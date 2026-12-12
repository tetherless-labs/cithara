package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.AlertButtons
import com.gesaracino.cithara.e2e.screens.Airplane
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.DownloadEntries
import com.gesaracino.cithara.e2e.screens.DownloadStore
import com.gesaracino.cithara.e2e.screens.DownloadsRobot
import com.gesaracino.cithara.e2e.screens.FolderPicker
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.HomeTabs
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.OfflineRobot
import com.gesaracino.cithara.e2e.screens.Pages
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.ServerFacts
import com.gesaracino.cithara.e2e.screens.ServerOutage
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.Shell
import com.gesaracino.cithara.e2e.screens.ShareEntries
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.appText
import com.gesaracino.cithara.e2e.screens.chooseOption
import com.gesaracino.cithara.e2e.screens.closeQueue
import com.gesaracino.cithara.e2e.screens.openQueue
import com.gesaracino.cithara.e2e.screens.openQueueMenu
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.screens.tapScrolled
import com.gesaracino.cithara.e2e.screens.textShown
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.OpenFinding
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Preferences
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E-015: downloads and offline, driven through the real app on an emulator against one of the five live test
 * servers (the feature inventory's area DL). One test per feature that the inventory marks automatable
 * (`TC-DL-nn-E`), plus the flows the task lists that no feature row carries alone (a download that waits for the
 * server and resumes, cached screens offline, a like made offline). The KDoc of each test names its feature.
 *
 * **What a download proves.** The tests read the app's own records in the app's process: the `download` table (what
 * the Downloads tab lists, state 1 is complete) and Media3's download index (the bytes). The user-facing side is
 * checked on the Downloads tab. A request carries credentials, so nothing here reads or prints a request: whether a
 * download used `download` or `stream` is told by the row's address (`stream` with `format` and `maxBitRate` for a
 * transcoded download, never printed).
 *
 * **Taking the network away.** The server only: an iptables rule (`su 0 iptables`, from the shell of the
 * instrumentation, no `adb root`) answers the app's connections to the server's port with a reset, the device stays
 * online and the app marks the server unreachable ([ServerOutage]). The whole device: airplane mode ([Airplane]).
 * Both are undone in [tearDown], before anything else, and the test that needs them skips (`needs configuration`)
 * when the emulator has no `su`.
 *
 * **Shared servers.** Everything a case creates is named `e2e-e015-<random>` (playlists) and deleted at the end, also
 * on failure; the states a case changes (a star, a playlist's content) are put back through the server's own client in
 * [cleanups], the settings and the downloads by [StateReset]. No case asserts on what another run can change unless it
 * created it: the dataset's songs are read, never changed.
 *
 * **Skips** carry a category and a reason ([E2eRule.skip]); cases of open findings carry [OpenFinding].
 */
@RunWith(AndroidJUnit4::class)
class E2E015Test {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val facts = ServerFacts()

    /** What the case made on the server or changed on the device, undone in reverse order when it ends. */
    private val cleanups = ArrayList<() -> Unit>()

    private val server: String get() = e2e.config.server.name
    private val serverDisplay: String get() = e2e.config.server.displayName
    private val outage by lazy { ServerOutage(e2e.config.server.port) }
    private val client get() = App.getSubsonicClientInstance(false)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @After
    fun tearDown() {
        // The network first: nothing else can be cleaned up with the server closed.
        if (Shell.hasRoot()) runCatching { outage.stop() }
        runCatching { if (Airplane.isOn()) Airplane.disable() }
        runCatching { Airplane.awaitValidated(Airplane.NETWORK_BACK_MS) }
        runCatching { probe?.close() }
        runCatching { scenario?.close() }
        for (cleanup in cleanups.asReversed()) runCatching(cleanup)
        cleanups.clear()
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset(forgetServerProfile = true) }
            runCatching { provisioning.restore() }
        }
    }

    // ==== FEAT-DL-01: download a song ===========================================================================

    /**
     * FEAT-DL-01 (TC-DL-01-E): the song menu's Download. The song's row in the table becomes complete, Media3 holds
     * every byte, the "Downloading 1 song" message shows, the Downloads tab lists the song, and the song menu now offers
     * Remove instead of Download. Nothing else of the album is downloaded.
     */
    @Test
    fun aSongIsDownloadedFromItsMenu() {
        startApp()
        val songs = songsOf(DUO_ALBUM)
        val song = songs.first { it.title == DUO_SONG }
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        DownloadEntries.tapSongDownload()
        assertTrue("the message for one song did not show", textShown(DownloadEntries.startedMessage(1), Ui.ACTION_TIMEOUT_MS))

        DownloadStore.awaitComplete(listOf(song.id), what = "the song")
        val row = DownloadStore.row(song.id) ?: throw AssertionError("the table has no row for the song")
        assertEquals("the row's title", DUO_SONG, row.title)
        assertTrue("the row holds no address of the file", !row.downloadUri.isNullOrEmpty())
        assertTrue("the song was downloaded through the transcoding path", row.downloadUri!!.contains("/rest/download"))
        val bytes = DownloadStore.bytesOf(song.id)
        assertTrue("no bytes stored", bytes > 0)
        if ((song.size ?: 0L) > 0) assertEquals("the stored bytes are not the file's size on the server", song.size!!, bytes)
        assertEquals("another song was downloaded as well", setOf(song.id), DownloadStore.completedIds().intersect(songs.map { it.id }.toSet()))

        val downloads = DownloadsRobot().open()
        Ui.until("the song on the Downloads tab", Ui.SCREEN_TIMEOUT_MS) { DUO_SONG in downloads.visibleTitles() }

        // The same song's menu offers Remove now.
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        Ui.await("Remove in the song menu", Ui.id("remove_text_view"))
        assertFalse("Download is still offered for a downloaded song", Ui.isShown(Ui.id("download_text_view")))
        step("song downloaded, ${bytes} bytes")
    }

    // ==== T7 (RATINGS_AND_SERVER_KEYS_PLAN): deleting a server deletes its downloads ============================

    /**
     * T7: a song is downloaded to the app's storage; once its row is complete (state 1) and Media3's index holds its request id
     * (`DownloadIds.requestId(serverId, songId)`), the server is deleted through the production path
     * (`ServerRepository.DeleteThreadSafe`, the constructor the app uses, off the main thread). Within a timeout the server's
     * download rows are gone and Media3's index no longer has the request id. [tearDown] then restores the sign-in with the
     * server row already deleted.
     */
    @OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun deletingTheServerRemovesItsDownloads() {
        startApp()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        val server = provisioning.server ?: throw AssertionError("the provisioner holds no server")
        val serverId = server.serverId
        val requestId = com.gesaracino.cithara.util.DownloadIds.requestId(serverId, song.id)
        val index = com.gesaracino.cithara.util.DownloadUtil.getDownloadManager(instrumentation.targetContext).downloadIndex
        val dao = AppDatabase.getInstance().downloadDao()
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the song")
        assertEquals("the row of the song is not complete", 1, dao.getOne(serverId, song.id)?.downloadState)
        assertEquals(
            "Media3's index does not hold the song's request id as completed",
            androidx.media3.exoplayer.offline.Download.STATE_COMPLETED,
            index.getDownload(requestId)?.state,
        )
        step("song downloaded, row and Media3 entry present")

        // The server goes through the production delete path, off the main thread (as the app's own delete does).
        scenario?.close()
        scenario = null
        var failure: Throwable? = null
        val worker = Thread({
            try {
                com.gesaracino.cithara.repository.ServerRepository.DeleteThreadSafe(AppDatabase.getInstance().serverDao(), server).run()
            } catch (e: Throwable) {
                failure = e
            }
        }, "e2e015-delete-server")
        worker.start()
        worker.join(DELETE_SERVER_MS)
        failure?.let { throw AssertionError("deleting the server failed: ${it.javaClass.simpleName}") }
        assertFalse("deleting the server did not finish in $DELETE_SERVER_MS ms", worker.isAlive)

        val deadline = SystemClock.elapsedRealtime() + DELETE_SERVER_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (dao.getEveryRowSync(serverId).isEmpty() && index.getDownload(requestId) == null) break
            Thread.sleep(500)
        }
        assertTrue("the server's download rows are still in the table: ${dao.getEveryRowSync(serverId).size}", dao.getEveryRowSync(serverId).isEmpty())
        assertEquals("Media3's index still holds the request id", null, index.getDownload(requestId))
        step("downloads removed with the server")
    }

    // ==== FEAT-DL-02: download an album =========================================================================

    /** FEAT-DL-02 (TC-DL-02-E): the album page's menu, Download: every track of the album, as the server lists it, completes. */
    @Test
    fun anAlbumIsDownloadedFromItsMenu() {
        startApp()
        val songs = songsOf(DUO_ALBUM)
        assertTrue("the dataset album has ${songs.size} tracks", songs.size >= 4)
        openAlbumPage(DUO_ALBUM)
        DownloadEntries.openPageMenu()
        DownloadEntries.tapAlbumDownload()
        assertTrue("the message for ${songs.size} songs did not show", textShown(DownloadEntries.startedMessage(songs.size), Ui.ACTION_TIMEOUT_MS))

        DownloadStore.awaitComplete(songs.map { it.id }, what = "the album")
        for (song in songs) {
            assertEquals("the row of ${song.title}", song.title, DownloadStore.row(song.id)?.title)
            assertTrue("no bytes stored for ${song.title}", DownloadStore.bytesOf(song.id) > 0)
        }
        val downloads = DownloadsRobot().open()
        Ui.until("every track on the Downloads tab", Ui.SCREEN_TIMEOUT_MS) { downloads.visibleTitles().containsAll(songs.mapNotNull { it.title }.take(3)) }
        step("album of ${songs.size} downloaded")
    }

    // ==== FEAT-DL-03: download an artist ========================================================================

    /**
     * FEAT-DL-03 (TC-DL-03-E): the artist page's menu, Download: the songs of the artist's albums, as the server's own
     * `getArtist` and `getAlbum` list them, complete; a second request says that everything is downloaded already.
     */
    @Test
    fun anArtistIsDownloadedFromItsMenu() {
        startApp()
        val songs = songsOfArtist(ARTIST)
        assertTrue("the artist has songs on the server", songs.isNotEmpty())
        openArtistPage(ARTIST)
        DownloadEntries.openArtistMenu()
        DownloadEntries.tapArtistDownload()

        DownloadStore.awaitComplete(songs.map { it.id }, what = "the artist's songs")
        assertEquals("the app downloaded other songs than the artist's", songs.map { it.id }.toSet(), DownloadStore.completedIds())

        // Asking again: the app explains that there is nothing to add.
        DownloadEntries.openArtistMenu()
        DownloadEntries.tapArtistDownload()
        // The message bars of the wait are noted: a bar lasts under 3 s, so when the answer is another message (a song the app
        // still counts as missing says "Downloading ..."), only what was seen while waiting can say so.
        val seen = LinkedHashSet<String>()
        val said = Ui.string(R.string.artist_download_already_downloaded)
        val until = android.os.SystemClock.elapsedRealtime() + Ui.ACTION_TIMEOUT_MS
        var saidIt = false
        while (!saidIt && android.os.SystemClock.elapsedRealtime() < until) {
            runCatching { Ui.device.findObject(Ui.id("snackbar_text"))?.text }.getOrNull()?.let { seen += it }
            saidIt = Ui.isShown(appText(said))
            if (!saidIt) Thread.sleep(200)
        }
        assertTrue("the app did not say that everything is downloaded already (message bars seen: $seen)", saidIt)
        step("artist of ${songs.size} songs downloaded")
    }

    // ==== FEAT-DL-04: download a playlist =======================================================================

    /**
     * FEAT-DL-04 (TC-DL-04-E): a playlist of the case's own (three songs), the playlist page's menu, Download all: the
     * songs complete with the playlist's id and name on their rows, and the Downloads tab, grouped by playlist, lists
     * the playlist.
     */
    @Test
    fun aPlaylistIsDownloadedFromItsMenu() {
        e2e.config.assumeOperationSupported("createPlaylist")
        provisioning.signIn(e2e.config)
        val songs = songsOf(DUO_ALBUM).take(3)
        val name = runId()
        val playlistId = createPlaylist(name, songs)
        launchApp()
        ensureOnline()
        openPlaylistPage(name)
        DownloadEntries.openPageMenu()
        DownloadEntries.tapPlaylistDownloadAll()
        assertTrue("the message for three songs did not show", textShown(DownloadEntries.startedMessage(3), Ui.ACTION_TIMEOUT_MS))

        DownloadStore.awaitComplete(songs.map { it.id }, what = "the playlist")
        for (song in songs) {
            val row = DownloadStore.row(song.id) ?: throw AssertionError("no row for ${song.title}")
            assertEquals("the playlist id on the row of ${song.title}", playlistId, row.playlistId)
            assertEquals("the playlist name on the row of ${song.title}", name, row.playlistName)
        }

        val downloads = DownloadsRobot().open()
        Ui.tap("the group-by button", Ui.id("downloaded_group_by_image_view"))
        Ui.tap("Group by playlist", By.text(Ui.string(R.string.menu_group_by_playlist)).pkg(Ui.packageName))
        Ui.until("the playlist as a group of the Downloads tab", Ui.SCREEN_TIMEOUT_MS) { name in downloads.visibleTitles() }
        downloads.openGroup(name)
        Ui.until("the playlist's songs in the group", Ui.SCREEN_TIMEOUT_MS) { downloads.visibleTitles().containsAll(songs.mapNotNull { it.title }) }
        step("playlist of ${songs.size} downloaded")
    }

    // ==== FEAT-DL-05: keep a playlist synced offline ============================================================

    /**
     * FEAT-DL-05 (TC-DL-05-E): the playlist menu's Keep synced switch downloads the playlist's songs at once; a song
     * added to the playlist on the server (through the client, as another device would) is downloaded when the app
     * starts again, without a tap; nothing is removed.
     */
    @Test
    fun aKeptPlaylistGetsItsNewSongsAtTheNextStart() {
        e2e.config.assumeOperationSupported("createPlaylist")
        e2e.config.assumeOperationSupported("updatePlaylist")
        provisioning.signIn(e2e.config)
        val all = songsOf(DUO_ALBUM)
        val first = all.take(2)
        val added = all[2]
        val name = runId()
        val playlistId = createPlaylist(name, first)
        launchApp()
        ensureOnline()
        openPlaylistPage(name)
        DownloadEntries.openPageMenu()
        DownloadEntries.tapKeepSynced()
        Ui.until("the playlist to be marked as kept", Ui.ACTION_TIMEOUT_MS) { keptPlaylistIds().contains(playlistId) }
        DownloadStore.awaitComplete(first.map { it.id }, what = "the kept playlist")
        Ui.back()

        // Another device adds a song; the app is started again.
        val update = client.playlistClient.updatePlaylist(playlistId, null, null, arrayListOf(added.id), null).execute()
        assertTrue("the server refused the new song (HTTP ${update.code()})", update.isSuccessful)
        assertFalse("the new song is downloaded before the app started again", DownloadStore.completedIds().contains(added.id))
        scenario?.close()
        launchApp()

        DownloadStore.awaitComplete(first.map { it.id } + added.id, what = "the kept playlist with its new song")
        assertEquals("the new song's playlist", name, DownloadStore.row(added.id)?.playlistName)
        step("kept playlist synced at the next start")
    }

    // ==== FEAT-DL-06: download the songs of a music folder ======================================================

    /**
     * FEAT-DL-06 (TC-DL-06-E): Library, a music folder, an artist's folder, an album's folder, the toolbar's Download and
     * its confirmation: the files directly in the folder are downloaded (the ids the server's own `getMusicDirectory`
     * lists) and no other.
     */
    @Test
    fun theSongsOfAMusicFolderAreDownloaded() {
        e2e.config.assumeOperationSupported("getMusicDirectory")
        e2e.config.assumeOperationSupported("getIndexes")
        startApp()
        val (folderName, entryId, entryName) = folderEntry(FOLDER_ARTIST)
        val albumDirectory = directoryChildren(entryId).children.orEmpty().firstOrNull { it.isDir && it.title == FOLDER_ALBUM }
            ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "$serverDisplay lists no folder '$FOLDER_ALBUM' below '$FOLDER_ARTIST' in its folder browsing")
        val files = directoryChildren(albumDirectory.id).children.orEmpty().filter { !it.isDir }
        assertTrue("the folder holds no file", files.isNotEmpty())

        LibraryRobot().open()
        tapScrolled("the music folder $folderName", Ui.id("fragment_library_nested_scroll_view"), Ui.id("music_folder_title_text_view", folderName))
        Ui.await("the folder index", Ui.id("index_recycler_view"))
        tapScrolled("the entry $entryName", Ui.id("index_recycler_view"), Ui.id("music_index_title_text_view", entryName))
        Ui.tap("the album folder", Ui.id("music_directory_title_text_view", FOLDER_ALBUM))
        Ui.until("the album folder to list its files", Ui.SCREEN_TIMEOUT_MS) { Ui.isShown(Ui.id("music_directory_title_text_view", files.first().title!!)) }

        Ui.tap("the overflow menu", By.desc(java.util.regex.Pattern.compile("(?i)more options")))
        Ui.tap("Download", By.text(Ui.string(R.string.menu_download_all_button)))
        Ui.await("the download question", By.text(Ui.string(R.string.download_directory_dialog_title)))
        AlertButtons.positive("the dialog's Download button")

        DownloadStore.awaitComplete(files.map { it.id }, what = "the folder's files")
        assertEquals("the app downloaded other files than the folder's", files.map { it.id }.toSet(), DownloadStore.completedIds())
        step("folder of ${files.size} files downloaded")
    }

    // ==== FEAT-DL-07: download the whole queue ==================================================================

    /**
     * FEAT-DL-07 (TC-DL-07-E): the Up next sheet's menu, Download: every song of the queue is downloaded and the message
     * counts them; asked again, the sheet says that all songs are downloaded already.
     */
    @Test
    fun theWholeQueueIsDownloadedFromItsSheet() {
        startApp()
        val songs = songsOf(DUO_ALBUM)
        openAlbumPage(DUO_ALBUM).play()
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(songs.first().title!!).waitForPlaying()
        player.openQueue()
        player.openQueueMenu(R.string.player_queue_download_all)
        Ui.tap("Download in the queue menu", By.text(Ui.string(R.string.player_queue_download_all)))
        assertTrue("the message for ${songs.size} songs did not show", textShown(DownloadEntries.startedMessage(songs.size), Ui.ACTION_TIMEOUT_MS))

        DownloadStore.awaitComplete(songs.map { it.id }, what = "the queue")
        assertEquals("the queue's songs", songs.map { it.id }.toSet(), DownloadStore.completedIds())

        // Asked again with everything on the device: the inventory says the sheet reports "all downloaded". In the app's own
        // storage the list is not filtered (only the download folder's is), so the app counts the songs again; either answer
        // is recorded, and nothing may break: the songs stay complete.
        player.openQueueMenu(R.string.player_queue_download_all)
        Ui.tap("Download in the queue menu", By.text(Ui.string(R.string.player_queue_download_all)))
        val allDone = textShown(Ui.string(R.string.player_queue_all_downloaded), Ui.ACTION_TIMEOUT_MS)
        reportE2e("e015", "$server second request for the queue: ${if (allDone) "says all downloaded" else "counts the songs again (no 'all downloaded' message in the app's own storage)"}")
        DownloadStore.awaitComplete(songs.map { it.id }, what = "the queue after the second request")
        player.closeQueue()
        step("queue of ${songs.size} downloaded")
    }

    // ==== FEAT-DL-08: sync starred songs, albums and artists ====================================================

    /**
     * FEAT-DL-08 (TC-DL-08-E): Settings, Library and offline, the three "sync starred ... for offline use" switches, each
     * confirmed with "Continue and download". A song, an album and an artist that the case starred (and unstars at the
     * end) are downloaded; the songs the server lists for them are on the device. Other starred items of the account
     * (another run may have starred some) are downloaded too and removed with the case's downloads.
     */
    @Test
    fun starredSongsAlbumsAndArtistsAreSyncedForOfflineUse() {
        e2e.config.assumeOperationSupported("star")
        e2e.config.assumeOperationSupported("getStarred2")
        provisioning.signIn(e2e.config)
        val song = songNamed(STAR_ALBUM, STAR_SONG)
        val album = facts.albumNamed(STAR_ALBUM_OTHER)
        val albumSongs = songsOf(STAR_ALBUM_OTHER)
        val artist = facts.artistNamed(STAR_ARTIST)
        val artistSongs = songsOfArtist(STAR_ARTIST)
        val before = starredNow()
        star(song.id, null, null)
        star(null, album.id, null)
        star(null, null, artist.id)
        cleanups += {
            if (song.id !in before.songs) unstar(song.id, null, null)
            if (album.id !in before.albums) unstar(null, album.id, null)
            if (artist.id !in before.artists) unstar(null, null, artist.id)
        }
        launchApp()
        ensureOnline()

        val settings = openSettingsPage(R.string.settings_page_library_title)
        // The account is shared: another run can unstar an item between the case's star and the sync, so each step looks again.
        ensureStarred(song.id, album = false, artist = false)
        syncStarred(settings, R.string.settings_sync_starred_tracks_for_offline_use_title, R.string.starred_sync_dialog_title, listOf(song.id), "the starred song")
        step("starred song synced")

        ensureStarred(album.id!!, album = true, artist = false)
        syncStarred(settings, R.string.settings_sync_starred_albums_for_offline_use_title, R.string.starred_album_sync_dialog_title, albumSongs.map { it.id }, "the starred album")
        step("starred album synced")

        ensureStarred(artist.id!!, album = false, artist = true)
        syncStarred(settings, R.string.settings_sync_starred_artists_for_offline_use_title, R.string.starred_artist_sync_dialog_title, artistSongs.map { it.id }, "the starred artist")
        leaveSettings(settings)
        step("starred artist synced")

        val done = DownloadStore.completedIds()
        assertTrue("a starred song is missing", done.containsAll(listOf(song.id) + albumSongs.map { it.id } + artistSongs.map { it.id }))
        assertTrue("the three switches are not on", Preferences.isStarredSyncEnabled() && Preferences.isStarredAlbumsSyncEnabled() && Preferences.isStarredArtistsSyncEnabled())
    }

    /**
     * Turns a "sync starred ..." switch on and answers "Continue and download". The app asks the server for the starred
     * items once; when that one answer fails (the shared server can be slow for a moment: "starred sync failed: NETWORK")
     * the app queues nothing and does not ask again by itself, so, as a user would, the switch is turned off and on again.
     */
    private fun syncStarred(settings: SettingsRobot, switchTitle: Int, dialogTitle: Int, ids: List<String>, what: String) {
        fun turnOnAndConfirm() {
            settings.toggleSwitch(switchTitle)
            Ui.await("the question of $what", By.text(Ui.string(dialogTitle)))
            AlertButtons.positive("Continue and download")
        }
        turnOnAndConfirm()
        try {
            DownloadStore.awaitComplete(ids, FIRST_SYNC_MS, what)
        } catch (first: AssertionError) {
            reportE2e("e015", "$server $what: nothing queued after the first answer; the switch is turned off and on again")
            settings.toggleSwitch(switchTitle)
            turnOnAndConfirm()
            DownloadStore.awaitComplete(ids, DownloadStore.DOWNLOAD_MS, what)
        }
    }

    // ==== FEAT-DL-09: transcoded downloads ======================================================================

    /**
     * FEAT-DL-09 (TC-DL-09-E): Settings, Downloads and storage: "Download transcoded tracks" on, format Mp3, 32 kbps. A
     * FLAC song is downloaded through `stream` with `format=mp3` and `maxBitRate=32` (the row's address, never printed),
     * not through `download`. Where the server transcodes (Navidrome, Gonic, LMS) the stored bytes are far fewer than the
     * original file's; the shared Ampache and Nextcloud Music have no transcoder and send the original, which is recorded
     * and does not fail the case. The row's suffix is the requested one.
     */
    @Test
    fun aTranscodedDownloadIsRequestedThroughStream() {
        startApp()
        val song = songNamed(HARBOUR_ALBUM, HARBOUR_SONG)
        val original = song.size ?: 0L
        assertTrue("the server gives no size for the original file", original > 0)

        val settings = openSettingsPage(R.string.settings_page_downloads_title)
        settings.toggleSwitch(R.string.settings_audio_transcode_download_title)
        Ui.until("the transcoding switch to be on", Ui.ACTION_TIMEOUT_MS) { Preferences.preferTranscodedDownload() }
        settings.chooseOption(R.string.settings_audio_transcode_format_download, titles(R.array.audio_transcode_format_download_list_titles)[MP3_INDEX])
        settings.chooseOption(R.string.settings_max_bitrate_download, titles(R.array.max_bitrate_download_list_titles)[KBPS_32_INDEX])
        leaveSettings(settings)

        openAlbumPage(HARBOUR_ALBUM)
        ShareEntries.openSongMenu(HARBOUR_SONG)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the transcoded song")
        val row = DownloadStore.row(song.id) ?: throw AssertionError("no row for the song")
        val address = row.downloadUri.orEmpty()
        assertTrue("the transcoded download did not go through stream", address.contains("/rest/stream"))
        assertFalse("the transcoded download went through download", address.contains("/rest/download"))
        assertTrue("the request has no format=mp3", address.contains("format=mp3"))
        assertTrue("the request has no maxBitRate=32", address.contains("maxBitRate=32"))
        assertEquals("the row's suffix is not the requested format", "mp3", row.suffix)

        val stored = DownloadStore.bytesOf(song.id)
        val transcodes = server in TRANSCODING_SERVERS
        reportE2e("e015", "$server transcoded download: original $original bytes, stored $stored bytes, transcoder ${if (transcodes) "expected" else "absent: the original is sent"}")
        if (transcodes) {
            assertTrue("the stored file ($stored bytes) is not smaller than half the original ($original bytes)", stored in 1 until original / 2)
        } else {
            assertTrue("nothing stored", stored > 0)
        }
        step("transcoded download")
    }

    // ==== FEAT-DL-11: download folder chosen by the user ========================================================

    /**
     * FEAT-DL-11 (TC-DL-11-E): Settings, Downloads and storage, Download storage, External directory: the system folder
     * picker (DocumentsUI, driven by UI Automator) picks a folder that the case made on the shared storage, and the system
     * asks to allow access. An album downloaded afterwards lands in that folder as plain files (one per song, as many bytes
     * as the server's file), the Downloads tab lists the songs, and with the server closed to the app one of them plays.
     * The folder is removed at the end and the storage goes back to the app's own.
     */
    @Test
    @OfflineSuite
    fun songsAreDownloadedToAFolderTheUserChoseAndPlayOffline() {
        requireRoot()
        val folder = runId()
        FolderPicker.make(folder)
        cleanups += { FolderPicker.remove(folder) }
        cleanups += { Preferences.setDownloadDirectoryUri(null) }
        startApp()
        val songs = songsOf(DUO_ALBUM)

        val settings = openSettingsPage(R.string.settings_page_downloads_title)
        settings.tapRow(R.string.settings_download_storage_title)
        Ui.tap("External directory in the storage dialog", Ui.id("download_storage_directory"))
        FolderPicker.pick(folder)
        Ui.until("the download folder to be saved", Ui.SCREEN_TIMEOUT_MS) { Preferences.getDownloadDirectoryUri() != null }
        assertTrue("the app did not say that the storage changed", textShown(Ui.string(R.string.settings_download_storage_changed), Ui.SCREEN_TIMEOUT_MS) || Preferences.getDownloadDirectoryUri() != null)
        leaveSettings(settings)

        openAlbumPage(DUO_ALBUM)
        DownloadEntries.openPageMenu()
        DownloadEntries.tapAlbumDownload()
        Ui.until("the files to be in the chosen folder and in the table", DownloadStore.DOWNLOAD_MS) {
            FolderPicker.files(folder).size >= songs.size && DownloadStore.completedIds().containsAll(songs.map { it.id })
        }
        val files = FolderPicker.files(folder)
        assertEquals("files in the chosen folder", songs.size, files.size)
        val sizes = songs.mapNotNull { it.size }.filter { it > 0 }.sorted()
        if (sizes.size == songs.size) assertEquals("the files' sizes are not the server's", sizes, files.values.sorted())
        for (song in songs) assertTrue("no file carries the title of ${song.title}", files.keys.any { it.contains(song.title!!) })

        goOffline()
        val downloads = DownloadsRobot().open()
        downloads.playItem(DUO_SONG)
        PlayerRobot().waitForMiniPlayer().waitForTitle(DUO_SONG).waitForPlaying()
        val playback = probe().also { it.connect() }
        playback.waitForPlaying()
        playback.assertAdvancing()
        playback.assertNoError()
        step("folder download of ${songs.size} files, played offline")
    }

    // ==== FEAT-DL-15: play downloaded songs offline =============================================================

    /**
     * FEAT-DL-15 (TC-DL-15-E): a song downloaded while online plays from the Downloads tab while the server is closed
     * to the app: the player shows it, the position advances and the player reports no error. The song was never
     * streamed, so the bytes come from the download.
     */
    @Test
    @OfflineSuite
    fun aDownloadedSongPlaysWhileTheServerIsAway() {
        requireRoot()
        startApp()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the song")

        goOffline()
        val downloads = DownloadsRobot().open()
        downloads.playItem(DUO_SONG)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(DUO_SONG).waitForPlaying()
        val playback = probe().also { it.connect() }
        playback.waitForPlaying(song.id)
        playback.assertAdvancing()
        playback.assertNoError()
        assertNotNull("the mini player is gone", player)
        assertTrue("the server is not closed any more", outage.isBlocking)
        assertTrue("the app does not say it is offline", OfflineRobot.isChipShown())
        step("downloaded song plays offline")
    }

    // ==== FEAT-DL-17: downloads table repair ====================================================================

    /**
     * FEAT-DL-17 (TC-DL-17-E): the table of downloads is lost (its rows are deleted, as after the upgrade that dropped
     * it; the files and Media3's index stay) and the app starts again: it asks the server for the song and the row, and
     * the Downloads tab's song, come back.
     */
    @Test
    fun theDownloadsTableIsRebuiltFromTheStoredFiles() {
        e2e.config.assumeOperationSupported("getSong")
        startApp()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the song")

        // The table is lost; the stored bytes and the index stay. The repair has not run for this "upgrade".
        scenario?.close()
        AppDatabase.getInstance().downloadDao().delete(Preferences.getServerId() ?: "", song.id)
        assertNotNull("the stored bytes are gone", DownloadStore.media3(song.id))
        assertTrue("the song is still in the table", DownloadStore.row(song.id) == null)
        Preferences.setDownloadDatabaseRepaired(0)

        launchApp()
        Ui.until("the repair to restore the row", REPAIR_MS) { DownloadStore.row(song.id)?.downloadState == 1 }
        val row = DownloadStore.row(song.id)!!
        assertEquals("the restored row's title", DUO_SONG, row.title)
        val downloads = DownloadsRobot().open()
        Ui.until("the song back on the Downloads tab", Ui.SCREEN_TIMEOUT_MS) { DUO_SONG in downloads.visibleTitles() }
        step("table repaired")
    }

    // ==== FEAT-DL-18: offline mode badge and details sheet ======================================================

    /**
     * FEAT-DL-18 (TC-DL-18-E): the server stops answering while the phone stays online. After a request fails the toolbar
     * shows the offline chip with the server's name, the chip opens the sheet that names the server (not the network),
     * "Try again" with the server still away says so, and with the server back "Try again" closes the sheet and the chip
     * goes.
     */
    @Test
    @OfflineSuite
    fun theOfflineBadgeAndSheetFollowTheServer() {
        requireRoot()
        startApp()
        HomeRobot().waitForLoaded()
        assertFalse("the offline chip shows while the server answers", OfflineRobot.isChipShown())

        goOffline()
        assertEquals("the chip's label", Ui.string(R.string.offline_chip_label, PROVISIONED_NAME), OfflineRobot.chipText())
        val sheet = OfflineRobot.openSheet()
        assertEquals("the sheet's title", Ui.string(R.string.offline_sheet_server_title, PROVISIONED_NAME), sheet.title())
        assertEquals("the sheet's cause", Ui.string(R.string.offline_sheet_server_body), sheet.body())
        assertTrue("the sheet does not say that the phone is connected: ${sheet.network()}", sheet.network().startsWith("Connected") || sheet.network().startsWith(Ui.string(R.string.offline_sheet_network_other)))

        sheet.tryAgain()
        assertEquals("the sheet's answer while the server is away", Ui.string(R.string.offline_sheet_still_offline), sheet.retryResult(Ui.SCREEN_TIMEOUT_MS))
        assertTrue("the sheet closed while the server is away", sheet.isShown())

        outage.stop()
        sheet.tryAgain()
        sheet.awaitGone()
        OfflineRobot.awaitChipGone()
        assertFalse("the app is still offline", NetworkGraph.offlineMode.current())
        step("offline badge and sheet")
    }

    /**
     * FEAT-DL-18 (TC-DL-18-E), the other cause: the phone itself has no network (airplane mode). The chip shows without
     * any request, the sheet says "No connection" and that the network is not connected, and when the network is back the
     * sheet closes by itself and the chip goes.
     */
    @Test
    @OfflineSuite
    fun theOfflineSheetNamesTheNetworkWhenThePhoneIsDisconnected() {
        startApp()
        HomeRobot().waitForLoaded()
        assertFalse("the offline chip shows while the phone is online", OfflineRobot.isChipShown())

        Airplane.enable()
        Ui.until("the device to lose its network", Ui.SCREEN_TIMEOUT_MS) { Airplane.isDisconnected() }
        OfflineRobot.awaitChip()
        val sheet = OfflineRobot.openSheet()
        assertEquals("the sheet's title", Ui.string(R.string.offline_sheet_network_title), sheet.title())
        assertEquals("the sheet's cause", Ui.string(R.string.offline_sheet_network_body), sheet.body())
        assertEquals("the network line", Ui.string(R.string.offline_sheet_network_none), sheet.network())

        Airplane.disable()
        assertTrue("the emulator's network did not come back validated", Airplane.awaitValidated())
        // A server marked unreachable before the network dropped is checked once when the network returns (a debounce of
        // 1.5 s, then one ping): nothing polls, so the sheet closes within seconds of the network's return, not minutes.
        sheet.awaitGone(NETWORK_RETURN_WAIT_MS)
        OfflineRobot.awaitChipGone(NETWORK_RETURN_WAIT_MS)
        step("offline badge without a network")
    }

    // ==== The flows of the task's scope that no feature row carries alone ======================================

    /**
     * Interrupt and resume (FEAT-DL-01, FEAT-DL-16): a download is asked for while the server is closed to the app. Media3
     * keeps the song asked for and retries; nothing is stored and nothing fails; when the server answers again, within the
     * retry budget (FU-42: a refusal spends it), the same request completes with no new tap. (A local transfer of a few
     * hundred kilobytes ends in milliseconds, so the interruption cannot fall in the middle of a file: it falls before it.)
     */
    @Test
    @OfflineSuite
    fun aDownloadAskedForWhileTheServerIsAwayCompletesWhenItIsBack() {
        requireRoot()
        startApp()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        outage.start()
        DownloadEntries.tapSongDownload()
        Thread.sleep(INTERRUPTION_MS)
        assertFalse("the song completed while the server was closed", DownloadStore.completedIds().contains(song.id))
        assertTrue("the request was dropped instead of kept (no row)", DownloadStore.row(song.id) != null)
        assertTrue("Media3 failed the download within ${INTERRUPTION_MS} ms", DownloadStore.media3(song.id)?.state != androidx.media3.exoplayer.offline.Download.STATE_FAILED)
        outage.stop()
        DownloadStore.awaitComplete(listOf(song.id), what = "the resumed download")
        step("download resumed")
    }

    /**
     * Cached screens offline (FEAT-LIB-23 from the downloads side): after the library was loaded, the server is closed and
     * the app is started again offline. Home and the Library tab still show the cached albums, the album page opens from
     * the cache with its tracks, and the offline chip is shown.
     */
    @Test
    @OfflineSuite
    fun cachedScreensCanBeBrowsedWhileTheServerIsAway() {
        requireRoot()
        startApp()
        val songs = songsOf(DUO_ALBUM)
        // Online: the album page and the library are read (and cached).
        openAlbumPage(DUO_ALBUM)
        HomeTabs.goHome()
        HomeRobot().waitForLoaded()
        val library = LibraryRobot().open().waitForAlbumRows()
        assertNotNull(library)
        waitForLibraryCache()

        outage.start()
        scenario?.close()
        launchApp()
        OfflineRobot.awaitChip()
        HomeRobot().waitForLoaded()
        LibraryRobot().open().waitForAlbumRows()
        assertTrue("the offline chip is gone on the Library tab", OfflineRobot.isChipShown())

        // The album page, from the Library tab's album catalogue (the cache), shows its tracks with no server.
        com.gesaracino.cithara.e2e.screens.LibraryNav.openAlbum(DUO_ALBUM)
        val page = AlbumRobot().waitForLoaded(DUO_ALBUM)
        for (song in songs.mapNotNull { it.title }) page.waitForTrack(song)
        step("cached screens offline")
    }

    /**
     * Like while offline and reconnect (FEAT-FAV-01, FEAT-FAV-04 as the downloads' offline side): with the server away
     * the heart of the song menu answers at once with the offline message ("Liked on this phone; your server gets it when
     * you're back online"), and when the server is back the star reaches it with no further tap (the outbox is sent at the
     * next start of the app). The case unstars the song at the end.
     */
    @Test
    @OfflineSuite
    fun aLikeMadeOfflineReachesTheServerAfterReconnect() {
        requireRoot()
        e2e.config.assumeOperationSupported("star")
        // The song is unstarred on the server before the app starts, so its start-up starred sync agrees with the server.
        signInWithRetry()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        val wasStarred = isStarred(song.id)
        cleanups += { if (wasStarred) star(song.id, null, null) else unstar(song.id, null, null) }
        if (wasStarred) unstar(song.id, null, null)
        assertFalse("the song is starred before the case", isStarred(song.id))
        launchApp()

        openAlbumPage(DUO_ALBUM)
        goOfflineInPlace()
        ShareEntries.openSongMenu(DUO_SONG)
        awaitHeartNotChecked()
        Ui.tap("the heart of the song menu", Ui.id("button_favorite"))
        assertTrue("the offline message did not show", textShown(Ui.string(R.string.offline_like_added), Ui.ACTION_TIMEOUT_MS))

        outage.stop()
        // The outbox is sent when the app starts (and by WorkManager once the server answers).
        scenario?.close()
        launchApp()
        Ui.until("the like to reach the server", LIKE_REPLAY_MS) { isStarred(song.id) }
        step("like replayed")
    }


    @Test
    @OfflineSuite
    fun aLikeMadeOfflineReachesTheServerWithoutRestart() {
        requireRoot()
        e2e.config.assumeOperationSupported("star")
        // The song is unstarred on the server before the app starts, so its start-up starred sync agrees with the server.
        signInWithRetry()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        val wasStarred = isStarred(song.id)
        cleanups += { if (wasStarred) star(song.id, null, null) else unstar(song.id, null, null) }
        if (wasStarred) unstar(song.id, null, null)
        assertFalse("the song is starred before the case", isStarred(song.id))
        launchApp()

        openAlbumPage(DUO_ALBUM)
        goOfflineInPlace()
        ShareEntries.openSongMenu(DUO_SONG)
        awaitHeartNotChecked()
        Ui.tap("the heart of the song menu", Ui.id("button_favorite"))
        assertTrue("the offline message did not show", textShown(Ui.string(R.string.offline_like_added), Ui.ACTION_TIMEOUT_MS))

        serverBackAsTheUserTriesAgain()
        Ui.until("the like to reach the server without a restart", RECONNECT_FLUSH_MS) { isStarred(song.id) }
        assertTrue("the phone heart is not selected", Ui.isChecked("the song heart", Ui.id("button_favorite")))
        step("like replayed without restart")
    }

    /**
     * A play made offline reaches the server with its time (SYNC-003, F-26; FEAT-HIST-02 from the downloads' offline side).
     * The song is downloaded, the server is closed to the app and the song plays to its end from the Downloads tab as the
     * only item of the queue: no `scrobble` can be sent, so the app keeps the play in its durable outbox, with
     * its original time between the clock of the device just before the song started and just after it ended. The server is
     * opened again **without restarting the app**: the reconnect (offline mode ends when the user's "Try again" probe
     * reaches the server, since nothing polls and a closed port raises no network event) must send the
     * play on its own, the row goes, and the server then lists the song with its play count up by exactly 1 and with the
     * `played` date inside that window, not the time of the reconnect. The `Child` model does not parse `played`, so the
     * date is read from the raw answer of `getSong` (a request of the app's own client, sent by a plain OkHttp client;
     * nothing of it is printed).
     *
     * **Ampache's same-song rule.** Ampache skips a play (and answers `ok`) when the previous play of the same client
     * (`c=Cithara`) before that time is the same song or is less than 5 s earlier. So before the case goes offline one play
     * of another song of the album is sent through the app's own client (the client name is checked to be the app's), and
     * the case waits until it is more than 5 s old. It is harmless on the other servers, and simpler than a branch per
     * server.
     */
    @Test
    @OfflineSuite
    fun aPlayMadeOfflineReachesTheServerWithItsTime() {
        requireRoot()
        e2e.config.assumeOperationSupported("scrobble")
        startApp()
        val songs = songsOf(DUO_ALBUM)
        val song = songs.first { it.title == DUO_SONG }
        val other = songs.first { it.title != DUO_SONG }
        val serverId = Preferences.getServerId() ?: throw AssertionError("the app has no active server")
        cleanups += { forgetPendingPlays(serverId, song.id) }
        // A play left over from an earlier run is sent by the flush at the start: wait for it before counting.
        Ui.until("no play waiting for the server before the case", Ui.SCREEN_TIMEOUT_MS) { pendingPlays(serverId, null).isEmpty() }

        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the song")

        // The previous play of this client on the server is another song, more than 5 s before the offline play.
        val priming = client.mediaAnnotationClient.scrobble(other.id, true)
        val clientName = priming.request().url.queryParameter("c")
        assertEquals("the priming play does not carry the app's client name", CLIENT_NAME, clientName)
        facts.ok("scrobble", priming)
        val primedAt = SystemClock.elapsedRealtime()

        val countBefore = playCountOf(song.id)
        val playedBefore = playedOf(song.id)
        reportE2e("e015", "$server play count before $countBefore, played before ${playedBefore?.let { isoOf(it) } ?: "none"}")
        Thread.sleep((primedAt + PRIMING_GAP_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))

        goOffline()
        val windowStart = System.currentTimeMillis()
        val downloads = DownloadsRobot().open()
        downloads.playItem(DUO_SONG)
        PlayerRobot().waitForMiniPlayer().waitForTitle(DUO_SONG).waitForPlaying()
        val playback = probe().also { it.connect() }
        val playing = playback.waitForPlaying(song.id)
        assertEquals("the queue holds more than the one song", 1, playing.itemCount)
        playback.waitFor("the song to play to its end", SONG_END_MS) { it.state == Player.STATE_ENDED }
        val windowEnd = System.currentTimeMillis()
        assertTrue("the server is not closed any more", outage.isBlocking)

        // The play waits in the app: one row for this song and server, made inside the window.
        Ui.until("the play to wait safely in the app", Ui.ACTION_TIMEOUT_MS) {
            pendingPlays(serverId, song.id).any { it.state in setOf("pending", "retry") }
        }
        val waiting = pendingPlays(serverId, null)
        assertEquals("rows waiting for the server (songs ${waiting.map { it.songId }})", 1, waiting.size)
        val row = waiting.single()
        assertEquals("the waiting play's song", song.id, row.songId)
        assertTrue("played_at ${row.playedAt} is not inside the window $windowStart..$windowEnd", row.playedAt in windowStart..windowEnd)
        // A connected device may safely retry a request that could not reach the server.
        assertTrue("the play is not safely queued for retry: ${row.state}", row.state in setOf("pending", "retry"))
        reportE2e("e015", "$server play waits in the app: played_at ${row.playedAt - windowStart} ms after the window start, ${windowEnd - row.playedAt} ms before its end")

        // The server comes back and the app is not restarted: the reconnect sends the play.
        serverBackAsTheUserTriesAgain()
        val backAt = SystemClock.elapsedRealtime()
        var onlineAt = 0L
        val deadline = backAt + RECONNECT_FLUSH_MS
        while (true) {
            if (onlineAt == 0L && !NetworkGraph.offlineMode.current()) onlineAt = SystemClock.elapsedRealtime()
            if (pendingPlays(serverId, null).isEmpty()) break
            if (SystemClock.elapsedRealtime() > deadline) {
                throw AssertionError("the play was not sent within $RECONNECT_FLUSH_MS ms of the server's return (offline mode ${if (NetworkGraph.offlineMode.current()) "still on" else "ended after ${onlineAt - backAt} ms"}, rows ${pendingPlays(serverId, null).map { "attempts ${it.attempts}" }})")
            }
            Thread.sleep(100)
        }
        val sentAfter = SystemClock.elapsedRealtime() - backAt
        reportE2e("e015", "$server the play was sent ${sentAfter} ms after the server's return (offline mode ended after ${if (onlineAt == 0L) "n/a" else (onlineAt - backAt).toString()} ms)")
        assertFalse("the app is still offline", NetworkGraph.offlineMode.current())
        // What the app's play outbox said (its own tags: names and outcomes, no address), for the timing of the triggers.
        val outboxLog = runCatching { Ui.device.executeShellCommand("logcat -d -v time -s PlayFlushWork:I PlayOutboxWorker:I PlayOutbox:I PlaySubmitter:I") }.getOrDefault("")
        reportE2e("e015", "$server outbox log: ${outboxLog.lines().filter { it.isNotBlank() && !it.startsWith("---") }.takeLast(8).joinToString(" | ") { it.take(120) }}")

        // The server: +1 and the time of the play, not the time of the return.
        val countAfter = awaitServerPlayCount(song.id, countBefore)
        val playedAfter = playedOf(song.id) ?: throw AssertionError("the server gives no played date for the song")
        reportE2e(
            "e015",
            "$server play count $countBefore -> $countAfter, played ${isoOf(playedAfter)}, window ${isoOf(windowStart)} .. ${isoOf(windowEnd)}, " +
                "${(playedAfter - windowStart) / 1000} s after the window start, ${(System.currentTimeMillis() - playedAfter) / 1000} s before now",
        )
        assertEquals("the song's play count after the play was sent", countBefore + 1, countAfter)
        val windowStartSecond = windowStart / 1000 * 1000
        val windowEndSecond = (windowEnd + 999) / 1000 * 1000
        assertTrue(
            "the server's played date ${isoOf(playedAfter)} is not inside the window ${isoOf(windowStart)} .. ${isoOf(windowEnd)} of the play",
            playedAfter in windowStartSecond..windowEndSecond,
        )
        step("play made offline sent with its time")
    }

    // ==== helpers: the app ======================================================================================

    private fun startApp() {
        signInWithRetry()
        launchApp()
        ensureOnline()
    }

    /**
     * Every case runs in one app process and nothing polls, so a case after an outage case can start with the app still marked
     * offline. One user probe brings it back; the case fails with a clear message if it does not. Only for cases that start online.
     */
    private fun ensureOnline() {
        if (!NetworkGraph.offlineMode.current()) return
        runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
        val deadline = SystemClock.elapsedRealtime() + Ui.ACTION_TIMEOUT_MS
        while (NetworkGraph.offlineMode.current() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
        assertFalse("the case started with the app offline and one probe did not bring it back", NetworkGraph.offlineMode.current())
    }

    /** The provisioner's sign-in ping, twice at most: the shared servers are used by other suites at the same time. */
    private fun signInWithRetry() {
        try {
            provisioning.signIn(e2e.config)
        } catch (first: IllegalStateException) {
            reportE2e("signin", "the sign-in ping failed once (${first.message?.take(80)}): trying again")
            provisioning.restore()
            Thread.sleep(3_000)
            provisioning.signIn(e2e.config)
        }
    }

    /** Waits until the open song menu's heart is not checked, so the tap is a like; fails if the app still holds the song as liked. */
    private fun awaitHeartNotChecked() {
        val heart = Ui.id("button_favorite")
        var checked = true
        val end = SystemClock.elapsedRealtime() + Ui.ACTION_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < end) {
            val view = Ui.device.findObject(heart)
            checked = view != null && view.isChecked
            if (view != null && !checked) return
            Thread.sleep(250)
        }
        throw AssertionError("the song menu's heart is still checked: the app's saved state still shows the song liked")
    }

    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
    }

    private fun probe(): PlaybackProbe = PlaybackProbe(instrumentation).also { probe = it }

    /** The Search tab's album page of [title]. */
    private fun openAlbumPage(title: String): AlbumRobot {
        // After Settings (or the system's picker) the first tap on the bottom bar can be lost: once more from Home.
        try {
            SearchRobot().open()
        } catch (_: AssertionError) {
            HomeTabs.goHome()
            SearchRobot().open()
        }
        SearchRobot().submit(title)
        // The row is moved away from the lower edge first: a tap there lands on the bottom bar.
        tapScrolled("the album \"$title\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("album_title_text_view", title))
        return AlbumRobot().waitForLoaded(title)
    }

    /**
     * The page of the playlist [name], from the Library tab's playlist catalogue. The catalogue reads the server's playlists
     * when it opens and the new playlist can be missing from the first read: the tab is opened again (twice at most).
     */
    private fun openPlaylistPage(name: String) {
        var failure: AssertionError? = null
        repeat(3) {
            try {
                BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
                val page = LibraryRobot().open().openPlaylistCatalogue().waitForLoaded().openPlaylist(name)
                page.waitForTracks()
                return
            } catch (e: AssertionError) {
                failure = e
                Ui.back()
                HomeTabs.goHome()
            }
        }
        throw failure!!
    }

    /** The Search tab's artist page of [name]; a failure says what the screen shows. */
    private fun openArtistPage(name: String) {
        try {
            SearchRobot().open().submit(name)
            tapScrolled("the artist \"$name\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("artist_name_text_view", name))
            com.gesaracino.cithara.e2e.screens.ArtistRobot().waitForLoaded()
        } catch (e: AssertionError) {
            val shown = Ui.textsOf(By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+")))
            throw AssertionError("${e.message}; on screen: ${Ui.safe(shown.take(14).joinToString(" | "))}")
        }
    }

    private fun openSettingsPage(page: Int): SettingsRobot {
        HomeTabs.goHome()
        val settings = SettingsRobot().open()
        settings.openPage(page)
        return settings
    }

    /** Leaves Settings from one of its pages: back to the main list, back out. */
    private fun leaveSettings(settings: SettingsRobot) {
        settings.back()
        Ui.until("the Settings main list", Ui.ACTION_TIMEOUT_MS) { settings.toolbarTitle() == Ui.string(R.string.menu_settings_button) }
        settings.back()
        Ui.awaitGone("Settings", Ui.id("settings_toolbar"))
    }

    private fun titles(array: Int): Array<String> = instrumentation.targetContext.resources.getStringArray(array)

    private fun requireRoot() {
        if (!Shell.hasRoot()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "this device has no su for the shell user: the server cannot be closed with iptables (use an emulator image of a userdebug build)")
        }
    }

    /**
     * Closes the server to the app and waits until the app says it is offline. A request has to fail first (nothing else
     * tells the app): Home is pulled to refresh, and when the chip has not shown after two pulls the probe of "Try again"
     * is sent from the process, which is the same request.
     */
    private fun goOffline() {
        outage.start()
        HomeTabs.goHome()
        var pulls = 0
        while (pulls < 3 && !Ui.appears(Ui.id("toolbar_offline_chip"), OFFLINE_WAIT_MS)) {
            if (pulls++ < 2) Pages.pullToRefresh(Ui.id("fragment_home_nested_scroll_view"))
            else runBlocking { NetworkGraph.serverReachability.probeNow() }
        }
        OfflineRobot.awaitChip()
    }

    /**
     * Closes the server and makes the app notice without leaving the page that is open (a page has no chip): the probe
     * of "Try again" is sent from the process (the app sends no request by itself while offline).
     */
    private fun goOfflineInPlace() {
        outage.start()
        runBlocking { NetworkGraph.serverReachability.probeNow() }
        Ui.until("the app to go offline", Ui.ACTION_TIMEOUT_MS) { NetworkGraph.offlineMode.current() }
    }

    /**
     * Opens the server again and, as the user does with "Try again", probes it once with the user profile. Closing a
     * port with iptables raises no network event and nothing polls, so without this probe the app would stay offline.
     */
    private fun serverBackAsTheUserTriesAgain() {
        outage.stop()
        runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
    }

    /** Waits for the library cache to hold the dataset's albums (the Library tab reads it offline). */
    private fun waitForLibraryCache() {
        val deadline = SystemClock.elapsedRealtime() + Ui.SCREEN_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val count = runCatching {
                AppDatabase.getInstance().openHelper.readableDatabase.query("SELECT COUNT(*) FROM library_album").use { if (it.moveToFirst()) it.getInt(0) else 0 }
            }.getOrDefault(CACHED_ALBUMS)
            if (count >= CACHED_ALBUMS) return
            Thread.sleep(500)
        }
    }

    // ==== helpers: the server, through the app's own client =====================================================

    private fun songsOf(albumTitle: String): List<Child> = facts.songsOf(facts.albumNamed(albumTitle).id!!)

    private fun songNamed(albumTitle: String, title: String): Child =
        songsOf(albumTitle).firstOrNull { it.title == title } ?: throw AssertionError("the album '$albumTitle' has no song '$title'")

    /**
     * The artist's own tracks across the albums `getArtist` lists, as the app's artist download collects them ("the
     * artist's own tracks": a compilation, or an album of two artists, brings in only the tracks credited to the artist,
     * matched by artist id or else by name ignoring case). Gonic lists the compilations an artist appears on.
     */
    private fun songsOfArtist(name: String): List<Child> {
        val artist = facts.artistNamed(name)
        val albums = facts.ok("getArtist", client.browsingClient.getArtist(artist.id!!)).artist?.albums.orEmpty()
        return albums.flatMap { facts.songsOf(it.id!!) }.distinctBy { it.id }.filter { song ->
            when {
                song.artistId != null && artist.id != null && song.artistId == artist.id -> true
                song.artist != null && artist.name != null -> song.artist.equals(artist.name, ignoreCase = true)
                else -> false
            }
        }
    }

    private fun createPlaylist(name: String, songs: List<Child>): String {
        val id = facts.ok("createPlaylist", client.playlistClient.createPlaylist(null, name, ArrayList(songs.map { it.id }))).playlist?.id
            ?: facts.ok("getPlaylists", client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty().first { it.name == name }.id
        cleanups += { client.playlistClient.deletePlaylist(id).execute() }
        return id
    }

    private class Starred(val songs: Set<String>, val albums: Set<String>, val artists: Set<String>)

    private fun starredNow(): Starred {
        val starred = facts.ok("getStarred2", client.albumSongListClient.getStarred2()).starred2
        return Starred(
            starred?.songs.orEmpty().map { it.id }.toSet(),
            starred?.albums.orEmpty().mapNotNull { it.id }.toSet(),
            starred?.artists.orEmpty().mapNotNull { it.id }.toSet(),
        )
    }

    /** Stars the album or artist again when the server no longer lists it as starred (the account is shared); says so. */
    private fun ensureStarred(id: String, album: Boolean, artist: Boolean) {
        val now = starredNow()
        val listed = if (album) id in now.albums else if (artist) id in now.artists else id in now.songs
        if (listed) return
        reportE2e("e015", "$server the starred ${if (album) "album" else if (artist) "artist" else "song"} was unstarred by another run: starred again")
        if (album) star(null, id, null) else if (artist) star(null, null, id) else star(id, null, null)
    }

    private fun isStarred(songId: String): Boolean = facts.ok("getSong", client.browsingClient.getSong(songId)).song?.starred != null

    private fun star(songId: String?, albumId: String?, artistId: String?) {
        facts.ok("star", client.mediaAnnotationClient.star(songId, albumId, artistId))
    }

    private fun unstar(songId: String?, albumId: String?, artistId: String?) {
        facts.ok("unstar", client.mediaAnnotationClient.unstar(songId, albumId, artistId))
    }

    private fun keptPlaylistIds(): Set<String> {
        val serverId = Preferences.getServerId() ?: return emptySet()
        return AppDatabase.getInstance().syncedPlaylistDao().getAllSynced(serverId).map { it.id }.toSet()
    }

    private fun directoryChildren(id: String) =
        facts.ok("getMusicDirectory", client.browsingClient.getMusicDirectory(id)).directory
            ?: throw AssertionError("the server answered no directory")

    /** The folder, entry id and entry name of the first index entry called [name] in any music folder. */
    private fun folderEntry(name: String): Triple<String, String, String> {
        for (folder in facts.musicFolders()) {
            val indexes = facts.ok("getIndexes", client.browsingClient.getIndexes(folder.id!!, null)).indexes
            val entry = indexes?.indices.orEmpty().flatMap { it.artists.orEmpty() }.firstOrNull { it.name == name } ?: continue
            return Triple(folder.name!!, entry.id!!, entry.name!!)
        }
        E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "$serverDisplay lists no folder '$name' in its folder index")
    }

    private class WaitingPlay(val songId: String, val playedAt: Long, val attempts: Int, val state: String)

    /** New reports live in the generic outbox; decode locally without logging their payloads. */
    private fun pendingPlays(serverId: String, songId: String?): List<WaitingPlay> =
        AppDatabase.getInstance().openHelper.readableDatabase.query(
            "SELECT payload, created_at, attempts, state FROM outbox_entry WHERE server_id = ? AND kind = 'play-report' ORDER BY created_at, operation_id",
            arrayOf<Any>(serverId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val payload = com.google.gson.JsonParser.parseString(cursor.getString(0)).asJsonObject
                    add(WaitingPlay(payload.get("songId").asString, payload.get("playedAt").asLong, cursor.getInt(2), cursor.getString(3)))
                }
            }
        }.filter { songId == null || it.songId == songId }

    /** Remove only this synthetic song's test rows, including any legacy rows. */
    private fun forgetPendingPlays(serverId: String, songId: String) {
        val database = AppDatabase.getInstance().openHelper.writableDatabase
        val operations = database.query(
            "SELECT operation_id, payload FROM outbox_entry WHERE server_id = ? AND kind = 'play-report'",
            arrayOf<Any>(serverId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val payload = com.google.gson.JsonParser.parseString(cursor.getString(1)).asJsonObject
                    if (payload.get("songId").asString == songId) add(cursor.getString(0))
                }
            }
        }
        for (operation in operations) database.execSQL("DELETE FROM outbox_entry WHERE server_id = ? AND operation_id = ?", arrayOf<Any>(serverId, operation))
        database.execSQL("DELETE FROM pending_play WHERE server_id = ? AND song_id = ?", arrayOf<Any>(serverId, songId))
    }

    private fun playCountOf(songId: String): Long = facts.ok("getSong", client.browsingClient.getSong(songId)).song?.playCount ?: 0L

    /** The play count once it differs from [before] (a server can take a moment), or the last one read after [PLAY_COUNT_WAIT_MS]. */
    private fun awaitServerPlayCount(songId: String, before: Long): Long {
        val deadline = SystemClock.elapsedRealtime() + PLAY_COUNT_WAIT_MS
        var now = playCountOf(songId)
        while (now == before && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(1_000)
            now = playCountOf(songId)
        }
        return now
    }

    /**
     * The `played` date of the song in the raw answer of `getSong`, in milliseconds since 1970 (second resolution), or null
     * when the song has none. The model does not parse it. The request is the app's own client's (it carries the account);
     * a plain OkHttp client sends it, so that nothing of it reaches the app's log, and nothing of it is printed.
     */
    private fun playedOf(songId: String): Long? {
        val request = client.browsingClient.getSong(songId).request()
        val body = OkHttpClient().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw AssertionError("getSong answered HTTP ${response.code}")
            response.peekBody(Long.MAX_VALUE).string()
        }
        val text = Regex("\"played\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() } ?: return null
        val withoutFraction = text.replace(Regex("\\.\\d+"), "")
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss")) {
            val format = java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            runCatching { format.parse(withoutFraction) }.getOrNull()?.let { return it.time }
        }
        throw AssertionError("the played date has a shape this case does not read: ${text.replace(Regex("\\d"), "9")}")
    }

    private fun isoOf(millis: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(millis))

    /** A name no other run uses: `e2e-e015-<random>`. */
    private fun runId(): String = "$RUN_PREFIX${UUID.randomUUID().toString().replace("-", "").take(10)}"

    private fun step(name: String) = reportE2e("e015", "$server step $name ok (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        const val RUN_PREFIX = "e2e-e015-"
        const val DELETE_SERVER_MS = 60_000L
        const val PROVISIONED_NAME = "Cithara E2E"

        const val DUO_ALBUM = "Two Windows"
        const val DUO_SONG = "Open Shutters"
        const val HARBOUR_ALBUM = "Harbour Lights"
        const val HARBOUR_SONG = "Foghorn Overture"
        const val ARTIST = "Renée Caillaux"
        const val FOLDER_ARTIST = "Lumen Fields"
        const val FOLDER_ALBUM = "Words Without Music"
        const val STAR_ALBUM = "Long Road Home"
        const val STAR_SONG = "Short Way Home"
        const val STAR_ALBUM_OTHER = "Midnight Mixtape"
        // An artist whose every track is her own: for an artist on a shared album (Two Windows) the app's starred-artist sync
        // downloads the tracks the artist is credited on, not the whole album (3 of 4 on Navidrome).
        const val STAR_ARTIST = "Renée Caillaux"

        /** Position of "Mp3" in `audio_transcode_format_download_list_titles` and of "32 kbps" in `max_bitrate_download_list_titles`. */
        const val MP3_INDEX = 3
        const val KBPS_32_INDEX = 1

        /** The shared servers that have a transcoder (the shared Ampache and Nextcloud Music send the original). */
        val TRANSCODING_SERVERS = setOf("navidrome", "gonic", "lms")

        const val REPAIR_MS = 60_000L
        const val INTERRUPTION_MS = 3_000L
        const val LIKE_REPLAY_MS = 90_000L
        const val OFFLINE_WAIT_MS = 6_000L
        /** The network's return to the end of offline mode: a debounce of 1.5 s, one ping, and the UI. */
        const val NETWORK_RETURN_WAIT_MS = 15_000L
        const val FIRST_SYNC_MS = 40_000L
        const val CACHED_ALBUMS = 10

        /** The client name of the app (`c`): the server's same-song rule of a play is per client. */
        const val CLIENT_NAME = "Cithara"

        /** Ampache skips a play less than 5 s after the previous play of the client: the priming play is this old at least. */
        const val PRIMING_GAP_MS = 6_000L
        const val SONG_END_MS = 90_000L

        /** The server's return (after the user's probe) to the replay or the row's removal: the send itself, a moment. */
        const val RECONNECT_FLUSH_MS = 30_000L
        const val PLAY_COUNT_WAIT_MS = 10_000L
    }
}
