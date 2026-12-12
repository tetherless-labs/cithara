package com.gesaracino.cithara.e2e.screens

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E-004: every screen robot is used by a passing test, against a live test server.
 *
 * - [walksHomeLibraryAlbumPlayerAndPause]: Home, Library, an album of the dataset, play, the mini
 *   player and the expanded player show it playing, pause (HomeRobot, LibraryRobot, AlbumRobot,
 *   PlayerRobot).
 * - [searchesPlaylistsDownloadsAndSettings]: search for a dataset title, the playlist catalogue, the
 *   Downloads tab, Settings and one of its pages and back (SearchRobot, PlaylistRobot,
 *   DownloadsRobot, SettingsRobot).
 * - [fillsTheServerFormAndTestsTheConnection]: from the signed-out app, the server list, "Add
 *   server", the form filled and read back, the Legacy switch, "Test connection", close (SignInRobot).
 *   It never saves the server and never signs in: the app is still signed out at the end. "Test
 *   connection" only pings the server with what is typed; it asks for no consent.
 *
 * What the robots do not cover here: sign in through the list (the end-to-end suites provision the
 * server instead), the queue's rows (Compose, no test tags), the Discovery carousel.
 *
 * Opt-in like every end-to-end class (E2eRule): skipped, with a reason, without `serverIt` and the
 * arguments of `E2eArguments`. Run on a throwaway emulator, with `ANDROID_SERIAL` set, for example
 * with the scratch runner (`e2e-run.sh <server> com.gesaracino.cithara.e2e.screens.RobotsSmokeTest`).
 * The dataset's albums, tracks and artists are the same on every server; the walk uses
 * `al-duo` ("Two Windows", four M4A tracks, an embedded cover) and `t-harbour-1-01`.
 */
@RunWith(AndroidJUnit4::class)
class RobotsSmokeTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var createdPlaylistId: String? = null

    @After
    fun tearDown() {
        // The screen first, then playback and state, then the sign-in, so nothing reads a client that is gone.
        runCatching { scenario?.close() }
        runCatching { deletePlaylist() }
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
    }

    @Test
    fun walksHomeLibraryAlbumPlayerAndPause() {
        startSignedIn()

        // Home, then the Library tab.
        val home = HomeRobot().waitForLoaded()
        assertTrue("Home is not on screen", home.isShown())
        step("home")
        val library = LibraryRobot().open()
        assertTrue("the Library tab is not on screen", library.isShown())
        assertTrue("the Library tab is not the selected tab", BottomBar.isSelected(Tab.LIBRARY))
        step("library")

        // An album of the dataset, by its title; it is in the catalogue even when the tab does not show it.
        val album = library.openAlbum(ALBUM)
        assertEquals("the album page shows another title", ALBUM, album.title())
        assertTrue("the album's first track is not listed: ${album.visibleTrackTitles().size} rows", FIRST_TRACK in album.visibleTrackTitles())
        step("album")

        // Play: the mini player shows the first track and says it plays; the expanded player agrees and the clock moves.
        album.play()
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(FIRST_TRACK).waitForPlaying()
        assertEquals("the mini player shows another track", FIRST_TRACK, player.title())
        step("playing")
        player.expand()
        assertTrue("the expanded player does not say it plays", player.isPlaying())
        player.waitForPosition(2)
        assertTrue("the expanded player shows no duration", player.durationSeconds() > 0)
        step("expanded")
        player.collapse()

        // Pause, and it stays paused.
        player.pause()
        assertFalse("the player shows playing after the pause", player.isPlaying())
        step("paused")

        // An artist of the dataset (accents), and one of its albums: the Library tab again (the album was
        // opened from its card or from the catalogue, so a tap on the tab is the way back to its page), artist, album.
        library.open()
        val artistAlbum = library.openArtist(ARTIST).openAlbum(ARTIST_ALBUM)
        assertEquals("the album page shows another title", ARTIST_ALBUM, artistAlbum.title())
        step("artist")
    }

    @Test
    fun searchesPlaylistsDownloadsAndSettings() {
        startSignedIn(withPlaylist = true)
        HomeRobot().waitForLoaded()

        // Search for a dataset title and find it among the songs.
        val search = SearchRobot().open().search(SEARCH_TITLE).waitForTrack(SEARCH_TITLE)
        assertTrue("the song is not listed", SEARCH_TITLE in search.visibleTrackTitles())
        // Only songs: the filter chip is selected and the song stays.
        search.selectFilter(SearchFilterChip.SONGS).waitForTrack(SEARCH_TITLE)
        step("search")

        // The playlist catalogue, through the Library tab, which shows its playlist section for the playlist created at the start.
        val playlists = LibraryRobot().open().openPlaylistCatalogue().waitForLoaded().waitForPlaylist(PLAYLIST)
        assertTrue("the playlist catalogue does not list the playlist", playlists.isPlaylistShown(PLAYLIST))
        playlists.openPlaylist(PLAYLIST).waitForTracks()
        playlists.back()
        playlists.waitForCatalogue()
        step("playlists")

        // Downloads: nothing was downloaded in a fresh state.
        val downloads = DownloadsRobot().open()
        assertTrue("the Downloads tab is not on screen", downloads.isShown())
        downloads.waitForEmpty()
        step("downloads")

        // Settings from Home: the main list, a page, back, out.
        HomeRobot().open()
        val settings = SettingsRobot().open()
        assertEquals("the toolbar does not say Settings", Ui.string(R.string.menu_settings_button), settings.toolbarTitle())
        assertTrue("the Settings main list is not on screen", settings.isOnMainList())
        settings.openPage(R.string.settings_page_playback_title)
        assertEquals("the page title is not Playback", Ui.string(R.string.settings_page_playback_title), settings.toolbarTitle())
        settings.back()
        settings.waitForMainList()
        settings.close()
        assertTrue("Home did not come back after Settings", HomeRobot().waitForLoaded().isShown())
        step("settings")
    }

    @Test
    fun fillsTheServerFormAndTestsTheConnection() {
        val config = e2e.config
        scenario = ActivityScenario.launch(MainActivity::class.java)

        val signIn = SignInRobot().waitForServerList()
        assertTrue("the server list is not the welcome of a first run", signIn.isListEmpty())
        step("server list")

        signIn.tapAddServer()
        assertTrue("the server form did not open", signIn.isFormShown())
        signIn.fill(config.serverUrl, config.user, config.secret, name = FORM_NAME)
        signIn.assertFilled(config.serverUrl, config.user, config.secret)
        signIn.setLegacySignIn(config.lowSecurity)
        step("form filled")

        val outcome = signIn.testConnection()
        assertEquals("the connection test did not end connected and signed in", SignInRobot.TestOutcome.ONLINE, outcome)
        step("connection tested")

        // Nothing was saved and nobody signed in: the form closes on the empty list.
        signIn.closeForm()
        signIn.waitForServerList()
        assertTrue("the server list is not empty after closing the form", signIn.isListEmpty())
        assertNull("the form signed the app in", Preferences.getServerId())
    }

    /** Provisions the server, starts the app and waits for the main screen (the sign-in is skipped). */
    private fun startSignedIn(withPlaylist: Boolean = false) {
        provisioning.signIn(e2e.config)
        if (withPlaylist) createPlaylist()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
    }

    /**
     * Creates a playlist of one track on the server, through the app's own client. The Library tab
     * and Home show their playlist section, and so a way to the playlist catalogue, only when the
     * account has a playlist; the test server has none for the test account.
     */
    private fun createPlaylist() {
        val client = App.getSubsonicClientInstance(false)
        val albumId = client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, 0, null, null).execute()
            .body()?.subsonicResponse?.albumList2?.albums?.firstOrNull()?.id ?: throw AssertionError("the server has no album")
        val songId = client.browsingClient.getAlbum(albumId).execute()
            .body()?.subsonicResponse?.album?.songs?.firstOrNull()?.id ?: throw AssertionError("the first album has no track")
        val created = client.playlistClient.createPlaylist(null, PLAYLIST, arrayListOf(songId)).execute()
        createdPlaylistId = created.body()?.subsonicResponse?.playlist?.id
            ?: throw AssertionError("the server did not answer the playlist it created (HTTP ${created.code()})")
    }

    private fun deletePlaylist() {
        val id = createdPlaylistId ?: return
        createdPlaylistId = null
        App.getSubsonicClientInstance(false).playlistClient.deletePlaylist(id).execute()
    }

    private fun step(name: String) = reportE2e("robots", "step $name ok (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        /** `al-duo` of the dataset: four M4A tracks, one of the albums every server has. */
        const val ALBUM = "Two Windows"

        /** `t-duo-01`, the first track of [ALBUM]. */
        const val FIRST_TRACK = "Open Shutters"

        /** `t-harbour-1-01`: a title that only one song has. */
        const val SEARCH_TITLE = "Foghorn Overture"

        /** `ar-renee` and her album `al-accents`. */
        const val ARTIST = "Renée Caillaux"
        const val ARTIST_ALBUM = "Café Nocturne"

        const val FORM_NAME = "Robot form"

        /** The playlist the playlist step creates, and deletes again. */
        const val PLAYLIST = "Robot Playlist"
    }
}
