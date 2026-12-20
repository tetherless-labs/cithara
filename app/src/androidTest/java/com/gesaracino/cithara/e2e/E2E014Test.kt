package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.E2E014Airplane
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.ContinueListening
import com.gesaracino.cithara.e2e.screens.DownloadedSongs
import com.gesaracino.cithara.e2e.screens.HomeDownloadRow
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.HomeSection
import com.gesaracino.cithara.e2e.screens.HomeTabs
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.LikeChip
import com.gesaracino.cithara.e2e.screens.PageHeart
import com.gesaracino.cithara.e2e.screens.PlayerChip
import com.gesaracino.cithara.e2e.screens.RatingDialogRobot
import com.gesaracino.cithara.e2e.screens.shownStars
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.E2E014PlaylistChooserRobot
import com.gesaracino.cithara.e2e.screens.E2E014WriteActions
import com.gesaracino.cithara.e2e.screens.PlaylistEditorRobot
import com.gesaracino.cithara.e2e.screens.PlaylistMenuRobot
import com.gesaracino.cithara.e2e.screens.PlaylistRobot
import com.gesaracino.cithara.e2e.screens.RequestLog
import com.gesaracino.cithara.e2e.screens.ResumeButton
import com.gesaracino.cithara.e2e.screens.ScrobbleLog
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.ShareEntries
import com.gesaracino.cithara.e2e.screens.SongMenu
import com.gesaracino.cithara.e2e.screens.Tab
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.awaitMessage
import com.gesaracino.cithara.e2e.screens.isQueueOpen
import com.gesaracino.cithara.e2e.screens.openArtistSafely
import com.gesaracino.cithara.e2e.screens.openQueue
import com.gesaracino.cithara.e2e.screens.openQueueMenu
import com.gesaracino.cithara.e2e.screens.openSongMenu
import com.gesaracino.cithara.e2e.screens.pageTitle
import com.gesaracino.cithara.e2e.screens.pullToRefresh
import com.gesaracino.cithara.e2e.screens.queueOf
import com.gesaracino.cithara.e2e.screens.setStarsAfterLoad
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.screens.tapChipInRow
import com.gesaracino.cithara.e2e.screens.tapUndo
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.FavoriteRegistry
import com.gesaracino.cithara.util.Preferences
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * E2E-014: playlists, favourites, ratings, plays, bookmarks and queue sync, driven through the real app on an
 * emulator against one of the five live test servers (the feature inventory's areas PLS, FAV and HIST). One test per
 * feature that the inventory marks automatable (`TC-PLS-nn-E`, `TC-FAV-nn-E`, `TC-HIST-nn-E`); the KDoc of a test
 * names its feature. FEAT-PLS-10 (pin) and FEAT-HIST-04 and 12 (a unit test each) have no end-to-end case in the
 * inventory.
 *
 * | Feature | Tests |
 * |---|---|
 * | PLS-01 | [playlistCatalogueListsTheAccountsPlaylistsAndSearches] |
 * | PLS-02 | [playlistPageShowsTheSongsInOrderAndAMissingPlaylistIsReported] |
 * | PLS-03 | [aPlaylistIsPlayedFromItsPageAndItsMenu] |
 * | PLS-04 | [aPlaylistIsCreatedFromASongMenu], [aNewPlaylistWithTheNameOfAnOwnPublicOneAsksFirstAndAddingKeepsItsSongs] |
 * | PLS-05 | [songsAreAddedToAnExistingPlaylistWithTheDuplicateCheck] |
 * | PLS-06 | [aSongInTheMiddleIsRemovedAndUndoPutsItBack], [theFirstSongOfAPlaylistIsRemoved] |
 * | PLS-07 | [editSongsReordersRemovesAndSaves], [editSongsOfASixHundredSongPlaylistKeepsEverySong] |
 * | PLS-08 | [aPlaylistIsRenamed] |
 * | PLS-09 | [aPlaylistIsDeleted] |
 * | PLS-11 | [keepSyncedDownloadsThePlaylistsSongsAndTheNewOnes] |
 * | PLS-12 | [theQueueIsSavedAsAPlaylist] |
 * | PLS-13 | [offlineRemovalPreservesConcurrentServerAppend] |
 * | read-only playlists | [aReadOnlyPlaylistIsOpenedAndWhatTheUiOffersIsRecorded], [aReadOnlyOrAnotherUsersPlaylistHasNoWriteActionsAndAnOwnOneKeepsThem] |
 * | FAV-01 | [aSongIsStarredAndUnstarred] |
 * | FAV-02 | [anAlbumIsStarredAndUnstarred] |
 * | FAV-03 | [anArtistIsStarredAndUnstarred] |
 * | FAV-04 | [aLikeMadeOfflineIsSentWhenTheNetworkIsBack] |
 * | FAV-05 | [theStarredSongsListShowsTheStarredSongsNewestFirst] |
 * | FAV-06 | [theStarredAlbumsAndArtistsAreListed] |
 * | FAV-07 | [aSongIsRatedFromItsMenuAndFromThePlayer], [theRatingOfASongIsCleared], [aRatingOfZeroStarsThatTheServerRefusesIsReportedAndTheSongKeepsItsStars] |
 * | FAV-08 | [anAlbumIsRated] |
 * | UI-01, UI-02 (ratings plan T3) | [aRatedAlbumKeepsItsStarsWhenThePhoneIsOffline], [aSongRatingStaysInThePlayerAfterSkippingBackOffline] |
 * | FAV-09 | [starringKeepsAnOfflineCopyWhenTheSwitchesAreOn] |
 * | FAV-10 | [theHomeDownloadRowFetchesTheMissingStarredSongs] |
 * | HIST-01 | [nowPlayingIsSentWhenASongStarts] |
 * | HIST-02 | [aCompletedPlayIsSent] |
 * | HIST-03 | [noScrobbleIsSentWhileTheSwitchIsOff] |
 * | HIST-05 | [aBookmarkIsCreatedWhileALongTrackPlays] |
 * | HIST-06 | [theBookmarkIsDeletedWhenTheTrackFinishes] |
 * | HIST-07 | [aServerBookmarkShowsInContinueListening] |
 * | HIST-08 | [aContinueListeningCardResumesAtTheSavedPosition] |
 * | HIST-09 | [theQueueSyncingSwitchGatesTheQueueRequests] |
 * | HIST-10 | [thePlayQueueIsSavedToTheServer] |
 * | HIST-11 | [theResumeButtonLoadsTheSavedQueue] |
 *
 * **Shared servers.** The account of the run is the one the integration suites and the other end-to-end suites use at
 * the same time, so everything a case creates is named `e2e-e014-<random>` and is deleted at the end (also when the case
 * fails: [cleanups]); every state a case changes (stars, ratings, bookmarks, the saved queue, settings) is put back
 * there too, and no case asserts on state that another run can change unless the case created it. The dataset songs,
 * albums and artists a case stars or rates are not the ones the integration suites use (INTEG-025).
 *
 * **Servers.** A case that cannot apply to a server is skipped through [E2eRule.skip] with a category and a reason
 * (`unsupported`, `capability not declared`, `needs configuration`, `not applicable`); where only some servers are
 * affected by a finding the class holds a plain case and a twin, like the integration suites. F-11 (Ampache drops
 * parameters whose value is `0`): `songIndexToRemove=0` is worked around since PLAYLIST-005 and the first-song case runs
 * on every server; `setRating` 0 has no work-around, and since SYNC-005 the app reports the refusal (a message, the Rate
 * chip and the server keep the old stars), which the twin of the clearing case asserts on Ampache, so no case of this
 * class is an expected failure ([OpenFinding]) any more. The read-only playlist actions that the UI still
 * offers are FU-58 (PLAYLIST-004, wave 7): the case records what the UI offers and asserts nothing about it.
 *
 * **What the cases never print.** Addresses, token URLs, user names, secrets and titles of the account's items: a
 * message names screens, ids of views and counts. Opt-in like every end-to-end class ([E2eRule]).
 */
@RunWith(AndroidJUnit4::class)
class E2E014Test {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private var airplaneUsed = false
    private var downloadsUsed = false

    /** What the case made or changed on the server, undone in reverse order when it ends. */
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()

    private val run = "e2e-e014-" + UUID.randomUUID().toString().replace("-", "").take(10)
    private val server: String get() = e2e.config.server.name
    private val api = ServerApi014()

    /**
     * The app keeps the likes it made in memory for the whole process (`FavoriteRegistry`, cleared when the user signs out);
     * [StateReset] does not clear it, and a like that an earlier case made would show on the next case's heart although the
     * case's clean-up removed the star on the server.
     */
    @Before
    fun forgetTheLikesOfEarlierCases() {
        FavoriteRegistry.clear()
    }

    @After
    fun tearDown() {
        FavoriteRegistry.clear()
        // The network first: what undoes the case's changes needs it.
        if (airplaneUsed) {
            runCatching { E2E014Airplane.restore() }
            // The emulator's network takes a while to carry traffic again: nothing else starts before the server answers.
            if (provisioning.server != null) runCatching { awaitServerReachable() }
        }
        runCatching { probe?.close() }
        probe = null
        runCatching { scenario?.close() }
        scenario = null
        // What a case downloaded stays in the download manager (StateReset does not see it): a later case would find those songs
        // on the phone, and the Home download row would not list them as missing.
        if (downloadsUsed) runCatching { DownloadedSongs.deleteAll() }
        downloadsUsed = false
        val failures = ArrayList<String>()
        if (provisioning.server != null) {
            for ((what, undo) in cleanups.asReversed()) {
                try {
                    undo()
                } catch (e: Throwable) {
                    failures += "$what (${e.javaClass.simpleName})"
                }
            }
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
        cleanups.clear()
        check(failures.isEmpty()) { "the case could not put back: ${failures.joinToString()}" }
    }

    // ==== Playlists (PLS) =====================================================================================

    /**
     * FEAT-PLS-01 (TC-PLS-01-E): the playlist catalogue lists the account's playlists. Two playlists of the case's own are
     * put on the server through the app's client; the catalogue (Library > Playlists, see all) shows both, and its search
     * narrows the list to the one asked for.
     */
    @Test
    fun playlistCatalogueListsTheAccountsPlaylistsAndSearches() {
        requireOperations("getPlaylists", "createPlaylist")
        signIn()
        val first = fixturePlaylist("-a", listOf(SONG_A, SONG_B))
        val second = fixturePlaylist("-b", listOf(SONG_C))
        launchApp()
        val catalogue = playlistCatalogue()
        catalogue.waitForPlaylist(first)
        catalogue.waitForPlaylist(second)
        assertTrue("the first playlist is not listed", catalogue.isPlaylistShown(first) || scrolledTo(catalogue, first))
        step("catalogue lists both")

        // Sorted by name, the playlist whose name sorts first is listed above the other (when both are on screen).
        Ui.tap("the sort control", Ui.id("playlist_list_sort_image_view"))
        Ui.tap("sort by name", By.text(Ui.string(R.string.menu_sort_name)))
        Ui.until("the list to be sorted by name", Ui.ACTION_TIMEOUT_MS) {
            val titles = Ui.textsOf(Ui.id("playlist_title_text_view"))
            val a = titles.indexOf(first)
            val b = titles.indexOf(second)
            if (a >= 0 && b >= 0) a < b else true
        }
        step("catalogue sorted by name")

        // The search of the catalogue's bar filters the list on the device: the playlist asked for stays, the other goes.
        Ui.tap("the search action of the playlist catalogue", By.res(Ui.packageName, "action_search"))
        val field = Ui.await("the search field", By.res("android:id/search_src_text"))
        field.text = second
        Ui.await("the playlist found", Ui.id("playlist_title_text_view", second))
        Ui.awaitGone("the other playlist", Ui.id("playlist_title_text_view", first), Ui.ACTION_TIMEOUT_MS)
        step("catalogue search")
    }

    /**
     * FEAT-PLS-02 (TC-PLS-02-E): a playlist page lists its songs in the server's order, and its search filters them on the
     * device. A playlist that a user removed elsewhere gives the "Playlist not found" question when its page is opened from
     * a list that still shows it (the server answers error 70), and OK closes the page.
     */
    @Test
    fun playlistPageShowsTheSongsInOrderAndAMissingPlaylistIsReported() {
        requireOperations("getPlaylists", "getPlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_B, SONG_C, SONG_A))
        val gone = fixturePlaylist("-gone", listOf(SONG_A))
        launchApp()
        val catalogue = playlistCatalogue()
        val page = catalogue.openPlaylist(name)
        page.waitForTracks()
        Ui.until("the three songs of the playlist", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles().size >= 3 }
        assertEquals("the songs are not in the server's order", listOf(SONG_B, SONG_C, SONG_A), page.visibleTrackTitles().take(3))
        assertEquals("the page shows another title", name, page.pageTitle())
        step("page in order")

        // Search inside the page: the song asked for stays, the others go.
        Ui.tap("the search action of the page", By.res(Ui.packageName, "action_search"))
        Ui.await("the search field", By.res("android:id/search_src_text")).text = SONG_C
        Ui.awaitGone("the songs that do not match", Ui.id("search_result_song_title_text_view", SONG_A), Ui.ACTION_TIMEOUT_MS)
        assertEquals("the search keeps the matching song", listOf(SONG_C), page.visibleTrackTitles())
        step("page search")
        Ui.back()
        Ui.back()
        catalogue.waitForCatalogue()

        // The playlist is removed on the server while the list still shows it: its page says it is gone.
        val goneId = api.playlistNamed(gone)!!.id
        api.deletePlaylist(goneId)
        catalogue.waitForPlaylist(gone)
        Ui.tap("the removed playlist", Ui.id("playlist_title_text_view", gone))
        Ui.await("the question that the playlist was not found", By.text(Ui.string(R.string.playlist_error_not_found_title)))
        Ui.tap("OK of the question", By.res("android:id/button1"))
        catalogue.waitForCatalogue()
        step("missing playlist")
    }

    /**
     * FEAT-PLS-03 (TC-PLS-03-E): Play on a playlist's page queues its songs in order and plays; Shuffle queues the same
     * songs; "Add to queue" of the playlist's menu appends them. The queue is read from the player (the probe).
     */
    @Test
    fun aPlaylistIsPlayedFromItsPageAndItsMenu() {
        requireOperations("getPlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B, SONG_C))
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()
        page.play()
        PlayerRobot().waitForMiniPlayer().waitForTitle(SONG_A).waitForPlaying()
        val playback = connectProbe()
        playback.waitForPlaying()
        playback.assertAdvancing()
        assertEquals("the queue is not the playlist in order", listOf(SONG_A, SONG_B, SONG_C), playback.queueOf().map { it.title })
        step("play")

        page.shuffle()
        playback.waitFor("the shuffled queue", 15_000) { it.itemCount == 3 }
        assertEquals("the shuffled queue has other songs", setOf(SONG_A, SONG_B, SONG_C), playback.queueOf().map { it.title }.toSet())
        step("shuffle")

        PlaylistMenuRobot().openFromPage().addToQueue()
        playback.waitFor("the songs to be appended", 15_000) { it.itemCount == 6 }
        step("add to queue")
    }

    /**
     * FEAT-PLS-04 (TC-PLS-04-E): "Add to playlist" on a song, "Create", a name (with an ampersand, a hash and an accent) and
     * Save: the message says it, and the server has the playlist with the song. A list shows it.
     */
    @Test
    fun aPlaylistIsCreatedFromASongMenu() {
        requireOperations("getPlaylists", "createPlaylist")
        signIn()
        val song = api.song(SONG_A)
        val name = "$run Mix & Match #1 é"
        cleanups += "the playlist" to { api.deletePlaylistsStartingWith(run) }
        launchApp()
        SearchRobot().open().submit(SONG_A).waitForTrack(SONG_A)
        openSongMenu(SONG_A)
        SongMenu.addToPlaylist()
        val dialog = E2E014PlaylistChooserRobot().waitForShown().createNew()
        dialog.fill(name).save()
        awaitConfirmation(Ui.string(R.string.action_feedback_playlist_created, name))
        dialog.waitForClosed()
        var id = ""
        awaitServer("the playlist on the server") { api.playlistNamed(name)?.also { id = it.id } != null }
        assertEquals("the playlist has other songs", listOf(song.id), api.entryIds(id))
        step("created")

        // The playlist is in the catalogue under the name as typed.
        BottomBar.select(Tab.LIBRARY)
        LibraryRobot().waitForLoaded().openPlaylistCatalogue().waitForLoaded().waitForPlaylist(name)
        step("listed")
    }

    /**
     * FEAT-PLS-05 (TC-PLS-05-E): a song is added to an existing playlist from the chooser ("Added to <name>", the server
     * holds it at the end); the same song again is skipped as a duplicate ("All songs were skipped") and nothing is sent;
     * with "Mark the playlist as public" on, a third song is added and what the server makes of the flag is recorded
     * (Nextcloud Music ignores it).
     */
    @Test
    fun songsAreAddedToAnExistingPlaylistWithTheDuplicateCheck() {
        requireOperations("getPlaylists", "getPlaylist", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A))
        val id = api.playlistNamed(name)!!.id
        val a = api.song(SONG_A)
        val b = api.song(SONG_B)
        val c = api.song(SONG_C)
        launchApp()
        SearchRobot().open().submit(SONG_B).waitForTrack(SONG_B)
        openSongMenu(SONG_B)
        SongMenu.addToPlaylist()
        E2E014PlaylistChooserRobot().waitForShown().pick(name)
        awaitAddedMessage(name) { api.entryIds(id) == listOf(a.id, b.id) }
        awaitServer("the song at the end of the playlist") { api.entryIds(id) == listOf(a.id, b.id) }
        step("added")

        // The same song again: the duplicate check drops it, the app says so and sends no write.
        openSongMenu(SONG_B)
        SongMenu.addToPlaylist()
        E2E014PlaylistChooserRobot().waitForShown().pick(name)
        awaitMessage(Ui.string(R.string.playlist_chooser_dialog_toast_all_skipped), CREATE_MESSAGE_MS)
        assertEquals("a duplicate was added", listOf(a.id, b.id), api.entryIds(id))
        step("duplicate skipped")

        // A third song with the public switch on.
        SearchRobot().submit(SONG_C).waitForTrack(SONG_C)
        openSongMenu(SONG_C)
        SongMenu.addToPlaylist()
        E2E014PlaylistChooserRobot().waitForShown().setPublic(true).pick(name)
        awaitAddedMessage(name) { api.entryIds(id) == listOf(a.id, b.id, c.id) }
        awaitServer("the third song") { api.entryIds(id) == listOf(a.id, b.id, c.id) }
        val listed = api.playlists().first { it.id == id }
        reportE2e("e014", "$server step public switch on: the server lists the playlist public=${listed.isUniversal}")
        step("public add")
    }

    /**
     * FEAT-PLS-06 (TC-PLS-06-E): "Remove from playlist" on a song in the middle: the song goes at once, the message offers
     * Undo, the server holds the other two; Undo puts the song back at its place (a replace of the contents).
     */
    @Test
    fun aSongInTheMiddleIsRemovedAndUndoPutsItBack() {
        requireOperations("getPlaylist", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B, SONG_C))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B, SONG_C).map { api.song(it).id }
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()
        Ui.until("the three songs", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles().size >= 3 }
        openSongMenu(SONG_B)
        SongMenu.removeFromPlaylist()
        awaitConfirmation(Ui.string(R.string.playlist_chooser_dialog_toast_remove_success))
        awaitServer("the song to be removed") { api.entryIds(id) == listOf(ids[0], ids[2]) }
        Ui.awaitGone("the removed song", Ui.id("search_result_song_title_text_view", SONG_B), Ui.ACTION_TIMEOUT_MS)
        step("removed")

        tapUndo()
        awaitServer("the song to be put back", 30) { api.entryIds(id) == ids }
        step("undone")
        Ui.until("the song back on the page", Ui.SCREEN_TIMEOUT_MS) { SONG_B in page.visibleTrackTitles() }
    }

    /**
     * FEAT-PLS-06 (TC-PLS-06-E), the first song: the app removes index 0, and the server holds the other two, on every server.
     * Ampache drops `songIndexToRemove=0` and answers ok (F-11), so there the app removes the first song with a replace of
     * the contents (PLAYLIST-005: it reads the list, drops the first song and sends the rest under the same playlist id).
     */
    @Test
    fun theFirstSongOfAPlaylistIsRemoved() {
        requireOperations("getPlaylist", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B, SONG_C))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B, SONG_C).map { api.song(it).id }
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()
        Ui.until("the three songs", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles().size >= 3 }
        openSongMenu(SONG_A)
        SongMenu.removeFromPlaylist()
        awaitConfirmation(Ui.string(R.string.playlist_chooser_dialog_toast_remove_success))
        awaitServer("the first song to be removed", 15) { api.entryIds(id) == listOf(ids[1], ids[2]) }
        assertEquals("the playlist has another id (a replace must keep the playlist)", id, api.playlistNamed(name)?.id)
        step("first song removed")
        Ui.awaitGone("the removed song", Ui.id("search_result_song_title_text_view", SONG_A), Ui.ACTION_TIMEOUT_MS)
        assertEquals("the page does not show the other two songs", listOf(SONG_B, SONG_C), page.visibleTrackTitles().take(2))
    }

    /**
     * FEAT-PLS-04 (TC-PLS-04-E), a name that is already one of the account's own public playlists, on a server that reuses
     * and refills such a playlist when it is created (Ampache, F-18, PLAYLIST-005; skipped as not applicable elsewhere): "Add
     * to playlist", "Create" and Save with that name asks first. Cancel sends nothing and leaves the name dialog open;
     * Save again and "Add songs" adds the song to the existing playlist: the server holds the old song and the new one under
     * the same playlist id, and no second playlist of that name exists.
     */
    @Test
    fun aNewPlaylistWithTheNameOfAnOwnPublicOneAsksFirstAndAddingKeepsItsSongs() {
        requireOperations("getPlaylists", "getPlaylist", "createPlaylist", "updatePlaylist")
        if (server != "ampache") {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} does not reuse the playlist of an existing name: no question is asked")
        }
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A))
        val id = api.playlistNamed(name)!!.id
        val a = api.song(SONG_A)
        val b = api.song(SONG_B)
        launchApp()
        SearchRobot().open().submit(SONG_B).waitForTrack(SONG_B)
        openSongMenu(SONG_B)
        SongMenu.addToPlaylist()
        // The chooser lists the playlist, so the app's list of playlists has it: that list is what the question is decided on.
        val chooser = E2E014PlaylistChooserRobot().waitForShown().waitForPlaylist(name)
        val dialog = chooser.createNew()
        dialog.fill(name).save()
        Ui.await("the question about the name", By.text(Ui.string(R.string.playlist_name_exists_title)))
        step("the question is asked")

        // Cancel: nothing is sent, the name dialog is still there.
        // Scope Cancel to the inline card because the editor also has a Cancel button.
        Ui.tap(
            "Cancel of the question",
            Ui.id("playlist_name_conflict_card"),
            By.text(Ui.string(R.string.playlist_name_exists_cancel)),
        )
        Ui.awaitGone("the question about the name", By.text(Ui.string(R.string.playlist_name_exists_title)))
        // The editor stays open and Save remains usable for another name or the same.
        assertTrue("Cancel closed the name dialog", Ui.appears(Ui.id("playlist_name_text_view"), Ui.ACTION_TIMEOUT_MS))
        assertTrue(
            "Save of the name dialog is off after Cancel",
            Ui.await("the Save button of the name dialog", By.res("android:id/button1").pkg(Ui.packageName)).isEnabled,
        )
        assertEquals("the playlist changed on Cancel", listOf(a.id), api.entryIds(id))
        step("cancelled")

        // Save again and add: the song joins the existing playlist.
        dialog.save()
        Ui.await("the question about the name", By.text(Ui.string(R.string.playlist_name_exists_title)))
        Ui.tap("Add songs of the question", By.text(Ui.string(R.string.playlist_name_exists_add)))
        awaitAddedMessage(name) { api.entryIds(id) == listOf(a.id, b.id) }
        awaitServer("the song to be added to the existing playlist") { api.entryIds(id) == listOf(a.id, b.id) }
        dialog.waitForClosed()
        assertEquals("the playlists of that name", listOf(id), api.playlists().filter { it.name == name }.map { it.id })
        step("added to the existing playlist")
    }

    /** Run with the disposable emulator clock set to 2025, the synthetic album's year. */
    @Test
    fun addNewReleaseAlbumToPlaylistFromHomeMenu() {
        if (InstrumentationRegistry.getArguments().getString("e2eNewRelease2025") != "true") {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the synthetic 2025 New releases fixture is not enabled")
        }
        requireOperations("getAlbum", "getPlaylist", "createPlaylist")
        signIn()
        val album = api.album("Format Sampler")
        val expected = api.albumSongs(album.id!!).map { it.id }
        assertEquals("Navidrome exposes six tracks in the synthetic album", 6, expected.size)
        val name = "$run home album"
        cleanups += "the playlist" to { api.deletePlaylistsStartingWith(run) }
        launchApp()
        HomeRobot().waitForLoaded().waitForSection(HomeSection.NEW_RELEASES)
        val section = Ui.await("the New releases albums", Ui.id("new_releases_recycler_view"))
        Ui.until("the synthetic New releases album", 60_000) {
            section.findObject(Ui.id("album_title_text_view", "Format Sampler")) != null
        }
        val title = section.findObject(Ui.id("album_title_text_view", "Format Sampler"))!!
        title.parent.findObject(Ui.id("album_more_button")).click()
        Ui.tap("Add to playlist in the album menu", Ui.id("add_to_playlist_text_view"))
        val chooser = E2E014PlaylistChooserRobot().waitForShown(LONG_LOAD_MS)
        assertEquals("one playlist chooser", 1, Ui.device.findObjects(Ui.id("playlist_chooser_dialog_create_button")).size)
        chooser.createNew().fill(name).save()
        var id = ""
        awaitServer("all album tracks in the new playlist", 90) {
            api.playlistNamed(name)?.also { id = it.id } != null && api.entryIds(id) == expected
        }
        assertEquals("the server playlist contains the album in order", expected, api.entryIds(id))
    }

    /**
     * FEAT-PLS-07 (TC-PLS-07-E): Edit songs. Leaving after a removal asks "Discard changes?" (Keep editing stays,
     * Discard leaves and the server is untouched); then a row is dragged down with its handle, another is removed, and
     * Save sends the list as the screen shows it: the server holds exactly that order, under the same playlist id.
     */
    @Test
    fun editSongsReordersRemovesAndSaves() {
        requireOperations("getPlaylist", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B, SONG_C))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B, SONG_C).map { api.song(it).id }
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()

        // Leave with an edit: the question; Keep editing stays; Discard leaves with nothing sent.
        PlaylistMenuRobot().openFromPage().editSongs()
        val editor = PlaylistEditorRobot().waitForShown()
        editor.remove(SONG_B)
        editor.close()
        assertTrue("leaving with edits did not ask", editor.isDiscardQuestionShown())
        editor.keepEditing()
        assertTrue("Keep editing left the screen", editor.staysShown())
        editor.close()
        assertTrue("leaving again did not ask", editor.isDiscardQuestionShown())
        editor.discard()
        editor.waitForClosed()
        assertEquals("a discarded edit reached the server", ids, api.entryIds(id))
        step("discard")

        // Reorder and remove, then Save.
        PlaylistMenuRobot().openFromPage().editSongs()
        editor.waitForShown()
        editor.drag(SONG_A, 1)
        Ui.until("the dragged row to move", Ui.ACTION_TIMEOUT_MS) { editor.visibleTitles().first() != SONG_A }
        editor.remove(SONG_C)
        val shown = editor.visibleTitles()
        assertEquals("the screen shows another list than expected", listOf(SONG_B, SONG_A), shown)
        editor.save()
        awaitConfirmation(Ui.string(R.string.playlist_editor_dialog_action_save_success))
        editor.waitForClosed()
        awaitServer("the saved order") { api.entryIds(id) == listOf(ids[1], ids[0]) }
        assertEquals("the playlist changed id or name", name, api.playlists().first { it.id == id }.name)
        step("saved")
    }

    /**
     * FEAT-PLS-07 (TC-PLS-07-E) and F-07: the 600 songs of the dataset's album "Short Cuts" are added to a new playlist
     * from the album's menu, the playlist is edited (its first row dragged down) and saved: the server has all 600 songs
     * in the order the screen showed, in the same playlist. The writes of this size are form POSTs on every server.
     */
    @Test
    fun editSongsOfASixHundredSongPlaylistKeepsEverySong() {
        requireOperations("getPlaylist", "updatePlaylist", "createPlaylist")
        signIn()
        val name = "$run six hundred"
        cleanups += "the playlist" to { api.deletePlaylistsStartingWith(run) }
        launchApp()
        // The album's menu: Add to playlist, Create, a name.
        SearchRobot().open().submit(ALBUM_LONG_LIST).openAlbum(ALBUM_LONG_LIST)
        ShareEntries.openAlbumMenu()
        Ui.tap("Add to playlist in the album menu", Ui.id("add_to_playlist_text_view"))
        val dialog = E2E014PlaylistChooserRobot().waitForShown(LONG_LOAD_MS).createNew()
        dialog.fill(name).save()
        awaitConfirmation(Ui.string(R.string.action_feedback_playlist_created, name))
        var id = ""
        awaitServer("the playlist with its songs", 60) { api.playlistNamed(name)?.also { id = it.id }?.songCount == 600 || (id.isNotEmpty() && api.entries(id).size == 600) }
        val original = api.entries(id)
        assertEquals("the server holds another number of songs", 600, original.size)
        step("600 created")

        // Edit songs: drag the first row down, Save.
        BottomBar.select(Tab.LIBRARY)
        val page = LibraryRobot().waitForLoaded().openPlaylistCatalogue().waitForLoaded().openPlaylist(name)
        page.waitForTracks()
        PlaylistMenuRobot().openFromPage().editSongs()
        val editor = PlaylistEditorRobot().waitForShown()
        val first = editor.visibleTitles().first()
        editor.drag(first, 3)
        Ui.until("the dragged row to move", Ui.ACTION_TIMEOUT_MS) { editor.visibleTitles().first() != first }
        val shown = editor.visibleTitles()
        val moved = original.first { it.title == first }.id
        editor.save()
        awaitConfirmation(Ui.string(R.string.playlist_editor_dialog_action_save_success))
        editor.waitForClosed(LONG_LOAD_MS)
        var after = emptyList<String>()
        awaitServer("the reordered playlist", 60) {
            after = api.entryIds(id)
            after.firstOrNull() != original.first().id
        }
        assertEquals("the playlist lost or gained songs", 600, after.size)
        assertEquals("the playlist has other songs", original.map { it.id }.toSet(), after.toSet())
        val newIndex = after.indexOf(moved)
        assertTrue("the dragged song is at $newIndex", newIndex in 1..8)
        assertEquals("the other songs changed order", original.map { it.id } - moved, after - moved)
        assertEquals("the screen showed another order than the server holds", shown.take(3), after.take(3).map { idOf -> original.first { it.id == idOf }.title })
        assertEquals("the playlist changed id", id, api.playlistNamed(name)!!.id)
        step("600 reordered, the first song now at $newIndex")
    }

    /**
     * FEAT-PLS-08 (TC-PLS-08-E): Rename from the playlist's menu: the dialog shows the current name, Save sends the new one
     * (with an ampersand, a hash and an accent), the page shows it, the server holds it with the songs unchanged.
     */
    @Test
    fun aPlaylistIsRenamed() {
        requireOperations("getPlaylists", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B).map { api.song(it).id }
        val renamed = "$run renamed & é #2"
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()
        val dialog = PlaylistMenuRobot().openFromPage().rename()
        assertEquals("the dialog does not show the current name", name, dialog.name())
        dialog.fill(renamed).save()
        awaitConfirmation(Ui.string(R.string.playlist_editor_dialog_action_save_success))
        dialog.waitForClosed()
        Ui.until("the page to show the new name", Ui.ACTION_TIMEOUT_MS) { page.pageTitle() == renamed }
        awaitServer("the new name") { api.playlists().any { it.id == id && it.name == renamed } }
        assertEquals("the songs changed with the rename", ids, api.entryIds(id))
        step("renamed")
    }

    /**
     * FEAT-PLS-09 (TC-PLS-09-E): Delete from the playlist's menu, confirmed: "Playlist deleted", the page closes, the server
     * has no such playlist and the catalogue no longer lists it.
     */
    @Test
    fun aPlaylistIsDeleted() {
        requireOperations("getPlaylists", "deletePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A))
        val id = api.playlistNamed(name)!!.id
        launchApp()
        val catalogue = playlistCatalogue()
        val page = catalogue.openPlaylist(name)
        page.waitForTracks()
        val menu = PlaylistMenuRobot().openFromPage()
        menu.delete()
        menu.confirmDelete()
        awaitConfirmation(Ui.string(R.string.playlist_editor_dialog_action_delete_success))
        Ui.until("the page to close on the playlist catalogue", LONG_LOAD_MS) { catalogue.isCatalogueShown() }
        awaitServer("the playlist to be gone") { api.playlists().none { it.id == id } }
        Ui.until("the catalogue to drop the playlist", Ui.SCREEN_TIMEOUT_MS) { !catalogue.isPlaylistShown(name) }
        step("deleted")
    }

    /**
     * FEAT-PLS-11 (TC-PLS-11-E): "Keep synced" on a playlist downloads its songs at once; a song added on the server is
     * downloaded the next time the page is opened. The downloads are read from the app's download manager.
     */
    @Test
    fun keepSyncedDownloadsThePlaylistsSongsAndTheNewOnes() {
        requireOperations("getPlaylist", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B).map { api.song(it).id }
        val third = api.song(SONG_C).id
        purgeDownloads()
        launchApp()
        val catalogue = playlistCatalogue()
        val page = catalogue.openPlaylist(name)
        page.waitForTracks()
        val menu = PlaylistMenuRobot().openFromPage()
        assertFalse("Keep synced was on", menu.isKeptSynced())
        menu.toggleKeepSynced()
        awaitDownloads(ids, 120)
        step("songs downloaded")

        // A song added on the server: the next fresh open of the page fetches it.
        api.addToPlaylist(id, listOf(third))
        Ui.back()
        catalogue.waitForCatalogue()
        catalogue.openPlaylist(name)
        awaitDownloads(ids + third, 120)
        step("new song downloaded")
    }

    /**
     * FEAT-PLS-12 (TC-PLS-12-E): the queue sheet's "Save Queue to Playlist" opens the chooser with the whole queue: "Create"
     * makes a playlist of the queue's songs in order; picking a playlist that exists adds them.
     */
    @Test
    fun theQueueIsSavedAsAPlaylist() {
        requireOperations("getPlaylists", "getPlaylist", "createPlaylist", "updatePlaylist")
        signIn()
        val existing = fixturePlaylist("-existing", listOf(SONG_D))
        val existingId = api.playlistNamed(existing)!!.id
        val name = "$run saved queue"
        cleanups += "the playlist" to { api.deletePlaylistsStartingWith(run) }
        launchApp()
        val player = playAlbum(ALBUM_QUEUE, ALBUM_QUEUE)
        val playback = connectProbe()
        playback.waitForPlaying()
        val queue = playback.queueOf()
        assertEquals("the queue is not the album", 4, queue.size)
        val queued = queue.map { it.mediaId }

        player.openQueue()
        player.openQueueMenu(R.string.player_queue_save_to_playlist)
        Ui.tap("Save Queue to Playlist", By.text(Ui.string(R.string.player_queue_save_to_playlist)))
        val dialog = E2E014PlaylistChooserRobot().waitForShown().createNew()
        dialog.fill(name).save()
        awaitConfirmation(Ui.string(R.string.action_feedback_playlist_created, name))
        var id = ""
        awaitServer("the playlist of the queue") { api.playlistNamed(name)?.also { id = it.id } != null }
        assertEquals("the playlist is not the queue in order", queued, api.entryIds(id))
        step("queue saved as a new playlist")

        // Into a playlist that exists: its song stays first, the queue follows. The queue sheet is still open over the player.
        if (!player.isQueueOpen()) player.openQueue()
        player.openQueueMenu(R.string.player_queue_save_to_playlist)
        Ui.tap("Save Queue to Playlist", By.text(Ui.string(R.string.player_queue_save_to_playlist)))
        E2E014PlaylistChooserRobot().waitForShown().pick(existing)
        awaitConfirmation(Ui.string(R.string.action_feedback_added_to_playlist, existing))
        awaitServer("the queue added to the playlist") { api.entryIds(existingId) == listOf(api.song(SONG_D).id) + queued }
        step("queue added to a playlist")
    }

    /**
     * An opt-in host-assisted case: after the two offline removals, a host harness reads the
     * synthetic playlist and song ids from the E2e marker, appends that song on the disposable
     * server, then sets the cithara_e2e_playlist_append setting to "done" on this emulator.
     * The host must verify its append succeeded before acknowledging it. This keeps the device
     * offline throughout the concurrent server write. Pass e2ePlaylistHostAppend=true to opt in.
     */
    @Test
    fun offlineRemovalPreservesConcurrentServerAppend() {
        if (InstrumentationRegistry.getArguments().getString("e2ePlaylistHostAppend") != "true") {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "host-assisted playlist append is not enabled")
        }
        requireOperations("getPlaylist", "getPlaylists", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("", listOf(SONG_A, SONG_B, SONG_C))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B, SONG_C, SONG_D).map { api.song(it).id }
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()
        Ui.until("the three songs", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles().size >= 3 }
        airplaneUsed = true
        E2E014Airplane.enable()
        E2E014Airplane.awaitAppOffline(true)
        for (title in listOf(SONG_A, SONG_B)) {
            openSongMenu(title)
            SongMenu.removeFromPlaylist()
            Ui.awaitGone("the removed song", Ui.id("search_result_song_title_text_view", title), Ui.SCREEN_TIMEOUT_MS)
        }
        val resources = instrumentation.targetContext.resources
        fun pageCount(count: Int) = resources.getQuantityString(R.plurals.playlist_song_count_plural, count, count)
        Ui.await("the projected page count", Ui.id("playlist_song_count_label", pageCount(1)))
        // The page can show an empty list for a moment after an offline removal: wait for the projection, bounded.
        Ui.until("the page to show the remaining song", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles() == listOf(SONG_C) }
        assertEquals("the page retains the remaining song", listOf(SONG_C), page.visibleTrackTitles())

        fun catalogueHasCount(count: Int): Boolean {
            val row = Ui.device.findObject(Ui.id("playlist_title_text_view", name))?.parent ?: return false
            val subtitle = row.findObject(Ui.id("playlist_subtitle_text_view"))?.text ?: return false
            val prefix = resources.getQuantityString(R.plurals.playlist_counted_tracks_plural, count, count, "").trim()
            return subtitle.startsWith(prefix)
        }
        page.back()
        PlaylistRobot().waitForLoaded().waitForPlaylist(name)
        Ui.until("the projected catalogue count", Ui.SCREEN_TIMEOUT_MS) { catalogueHasCount(1) }
        PlaylistRobot().openPlaylist(name)
        Ui.until("the offline page to retain the remaining song", Ui.SCREEN_TIMEOUT_MS) {
            page.visibleTrackTitles() == listOf(SONG_C)
        }

        Ui.device.executeShellCommand("settings delete global cithara_e2e_playlist_append")
        android.util.Log.i("E2e", "playlist-host-append $id ${ids[3]}")
        Ui.until("the host to append the synthetic song", 120_000) {
            Ui.device.executeShellCommand("settings get global cithara_e2e_playlist_append").trim() == "done"
        }
        assertTrue("the device must still be offline after the host append", com.gesaracino.cithara.ui.feedback.OfflineNotice.isOffline())
        E2E014Airplane.disable()
        E2E014Airplane.awaitAppOffline(false, 60_000)
        awaitServerReachable()
        awaitServer("the removals and concurrent append", 60) { api.entryIds(id) == listOf(ids[2], ids[3]) }
        Ui.until("the page to converge", 60_000) { page.visibleTrackTitles() == listOf(SONG_C, SONG_D) }
        Ui.await("the final page count", Ui.id("playlist_song_count_label", pageCount(2)))
        page.back()
        val catalogue = PlaylistRobot().waitForLoaded().waitForPlaylist(name)
        Ui.until("the final catalogue count", 60_000) { catalogueHasCount(2) }
        catalogue.openPlaylist(name)
        Ui.until("the reopened playlist to converge", 60_000) { page.visibleTrackTitles() == listOf(SONG_C, SONG_D) }
        Ui.await("the reopened page count", Ui.id("playlist_song_count_label", pageCount(2)))
    }

    /** Host replaces the synthetic playlist while two offline edits are queued. */
    @Test
    fun useServerVersionRestoresOpenPlaylistAfterOfflineRemovals() = resolveOfflinePlaylistConflict(false)

    @Test
    fun applyMyEditResolvesAllOfflinePlaylistRemovals() = resolveOfflinePlaylistConflict(true)

    private fun resolveOfflinePlaylistConflict(applyMine: Boolean) {
        if (InstrumentationRegistry.getArguments().getString("e2ePlaylistHostReplace") != "true") {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "host-assisted playlist replacement is not enabled")
        }
        requireOperations("getPlaylist", "getPlaylists", "updatePlaylist", "createPlaylist")
        signIn()
        val name = fixturePlaylist("-server-version", listOf(SONG_A, SONG_B, SONG_C))
        val id = api.playlistNamed(name)!!.id
        val ids = listOf(SONG_A, SONG_B, SONG_C, SONG_D).map { api.song(it).id }
        val expectedIds = listOf(ids[3], ids[2], ids[1], ids[0], ids[3], ids[2], ids[1])
        val expectedTitles = listOf(SONG_D, SONG_C, SONG_B, SONG_A, SONG_D, SONG_C, SONG_B)
        launchApp()
        val page = playlistCatalogue().openPlaylist(name)
        page.waitForTracks()
        Ui.until("the initial songs", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles().size >= 3 }
        airplaneUsed = true
        E2E014Airplane.enable()
        E2E014Airplane.awaitAppOffline(true)
        for (title in listOf(SONG_A, SONG_B)) {
            openSongMenu(title)
            SongMenu.removeFromPlaylist()
            Ui.awaitGone("the removed song", Ui.id("search_result_song_title_text_view", title), Ui.SCREEN_TIMEOUT_MS)
        }
        // The page can show an empty list for a moment after an offline removal: wait for the projection, bounded.
        Ui.until("the page to show the remaining song", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles() == listOf(SONG_C) }
        assertEquals(listOf(SONG_C), page.visibleTrackTitles())
        fun pendingRows() = kotlinx.coroutines.runBlocking {
            AppDatabase.getInstance().outboxDao().forKey(
                provisioning.server!!.serverId,
                com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.key(id),
            )
        }
        Ui.until("both offline removals to be saved", 30_000) { pendingRows().size >= 2 }
        Ui.device.executeShellCommand("settings delete global cithara_e2e_playlist_replace")
        android.util.Log.i("E2e", "playlist-host-replace $id ${ids.joinToString(" ")}")
        Ui.until("the host to replace and verify the playlist", 120_000) {
            Ui.device.executeShellCommand("settings get global cithara_e2e_playlist_replace").trim() == "done"
        }
        assertTrue(com.gesaracino.cithara.ui.feedback.OfflineNotice.isOffline())
        E2E014Airplane.disable()
        E2E014Airplane.awaitAppOffline(false, 60_000)
        awaitServerReachable()
        awaitServer("the divergent server playlist", 60) { api.entryIds(id) == expectedIds }
        Ui.until("the durable playlist conflict", 120_000) { pendingRows().firstOrNull()?.state == "conflict" }
        val card = Ui.await("the playlist conflict", Ui.id("playlist_conflict_card"))
        assertEquals(Ui.string(R.string.playlist_metadata_attention), card.findObject(Ui.id("action_message_title"))?.text)
        assertEquals(Ui.string(R.string.playlist_conflict_server), card.findObject(Ui.id("action_message_primary"))?.text)
        assertEquals(Ui.string(R.string.playlist_conflict_apply), card.findObject(Ui.id("action_message_secondary"))?.text)
        if (InstrumentationRegistry.getArguments().getString("e2eCaptureConflict") == "true") {
            Ui.device.executeShellCommand("settings delete global cithara_e2e_conflict_capture")
            android.util.Log.i("E2e", "playlist-conflict-ready")
            Ui.until("the host to capture the conflict card", 60_000) {
                Ui.device.executeShellCommand("settings get global cithara_e2e_conflict_capture").trim() == "done"
            }
        }
        Ui.await("the selected conflict choice", Ui.id(if (applyMine) "action_message_secondary" else "action_message_primary")).click()
        val resolvedIds = if (applyMine) listOf(ids[2]) else expectedIds
        val resolvedTitles = if (applyMine) listOf(SONG_C) else expectedTitles
        val count = resolvedIds.size
        val resources = instrumentation.targetContext.resources
        val countText = resources.getQuantityString(R.plurals.playlist_song_count_plural, count, count)
        awaitServer("the chosen playlist on the server", 60) { api.entryIds(id) == resolvedIds }
        Ui.until("the playlist edits to clear", 60_000) { pendingRows().isEmpty() }
        Ui.await("the resolved page count", Ui.id("playlist_song_count_label", countText), 60_000)
        Ui.until("the first resolved song on the open page", 60_000) {
            page.visibleTrackTitles().firstOrNull() == resolvedTitles.first()
        }
        Ui.awaitGone("the resolved conflict card", Ui.id("playlist_conflict_card"), 30_000)
        Ui.awaitGone("the saved edits control", Ui.id("playlist_review_saved_edits"), 30_000)
        assertEquals("the server has the chosen playlist", resolvedIds, api.entryIds(id))
        page.back()
        val catalogue = PlaylistRobot().waitForLoaded().waitForPlaylist(name)
        Ui.until("the server catalogue count", 60_000) {
            val row = Ui.device.findObject(Ui.id("playlist_title_text_view", name))?.parent
            val subtitle = row?.findObject(Ui.id("playlist_subtitle_text_view"))?.text.orEmpty()
            val prefix = resources.getQuantityString(R.plurals.playlist_counted_tracks_plural, count, count, "").trim()
            subtitle.startsWith(prefix)
        }
        catalogue.openPlaylist(name)
        Ui.await("the reopened page count", Ui.id("playlist_song_count_label", countText), 60_000)
        Ui.awaitGone("the reopened conflict card", Ui.id("playlist_conflict_card"), 30_000)
        Ui.awaitGone("the reopened saved edits control", Ui.id("playlist_review_saved_edits"), 30_000)
        Ui.until("the reopened resolved songs", 60_000) {
            val visible = page.visibleTrackTitles()
            visible.isNotEmpty() && visible == resolvedTitles.take(visible.size)
        }
    }

    /**
     * Read-only playlists (FU-58, PLAYLIST-004 is wave 7): the playlist the server reports as read-only (Navidrome's smart
     * playlist "Recent Releases", and every own playlist on Ampache) opens, lists its songs and plays. What the UI offers
     * for it today (Rename, Edit songs, Delete) is recorded, not asserted: Cithara does not hide the write actions yet.
     */
    @Test
    fun aReadOnlyPlaylistIsOpenedAndWhatTheUiOffersIsRecorded() {
        requireOperations("getPlaylists", "getPlaylist", "createPlaylist")
        signIn()
        val own = fixturePlaylist("", listOf(SONG_A, SONG_B))
        val readOnly = api.playlists().firstOrNull { it.readonly == true }
            ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} reports no playlist of the account as read-only")
        val title = readOnly.name!!
        val expected = api.entries(readOnly.id).size
        launchApp()
        val page = playlistCatalogue().openPlaylist(title)
        page.waitForTracks()
        if (expected > 0) assertTrue("the read-only playlist shows no songs", page.visibleTrackTitles().isNotEmpty())
        val menu = PlaylistMenuRobot().openFromPage()
        val offers = listOf("edit_playlist_details_row" to "rename", "edit_playlist_row" to "edit songs", "delete_row" to "delete")
            .filter { (id, _) -> Ui.isShown(Ui.id(id)) || runCatching { Ui.scrollTo("a menu row", Ui.id("option_linear_layout"), Ui.id(id), Ui.GLANCE_TIMEOUT_MS) }.isSuccess }
            .map { it.second }
        reportE2e("e014", "$server step read-only playlist (own=${title == own}, songs=$expected): the UI offers $offers (FU-58)")
        menu.play()
        PlayerRobot().waitForMiniPlayer().waitForPlaying()
        if (expected > 0) {
            val playback = connectProbe()
            playback.waitForPlaying()
            assertEquals("the queue is not the playlist", expected, playback.snapshot().itemCount)
        }
        step("read-only playlist played")
    }

    /**
     * Read-only and other users' playlists (PLAYLIST-004, F-18): a playlist that the server marks read-only or that belongs to
     * another user has no Rename, Edit songs or Delete in its menu, no Remove from playlist in a song's menu and is not offered
     * by the "Add to playlist" chooser; its page and its menu say why (`playlist_read_only`). A playlist of the account's own,
     * made by the case, keeps every one of them (on Ampache too, where the server marks the owner's own playlists read-only).
     * Playing it still works (the case above). Skipped on a server whose list has no playlist of another account (Navidrome's
     * smart playlist, owned by the admin, is the one this was written for).
     */
    @Test
    fun aReadOnlyOrAnotherUsersPlaylistHasNoWriteActionsAndAnOwnOneKeepsThem() {
        requireOperations("getPlaylists", "getPlaylist", "createPlaylist")
        signIn()
        val own = fixturePlaylist("", listOf(SONG_A, SONG_B))
        val account = e2e.config.user
        val listed = api.playlists().filter { !it.name.isNullOrEmpty() && it.name != own }
        // A playlist of another account, or one of the account's own that the server marks read-only (a smart one). Ampache marks every
        // playlist a user made read-only, so there the case's own playlist tells: when it is marked, "read-only" says nothing.
        val ownIsMarked = api.playlistNamed(own)?.readonly == true
        // Candidates, the most certain first. A server may regenerate a smart playlist between the list and the page (Ampache's
        // system playlists expire after minutes), so a candidate that does not open is left for the next one.
        val candidates = (listed.filter { it.owner != null && !it.owner.equals(account, ignoreCase = true) && it.readonly == true } +
            listed.filter { it.owner != null && !it.owner.equals(account, ignoreCase = true) } +
            listed.filter { !ownIsMarked && it.readonly == true }).distinctBy { it.id }.take(4)
        if (candidates.isEmpty()) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} lists no read-only playlist and none of another account for this account")
        }
        reportE2e("e014", "$server step write actions: ${candidates.size} candidate(s), the first has ${if (candidates.first().readonly == true) "readonly true" else "no readonly true"}")
        launchApp()
        val catalogue = playlistCatalogue()

        // The playlist of the case's own: the page has no note, the menu has the three actions and no note, a song's menu removes.
        val ownPage = catalogue.openPlaylist(own)
        ownPage.waitForTracks()
        assertTrue("the page of an own playlist shows the read-only note", E2E014WriteActions.pageNoteAbsent())
        PlaylistMenuRobot().openFromPage()
        assertEquals("the menu of an own playlist lacks write actions", E2E014WriteActions.allWriteRows, E2E014WriteActions.writeRowsOffered())
        assertTrue("the menu of an own playlist shows the read-only note", E2E014WriteActions.menuNoteAbsent())
        step("own playlist menu")
        Ui.back()
        Ui.awaitGone("the playlist menu", Ui.id("play_row"), Ui.ACTION_TIMEOUT_MS)
        openSongMenu(SONG_A)
        assertTrue("an own playlist's song menu has no Remove from playlist", SongMenu.hasRemoveFromPlaylist())
        step("own song menu")

        // The chooser lists the own playlist and leaves the other account's out.
        SongMenu.addToPlaylist()
        val chooser = E2E014PlaylistChooserRobot().waitForShown()
        chooser.waitForPlaylist(own)
        val offered = candidates.any { candidate ->
            val title = candidate.name!!
            chooser.isListed(title) ||
                runCatching { Ui.scrollTo("a playlist of another account in the chooser", Ui.id("playlist_dialog_recycler_view"), Ui.id("playlist_dialog_title_text_view", title), Ui.GLANCE_TIMEOUT_MS) }.isSuccess
        }
        assertFalse("the chooser offers a playlist that cannot be changed", offered)
        step("chooser leaves the playlist out")
        chooser.cancel()
        // Where the chooser leaves the app depends on the song's menu behind it: the catalogue is opened again from the Library tab.
        Ui.device.waitForIdle(500)
        playlistCatalogue()

        // The other account's playlist: the page and the menu say why, the menu has no write action, the song menu no Remove.
        var lockedPage: PlaylistRobot? = null
        var lockedSongs = 0
        for (candidate in candidates) {
            val title = candidate.name!!
            try {
                catalogue.waitForPlaylist(title)
            } catch (gone: AssertionError) {
                continue
            }
            Ui.tap("a playlist that cannot be changed", Ui.id("playlist_title_text_view", title))
            val notFound = By.text(Ui.string(R.string.playlist_error_not_found_title))
            var opened = false
            val answered = runCatching {
                Ui.until("the page or the question that the playlist is gone", Ui.SCREEN_TIMEOUT_MS) {
                    opened = Ui.isShown(Ui.id("playlist_name_label", title))
                    opened || Ui.isShown(notFound)
                }
            }.isSuccess
            if (opened) {
                lockedPage = catalogue.waitForPage(title)
                lockedSongs = runCatching { api.entries(candidate.id).size }.getOrDefault(0)
                break
            }
            if (answered) Ui.tap("OK of the question", By.res("android:id/button1")) else Ui.back()
            catalogue.waitForCatalogue()
        }
        if (lockedPage == null) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName}: the playlists of another account did not open (regenerated)")
        }
        assertTrue("the page does not show the read-only note", E2E014WriteActions.pageNoteShown())
        PlaylistMenuRobot().openFromPage()
        // writeRowsOffered also waits for Copy link, which sits between the Edit rows and Delete: the reading rows are still there.
        assertEquals("the menu offers actions on a playlist that cannot be changed", emptyList<String>(), E2E014WriteActions.writeRowsOffered())
        assertTrue("the menu does not show the read-only note", E2E014WriteActions.menuNoteShown())
        step("read-only menu: note, no write rows")
        Ui.back()
        Ui.awaitGone("the playlist menu", Ui.id("copy_link_row"), Ui.ACTION_TIMEOUT_MS)
        if (lockedSongs > 0) {
            lockedPage!!.waitForTracks()
            val first = lockedPage.visibleTrackTitles().first()
            openSongMenu(first)
            assertFalse("the song menu of a playlist that cannot be changed has Remove from playlist", SongMenu.hasRemoveFromPlaylist())
            step("read-only song menu")
            SongMenu.close()
        }
    }

    // ==== Favourites and ratings (FAV)========================================================================

    /**
     * FEAT-FAV-01 (TC-FAV-01-E): the heart of a song's menu stars it (the server lists it starred, the Starred tracks list
     * shows it); played from that list, the player's Like chip shows it liked and unstars it with a tap.
     */
    @Test
    fun aSongIsStarredAndUnstarred() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val song = api.song(SONG_STAR)
        api.setStarred(Kind.SONG, song.id, false)
        cleanups += "the star of the song" to { api.setStarred(Kind.SONG, song.id, false) }
        launchApp()
        SearchRobot().open().submit(SONG_STAR).waitForTrack(SONG_STAR)
        openSongMenu(SONG_STAR)
        assertFalse("the heart is on before the tap", SongMenu.isLiked())
        SongMenu.toggleHeart()
        awaitServer("the song to be starred") { api.isStarred(Kind.SONG, song.id) }
        SongMenu.close()
        step("starred from the menu")

        // The Starred tracks list shows it; played from there, the Like chip is on and a tap unstars.
        val row = Ui.id("search_result_song_title_text_view", SONG_STAR)
        openStarredList(HomeSection.STARRED_TRACKS, "song_list_recycler_view", row)
        Ui.tap("the starred song", row)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(SONG_STAR).waitForPlaying()
        player.expand()
        assertTrue("the Like chip is off for a starred song", LikeChip.isLiked())
        LikeChip.toggle()
        awaitServer("the song to be unstarred") { !api.isStarred(Kind.SONG, song.id) }
        step("unstarred from the player")
        LikeChip.toggle()
        awaitServer("the song to be starred again") { api.isStarred(Kind.SONG, song.id) }
        step("starred from the player")
    }

    /** A fresh Home answer reaches the current player and a subsequently opened song menu. */
    @Test
    fun externalSongUnstarAfterConfirmedAppStarUpdatesPlayerAndMenu() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val songId = api.song(SONG_STAR).id
        val serverId = provisioning.server!!.serverId
        api.setStarred(Kind.SONG, songId, false)
        cleanups += "the star of the song" to { api.setStarred(Kind.SONG, songId, false) }
        launchApp()
        val player = playSong(SONG_STAR).expand()
        pauseForSure(player)
        assertFalse("the song starts unstarred", LikeChip.isLiked())
        LikeChip.toggle()
        awaitServer("the app's song star") { api.isStarred(Kind.SONG, songId) }
        Ui.until("the song star acknowledgement", 60_000) {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                AppDatabase.getInstance().favoriteDao().getForServer(serverId).none { it.songId == songId }
            }
        }
        player.collapse()
        // The Search results stay on the navigation stack beneath the player. Pop them before
        // selecting Home; a bottom-tab tap while Search is still foregrounded can leave it there.
        Ui.back()
        HomeTabs.goHome()
        homeToTop()
        pullToRefresh("Home", Ui.id("fragment_home_nested_scroll_view"))
        fun cachedStarred() = kotlinx.coroutines.runBlocking {
            AppDatabase.getInstance().librarySongDao().observeStarred(serverId).first().any { it.song.id == songId }
        }
        Ui.until("the starred song in the refreshed cache", 60_000) { cachedStarred() }

        api.setStarred(Kind.SONG, songId, false)
        awaitServer("the independent song unstar") { !api.isStarred(Kind.SONG, songId) }
        homeToTop()
        pullToRefresh("Home", Ui.id("fragment_home_nested_scroll_view"))
        Ui.until("Home's refreshed song unstar", 60_000) { !cachedStarred() }
        player.expand()
        Ui.until("the current player's Like chip to turn off", 30_000) { !LikeChip.isLiked() }
        player.collapse()
        SearchRobot().open().submit(SONG_STAR).waitForTrack(SONG_STAR)
        openSongMenu(SONG_STAR)
        Ui.until("the reopened song menu heart to turn off", 30_000) { !SongMenu.isLiked() }
    }

    /**
     * FEAT-FAV-02 (TC-FAV-02-E): the heart of an album's page stars it and a second tap unstars it; the heart of the
     * album's menu does the same. The server lists the album starred (with its ID3 album id) in between.
     */
    @Test
    fun anAlbumIsStarredAndUnstarred() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val album = api.album(ALBUM_STAR)
        api.setStarred(Kind.ALBUM, album.id!!, false)
        cleanups += "the star of the album" to { api.setStarred(Kind.ALBUM, album.id!!, false) }
        launchApp()
        val page = SearchRobot().open().submit(ALBUM_STAR).openAlbum(ALBUM_STAR)
        assertFalse("the heart is on before the tap", PageHeart.isLiked())
        PageHeart.toggle()
        awaitServer("the album to be starred") { api.isStarred(Kind.ALBUM, album.id!!) }
        assertTrue("the heart is off after starring", PageHeart.isLiked())
        PageHeart.toggle()
        awaitServer("the album to be unstarred") { !api.isStarred(Kind.ALBUM, album.id!!) }
        step("page heart")

        ShareEntries.openAlbumMenu()
        assertFalse("the menu heart is on for an unstarred album", SongMenu.isLiked())
        SongMenu.toggleHeart()
        awaitServer("the album to be starred from the menu") { api.isStarred(Kind.ALBUM, album.id!!) }
        SongMenu.toggleHeart()
        awaitServer("the album to be unstarred from the menu") { !api.isStarred(Kind.ALBUM, album.id!!) }
        SongMenu.close()
        assertTrue("the album page closed", page.isShown())
        step("menu heart")
    }

    /** A fresh Home starred answer also updates an album page opened afterwards. */
    @Test
    fun externalAlbumUnstarAfterConfirmedAppStarUpdatesTheAlbumPage() {
        requireOperations("star", "unstar", "getStarred2", "getAlbum")
        signIn()
        val albumId = api.album(ALBUM_STAR).id!!
        val serverId = provisioning.server!!.serverId
        api.setStarred(Kind.ALBUM, albumId, false)
        cleanups += "the star of the album" to { api.setStarred(Kind.ALBUM, albumId, false) }
        launchApp()
        SearchRobot().open().submit(ALBUM_STAR).openAlbum(ALBUM_STAR)
        assertFalse("the album starts unstarred", PageHeart.isLiked())
        PageHeart.toggle()
        awaitServer("the app's album star") { api.isStarred(Kind.ALBUM, albumId) }
        // A server answer alone can precede the local acknowledgement. Wait for the intent to
        // leave the outbox before an independent client changes the same favourite.
        Ui.until("the album star acknowledgement", 60_000) {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                AppDatabase.getInstance().favoriteDao().getForServer(serverId).none { it.albumId == albumId }
            }
        }
        HomeTabs.goHome()
        homeToTop()
        pullToRefresh("Home", Ui.id("fragment_home_nested_scroll_view"))
        fun cachedStarred() = kotlinx.coroutines.runBlocking {
            AppDatabase.getInstance().libraryAlbumDao().getAlbum(serverId, albumId)?.starred
        }
        Ui.until("the starred album in the refreshed cache", 60_000) { cachedStarred() != null }
        HomeRobot().waitForSection(HomeSection.STARRED_ALBUMS)
        val albumCard = Ui.id("album_title_text_view", ALBUM_STAR)
        Ui.until("the album in Home's Starred albums", 30_000) {
            Ui.device.findObject(Ui.id("starred_albums_recycler_view"))?.findObject(albumCard) != null
        }

        api.setStarred(Kind.ALBUM, albumId, false)
        awaitServer("the independent album unstar") { !api.isStarred(Kind.ALBUM, albumId) }
        homeToTop()
        pullToRefresh("Home", Ui.id("fragment_home_nested_scroll_view"))
        Ui.until("Home's refreshed unstar", 60_000) { cachedStarred() == null }
        HomeRobot().waitForSection(HomeSection.STARRED_ALBUMS)
        Ui.until("the album to leave Home's Starred albums", 30_000) {
            Ui.device.findObject(Ui.id("starred_albums_recycler_view"))?.findObject(albumCard) == null
        }

        SearchRobot().open().submit(ALBUM_STAR).openAlbum(ALBUM_STAR)
        Ui.until("the album page heart to follow Home's unstar", 30_000) { !PageHeart.isLiked() }
        fun detailState() = kotlinx.coroutines.runBlocking {
            AppDatabase.getInstance().librarySyncStateDao().get(serverId, "ALBUM_DETAIL", albumId)
        }
        Ui.until("the initial album detail refresh", 60_000) {
            detailState()?.let { it.lastSuccessAt != null && it.lastAttemptAt != null && it.lastSuccessAt >= it.lastAttemptAt } == true
        }
        val generation = detailState()!!.generation
        pullToRefresh("the album page", Ui.id("album_page_swipe_refresh"))
        Ui.until("the album page refresh to finish", 60_000) {
            detailState()?.let { it.generation > generation && it.lastSuccessAt != null && it.lastAttemptAt != null && it.lastSuccessAt >= it.lastAttemptAt } == true
        }
        Ui.until("the album page heart after refresh", 30_000) { !PageHeart.isLiked() }

        // Change the server again with the page open: this time only the album refresh sees it.
        val unstarredGeneration = detailState()!!.generation
        api.setStarred(Kind.ALBUM, albumId, true)
        awaitServer("the independent album star") { api.isStarred(Kind.ALBUM, albumId) }
        pullToRefresh("the album page", Ui.id("album_page_swipe_refresh"))
        Ui.until("the album-only refresh to finish", 60_000) {
            detailState()?.let { it.generation > unstarredGeneration && it.lastSuccessAt != null && it.lastAttemptAt != null && it.lastSuccessAt >= it.lastAttemptAt } == true
        }
        Ui.until("the album page heart after the independent star", 30_000) { PageHeart.isLiked() }
    }

    /** FEAT-FAV-03 (TC-FAV-03-E): the heart of an artist's page stars the artist (`artistId`) and a second tap unstars it. */
    @Test
    fun anArtistIsStarredAndUnstarred() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val artist = api.artist(ARTIST_STAR)
        api.setStarred(Kind.ARTIST, artist.id!!, false)
        cleanups += "the star of the artist" to { api.setStarred(Kind.ARTIST, artist.id!!, false) }
        launchApp()
        SearchRobot().open().submit(ARTIST_STAR).openArtistSafely(ARTIST_STAR)
        assertFalse("the heart is on before the tap", PageHeart.isLiked())
        PageHeart.toggle()
        awaitServer("the artist to be starred") { api.isStarred(Kind.ARTIST, artist.id!!) }
        PageHeart.toggle()
        awaitServer("the artist to be unstarred") { !api.isStarred(Kind.ARTIST, artist.id!!) }
        step("artist heart")
    }

    /**
     * FEAT-FAV-04 (TC-FAV-04-E): a like made while the phone is offline is kept on it ("You're offline. Liked on this
     * phone", the heart is on) and reaches the server when the network is back (the outbox replays it; a restart of the app
     * is the second chance the case allows it).
     */
    @Test
    @OfflineSuite
    fun aLikeMadeOfflineIsSentWhenTheNetworkIsBack() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val song = api.song(SONG_STAR)
        api.setStarred(Kind.SONG, song.id, false)
        cleanups += "the star of the song" to { api.setStarred(Kind.SONG, song.id, false) }
        launchApp()
        SearchRobot().open().submit(SONG_STAR).waitForTrack(SONG_STAR)
        openSongMenu(SONG_STAR)
        airplaneUsed = true
        E2E014Airplane.enable()
        E2E014Airplane.awaitAppOffline(true)
        SongMenu.toggleHeart()
        awaitMessage(Ui.string(R.string.offline_like_added), CREATE_MESSAGE_MS)
        assertTrue("the heart is off after an offline like", SongMenu.isLiked())
        SongMenu.close()
        step("liked offline")

        E2E014Airplane.disable()
        E2E014Airplane.awaitAppOffline(false, 60_000)
        awaitServerReachable()
        var restarted = false
        try {
            awaitServer("the like to reach the server", 60) { api.isStarred(Kind.SONG, song.id) }
        } catch (first: AssertionError) {
            // The outbox also replays at the start of the app.
            scenario?.close()
            launchApp()
            restarted = true
            awaitServer("the like to reach the server after a restart", 90) { api.isStarred(Kind.SONG, song.id) }
        }
        step("like replayed (after a restart: $restarted)")
    }

    /**
     * FEAT-FAV-05 (TC-FAV-05-E): the Starred tracks list shows the starred songs newest first: two songs starred in turn
     * on the server are both there and the later one is above; the count is shown, and Shuffle plays them.
     */
    @Test
    fun theStarredSongsListShowsTheStarredSongsNewestFirst() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val older = api.song(SONG_STAR)
        val newer = api.song(SONG_STAR_2)
        for (song in listOf(older, newer)) {
            api.setStarred(Kind.SONG, song.id, false)
            cleanups += "the star of a song" to { api.setStarred(Kind.SONG, song.id, false) }
        }
        api.setStarred(Kind.SONG, older.id, true)
        Thread.sleep(STAR_GAP_MS)
        api.setStarred(Kind.SONG, newer.id, true)
        launchApp()
        val list = Ui.id("song_list_recycler_view")
        openStarredList(HomeSection.STARRED_TRACKS, "song_list_recycler_view", Ui.id("search_result_song_title_text_view", SONG_STAR_2))
        val newerY = Ui.await("the newer starred song", Ui.id("search_result_song_title_text_view", SONG_STAR_2)).visibleBounds.centerY()
        Ui.scrollTo("the older starred song", list, Ui.id("search_result_song_title_text_view", SONG_STAR), Ui.SCREEN_TIMEOUT_MS)
        assertTrue("the count of starred songs is not shown", Ui.textOf("the count", Ui.id("song_list_count_text_view")).isNotEmpty())
        val order = starredOrder(SONG_STAR, SONG_STAR_2)
        assertEquals("the starred songs are not newest first", listOf(SONG_STAR_2, SONG_STAR), order)
        step("starred list newest first (newer was at y=$newerY)")

        Ui.tap("Shuffle of the list", Ui.id("song_list_shuffle_image_view"))
        PlayerRobot().waitForMiniPlayer().waitForPlaying()
        val playback = connectProbe()
        playback.waitForPlaying()
        assertTrue("Shuffle queued fewer than the two starred songs", playback.snapshot().itemCount >= 2)
        step("starred shuffle")
    }

    /**
     * FEAT-FAV-06 (TC-FAV-06-E): the Starred albums and Starred artists lists show the album and the artist starred on the
     * server.
     */
    @Test
    fun theStarredAlbumsAndArtistsAreListed() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val album = api.album(ALBUM_STAR)
        val artist = api.artist(ARTIST_STAR)
        api.setStarred(Kind.ALBUM, album.id!!, false)
        api.setStarred(Kind.ARTIST, artist.id!!, false)
        cleanups += "the star of the album" to { api.setStarred(Kind.ALBUM, album.id!!, false) }
        cleanups += "the star of the artist" to { api.setStarred(Kind.ARTIST, artist.id!!, false) }
        api.setStarred(Kind.ALBUM, album.id!!, true)
        api.setStarred(Kind.ARTIST, artist.id!!, true)
        launchApp()
        openStarredList(HomeSection.STARRED_ALBUMS, "album_list_recycler_view", ALBUM_STAR)
        step("starred album listed")
        openStarredList(HomeSection.STARRED_ARTISTS, "artist_list_recycler_view", ARTIST_STAR)
        step("starred artist listed")
    }

    /**
     * FEAT-FAV-07 (TC-FAV-07-E): a song is rated from its menu (Rate, four stars, Save) and from the player's Rate chip
     * (two stars): the server stores each, and the chip shows the stars the song has.
     */
    @Test
    fun aSongIsRatedFromItsMenuAndFromThePlayer() {
        requireOperations("setRating", "getSong")
        signIn()
        val song = rememberRating(SONG_RATE)
        val stored = api.songRating(song.id) ?: 0
        launchApp()
        SearchRobot().open().submit(SONG_RATE).waitForTrack(SONG_RATE)
        openSongMenu(SONG_RATE)
        SongMenu.rate().setStarsAfterLoad(scenario!!, stored, 4).save()
        awaitServer("the rating of four stars", 40) { api.songRating(song.id) == 4 }
        step("rated from the menu")

        SearchRobot().waitForTrack(SONG_RATE)
        SearchRobot().playTrack(SONG_RATE)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(SONG_RATE).waitForPlaying().expand()
        player.tapChipInRow(PlayerChip.RATE)
        com.gesaracino.cithara.e2e.screens.RatingDialogRobot().waitForShown().setStarsAfterLoad(scenario!!, 4, 2).save()
        awaitServer("the rating of two stars") { api.songRating(song.id) == 2 }
        Ui.until("the Rate chip to show the stars", Ui.ACTION_TIMEOUT_MS) { LikeChip.rateText().contains("2") }
        step("rated from the player")
    }

    /**
     * FEAT-FAV-07 (TC-FAV-07-E), clearing: a rating of 0 stars in the dialog clears the song's rating on the server. Ampache
     * drops `setRating` 0 (F-11): its twin is [aRatingOfZeroStarsThatTheServerRefusesIsReportedAndTheSongKeepsItsStars].
     */
    @Test
    fun theRatingOfASongIsCleared() {
        if (server == "ampache") {
            E2eRule.skip(E2eSkipCategory.OPEN_FINDING, "Ampache drops setRating 0: F-11, the twin case aRatingOfZeroStarsThatTheServerRefusesIsReportedAndTheSongKeepsItsStars covers it")
        }
        val song = songWithThreeStars()
        SongMenu.rate().setStarsAfterLoad(scenario!!, 3, 0).save()
        awaitServer("the rating to be cleared", 20) { (api.songRating(song.id) ?: 0) == 0 }
        step("rating cleared")
    }

    /**
     * F-11 on Ampache, SYNC-005 (the twin of [theRatingOfASongIsCleared]): Ampache refuses `setRating` 0 (error 10) and has
     * no other way to clear a rating, so a rating of 0 stars saved from the dialog is not stored. The app says so with the
     * message "Couldn't save the rating", and the server still holds the three stars: the rating does not look applied.
     */
    @Test
    fun aRatingOfZeroStarsThatTheServerRefusesIsReportedAndTheSongKeepsItsStars() {
        if (server != "ampache") {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} clears a rating with setRating 0: the plain case covers it")
        }
        val song = songWithThreeStars()
        SongMenu.rate().setStarsAfterLoad(scenario!!, 3, 0).save()
        awaitMessage(Ui.string(R.string.rating_save_failure))
        assertEquals("the server still holds the three stars", 3, api.songRating(song.id))
        step("refused rating reported")
    }

    /** Signs in, gives the rated song three stars on the server (undone when the case ends) and opens its menu in the app. */
    private fun songWithThreeStars(): Child {
        requireOperations("setRating", "getSong")
        signIn()
        val song = rememberRating(SONG_RATE)
        api.setRating(song.id, 3)
        awaitServer("the rating of three stars") { api.songRating(song.id) == 3 }
        launchApp()
        SearchRobot().open().submit(SONG_RATE).waitForTrack(SONG_RATE)
        openSongMenu(SONG_RATE)
        return song
    }

    /**
     * FEAT-FAV-08 (TC-FAV-08-E): an album is rated from its menu (Rate, three stars, Save): the server stores the rating
     * under the album's id where it accepts an album id for `setRating`.
     */
    @Test
    fun anAlbumIsRated() {
        requireOperations("setRating", "getAlbum")
        signIn()
        val album = api.album(ALBUM_RATE)
        val before = api.albumRating(album.id!!)
        cleanups += "the rating of the album" to { if ((api.albumRating(album.id!!) ?: 0) != (before ?: 0)) api.setRating(album.id!!, before ?: 0) }
        launchApp()
        SearchRobot().open().submit(ALBUM_RATE).openAlbum(ALBUM_RATE)
        ShareEntries.openAlbumMenu()
        Ui.tap("Rate in the album menu", Ui.id("rate_text_view"))
        com.gesaracino.cithara.e2e.screens.RatingDialogRobot().waitForShown().setStarsAfterLoad(scenario!!, before ?: 0, 3).save()
        awaitServer("the rating of the album", 40) { api.albumRating(album.id!!) == 3 }
        step("album rated")
    }

    /**
     * UI-01 (OUTBOX_AND_SSOT_AUDIT, RATINGS_AND_SERVER_KEYS_PLAN T3): a rated album keeps its stars in the Rate dialog while the
     * phone is offline. Online, the album's menu is opened (the app asks for `getAlbum`, which the old code later served from the
     * HTTP cache with the stars of that moment), the album is rated, and the case waits until the server has the rating **and**
     * the app has confirmed it (no outbox row, the rating table holds it). With airplane mode on, the menu's Rate dialog shows the
     * new stars and no "Pending" label. The album's own rating is put back at the end, and the network in [tearDown].
     */
    @Test
    @OfflineSuite
    fun aRatedAlbumKeepsItsStarsWhenThePhoneIsOffline() {
        requireOperations("setRating", "getAlbum")
        signIn()
        val album = api.album(ALBUM_RATE)
        val albumId = album.id!!
        val before = api.albumRating(albumId) ?: 0
        val target = if (before == 3) 4 else 3
        cleanups += "the rating of the album" to { if ((api.albumRating(albumId) ?: 0) != before) api.setRating(albumId, before) }
        launchApp()
        SearchRobot().open().submit(ALBUM_RATE).openAlbum(ALBUM_RATE)
        ShareEntries.openAlbumMenu()
        Ui.tap("Rate in the album menu", Ui.id("rate_text_view"))
        RatingDialogRobot().waitForShown().setStarsAfterLoad(scenario!!, before, target).save()
        awaitServer("the rating of the album", 40) { api.albumRating(albumId) == target }
        awaitRatingConfirmed("ALBUM", albumId, target)
        step("album rated and confirmed")

        airplaneUsed = true
        E2E014Airplane.enable()
        E2E014Airplane.awaitAppOffline(true)
        ShareEntries.openAlbumMenu()
        Ui.tap("Rate in the album menu", Ui.id("rate_text_view"))
        val dialog = RatingDialogRobot().waitForShown()
        Ui.until("the offline dialog to show the album's new stars", Ui.ACTION_TIMEOUT_MS) { dialog.shownStars(scenario!!) == target }
        assertFalse("the offline dialog says the rating is pending", Ui.isShown(By.text(Ui.string(R.string.rating_pending))))
        assertEquals("the offline dialog's stars", target, dialog.shownStars(scenario!!))
        dialog.cancel()
        dialog.waitForClosed()
        step("album stars offline")
    }

    /**
     * UI-02 (OUTBOX_AND_SSOT_AUDIT, RATINGS_AND_SERVER_KEYS_PLAN T3): a song's rating stays in the player after skipping forward
     * and back while the phone is offline. An album is played, the playing song is rated from the player's Rate chip, and the
     * case waits for the server and for the app's confirmation. With airplane mode on, next and previous bring the song back, and
     * the Rate chip shows the stars (the old code showed the queue's copy of the song, taken before the rating). The song's rating
     * is put back at the end, and the network in [tearDown].
     */
    @Test
    @OfflineSuite
    fun aSongRatingStaysInThePlayerAfterSkippingBackOffline() {
        requireOperations("setRating", "getSong")
        signIn()
        launchApp()
        val page = searchFor(ALBUM_QUEUE).openAlbum(ALBUM_QUEUE)
        val titles = page.visibleTrackTitles()
        assertTrue("the album has fewer than two songs", titles.size >= 2)
        val first = titles.first()
        val song = rememberRating(first)
        val before = api.songRating(song.id) ?: 0
        val target = if (before == 3) 4 else 3
        page.play()
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(first).waitForPlaying().expand()
        player.tapChipInRow(PlayerChip.RATE)
        RatingDialogRobot().waitForShown().setStarsAfterLoad(scenario!!, before, target).save()
        awaitServer("the song rating", 40) { api.songRating(song.id) == target }
        awaitRatingConfirmed("SONG", song.id, target)
        Ui.until("the Rate chip to show the stars", Ui.ACTION_TIMEOUT_MS) { LikeChip.rateText().contains("$target") }
        step("song rated from the player and confirmed")

        airplaneUsed = true
        E2E014Airplane.enable()
        E2E014Airplane.awaitAppOffline(true)
        val playback = connectProbe()
        val firstId = playback.snapshot().mediaId
        player.next()
        playback.waitFor("the next song to be current", 20_000, failOnError = false) { it.index == 1 }
        player.previous()
        playback.waitFor("the first song to be current again", 20_000, failOnError = false) { it.index == 0 && it.mediaId == firstId }
        Ui.until("the Rate chip to show the stars after skipping back offline", Ui.ACTION_TIMEOUT_MS) { LikeChip.rateText().contains("$target") }
        assertTrue("the Rate chip shows another rating: ${LikeChip.rateText()}", LikeChip.rateText().contains("$target"))
        step("song stars offline after skipping back")
    }

    /** Waits until the app has confirmed a rating: no outbox row for it and the rating table holds [stars] as its confirmed value. */
    private fun awaitRatingConfirmed(itemType: String, itemId: String, stars: Int) {
        val serverId = provisioning.server!!.serverId
        awaitServer("the app to confirm the $itemType rating", 40) {
            runBlocking {
                val database = AppDatabase.getInstance()
                database.outboxDao().get(serverId, "rating:$itemType:$itemId") == null &&
                    database.userItemStateDao().get(serverId, itemType, itemId)?.confirmedRating == stars
            }
        }
    }

    /**
     * FEAT-FAV-09 (TC-FAV-09-E): with the three "Favorites offline" switches on (Settings > Library & offline; "Continue"
     * keeps syncing without a download of everything starred), starring a song, an album (from its menu) and an artist
     * downloads them: the app's download manager holds each song as completed.
     */
    @Test
    fun starringKeepsAnOfflineCopyWhenTheSwitchesAreOn() {
        requireOperations("star", "unstar", "getStarred2", "getAlbum", "getArtist")
        signIn()
        val song = api.song(SONG_STAR)
        val album = api.album(ALBUM_STAR)
        val artist = api.artist(ARTIST_OFFLINE)
        val albumSongs = api.albumSongs(album.id!!).map { it.id }
        purgeDownloads()
        for ((kind, id) in listOf(Kind.SONG to song.id, Kind.ALBUM to album.id!!, Kind.ARTIST to artist.id!!)) {
            api.setStarred(kind, id, false)
            cleanups += "a star" to { api.setStarred(kind, id, false) }
        }
        launchApp()
        // The three switches, each with "Continue" (keep syncing, no download of what is starred already).
        val settings = openSettings()
        settings.openPage(R.string.settings_page_library_title)
        val states = listOf<Pair<Int, () -> Boolean>>(
            R.string.settings_sync_starred_tracks_for_offline_use_title to { Preferences.isStarredSyncEnabled() },
            R.string.settings_sync_starred_albums_for_offline_use_title to { Preferences.isStarredAlbumsSyncEnabled() },
            R.string.settings_sync_starred_artists_for_offline_use_title to { Preferences.isStarredArtistsSyncEnabled() },
        )
        for ((title, state) in states) {
            turnOnWithQuestion(settings, title, state)
        }
        leaveSettings(settings)
        step("switches on")

        // A song, starred from its menu.
        SearchRobot().open().submit(SONG_STAR).waitForTrack(SONG_STAR)
        openSongMenu(SONG_STAR)
        SongMenu.toggleHeart()
        awaitServer("the song to be starred") { api.isStarred(Kind.SONG, song.id) }
        SongMenu.close()
        awaitDownloads(listOf(song.id), 120)
        step("song copy")

        // An album, starred from its menu.
        val albumPage = SearchRobot().submit(ALBUM_STAR).openAlbum(ALBUM_STAR)
        ShareEntries.openAlbumMenu()
        SongMenu.toggleHeart()
        awaitServer("the album to be starred") { api.isStarred(Kind.ALBUM, album.id!!) }
        SongMenu.close()
        awaitDownloads(albumSongs, 180)
        step("album copy of ${albumSongs.size} songs")

        // An artist, starred from the artist's page (opened from the album's artist line).
        albumPage.openArtist()
        PageHeart.toggle()
        awaitServer("the artist to be starred") { api.isStarred(Kind.ARTIST, artist.id!!) }
        val artistSongs = api.artistSongs(artist.id!!)
        assertTrue("the artist has no songs on the server", artistSongs.isNotEmpty())
        awaitDownloads(artistSongs, 180)
        step("artist copy of ${artistSongs.size} songs")
    }

    /**
     * FEAT-FAV-10 (TC-FAV-10-E): with the starred songs switch on and a starred song not on the phone, Home shows the
     * download row; its Download fetches the song.
     */
    @Test
    fun theHomeDownloadRowFetchesTheMissingStarredSongs() {
        requireOperations("star", "unstar", "getStarred2")
        signIn()
        val song = api.song(SONG_STAR)
        api.setStarred(Kind.SONG, song.id, false)
        cleanups += "the star of the song" to { api.setStarred(Kind.SONG, song.id, false) }
        // A process that dismissed the row earlier (another case) must not hide it.
        com.gesaracino.cithara.ui.section.StarredDownloadRow.dismiss(com.gesaracino.cithara.ui.section.MissingStarred(0, 0, 0))
        // A song that an earlier case (or run) downloaded is on the phone: the row would not list it as missing.
        purgeDownloads()
        launchApp()
        val settings = openSettings()
        settings.openPage(R.string.settings_page_library_title)
        turnOnWithQuestion(settings, R.string.settings_sync_starred_tracks_for_offline_use_title) { Preferences.isStarredSyncEnabled() }
        leaveSettings(settings)

        api.setStarred(Kind.SONG, song.id, true)
        HomeTabs.goHome()
        try {
            Ui.until("the download row for the missing starred song", LONG_LOAD_MS) {
                // A pull is a refresh only from the top of the page, and the look for the row below leaves the page scrolled
                // (Navidrome, API 37, 2026-11-26: one refresh in 90 s): back to the top first, then the pull.
                homeToTop()
                pullToRefresh("Home", Ui.id("fragment_home_nested_scroll_view"))
                Ui.scrollTo("the download row", Ui.id("fragment_home_nested_scroll_view"), Ui.id("home_download_row"), Ui.GLANCE_TIMEOUT_MS)
                HomeDownloadRow.isShown()
            }
        } catch (e: AssertionError) {
            val texts = Ui.device.findObjects(By.pkg(Ui.packageName)).mapNotNull { runCatching { it.text }.getOrNull() }.filter { it.isNotEmpty() }
            reportE2e(
                "e014",
                "$server download row not shown: starred sync on=${Preferences.isStarredSyncEnabled()}, starred on the server=" +
                    "${runCatching { api.isStarred(Kind.SONG, song.id) }.getOrNull()}, song downloaded=${DownloadedSongs.isComplete(song.id)}, " +
                    "Home shows ${texts.take(30)}",
            )
            throw e
        }
        reportE2e("e014", "$server step download row shown: ${HomeDownloadRow.text().filter { !it.isLetter() }.take(12)}")
        HomeDownloadRow.tapDownload()
        if (Ui.appears(By.res("android:id/button1"), Ui.GLANCE_TIMEOUT_MS)) com.gesaracino.cithara.e2e.screens.AlertButtons.positive("Download of the question")
        awaitDownloads(listOf(song.id), 120)
        step("starred song downloaded")
    }

    // ==== Plays, bookmarks and queue sync (HIST) ==============================================================

    /**
     * FEAT-HIST-01 (TC-HIST-01-E): starting a song sends "now playing" (`scrobble`, submission false) once, and no play
     * yet. The server's own view (`getNowPlaying`) is recorded.
     */
    @Test
    fun nowPlayingIsSentWhenASongStarts() {
        requireOperations("scrobble")
        signIn()
        launchApp()
        val window = ScrobbleLog.mark()
        SearchRobot().open().submit(SONG_PLAY).playTrack(SONG_PLAY)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(SONG_PLAY).waitForPlaying()
        player.pause()
        Ui.until("the now playing request", 15_000) { window.counts().first >= 1 }
        val (nowPlaying, plays) = window.counts()
        assertEquals("a play was sent before the song ended", 0, plays)
        assertEquals("now playing was sent more than once", 1, nowPlaying)
        reportE2e("e014", "$server step now playing sent; the server lists the song as playing: ${api.isNowPlaying(api.song(SONG_PLAY).id)}")
    }

    /**
     * FEAT-HIST-02 (TC-HIST-02-E): a song that plays to its end sends a completed play (`scrobble`, submission true), the
     * song's play count on the server is recorded before and after.
     */
    @Test
    fun aCompletedPlayIsSent() {
        requireOperations("scrobble")
        signIn()
        val song = api.song(SONG_PLAY)
        val before = api.playCount(song.id)
        launchApp()
        val window = ScrobbleLog.mark()
        playToTheEnd(SONG_PLAY)
        Ui.until("the completed play", 30_000) { window.counts().second >= 1 }
        val (nowPlaying, plays) = window.counts()
        assertEquals("a completed play is sent once", 1, plays)
        assertTrue("now playing was not sent", nowPlaying >= 1)
        val after = awaitPlayCount(song.id, before)
        reportE2e("e014", "$server step completed play sent; play count $before -> $after")
    }

    /**
     * FEAT-HIST-03 (TC-HIST-03-E): with "Enable music scrobbling" off (Settings > Scrobbling & sharing) a song that plays to
     * its end sends no scrobble of either kind, and the play is still written to the local history.
     */
    @Test
    fun noScrobbleIsSentWhileTheSwitchIsOff() {
        requireOperations("scrobble")
        signIn()
        launchApp()
        val settings = openSettings()
        settings.openPage(R.string.settings_page_scrobbling_title)
        assertTrue("scrobbling is on by default", Preferences.isScrobblingEnabled())
        setSwitch(settings, R.string.settings_scrobble_title, false) { Preferences.isScrobblingEnabled() }
        leaveSettings(settings)
        val window = ScrobbleLog.mark()
        val historyBefore = chronologyRows()
        playToTheEnd(SONG_PLAY)
        // The song has ended (the player moved on or stopped): give the app the time that a scrobble would take.
        Ui.until("the play to be written to the local history", 30_000) { chronologyRows() > historyBefore }
        Thread.sleep(QUIET_WINDOW_MS)
        assertEquals("a scrobble was sent while the switch is off", 0 to 0, window.counts())
        step("no scrobble")
    }

    /**
     * FEAT-HIST-05 (TC-HIST-05-E): a track longer than ten minutes that plays and is paused makes a bookmark on the server
     * (the track's id, the position where it was paused). Tracks only: Navidrome and the others keep them; the bookmark is
     * deleted at the end.
     */
    @Test
    fun aBookmarkIsCreatedWhileALongTrackPlays() {
        requireOperations("createBookmark", "getBookmarks", "deleteBookmark")
        signIn()
        val song = rememberBookmark(SONG_LONG)
        launchApp()
        val player = playLongTrack()
        val playback = connectProbe()
        playback.waitForPlaying()
        playback.seekTo(BOOKMARK_SEEK_MS)
        playback.waitForPosition(BOOKMARK_SEEK_MS + 2_000)
        player.pause()
        val position = playback.snapshot().positionMs
        var stored = 0L
        awaitServer("the bookmark on the server", 30) {
            stored = api.bookmarks().firstOrNull { it.entry?.id == song.id }?.position ?: -1
            stored >= 0
        }
        assertTrue("the bookmark is at $stored ms, the player paused at $position ms", kotlin.math.abs(stored - position) < 15_000)
        step("bookmark created")
    }

    /**
     * FEAT-HIST-06 (TC-HIST-06-E): the bookmark of that track is deleted on the server when the track plays to its end.
     */
    @Test
    fun theBookmarkIsDeletedWhenTheTrackFinishes() {
        requireOperations("createBookmark", "getBookmarks", "deleteBookmark")
        signIn()
        val song = rememberBookmark(SONG_LONG)
        launchApp()
        val player = playLongTrack()
        val playback = connectProbe()
        playback.waitForPlaying()
        playback.seekTo(BOOKMARK_SEEK_MS)
        playback.waitForPosition(BOOKMARK_SEEK_MS + 2_000)
        player.pause()
        awaitServer("the bookmark on the server", 30) { api.bookmarks().any { it.entry?.id == song.id } }
        step("bookmark exists")

        val duration = playback.snapshot().durationMs
        playback.seekTo(duration - 3_000)
        player.resume()
        playback.waitFor("the track to end and the next one to start", 40_000) { it.index == 1 || it.mediaId != song.id }
        awaitServer("the bookmark to be deleted", 30) { api.bookmarks().none { it.entry?.id == song.id } }
        step("bookmark deleted")
    }

    /**
     * FEAT-HIST-07 (TC-HIST-07-E): a bookmark made on the server (by another device) shows as a card of Continue listening
     * when Home opens.
     */
    @Test
    fun aServerBookmarkShowsInContinueListening() {
        requireOperations("createBookmark", "getBookmarks", "deleteBookmark")
        signIn()
        val song = rememberBookmark(SONG_LONG)
        api.createBookmark(song.id, RESUME_MS)
        awaitServer("the bookmark on the server") { api.bookmarks().any { it.entry?.id == song.id } }
        launchApp()
        HomeRobot().waitForLoaded()
        ContinueListening.waitForCard(SONG_LONG)
        step("card shown")
    }

    /** Saved progress and completion update an already open Home screen without a refresh. */
    @Test
    fun continueListeningUpdatesWhileHomeRemainsOpen() {
        requireOperations("createBookmark", "getBookmarks", "deleteBookmark")
        signIn()
        val song = rememberBookmark(SONG_LONG)
        launchApp()
        HomeRobot().waitForLoaded()

        com.gesaracino.cithara.repository.QueueRepository.saveServerResumePoint(
            song.id, RESUME_MS, SONG_LONG, song.album, song.artist, song.albumId,
            song.coverArtId, "music", 0L, song.id,
        )
        ContinueListening.waitForCard(SONG_LONG)
        com.gesaracino.cithara.repository.QueueRepository().completeResumePoint(song.id, song.id, true)
        awaitServer("the completed Continue Listening card to disappear") { !ContinueListening.isShown(SONG_LONG) }
    }

    /**
     * FEAT-HIST-08 (TC-HIST-08-E): a tap on the Continue listening card plays the track from the saved position (the album is
     * queued from that track).
     */
    @Test
    fun aContinueListeningCardResumesAtTheSavedPosition() {
        requireOperations("createBookmark", "getBookmarks", "deleteBookmark")
        signIn()
        val song = rememberBookmark(SONG_LONG)
        api.createBookmark(song.id, RESUME_MS)
        awaitServer("the bookmark on the server") { api.bookmarks().any { it.entry?.id == song.id } }
        launchApp()
        HomeRobot().waitForLoaded()
        ContinueListening.waitForCard(SONG_LONG)
        ContinueListening.tapCard(SONG_LONG)
        PlayerRobot().waitForMiniPlayer().waitForTitle(SONG_LONG).waitForPlaying()
        val playback = connectProbe()
        val snapshot = playback.waitFor("the track to play from the saved position", 30_000) {
            it.mediaId == song.id && it.isPlaying && it.positionMs >= RESUME_MS - 2_000
        }
        assertTrue("the track resumed at ${snapshot.positionMs} ms, not at the saved position", snapshot.positionMs in (RESUME_MS - 2_000)..(RESUME_MS + 30_000))
        step("resumed at ${snapshot.positionMs / 1000} s")
    }

    /**
     * FEAT-HIST-09 (TC-HIST-09-E): the queue syncing switch (Settings > Scrobbling & sharing, off by default) gates the queue
     * requests: with it off, playing and pausing send no `savePlayQueue`; with it on, they do.
     */
    @Test
    fun theQueueSyncingSwitchGatesTheQueueRequests() {
        requireOperations("savePlayQueue", "getPlayQueue")
        signIn()
        rememberSavedQueue()
        launchApp()
        assertFalse("queue syncing is on by default", Preferences.isSyncronizationEnabled())
        val off = RequestLog.mark()
        val player = playSong(SONG_PLAY_2)
        Thread.sleep(2_000)
        pauseForSure(player)
        Thread.sleep(QUIET_WINDOW_MS)
        assertEquals("the queue was saved with the switch off", 0, off.count("savePlayQueue"))
        step("off: no save")

        enableQueueSyncing()
        assertTrue("the setting did not turn on", Preferences.isSyncronizationEnabled())
        val on = RequestLog.mark()
        try {
            player.resume()
        } catch (e: AssertionError) {
            // Seen once on Ampache under host load: no play within 20 s after the first tap (the case passed when run alone). The state is
            // reported and the player is asked once more.
            reportE2e("e014", "$server resume did not start the player at the first tap: ${connectProbe().snapshot().describe()}")
            player.resume()
        }
        Thread.sleep(3_000)
        pauseForSure(player)
        Ui.until("the queue to be saved with the switch on", 30_000) { on.count("savePlayQueue") >= 1 }
        step("on: saved")
    }

    /**
     * FEAT-HIST-10 (TC-HIST-10-E): with queue syncing on, playing an album and pausing saves the queue on the server: its
     * songs and the current one. After a skip the saved current song follows. LMS returns the entries in its own order and
     * an unreliable current song (FU-59): there only the set of songs is compared.
     */
    @Test
    fun thePlayQueueIsSavedToTheServer() {
        requireOperations("savePlayQueue", "getPlayQueue")
        signIn()
        rememberSavedQueue()
        launchApp()
        enableQueueSyncing()
        val player = playAlbum(ALBUM_QUEUE, ALBUM_QUEUE)
        val playback = connectProbe()
        playback.waitForPlaying()
        val queued = playback.queueOf().map { it.mediaId }
        assertEquals("the queue is not the album", 4, queued.size)
        Thread.sleep(3_000)
        pauseForSure(player)
        var stored: PlayQueue? = null
        awaitServer("the queue on the server", 40) {
            stored = api.playQueue()
            stored?.entries?.map { it.id }?.toSet() == queued.toSet()
        }
        if (server != "lms" && stored!!.current == null) {
            // Ampache replaces the list of a save that comes within 2 s of the previous one but does not store `current`
            // (docs/api/evidence/server-ampache.md, savePlayQueue). The app saves at every change of play state, and a player that
            // rebuffers every second (an API 24 emulator under load, 2026-11-26: eight saves in a burst, the last one without `current`)
            // makes such a burst. A save that is more than 2 s after the one before stores it: the player is started and paused again,
            // each step 3 s after the one before, and `current` is asserted as before.
            reportE2e("e014", "$server the queue was saved without its current song (a burst of saves); saving again 3 s apart")
            Thread.sleep(3_000)
            player.resume()
            Thread.sleep(3_000)
            pauseForSure(player)
            awaitServer("the saved current song", 40) {
                stored = api.playQueue()
                stored?.current != null
            }
        }
        if (server != "lms") {
            assertEquals("the saved queue is in another order", queued, stored!!.entries!!.map { it.id })
            assertEquals("the saved current song is another", queued[0], stored!!.current)
        }
        reportE2e("e014", "$server step queue saved: position ${stored!!.position}")

        // After a skip the saved current song follows (Ampache keeps 3.5 s between two saves).
        player.next()
        player.waitForTitle(playback.queueOf()[1].title!!)
        Thread.sleep(3_500)
        player.pause()
        if (server != "lms") awaitServer("the saved current song to follow the skip", 40) { api.playQueue()?.current == queued[1] }
        step("current song follows the skip")
    }

    /**
     * FEAT-HIST-11 (TC-HIST-11-E): with queue syncing on and a queue saved on the server by another device, the mini
     * player shows the resume button for a few seconds after the app starts; a tap plays that queue from the saved song.
     */
    @Test
    fun theResumeButtonLoadsTheSavedQueue() {
        requireOperations("savePlayQueue", "getPlayQueue")
        signIn()
        rememberSavedQueue()
        val saved = api.albumSongs(api.album(ALBUM_QUEUE).id!!).sortedBy { it.track ?: 0 }
        val answer = api.call(api.client.bookmarksClient.savePlayQueue(ArrayList(saved.map { it.id }), saved[1].id, SAVED_POSITION_MS))
        assertTrue("the server refused the saved queue (${answer.shape()})", answer.ok)
        val stored = api.playQueue()
        assertEquals("the server did not keep the current song", saved[1].id, stored?.current)
        launchApp()
        // Something plays and is paused with queue syncing off (nothing is saved), so that the app holds a queue and shows its
        // player again after a restart; then queue syncing goes on.
        playSong(SONG_PLAY_2).pause()
        assertEquals("the server's queue changed while syncing is off", saved[1].id, api.playQueue()?.current)
        enableQueueSyncing()
        // The button belongs to the player's creation and shows for five seconds: a new start of the app, with the setting on.
        // On a loaded host the saved queue can arrive after the five seconds are over (seen once on Navidrome): a new start is
        // tried up to five times, each with its own five seconds (API 24 on LMS and Gonic needed three or more on 2026-11-26,
        // with the emulator's audio stalled; the view of the button is read in the app, see `tapWhenShown`).
        var tapped = false
        repeat(RESUME_BUTTON_STARTS) {
            if (!tapped) {
                scenario?.close()
                // The button is there for LOAD_BUTTON_VISIBLE_MS (5 s) counted from the player fragment's creation, which is before
                // `launch` returns: how long the launch takes says how much of the window is left for the look.
                val launchStart = android.os.SystemClock.elapsedRealtime()
                scenario = ActivityScenario.launch(MainActivity::class.java)
                reportE2e("e014", "the app took ${android.os.SystemClock.elapsedRealtime() - launchStart} ms to launch (the button's window is 5000 ms from the player's creation)")
                tapped = ResumeButton.tapWhenShown(RESUME_BUTTON_WAIT_MS, scenario)
            }
        }
        assertTrue("the resume button did not show within its time ($RESUME_BUTTON_STARTS starts of the app)", tapped)
        val playback = connectProbe()
        playback.waitFor("the saved queue to play", 30_000) { it.itemCount == saved.size && it.mediaId == saved[1].id && it.isPlaying }
        val loaded = playback.queueOf().map { it.mediaId }
        assertEquals("the queue is not made of the saved songs", saved.map { it.id }.toSet(), loaded.toSet())
        if (server != "lms") assertEquals("the saved queue came back in another order", saved.map { it.id }, loaded)
        if ((stored?.position ?: 0L) > 0L) {
            assertTrue("the saved position was not used: ${playback.snapshot().positionMs} ms", playback.snapshot().positionMs >= SAVED_POSITION_MS - 1_000)
        }
        step("saved queue resumed")
    }

    // ==== helpers: the app ====================================================================================

    private fun requireOperations(vararg operations: String) {
        for (operation in operations) e2e.config.assumeOperationSupported(operation)
    }

    /**
     * Signs in like the provisioner does; a sign-in ping that is refused is asked once more after a pause (the servers refuse
     * a request for a moment now and then when the host is loaded, FU-68/E2E-011 lesson).
     */
    private fun signIn() {
        repeat(SIGN_IN_ATTEMPTS - 1) {
            try {
                provisioning.signIn(e2e.config)
                return
            } catch (refused: IllegalStateException) {
                if (provisioning.server == null) throw refused
                provisioning.restore()
                Thread.sleep(SIGN_IN_RETRY_MS)
            }
        }
        provisioning.signIn(e2e.config)
    }

    /** Starts the app (already signed in) and waits for the main screen. */
    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
    }

    private fun connectProbe(): PlaybackProbe {
        probe?.let { return it }
        return PlaybackProbe(instrumentation).also {
            probe = it
            it.connect()
        }
    }

    /**
     * Pauses and checks it with the player's own state. The mini player's button follows `isPlaying`, which is false for the
     * moments a stream rebuffers, while a tap acts on `playWhenReady`: on an API 24 emulator under load the song rebuffers every
     * second or so (Navidrome, 2026-11-26: 32 `onIsPlayingChanged` in one case where API 37 has 4), and a tap taken from what the
     * button shows can be taken as no pause or lost. So the tap is made while `playWhenReady` is true, up to four times, and
     * what ends it is `playWhenReady` false, read from the player; then the screen must show paused as well.
     */
    private fun pauseForSure(player: PlayerRobot): PlayerRobot {
        val playback = connectProbe()
        for (attempt in 1..PAUSE_ATTEMPTS) {
            if (!playback.snapshot().playWhenReady) break
            player.togglePlayPause()
            runCatching { playback.waitFor("the pause", PAUSE_CHECK_MS, failOnError = false) { !it.playWhenReady } }
        }
        val last = playback.snapshot()
        assertFalse("the player is still set to play after $PAUSE_ATTEMPTS taps on pause: ${last.describe()}", last.playWhenReady)
        return player.waitForPaused()
    }

    private fun step(name: String) = reportE2e("e014", "$server step $name ok (sdk ${android.os.Build.VERSION.SDK_INT})")

    /** Opens Settings from Home. */
    private fun openSettings(): SettingsRobot {
        HomeTabs.goHome()
        return SettingsRobot().open()
    }

    /** Leaves Settings from one of its pages: back to the main list, back out. */
    private fun leaveSettings(settings: SettingsRobot) {
        // A back press right after a question closed can be swallowed: press again until Settings is gone (a page, the main list, out).
        // After each press the case waits for the effect (the toolbar gone, or its title changed) and presses again only when
        // nothing happened within three seconds: a press that came too late would leave the app.
        // The toolbar is missing for an instant while a page changes, so "out" is the bottom bar of the main screen being shown.
        val out = { BottomBar.isShown() && !Ui.isShown(Ui.id("settings_toolbar")) }
        repeat(8) {
            if (out()) return
            if (!Ui.isShown(Ui.id("settings_toolbar"))) {
                Thread.sleep(500)
                return@repeat
            }
            val before = runCatching { settings.toolbarTitle() }.getOrNull()
            settings.back()
            val deadline = SystemClock.elapsedRealtime() + 3_000
            while (SystemClock.elapsedRealtime() < deadline) {
                if (out()) return
                if (runCatching { settings.toolbarTitle() }.getOrNull().let { it != null && it != before }) break
                Thread.sleep(250)
            }
        }
        Ui.until("the main screen after Settings", Ui.SCREEN_TIMEOUT_MS) { out() }
    }

    /**
     * Puts the switch of the row with this title in the state [on], read from the setting itself ([state]): a tap right after
     * the list was scrolled into place can be swallowed by the fling, so the setting is read back and the tap repeated (up to
     * three times).
     */
    private fun setSwitch(settings: SettingsRobot, @androidx.annotation.StringRes title: Int, on: Boolean, state: () -> Boolean) {
        repeat(3) {
            if (state() == on) return
            settings.toggleSwitch(title)
            val deadline = SystemClock.elapsedRealtime() + 3_000
            while (SystemClock.elapsedRealtime() < deadline) {
                if (state() == on) return
                Thread.sleep(300)
            }
        }
        Ui.fail("the switch does not turn ${if (on) "on" else "off"}")
    }

    /** Turns on one of the three "Sync starred ... for offline use" switches and answers the question that follows with "Continue". */
    private fun turnOnWithQuestion(settings: SettingsRobot, @androidx.annotation.StringRes title: Int, state: () -> Boolean) {
        val question = By.res("android:id/button2").pkg(Ui.packageName)
        repeat(3) {
            if (!state()) settings.toggleSwitch(title)
            if (Ui.appears(question, 4_000)) {
                com.gesaracino.cithara.e2e.screens.AlertButtons.negative("Continue of the question")
                Ui.awaitGone("the question", question, Ui.ACTION_TIMEOUT_MS)
                Ui.until("the setting to be on", Ui.ACTION_TIMEOUT_MS) { state() }
                return
            }
        }
        Ui.fail("the question of the starred sync switch did not come")
    }

    /** Turns "Queue syncing" on through Settings > Scrobbling & sharing (the setting is back to its default when the case ends). */
    private fun enableQueueSyncing() {
        val settings = openSettings()
        settings.openPage(R.string.settings_page_scrobbling_title)
        setSwitch(settings, R.string.settings_queue_sync_title, true) { Preferences.isSyncronizationEnabled() }
        Ui.until("queue syncing to be on", Ui.ACTION_TIMEOUT_MS) { Preferences.isSyncronizationEnabled() }
        leaveSettings(settings)
    }

    /**
     * Opens Home's "see all" list of [section] and finds [text] in it. Home can be read before the server answered for the
     * item starred a moment ago (Home is rebuilt from the cache first, FU-66): when the list does not hold it, Home is
     * refreshed by a pull and the list opened again (three tries).
     */
    private fun openStarredList(section: HomeSection, listId: String, text: String) {
        openStarredList(section, listId, By.pkg(Ui.packageName).text(text))
    }

    /** Drags Home's Music page down to its top: six slow drags, which is more than the page has screens (it moves by itself, so no "nothing changed" test). */
    private fun homeToTop() {
        val page = Ui.await("Home", Ui.id("fragment_home_nested_scroll_view"))
        repeat(HOME_TOP_DRAGS) {
            com.gesaracino.cithara.e2e.screens.Pages.swipe(page, horizontal = false, towardsEnd = false, fraction = 0.7f)
        }
    }

    private fun openStarredList(section: HomeSection, listId: String, target: androidx.test.uiautomator.BySelector) {
        var last: AssertionError? = null
        repeat(3) {
            try {
                HomeTabs.goHome()
                HomeRobot().waitForLoaded().openSeeAll(section)
                Ui.scrollTo("the starred item", Ui.id(listId), target, Ui.SCREEN_TIMEOUT_MS)
                return
            } catch (e: AssertionError) {
                last = e
                val texts = Ui.device.findObjects(By.pkg(Ui.packageName)).mapNotNull { runCatching { it.text }.getOrNull() }.filter { it.isNotEmpty() }
                reportE2e("e014", "$server step the starred list for ${section.name} did not hold the item (try ${it + 1}); the screen shows ${texts.take(25)}")
                HomeTabs.goHome()
                runCatching { pullToRefresh("Home", Ui.id("fragment_home_nested_scroll_view")) }
            }
        }
        throw last!!
    }

    /**
     * The confirmation of a write ("Playlist saved", "Playlist deleted", ...) is a snackbar that goes within seconds: a loaded
     * host or a slow server can show it before the case looks (seen on Navidrome, Ampache: the page already showed the result
     * while the message was missed). The message is waited for [CONFIRMATION_MS]; when it is not seen the case records that
     * and goes on, and the check of the server's state that follows every call decides (a write that did not reach the server
     * still fails there).
     */
    private fun awaitConfirmation(text: String) {
        try {
            awaitMessage(text, CONFIRMATION_MS)
        } catch (missed: AssertionError) {
            reportE2e("e014", "$server step a confirmation message was not seen (the server's state is checked next)")
        }
    }

    /**
     * "Added to <name>" is a snackbar that goes within seconds, and a loaded host or a slow server can show it before the
     * case looks (failed twice in a row on Ampache, then passed): when it is not seen but [applied] says the server has the
     * song, the case records that and goes on; a write that never reached the server still fails.
     */
    private fun awaitAddedMessage(name: String, applied: () -> Boolean) {
        try {
            awaitMessage(Ui.string(R.string.action_feedback_added_to_playlist, name), ADDED_MESSAGE_MS)
        } catch (missed: AssertionError) {
            awaitServer("the song to be added after the message was missed", 30) { applied() }
            reportE2e("e014", "$server step the Added-to message was not seen, the server holds the song")
        }
    }

    /** Library > Playlists, see all; once more from a fresh Library when the first try did not reach the catalogue (a moving card can take the tap, FU-70). */
    private fun playlistCatalogue(): PlaylistRobot {
        return try {
            LibraryRobot().open().openPlaylistCatalogue().waitForLoaded()
        } catch (e: AssertionError) {
            BottomBar.select(Tab.HOME)
            LibraryRobot().open().openPlaylistCatalogue().waitForLoaded()
        }
    }

    /** Opens Search and submits [query] (the suggestions can be slow on a loaded host: asked once more when they did not come). */
    private fun searchFor(query: String): SearchRobot {
        val search = SearchRobot().open()
        return try {
            search.submit(query)
        } catch (slow: AssertionError) {
            search.submit(query)
        }
    }

    /** Through Search: an album's page, its Play, and the mini player on the first track. The query is the title: Ampache's search matches the start of a name. */
    private fun playAlbum(title: String, query: String): PlayerRobot {
        val page: AlbumRobot = searchFor(query).openAlbum(title)
        val first = page.visibleTrackTitles().first()
        page.play()
        return PlayerRobot().waitForMiniPlayer().waitForTitle(first).waitForPlaying()
    }

    /** Plays one song found by Search and waits until it plays. */
    private fun playSong(title: String): PlayerRobot {
        searchFor(title).playTrack(title)
        return PlayerRobot().waitForMiniPlayer().waitForTitle(title).waitForPlaying()
    }

    /** Plays [title] from Search, moves to four seconds before its end and waits until it has ended. */
    private fun playToTheEnd(title: String) {
        playSong(title)
        val playback = connectProbe()
        playback.waitForPlaying()
        val duration = playback.snapshot().durationMs
        playback.seekTo(duration - 4_000)
        playback.waitFor("the song to end", 30_000) { !it.isPlaying || it.positionMs < duration - 5_000 || it.state == androidx.media3.common.Player.STATE_ENDED }
    }

    /** The long track (twelve minutes) from the album page: it keeps playing while the screens are driven. */
    private fun playLongTrack(): PlayerRobot {
        val page = searchFor(ALBUM_LONG).openAlbum(ALBUM_LONG)
        page.playTrack(SONG_LONG)
        return PlayerRobot().waitForMiniPlayer().waitForTitle(SONG_LONG).waitForPlaying()
    }

    private fun starredOrder(vararg titles: String): List<String> {
        val positions = titles.associateWith { title ->
            runCatching { Ui.await("the row", Ui.id("search_result_song_title_text_view", title), Ui.ACTION_TIMEOUT_MS).visibleBounds.centerY() }.getOrNull()
        }
        // A row that scrolled away from the screen is above (smaller) or below the one shown: scroll to both ends once more.
        val complete = positions.mapValues { it.value ?: Int.MAX_VALUE }
        return titles.sortedBy { complete[it] }
    }

    private fun chronologyRows(): Int =
        AppDatabase.getInstance().openHelper.readableDatabase.query("SELECT COUNT(*) FROM chronology").use { if (it.moveToFirst()) it.getInt(0) else 0 }

    // ==== helpers: the server (the app's own client) ===========================================================

    /** Creates a playlist named `<run><suffix>` of the dataset songs [titles] on the server; deleted when the case ends. Returns its name. */
    private fun fixturePlaylist(suffix: String, titles: List<String>): String {
        val name = run + suffix
        cleanups += "the playlist $suffix" to { api.deletePlaylistsStartingWith(run) }
        api.createPlaylist(name, titles.map { api.song(it).id })
        return name
    }

    /** Remembers the rating of a dataset song and puts it back when the case ends (Ampache cannot clear a rating: F-11). */
    private fun rememberRating(title: String): Child {
        val song = api.song(title)
        val before = api.songRating(song.id) ?: 0
        cleanups += "the rating of the song" to { api.setRating(song.id, before) }
        return song
    }

    /** Remembers the bookmark of a song (none expected) and deletes what the case made. */
    private fun rememberBookmark(title: String): Child {
        val song = api.song(title)
        cleanups += "the bookmark" to { api.deleteBookmark(song.id) }
        api.deleteBookmark(song.id)
        return song
    }

    /** Remembers the account's saved queue and puts it back when the case ends. */
    private fun rememberSavedQueue() {
        val stored = api.playQueue()
        val ids = ArrayList(stored?.entries.orEmpty().map { it.id })
        val current = stored?.current
        val position = stored?.position ?: 0L
        cleanups += "the saved queue" to {
            api.call(api.client.bookmarksClient.savePlayQueue(if (current != null && ids.isNotEmpty()) ids else ArrayList(), current.takeIf { ids.isNotEmpty() }, position))
        }
    }

    private fun scrolledTo(catalogue: PlaylistRobot, name: String): Boolean = runCatching { catalogue.waitForPlaylist(name) }.isSuccess

    /** Waits until every id in [ids] has a completed download. */
    /** Deletes every download of the app before a case that waits for downloads (one left by an earlier case would pass it for nothing). */
    private fun purgeDownloads() {
        downloadsUsed = true
        DownloadedSongs.deleteAll()
    }

    private fun awaitDownloads(ids: List<String>, seconds: Long) {
        downloadsUsed = true
        awaitServer("the downloads of ${ids.size} songs", seconds) { DownloadedSongs.completeAmong(ids).size == ids.toSet().size }
    }

    private fun awaitPlayCount(id: String, before: Long?): Long? {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var now = api.playCount(id)
        while (now == before && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(1_000)
            now = api.playCount(id)
        }
        return now
    }

    /** Waits until the server answers a ping through the app's client (after the network came back). */
    private fun awaitServerReachable(seconds: Long = 120) {
        awaitServer("the server to answer after the network came back", seconds) { api.call(api.client.systemClient.ping()).ok }
    }

    /** Polls [condition] every half second for [seconds] seconds; a throw counts as not yet. Fails with [what]. */
    private fun awaitServer(what: String, seconds: Long = 20, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + seconds * 1000
        while (true) {
            if (runCatching(condition).getOrDefault(false)) return
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("timed out after $seconds s waiting for $what")
            Thread.sleep(500)
        }
    }

    private companion object {
        // Dataset songs (tools/api-compat/dataset/spec.yaml): the ones the integration suites use (INTEG-025) are avoided.
        const val SONG_A = "Beach Radio"
        const val SONG_B = "Sunburn Sunday"
        const val SONG_C = "Ferry to Nowhere"
        const val SONG_D = "Lemonade Static"
        const val SONG_STAR = "Thaw"
        const val SONG_STAR_2 = "Windfall"
        const val SONG_RATE = "Closing Shift"
        const val SONG_PLAY = "Complete Track"
        const val SONG_PLAY_2 = "Umbrella Math"
        const val SONG_LONG = "Long Road Home"
        const val ALBUM_LONG = "Long Road Home"
        const val ALBUM_LONG_LIST = "Short Cuts"
        const val ALBUM_QUEUE = "Café Nocturne"
        const val ALBUM_STAR = "Café Nocturne"
        const val ALBUM_RATE = "Summer Tape"
        const val ARTIST_STAR = "Renée Caillaux"
        const val ARTIST_OFFLINE = "Renée Caillaux"

        const val ADDED_MESSAGE_MS = 12_000L
        const val CONFIRMATION_MS = 12_000L
        const val SIGN_IN_RETRY_MS = 5_000L
        const val SIGN_IN_ATTEMPTS = 3
        const val CREATE_MESSAGE_MS = 30_000L
        const val MESSAGE_GONE_MS = 20_000L
        const val LONG_LOAD_MS = 90_000L
        const val STAR_GAP_MS = 2_200L
        const val QUIET_WINDOW_MS = 8_000L
        const val BOOKMARK_SEEK_MS = 300_000L
        const val RESUME_MS = 120_000L
        const val SAVED_POSITION_MS = 5_000L
        const val RESUME_BUTTON_WAIT_MS = 8_000L
        const val RESUME_BUTTON_STARTS = 5
        const val HOME_TOP_DRAGS = 6
        const val PAUSE_ATTEMPTS = 4
        const val PAUSE_CHECK_MS = 4_000L
    }
}

/** What a star is put on: a song (`id`), an album (`albumId`) or an artist (`artistId`). */
private enum class Kind { SONG, ALBUM, ARTIST }

/**
 * The server side of a case: the app's own client (signed in as the run's account by the [Provisioner]), used for what a
 * case puts on the server and reads back, and for its clean-up. Nothing here prints an address or a message of the server:
 * failures name the operation's purpose, the HTTP status and the Subsonic error code.
 */
private class ServerApi014 {
    val client get() = App.getSubsonicClientInstance(false)

    class Answer(val http: Int, val body: SubsonicResponse?) {
        val ok: Boolean get() = http in 200..299 && body?.status == ResponseStatus.OK
        val errorCode: Int? get() = body?.error?.code
        fun shape(): String = "HTTP $http, status ${body?.status}, error code $errorCode"
    }

    /** One request; a connection that could not be made (a loaded host, a server busy for a moment) is tried once more. */
    fun call(call: Call<ApiResponse>): Answer {
        val response = try {
            call.execute()
        } catch (first: java.io.IOException) {
            Thread.sleep(2_000)
            call.clone().execute()
        }
        return Answer(response.code(), response.body()?.subsonicResponse)
    }

    private fun read(call: Call<ApiResponse>, what: String): SubsonicResponse {
        val answer = call(call)
        if (!answer.ok) throw AssertionError("$what failed: ${answer.shape()}")
        return answer.body!!
    }

    // ---- the dataset

    fun song(title: String): Child {
        val found = read(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0), "the song search").searchResult3?.songs
        return found?.firstOrNull { it.title == title } ?: throw AssertionError("the dataset song is not on the server")
    }

    fun album(name: String): AlbumID3 {
        val found = read(client.searchingClient.search3(name, 0, 0, 20, 0, 0, 0), "the album search").searchResult3?.albums
        return found?.firstOrNull { it.name == name } ?: throw AssertionError("the dataset album is not on the server")
    }

    fun artist(name: String): ArtistID3 {
        val found = read(client.searchingClient.search3(name, 0, 0, 0, 0, 20, 0), "the artist search").searchResult3?.artists
        return found?.firstOrNull { it.name == name } ?: throw AssertionError("the dataset artist is not on the server")
    }

    fun albumSongs(albumId: String): List<Child> {
        val album: AlbumWithSongsID3 = read(client.browsingClient.getAlbum(albumId), "the album").album ?: throw AssertionError("the album is empty")
        return album.songs.orEmpty()
    }

    /** The ids of the songs of an artist's albums that the artist is credited on (what the offline copy keeps). */
    fun artistSongs(artistId: String): List<String> {
        val albums = read(client.browsingClient.getArtist(artistId), "the artist").artist?.albums.orEmpty()
        return albums.flatMap { albumSongs(it.id!!) }.filter { it.artistId == artistId || it.artistId == null }.map { it.id }
    }

    // ---- playlists

    fun createPlaylist(name: String, ids: List<String>): String {
        val answer = call(client.playlistClient.createPlaylist(null, name, ArrayList(ids)))
        if (!answer.ok) throw AssertionError("the playlist fixture failed: ${answer.shape()}")
        return answer.body?.playlist?.id ?: playlistNamed(name)?.id ?: throw AssertionError("the server lists no playlist after createPlaylist")
    }

    fun playlists(): List<Playlist> = read(client.playlistClient.getPlaylists(), "the playlist list").playlists?.playlists.orEmpty()

    fun playlistNamed(name: String): Playlist? = playlists().firstOrNull { it.name == name }

    fun entries(id: String): List<Child> = read(client.playlistClient.getPlaylist(id), "the playlist").playlist?.entries.orEmpty()

    fun entryIds(id: String): List<String> = entries(id).map { it.id }

    fun addToPlaylist(id: String, ids: List<String>) {
        val answer = call(client.playlistClient.updatePlaylist(id, null, null, ArrayList(ids), null))
        if (!answer.ok) throw AssertionError("the playlist update failed: ${answer.shape()}")
    }

    fun deletePlaylist(id: String) {
        call(client.playlistClient.deletePlaylist(id))
    }

    fun deletePlaylistsStartingWith(prefix: String) {
        for (playlist in playlists().filter { it.name.orEmpty().startsWith(prefix) }) deletePlaylist(playlist.id)
    }

    // ---- stars and ratings

    private fun starred(): Starred2 = read(client.albumSongListClient.getStarred2(), "the starred items").starred2 ?: Starred2()

    fun isStarred(kind: Kind, id: String): Boolean {
        val starred = starred()
        return when (kind) {
            Kind.SONG -> starred.songs.orEmpty().any { it.id == id }
            Kind.ALBUM -> starred.albums.orEmpty().any { it.id == id }
            Kind.ARTIST -> starred.artists.orEmpty().any { it.id == id }
        }
    }

    fun setStarred(kind: Kind, id: String, starred: Boolean) {
        val star = client.mediaAnnotationClient
        val call = when (kind) {
            Kind.SONG -> if (starred) star.star(id, null, null) else star.unstar(id, null, null)
            Kind.ALBUM -> if (starred) star.star(null, id, null) else star.unstar(null, id, null)
            Kind.ARTIST -> if (starred) star.star(null, null, id) else star.unstar(null, null, id)
        }
        call(call)
    }

    fun songRating(id: String): Int? = read(client.browsingClient.getSong(id), "the song").song?.userRating

    fun albumRating(id: String): Int? = read(client.browsingClient.getAlbum(id), "the album").album?.userRating

    fun setRating(id: String, rating: Int) {
        call(client.mediaAnnotationClient.setRating(id, rating))
    }

    fun playCount(id: String): Long? = read(client.browsingClient.getSong(id), "the song").song?.playCount

    fun isNowPlaying(id: String): Boolean = runCatching {
        read(client.albumSongListClient.getNowPlaying(), "the now playing list").nowPlaying?.entries.orEmpty().any { it.id == id }
    }.getOrDefault(false)

    // ---- bookmarks and the saved queue

    fun bookmarks(): List<Bookmark> = read(client.bookmarksClient.getBookmarks(), "the bookmark list").bookmarks?.bookmarks.orEmpty()

    fun createBookmark(id: String, positionMs: Long) {
        val answer = call(client.bookmarksClient.createBookmark(id, positionMs))
        if (!answer.ok) throw AssertionError("the bookmark fixture failed: ${answer.shape()}")
    }

    fun deleteBookmark(id: String) {
        call(client.bookmarksClient.deleteBookmark(id))
    }

    fun playQueue(): PlayQueue? = runCatching { read(client.bookmarksClient.getPlayQueue(), "the saved queue").playQueue }.getOrNull()
}
