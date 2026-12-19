package com.gesaracino.cithara.e2e

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.ArtistRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.CataloguePage
import com.gesaracino.cithara.e2e.screens.DownloadsRobot
import com.gesaracino.cithara.e2e.screens.Findings
import com.gesaracino.cithara.e2e.screens.HomePart
import com.gesaracino.cithara.e2e.screens.HomeParts
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.LibraryNav
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.tapScrolled
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.Pages
import com.gesaracino.cithara.e2e.screens.PlaylistRobot
import com.gesaracino.cithara.e2e.screens.QueueReader
import com.gesaracino.cithara.e2e.screens.SearchFilterChip
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.SectionShows
import com.gesaracino.cithara.e2e.screens.ServerFacts
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.awaitPageTitle
import com.gesaracino.cithara.e2e.screens.sameIgnoringCase
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.OpenFinding
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.PlayerSnapshot
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.AssetLinkUtil
import com.gesaracino.cithara.util.Preferences
import java.io.File
import java.util.UUID
import org.junit.AssumptionViolatedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * E2E-011: browsing and search, driven through the real app on an emulator against one live test
 * server (areas HOME, LIB and SRCH of the feature inventory). One test per feature that the inventory
 * marks as an end-to-end case (`TC-<feature>-E`); the names start with the feature (`home01_...`,
 * `lib17_...`, `srch05_...`). Features that the inventory marks as unit tests (HOME-08 top songs,
 * HOME-13 pinned playlists, SRCH-01 recent searches) are not here.
 *
 * What a test does: it provisions the server (`Provisioner`, no sign-in screen), starts the app, and
 * drives the screens through the robots (`e2e/screens`, plus `E2E011TestRobots.kt` for what this
 * suite adds). What a screen shows is compared with what the server holds, asked through the app's
 * own client (`ServerFacts`), or with the dataset (`tools/api-compat/dataset/spec.yaml`: names,
 * years, genres, which are the same on every server). Playback is judged by the player
 * (`PlaybackProbe`, and the queue as `QueueReader` reads it), never by hearing.
 *
 * **Servers differ, and cases that show an open finding come as a pair.** The integration suites
 * (INTEG-021, INTEG-022) measured where a server departs from what Cithara relies on; [Findings]
 * lists those servers. The plain case is skipped there (category `open finding`) and its twin, which
 * carries `@OpenFinding("F-xx")` and the same assertions, runs there: an expected failure today, a
 * "finding fixed" row the day the server or the app changes. A case that cannot apply to a server is
 * skipped with its reason (`not applicable`, `unsupported`).
 *
 * **Shared servers.** Other agents use the same servers and the same account at the same time, so a
 * test never asserts on state somebody else can change unless it created it: what it creates (a
 * playlist) is named `e2e-e011-<random>`, what it stars or bookmarks is a dataset item no other suite
 * uses, and everything is restored in `@After`, also after a failure.
 *
 * Opt-in like every end-to-end class (E2eRule). Run with `tools/api-compat/run-e2e.sh <server>
 * <serial> --reuse --class com.gesaracino.cithara.e2e.E2E011Test`.
 */
@RunWith(AndroidJUnit4::class)
class E2E011Test {
    private val e2e = E2eRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val provisioning = Provisioner()
    private val facts = ServerFacts()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()
    private val runId = "e2e-e011-" + UUID.randomUUID().toString().take(8)

    private val serverName get() = e2e.config.server.name
    private val serverDisplay get() = e2e.config.server.displayName

    /**
     * Runs inside [E2eRule] (so a skip or an open finding is judged after it) and around the case: a failed
     * case leaves a screenshot of the screen as it was (the runner collects it), and whatever the case did is
     * put back, also after a failure or a skip. The order: the player first, then the screen, then what the
     * case changed on the server (it needs the client), then the app's state and its sign-in, so nothing
     * reads a client that is gone.
     */
    private val lifecycle = TestRule { base, description ->
        object : Statement() {
            override fun evaluate() {
                try {
                    base.evaluate()
                } catch (failure: Throwable) {
                    if (failure !is AssumptionViolatedException) screenshot(description.methodName)
                    throw failure
                } finally {
                    tearDown()
                }
            }
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(e2e).around(lifecycle)

    private fun screenshot(name: String) {
        runCatching {
            val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
            val file = File(directory, "$name.png")
            file.parentFile?.mkdirs()
            Ui.device.takeScreenshot(file)
        }
    }

    private fun tearDown() {
        runCatching { probe?.close() }
        runCatching { scenario?.close() }
        for ((name, undo) in cleanups.reversed()) {
            runCatching(undo).onFailure { reportE2e("cleanup", "$name failed: ${it.javaClass.simpleName}") }
        }
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
    }

    // ==== Helpers ===============================================================================

    /**
     * Provisions the server and starts the app on the main screen. [beforeStart] runs between the two, with the
     * client usable: what a case sets up on the server (a star, a bookmark) before the app first loads it.
     */
    private fun startSignedIn(withPlayer: Boolean = false, beforeStart: () -> Unit = {}) {
        signInWithRetry()
        beforeStart()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        if (withPlayer) probe = PlaybackProbe(instrumentation).also { it.connect() }
    }

    /**
     * The provisioner's sign-in ping, twice at most: the shared servers are used by other suites at the same time
     * and a ping can be refused for a moment (seen once on Gonic and once on Ampache). The second failure fails.
     */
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

    /** Closes the app's screen and starts it again, signed in as before (state kept). */
    private fun restartApp() {
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
    }

    private val player: PlaybackProbe get() = probe ?: throw IllegalStateException("start the case with startSignedIn(withPlayer = true)")

    private fun undoLater(name: String, undo: () -> Unit) {
        cleanups += name to undo
    }

    private fun skipWhereOpen(affected: Set<String>, finding: String, twin: String) {
        if (serverName in affected) E2eRule.skip(E2eSkipCategory.OPEN_FINDING, "$serverDisplay is listed by $finding: $twin covers it")
    }

    private fun runOnlyWhereOpen(affected: Set<String>, finding: String) {
        if (serverName !in affected) E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "$finding does not list $serverDisplay: the plain case covers it")
    }

    private fun step(name: String) = reportE2e("e011", "$name ok (server $serverName, sdk ${android.os.Build.VERSION.SDK_INT})")

    private fun measure(text: String) = reportE2e("e011", "measure $serverName $text")

    /** The queue as the player holds it, once the player says it plays (`waitForPlaying`). */
    private fun playingQueue(mediaId: String? = null): Pair<PlayerSnapshot, com.gesaracino.cithara.e2e.screens.QueueState> {
        val snapshot = player.waitForPlaying(mediaId)
        return snapshot to QueueReader.read()
    }

    private fun assertNothingPlays(forMs: Long, why: String) {
        val end = SystemClock.elapsedRealtime() + forMs
        while (SystemClock.elapsedRealtime() < end) {
            val snapshot = player.snapshot()
            assertFalse("$why: the player has a queue or plays: ${snapshot.describe()}", snapshot.isPlaying || snapshot.itemCount > 0)
            Thread.sleep(400)
        }
    }

    /** Stars through the server (not through the app), unstars in the cleanup. */
    private fun star(songId: String? = null, albumId: String? = null, artistId: String? = null) {
        val client = App.getSubsonicClientInstance(false)
        facts.ok("star", client.mediaAnnotationClient.star(songId, albumId, artistId))
        undoLater("unstar") { client.mediaAnnotationClient.unstar(songId, albumId, artistId).execute() }
    }

    private val homePage get() = Ui.id("fragment_home_nested_scroll_view")
    private val libraryPage get() = Ui.id("fragment_library_nested_scroll_view")

    /**
     * Taps the first card of a sample of the Library tab (once the sample has loaded) and returns the text of its label.
     * The card is brought clear of the bottom bar and the page is let to settle first.
     */
    private fun tapSampleCard(what: String, listId: String, labelId: String): String {
        Ui.scrollTo(what, libraryPage, Ui.id(listId))
        // Inside the sample's own list: an album card has an artist_name_label too.
        var label = ""
        Ui.until("the first card of $what") {
            label = Ui.device.findObject(Ui.id(listId))?.findObject(Ui.id(labelId))?.text.orEmpty()
            label.isNotEmpty()
        }
        Pages.bringToUpperHalf(libraryPage, Ui.id(listId))
        Pages.waitForStill(Ui.id(listId))
        Ui.tap(what, Ui.id(listId), Ui.id(labelId, label))
        return label
    }

    /** The refresh gesture of Home: a pull from the top of the page. */
    private fun refreshHome() {
        Pages.toTop(homePage, HOME_TOP)
        Pages.pullToRefresh(homePage)
    }

    /** A view at the top of Home (the page moves by itself, so its top is found by this view). */
    private val HOME_TOP get() = Ui.id(HomePart.DISCOVERY.titleId)

    private val albumCatalogue = CataloguePage("album_catalogue_count_text_view", "album_list_sort_image_view", "album_catalogue_recycler_view")
    private val artistCatalogue = CataloguePage("artist_catalogue_count_text_view", "artist_list_sort_image_view", "artist_catalogue_recycler_view")
    private val genreCatalogue = CataloguePage("genre_catalogue_count_text_view", "genre_list_sort_image_view", "genre_catalogue_recycler_view")

    private fun openAlbumFromLibrary(title: String): AlbumRobot {
        LibraryRobot().open()
        return LibraryNav.openAlbum(title)
    }

    private fun openArtistFromLibrary(name: String): ArtistRobot {
        LibraryRobot().open()
        return LibraryNav.openArtist(name)
    }

    /** Opens the Library tab and then a catalogue from it (see [LibraryNav]). */
    private fun openAlbumCatalogue() {
        LibraryRobot().open()
        LibraryNav.openAlbumCatalogue()
    }

    private fun openArtistCatalogue() {
        LibraryRobot().open()
        LibraryNav.openArtistCatalogue()
    }

    private fun openGenreCatalogue() {
        LibraryRobot().open()
        LibraryNav.openGenreCatalogue()
    }

    /** The titles of the song rows of a song list page, scrolled from top to end. */
    private fun songListTitles(): List<String> = Pages.collectTexts(Ui.id("song_list_recycler_view"), Ui.id("search_result_song_title_text_view"))

    private fun songListCount(): Int? =
        Ui.device.findObject(Ui.id("song_list_count_text_view"))?.text?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }

    // ==== HOME ===================================================================================

    /**
     * TC-HOME-01-E: Home's Music tab opens with its sections filled, each one showing a list or "No
     * content" (never a failure notice), and a pull to refresh leaves it filled.
     */
    @Test
    fun home01_homeOpensWithItsSectionsAndRefreshes() {
        startSignedIn()
        HomeRobot().waitForLoaded()

        // Discovery, Recently added and Flashback have content on every server; the others show a list or "No content".
        assertEquals("Discovery", SectionShows.CONTENT, HomeParts.settled(HomePart.DISCOVERY))
        assertTrue("Discovery shows no song", Ui.appears(Ui.id("title_discover_song_label")))
        assertEquals("Recently added", SectionShows.CONTENT, HomeParts.settled(HomePart.RECENTLY_ADDED))
        // Every section of the default layout is on the page, and none says it failed, is offline or still loads.
        val seen = HomeParts.walk()
        for (part in HomePart.values()) {
            assertTrue("the Home section ${part.name} is not on Home", Ui.string(part.title) in seen)
        }
        for (notice in listOf(R.string.section_update_failed, R.string.section_offline_nothing_saved, R.string.section_loading)) {
            assertFalse("a Home section shows \"${Ui.string(notice)}\"", Ui.string(notice) in seen)
        }
        step("sections")

        // Pull to refresh from the top of the page: the sections are there again, filled.
        Pages.toTop(homePage, HOME_TOP)
        Pages.pullToRefresh(homePage)
        assertEquals("Discovery after the refresh", SectionShows.CONTENT, HomeParts.settled(HomePart.DISCOVERY))
        assertEquals("Recently added after the refresh", SectionShows.CONTENT, HomeParts.settled(HomePart.RECENTLY_ADDED))
        assertFalse("a section says it could not update after the refresh", Ui.isShown(By.text(Ui.string(R.string.section_update_failed))))
        step("refresh")
    }

    /** Taps a card of the Discovery carousel and returns its title; the carousel may move, so the title is read just before the tap. */
    private fun tapDiscoverySong(): String {
        HomeParts.settled(HomePart.DISCOVERY)
        val card = Ui.await("a Discovery song", Ui.id("title_discover_song_label"))
        val title = card.text
        card.click()
        PlayerRobot().waitForMiniPlayer()
        return title
    }

    /** TC-HOME-02-E: a Discovery song plays, the queue is the carousel's list from that song. */
    @Test
    fun home02_aDiscoverySongPlays() {
        startSignedIn(withPlayer = true)
        // A tap on a Discovery song starts an instant mix of it (the code: MEDIA_MIX; the inventory says the carousel's
        // list). A server that answers no similar songs for it gives no mix: nothing plays, as for Made for you.
        HomeRobot().waitForLoaded()

        val title = tapDiscoverySong()

        val started = runCatching {
            player.waitFor("the first song to be ready", MIX_START_MS) { it.itemCount > 0 && it.state == Player.STATE_READY }
        }.getOrNull()
        if (started == null) {
            // Nothing plays: the server must have no similar songs for the tapped song (found by its title).
            val client = App.getSubsonicClientInstance(false)
            val tapped = facts.ok("search3", client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0)).searchResult3?.songs.orEmpty()
                .filter { it.title == title }
            val similar = tapped.flatMap { song ->
                facts.any(client.browsingClient.getSimilarSongs(song.id, 20))
                    ?.takeIf { it.status == com.gesaracino.cithara.subsonic.models.ResponseStatus.OK }?.similarSongs?.songs.orEmpty()
            }
            measure("Discovery tap: nothing plays; similar songs of the tapped title: ${similar.size}")
            assertTrue("the server has ${similar.size} similar songs for the tapped song, yet no mix played", similar.isEmpty())
            return
        }
        // The songs are one second long, so the queue moves on quickly: the first song the player has ready is
        // one of the queue. The carousel moves by itself, so the tapped title is not compared with what plays.
        val first = started
        val queue = QueueReader.read()
        measure("Discovery tap: tapped a card, mix of ${queue.items.size} songs, tapped title in the mix: ${title in queue.titles}")
        assertTrue("the song that plays is not in the queue", queue.items.any { it.mediaId == first.mediaId })
        assertTrue("the instant mix holds ${queue.items.size} songs: one to 21 (the seed and 20 similar)", queue.items.size in 1..21)
        assertEquals("the player reported an error", null, player.snapshot().errorName)
        step("plays")
    }

    /** TC-HOME-03-E: the Discovery heading's shuffle button queues 100 random songs and plays. */
    @Test
    fun home03_shuffleAllPlaysAHundredRandomSongs() {
        startSignedIn(withPlayer = true)
        HomeRobot().waitForLoaded()

        HomeParts.seeAll(HomePart.DISCOVERY)

        val (snapshot, queue) = playingQueue()
        assertEquals("songs in the queue", 100, queue.items.size)
        assertEquals("a song is queued twice", 100, queue.items.map { it.mediaId }.toSet().size)
        assertEquals("the player reported an error", null, snapshot.errorName)
        PlayerRobot().waitForMiniPlayer()
        step("shuffled")
    }

    /**
     * TC-HOME-04-E: Continue listening. A bookmark of a song (made through the server, on a song no
     * other suite uses) shows as a card; tapping it plays the album from that song at the saved position.
     */
    @Test
    fun home04_continueListeningResumesAtTheSavedPosition() {
        e2e.config.assumeOperationSupported("createBookmark")
        lateinit var songs: List<com.gesaracino.cithara.subsonic.models.Child>
        lateinit var song: com.gesaracino.cithara.subsonic.models.Child
        startSignedIn(withPlayer = true) {
            val client = App.getSubsonicClientInstance(false)
            songs = facts.songsOf(facts.albumNamed(DUO_ALBUM).id!!)
            song = songs.first { it.title == DUO_SONGS[2] }
            facts.ok("createBookmark", client.bookmarksClient.createBookmark(song.id, SAVED_POSITION_MS))
            undoLater("deleteBookmark") { client.bookmarksClient.deleteBookmark(song.id).execute() }
        }

        HomeRobot().waitForLoaded()
        // The bookmarks are fetched when Continue listening is set up; a pull to refresh fetches them again.
        val card = Ui.id("continue_listening_title_label", DUO_SONGS[2])
        HomeParts.scrollTo(HomePart.CONTINUE_LISTENING)
        if (!Ui.appears(card, Ui.SCREEN_TIMEOUT_MS)) {
            Pages.toTop(homePage, HOME_TOP)
            Pages.pullToRefresh(homePage)
            Pages.scrollHorizontallyTo("the resume card", Ui.id(HomePart.CONTINUE_LISTENING.listId), card)
        }
        step("card")

        Ui.tap("the resume card", card)

        val playing = player.waitFor("the saved song to play from its position", PLAY_START_MS) {
            it.mediaId == song.id && it.isPlaying && it.positionMs >= SAVED_POSITION_MS
        }
        val queue = QueueReader.read()
        assertEquals("the queue is not the album", songs.map { it.title }, queue.titles)
        assertEquals("the album does not continue from the saved song", song.id, queue.current?.mediaId)
        assertEquals("the player reported an error", null, playing.errorName)
    }

    /** The server's answer for what an artist tile plays: the top songs, by id where the server declares it. */
    private fun topSongsOf(artist: ArtistID3): List<com.gesaracino.cithara.subsonic.models.Child> =
        facts.topSongs(artist, 10, byId = e2e.config.server.declaresExtension("topSongsByArtistId"))

    /**
     * TC-HOME-05-E: Made for you. A starred song (starred through the server) is in the carousel; tapping it
     * starts an instant mix: the song first and the similar songs after it where the server has any, and
     * nothing where the server answers none.
     */
    @Test
    fun home05_madeForYouStartsAnInstantMixFromTheTappedSong() {
        lateinit var song: com.gesaracino.cithara.subsonic.models.Child
        startSignedIn(withPlayer = true) {
            song = facts.songNamed(MIX_ALBUM, MIX_SONG)
            star(songId = song.id)
        }
        val similar = facts.any(App.getSubsonicClientInstance(false).browsingClient.getSimilarSongs(song.id, 20))
            ?.takeIf { it.status == com.gesaracino.cithara.subsonic.models.ResponseStatus.OK }?.similarSongs?.songs.orEmpty()
        measure("getSimilarSongs: ${similar.size} songs")

        HomeRobot().waitForLoaded()
        HomeParts.settled(HomePart.MADE_FOR_YOU)
        val card = Ui.id("title_track_label", MIX_SONG)
        Pages.scrollHorizontallyTo("the starred song in Made for you", Ui.id(HomePart.MADE_FOR_YOU.listId), card)
        Ui.tap("the starred song in Made for you", card)

        if (similar.isNotEmpty()) {
            val (_, queue) = playingQueue(song.id)
            assertEquals("the mix does not start with the tapped song", MIX_SONG, queue.items.first().title)
            assertTrue("the mix holds only the tapped song", queue.items.size > 1)
            assertTrue("the mix holds more than 21 songs: ${queue.items.size}", queue.items.size <= 21)
        } else {
            assertNothingPlays(NOTHING_PLAYS_MS, "the server has no similar songs, so nothing plays")
        }
    }

    private fun artistTileCase(part: HomePart, why: String) {
        lateinit var artist: ArtistID3
        startSignedIn(withPlayer = true) {
            artist = facts.artistNamed(TILE_ARTIST)
            star(artistId = artist.id)
        }
        val expected = topSongsOf(artist)
        measure("top songs of the tile artist: ${expected.size}")

        HomeRobot().waitForLoaded()
        HomeParts.settled(part)
        val tile = Ui.id("artist_name_label", TILE_ARTIST)
        Pages.scrollHorizontallyTo("the starred artist in ${part.name}", Ui.id(part.listId), tile)
        Ui.tap("the starred artist in ${part.name}", tile)

        if (expected.isNotEmpty()) {
            val (_, queue) = playingQueue()
            if (topSongsOf(artist).map { it.title } == expected.map { it.title }) {
                assertEquals("the queue is not the artist's top songs", expected.map { it.title }, queue.titles)
            } else {
                // The server answers another selection each time (Ampache): the queue is a selection of the artist's songs.
                measure("the server's top songs change from one call to the next")
                assertTrue("songs in the queue: ${queue.items.size}", queue.items.size in 1..10)
                assertTrue("a song of the queue is not the artist's: ${queue.items.map { it.artist }}", queue.items.all { it.artist.orEmpty().contains(TILE_ARTIST) })
            }
        } else {
            assertNothingPlays(NOTHING_PLAYS_MS, why)
            assertTrue("the app left Home after the tap", HomeRobot().isShown())
        }
    }

    /** TC-HOME-06-E: Best of: a starred artist's tile plays the artist's top songs (nothing where the server has none). */
    @Test
    fun home06_bestOfPlaysTheTopSongsOfTheArtist() = artistTileCase(HomePart.BEST_OF, "the server has no top songs, so nothing plays")

    /**
     * TC-HOME-09-E: the starred sections. A song, an album and an artist starred through the server are
     * in their sections, the "see all" buttons open their lists, and an album opens its page.
     */
    @Test
    fun home09_starredSectionsListWhatIsStarred() {
        startSignedIn {
            star(songId = facts.songNamed(STAR_ALBUM, STAR_SONG).id)
            star(albumId = facts.albumNamed(STAR_ALBUM).id)
            star(artistId = facts.artistNamed(STAR_ARTIST).id)
        }

        HomeRobot().waitForLoaded()
        // The first load can have been answered before the stars: a pull to refresh asks the server again.
        refreshHome()
        // What was starred is on the server (another suite shares the account: say so when it is not).
        val client = App.getSubsonicClientInstance(false)
        val onServer = facts.ok("getStarred2", client.albumSongListClient.getStarred2()).starred2
        measure("starred on the server: songs ${onServer?.songs?.size ?: 0}, albums ${onServer?.albums?.size ?: 0}, artists ${onServer?.artists?.size ?: 0}")
        assertTrue("the song starred for the case is not starred on the server", onServer?.songs.orEmpty().any { it.title == STAR_SONG })
        Ui.until("the starred songs to show content", Ui.SCREEN_TIMEOUT_MS) {
            HomeParts.scrollTo(HomePart.STARRED_TRACKS)
            HomeParts.shows(HomePart.STARRED_TRACKS) == SectionShows.CONTENT
        }
        Pages.scrollHorizontallyTo("the starred song", Ui.id(HomePart.STARRED_TRACKS.listId), Ui.id("search_result_song_title_text_view", STAR_SONG))
        HomeParts.settled(HomePart.STARRED_ALBUMS)
        Pages.scrollHorizontallyTo("the starred album", Ui.id(HomePart.STARRED_ALBUMS.listId), Ui.id("album_title_text_view", STAR_ALBUM))
        HomeParts.settled(HomePart.STARRED_ARTISTS)
        Pages.scrollHorizontallyTo("the starred artist", Ui.id(HomePart.STARRED_ARTISTS.listId), Ui.id("artist_name_text_view", STAR_ARTIST))
        step("sections")

        // See all: the lists of what is starred.
        HomeParts.seeAll(HomePart.STARRED_TRACKS)
        Ui.await("the starred songs list", Ui.id("song_list_recycler_view"))
        assertTrue("the starred song is not in the starred list", STAR_SONG in songListTitles())
        Ui.back()
        HomeRobot().waitForLoaded()
        HomeParts.seeAll(HomePart.STARRED_ALBUMS)
        Ui.await("the starred albums list", Ui.id("album_list_recycler_view"))
        val albumRow = Ui.id("album_title_text_view", STAR_ALBUM)
        tapScrolled("the starred album", Ui.id("album_list_recycler_view"), albumRow)
        assertEquals("the album page shows another title", STAR_ALBUM, AlbumRobot().waitForLoaded(STAR_ALBUM).title())
        Ui.back()
        Ui.await("the starred albums list", Ui.id("album_list_recycler_view"))
        Ui.back()
        HomeRobot().waitForLoaded()
        HomeParts.seeAll(HomePart.STARRED_ARTISTS)
        Ui.await("the starred artists list", Ui.id("artist_list_recycler_view"))
        Ui.scrollTo("the starred artist", Ui.id("artist_list_recycler_view"), Ui.id("artist_name_text_view", STAR_ARTIST))
        step("lists")
    }

    /**
     * TC-HOME-10-E: New releases asks for the albums of the current year. The dataset has none, so the
     * section shows "No content" (an empty section stays on Home); where an album of this year exists it
     * is tapped and opens its page.
     */
    @Test
    fun home10_newReleasesShowsTheAlbumsOfThisYear() {
        startSignedIn()
        HomeRobot().waitForLoaded()

        val shows = HomeParts.settled(HomePart.NEW_RELEASES)

        assertTrue("New releases shows $shows", shows == SectionShows.EMPTY || shows == SectionShows.CONTENT)
        if (shows == SectionShows.CONTENT) {
            val card = Ui.id("album_title_text_view")
            val title = Ui.textOf("the first new release", card)
            Ui.tap("the first new release", card)
            AlbumRobot().waitForLoaded(title)
        } else {
            assertEquals("the empty section's notice", Ui.string(R.string.section_empty), HomeParts.notice(HomePart.NEW_RELEASES))
        }
    }

    /** The decades the dataset's songs span (spec.yaml: 1965 to 2025), as Flashback lists them. */
    private val decades = listOf("1960", "1970", "1980", "1990", "2000", "2010", "2020")

    private fun checkFlashback() {
        startSignedIn()
        HomeRobot().waitForLoaded()
        assertEquals("Flashback", SectionShows.CONTENT, HomeParts.settled(HomePart.FLASHBACK))

        val seen = Pages.collectHorizontally(Ui.id(HomePart.FLASHBACK.listId), Ui.id("year_label"))
        measure("Flashback decades: $seen")
        assertEquals("the decades of Flashback", decades, seen)

        // A decade opens the year page of that decade.
        Pages.scrollHorizontallyTo("the decade 1960", Ui.id(HomePart.FLASHBACK.listId), Ui.id("year_label", "1960"))
        Ui.tap("the decade 1960", Ui.id("year_label", "1960"))
        awaitPageTitle(Ui.string(R.string.song_list_page_year, 1960))
    }

    /**
     * TC-HOME-11-E: Flashback shows every decade of the dataset on every server, and a decade opens its year
     * page. The years come from the cached album catalogue (LIB-005), so Gonic and Ampache, which do not
     * honour the reversed year range of the two requests Flashback used to make, show every decade too.
     */
    @Test
    fun home11_flashbackShowsEveryDecade() {
        checkFlashback()
    }

    /**
     * TC-HOME-12-E: Most played, Last played and Recently added. Recently added holds albums (tapped: an
     * album page; See all: the list of up to 500 with its count); the two play-based sections show a list or
     * "No content" and their See all buttons open an album list page.
     */
    @Test
    fun home12_albumSectionsOpenTheirAlbumsAndLists() {
        startSignedIn()
        HomeRobot().waitForLoaded()
        val newest = facts.ok("getAlbumList2", App.getSubsonicClientInstance(false).albumSongListClient.getAlbumList2("newest", 500, 0, null, null))
            .albumList2?.albums.orEmpty()

        assertEquals("Recently added", SectionShows.CONTENT, HomeParts.settled(HomePart.RECENTLY_ADDED))
        val card = Ui.id("album_name_label")
        val title = Ui.textOf("the first recently added album", card)
        Ui.tap("the first recently added album", card)
        AlbumRobot().waitForLoaded(title)
        Ui.back()
        HomeRobot().waitForLoaded()
        step("recently added album")

        HomeParts.seeAll(HomePart.RECENTLY_ADDED)
        Ui.await("the recently added list", Ui.id("album_list_recycler_view"))
        val count = Ui.device.wait(
            androidx.test.uiautomator.Until.findObject(Ui.id("album_list_count_text_view")), Ui.SCREEN_TIMEOUT_MS,
        )?.text?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }
        assertEquals("albums in the Recently added list", newest.size, count)
        Ui.back()
        HomeRobot().waitForLoaded()
        step("recently added list")

        for (part in listOf(HomePart.MOST_PLAYED, HomePart.LAST_PLAYED)) {
            val shows = HomeParts.settled(part)
            if (shows == SectionShows.FAILED) {
                // "Couldn't update" is right when the server itself refuses the list (Gonic answered an HTTP error for
                // `recent` while nobody had played anything, once in six runs): ask it the same.
                val type = if (part == HomePart.MOST_PLAYED) "frequent" else "recent"
                val answer = runCatching {
                    App.getSubsonicClientInstance(false).albumSongListClient.getAlbumList2(type, 20, 0, null, null).execute()
                }.getOrNull()
                val refused = answer == null || !answer.isSuccessful ||
                    answer.body()?.subsonicResponse?.status != com.gesaracino.cithara.subsonic.models.ResponseStatus.OK
                measure("${part.name} says it could not update; the server answers the list $type: ${if (refused) "with an error" else "fine"}")
                assertTrue("${part.name} shows $shows although the server answers the list", refused)
            } else {
                assertTrue("${part.name} shows $shows", shows == SectionShows.CONTENT || shows == SectionShows.EMPTY)
            }
            HomeParts.seeAll(part)
            Ui.await("the ${part.name} list", Ui.id("album_list_recycler_view"))
            Ui.back()
            HomeRobot().waitForLoaded()
        }
        step("play based sections")
    }

    /**
     * TC-HOME-14-E: the rearrangement dialog. A section switched off and saved is gone from Home after the
     * app starts again; Reset brings the default layout back.
     */
    @Test
    fun home14_aHomeSectionCanBeSwitchedOffAndReset() {
        startSignedIn()
        HomeRobot().waitForLoaded()

        // The button appears 5 s after Home opens, at the end of the page.
        val button = Ui.id("home_sector_rearrangement_button")
        Ui.until("the rearrange button of Home", 60_000L) {
            runCatching { Ui.scrollTo("the rearrange button", homePage, button, 6_000L) }.isSuccess
        }
        Pages.bringToUpperHalf(homePage, button)
        Ui.tap("the rearrange button", button)
        val flashback = Ui.id("home_sector_title_check_box", Ui.string(R.string.home_title_flashback))
        val rows = Ui.id("home_sector_item_recycler_view")
        Ui.scrollTo("the Flashback row of the dialog", rows, flashback)
        assertTrue("Flashback is not ticked in the default layout", Ui.isChecked("the Flashback row", flashback))
        Ui.tap("the Flashback row", flashback)
        assertFalse("Flashback is still ticked", Ui.isChecked("the Flashback row", flashback))
        Ui.tap("Save", By.res("android", "button1"))
        Ui.awaitGone("the rearrangement dialog", rows)
        step("saved")

        // After the app starts again Flashback is not on Home; the others are.
        restartApp()
        HomeRobot().waitForLoaded()
        assertEquals("Recently added", SectionShows.CONTENT, HomeParts.settled(HomePart.RECENTLY_ADDED))
        assertTrue("Flashback is still on Home after it was switched off", runCatching { HomeParts.scrollTo(HomePart.FLASHBACK) }.isFailure)
        step("flashback gone")

        // Reset: the default layout, Flashback back.
        Ui.until("the rearrange button of Home", 60_000L) {
            runCatching { Ui.scrollTo("the rearrange button", homePage, button, 6_000L) }.isSuccess
        }
        Pages.bringToUpperHalf(homePage, button)
        Ui.tap("the rearrange button", button)
        Ui.await("the rearrangement dialog", rows)
        Ui.tap("Reset", By.res("android", "button3"))
        Ui.awaitGone("the rearrangement dialog", rows)
        restartApp()
        HomeRobot().waitForLoaded()
        assertEquals("Flashback after the reset", SectionShows.CONTENT, HomeParts.settled(HomePart.FLASHBACK))
        step("reset")
    }

    // ==== LIB ====================================================================================

    /**
     * TC-LIB-01-E: the Library tab has its five sections; an album, an artist and a genre of the samples
     * open their pages; a pull to refresh leaves the sections there.
     */
    @Test
    fun lib01_libraryShowsItsSectionsAndSamples() {
        startSignedIn()
        val library = LibraryRobot().open().waitForAlbumRows()

        for (sector in listOf("library_music_folder_sector", "library_album_sector", "library_artist_sector", "library_genres_sector", "library_playlist_sector")) {
            Ui.scrollTo("the Library section $sector", libraryPage, Ui.id(sector))
        }
        step("sections")

        // The Music folders section lists the server's libraries.
        val folders = facts.musicFolders().mapNotNull { it.name }
        Ui.scrollTo("the music folders", libraryPage, Ui.id("music_folder_recycler_view"))
        for (name in folders) Ui.scrollTo("the music folder $name", libraryPage, Ui.id("music_folder_title_text_view", name))

        // An album of the sample opens its page; so does an artist; a genre opens the genre page.
        val album = tapSampleCard("an album of the sample", "album_recycler_view", "album_name_label")
        assertEquals("the album page shows another title", album, AlbumRobot().waitForLoaded(album).title())
        Ui.back()
        library.waitForLoaded()
        step("album")

        tapSampleCard("an artist of the sample", "artist_recycler_view", "artist_name_label")
        ArtistRobot().waitForLoaded()
        Ui.back()
        library.waitForLoaded()
        step("artist")

        val genre = tapSampleCard("a genre of the sample", "genre_recycler_view", "genre_label")
        Ui.await("the genre page", Ui.id("song_list_recycler_view"))
        awaitPageTitle(genre)
        Ui.back()
        library.waitForLoaded()
        step("genre")

        Pages.toTop(libraryPage)
        Pages.pullToRefresh(libraryPage)
        library.waitForAlbumRows()
        Ui.scrollTo("the albums section after the refresh", libraryPage, Ui.id("library_album_sector"))
        step("refresh")
    }

    /**
     * FU-50 (UX-050): with an account that has no playlist, Home and Library still show the Playlists
     * section with "No content", and "See all" opens the empty playlist catalogue. Skipped (needs
     * configuration) while the account has a playlist: somebody else's suite may hold one.
     */
    @Test
    fun lib01_playlistsSectionsShowNoContentWhenThereIsNoPlaylist() {
        startSignedIn()
        if (facts.playlistNames().isNotEmpty()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the account has a playlist (another suite's): FU-50 needs an account without one")
        }
        val empty = Ui.string(R.string.section_empty)

        // Library
        val library = LibraryRobot().open()
        Ui.scrollTo("the Playlists section of Library", libraryPage, Ui.id("library_playlist_sector"))
        Ui.until("the Playlists section of Library to say No content") { Ui.device.findObject(Ui.id("playlist_notice"))?.text == empty }
        val catalogue = library.openPlaylistCatalogue().waitForLoaded()
        assertTrue("the playlist catalogue is not the empty one", catalogue.isCatalogueEmpty())
        catalogue.back()
        library.waitForLoaded()
        step("library")

        // Home
        HomeRobot().open()
        val shows = HomeParts.settled(HomePart.PINNED_PLAYLISTS)
        assertEquals("the Playlists section of Home", SectionShows.EMPTY, shows)
        HomeParts.seeAll(HomePart.PINNED_PLAYLISTS)
        assertTrue("the playlist catalogue opened from Home is not the empty one", PlaylistRobot().waitForCatalogue().waitForLoaded().isCatalogueEmpty())
        step("home")
    }

    /** The visible texts of a list, which must be in order [expected]'s first elements. */
    private fun assertPrefixOrder(what: String, visible: List<String>, expected: List<String>) {
        assertTrue("$what: nothing on screen", visible.isNotEmpty())
        assertEquals("$what: the rows on screen are not the first of the order", expected.take(visible.size), visible)
    }

    /**
     * TC-LIB-02-E: the Albums catalogue: every album of the server is counted, the sorts order the list, the
     * search icon filters it, and a pull to refresh keeps it.
     */
    @Test
    fun lib02_albumCatalogueCountsSortsAndSearches() {
        startSignedIn()
        val albums = facts.albums()
        openAlbumCatalogue()

        assertEquals("albums in the catalogue", albums.size, albumCatalogue.waitForCount())
        Ui.until("the rows of the catalogue") { Ui.isShown(Ui.id("album_name_label")) }
        step("count")

        // Name: case-insensitive, ascending. The order is the one the server's names give.
        albumCatalogue.chooseSort(R.string.menu_sort_name)
        val byName = albums.mapNotNull { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        assertPrefixOrder("sorted by name", albumCatalogue.visibleLabels("album_name_label"), byName)

        // Artist: ascending by artist name.
        albumCatalogue.chooseSort(R.string.menu_sort_artist)
        val byArtist = albums.mapNotNull { it.artist }.filter { it.isNotEmpty() }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        assertPrefixOrder("sorted by artist", albumCatalogue.visibleLabels("artist_name_label"), byArtist)

        // Year: the oldest year first.
        albumCatalogue.chooseSort(R.string.menu_sort_year)
        // The app sorts by the number the server sent: an album without a year (0) comes first.
        val oldest = albums.minOf { it.year }
        val oldestNames = albums.filter { it.year == oldest }.mapNotNull { it.name }
        val firstShown = albumCatalogue.visibleLabels("album_name_label").firstOrNull()
        assertTrue("sorted by year the first album is '$firstShown', not one of the oldest ($oldest): $oldestNames", firstShown in oldestNames)

        // Random: another order, the same albums.
        albumCatalogue.chooseSort(R.string.menu_sort_random)
        assertEquals("the sort button after Random", Ui.string(R.string.menu_sort_random), albumCatalogue.sortLabel())
        assertEquals("albums after Random", albums.size, albumCatalogue.count())
        step("sorts")

        // Pull to refresh: the same albums.
        albumCatalogue.chooseSort(R.string.menu_sort_name)
        Pages.toTop(Ui.id("album_catalogue_recycler_view"))
        Pages.pullToRefresh(Ui.id("album_catalogue_recycler_view"))
        Ui.until("the catalogue to keep its albums after the refresh") { albumCatalogue.count() == albums.size }
        step("refresh")

        // Search: the list is filtered by name.
        albumCatalogue.search("nocturne")
        val expected = albums.mapNotNull { it.name }.filter { it.lowercase().contains("nocturne") }
        Ui.until("the list to show only the albums with 'nocturne'") {
            albumCatalogue.visibleLabels("album_name_label").toSet() == expected.toSet()
        }
        step("search")
    }

    /**
     * TC-LIB-03-E: the Artists catalogue: the count, the sorts (name, album count, random), the search icon.
     */
    @Test
    fun lib03_artistCatalogueCountsSortsAndSearches() {
        startSignedIn()
        val artists = facts.artists()
        openArtistCatalogue()

        assertEquals("artists in the catalogue", artists.size, artistCatalogue.waitForCount())
        Ui.until("the rows of the catalogue") { Ui.isShown(Ui.id("artist_name_label")) }

        artistCatalogue.chooseSort(R.string.menu_sort_name)
        assertPrefixOrder("sorted by name", artistCatalogue.visibleLabels("artist_name_label"), artists.mapNotNull { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))

        // Album count, most first: what is shown has a non-increasing album count.
        artistCatalogue.chooseSort(R.string.menu_sort_album_count)
        val counts = artists.associate { it.name to it.albumCount }
        val shownCounts = artistCatalogue.visibleLabels("artist_name_label").map { counts[it] ?: Ui.fail("an artist on screen is not in the server's index") }
        assertEquals("album counts of the rows on screen, most first", shownCounts.sortedDescending(), shownCounts)
        assertEquals("the first artist has the most albums", artists.maxOf { it.albumCount }, shownCounts.first())

        artistCatalogue.chooseSort(R.string.menu_sort_random)
        assertEquals("the sort button after Random", Ui.string(R.string.menu_sort_random), artistCatalogue.sortLabel())
        step("sorts")

        artistCatalogue.chooseSort(R.string.menu_sort_name)
        Pages.toTop(Ui.id("artist_catalogue_recycler_view"))
        Pages.pullToRefresh(Ui.id("artist_catalogue_recycler_view"))
        Ui.until("the catalogue to keep its artists after the refresh") { artistCatalogue.count() == artists.size }
        step("refresh")

        artistCatalogue.search("renée")
        val expected = artists.mapNotNull { it.name }.filter { it.lowercase().contains("renée") }
        assertTrue("the dataset's artist with an accent is not in the server's index", expected.contains(ARTIST_ACCENTS))
        Ui.until("the list to show only the artists with 'renée'") {
            artistCatalogue.visibleLabels("artist_name_label").toSet() == expected.toSet()
        }
        step("search")
    }

    /** TC-LIB-04-E: the Genres catalogue: the count, name order, random order, the search icon, and a genre opens its page. */
    @Test
    fun lib04_genreCatalogueCountsSortsAndSearches() {
        startSignedIn()
        val genres = facts.genres()
        openGenreCatalogue()

        assertEquals("genres in the catalogue", genres.size, genreCatalogue.waitForCount())
        Ui.until("the rows of the catalogue") { Ui.isShown(Ui.id("genre_label")) }

        genreCatalogue.chooseSort(R.string.menu_sort_name)
        assertPrefixOrder("sorted by name", genreCatalogue.visibleLabels("genre_label"), genres.sorted())
        genreCatalogue.chooseSort(R.string.menu_sort_random)
        assertEquals("the sort button after Random", Ui.string(R.string.menu_sort_random), genreCatalogue.sortLabel())
        step("sorts")

        genreCatalogue.search("jaz")
        Ui.until("the list to show only the genres with 'jaz'") {
            genreCatalogue.visibleLabels("genre_label").let { it.isNotEmpty() && it.all { name -> name.lowercase().contains("jaz") } }
        }
        assertTrue("Jazz is not listed", "Jazz" in genreCatalogue.visibleLabels("genre_label"))
        Ui.tap("the genre Jazz", Ui.id("genre_label", "Jazz"))
        Ui.await("the genre page", Ui.id("song_list_recycler_view"))
        awaitPageTitle("Jazz")
        step("genre")
    }

    private fun openGenreFromCatalogue(genre: String) {
        openGenreCatalogue()
        val label = Ui.id("genre_label", genre)
        tapScrolled("the genre $genre", Ui.id("genre_catalogue_recycler_view"), label)
        Ui.await("the genre page", Ui.id("song_list_recycler_view"))
        awaitPageTitle(genre)
    }

    private fun checkGenrePage() {
        startSignedIn(withPlayer = true)
        openGenreFromCatalogue("Jazz")

        Ui.until("the genre page to list its songs") { Ui.isShown(Ui.id("search_result_song_title_text_view")) }
        Ui.until("the genre page to settle") { songListCount() != null }
        val titles = songListTitles()
        measure("the Jazz page lists ${titles.size} songs")
        assertEquals("the songs of the Jazz page", JAZZ_SONGS, titles.toSet())
        assertEquals("a song is listed twice", titles.size, titles.toSet().size)
        assertEquals("the count of the Jazz page", JAZZ_SONGS.size, songListCount())
        step("songs")

        // Shuffle plays the list.
        Ui.tap("the shuffle button", Ui.id("song_list_shuffle_image_view"))
        val (_, queue) = playingQueue()
        assertEquals("the shuffled queue holds the songs of the genre", JAZZ_SONGS, queue.titles.filterNotNull().toSet())
        assertEquals("songs in the shuffled queue", JAZZ_SONGS.size, queue.items.size)
    }

    /**
     * TC-LIB-05-E: the genre page lists the songs of the genre (Jazz: seven songs) and Shuffle plays them, on every
     * server. LMS answers random songs of any genre to getRandomSongs, so there the page asks getSongsByGenre (LIB-005).
     */
    @Test
    fun lib05_genrePageListsTheSongsOfTheGenre() {
        checkGenrePage()
    }

    /**
     * TC-LIB-06-E: the Filter page. Two genre chips and Finish open a song list titled with both, and every
     * song on it is of one of the two genres (each answer replaces the list: the last one wins).
     */
    @Test
    fun lib06_filterPageListsTheSongsOfTheChosenGenres() {
        startSignedIn()
        openGenreCatalogue()
        Ui.tap("the filter button", Ui.id("filter_genres_text_view_clickable"))
        Ui.await("the filter page", Ui.id("filters_chips_group"))

        for (genre in listOf("Jazz", "Soul")) {
            val chip = By.text(genre)
            tapScrolled("the chip $genre", Ui.id("filters_chips_group"), chip)
        }
        Ui.tap("Finish", Ui.id("finish_filtering_text_view_clickable"))

        Ui.await("the filtered song list", Ui.id("song_list_recycler_view"))
        Ui.until("the filtered song list to show songs") { Ui.isShown(Ui.id("search_result_song_title_text_view")) }
        val titles = songListTitles()
        measure("the filter page lists ${titles.size} songs")
        assertTrue("the filter page lists no song", titles.isNotEmpty())
        assertTrue("a song of another genre is listed: ${titles - (JAZZ_SONGS + SOUL_SONGS)}", (JAZZ_SONGS + SOUL_SONGS).containsAll(titles))
    }

    /** Opens the year page from the album page's year link (1965 to 1975) and returns the album page. */
    private fun openYearPage(): AlbumRobot {
        startSignedIn()
        val library = LibraryRobot().open()
        val album = LibraryNav.openAlbum(ORCHARD_ALBUM)
        val year = Ui.textOf("the year of the album", Ui.id("album_release_year_label"))
        assertEquals("the year of $ORCHARD_ALBUM", "1965", year)

        Ui.tap("the year link", Ui.id("album_release_year_label"))

        awaitPageTitle(Ui.string(R.string.song_list_page_year, 1965))
        return album
    }

    private fun checkYearPage() {
        val album = openYearPage()
        Ui.until("the year page to list its songs") { Ui.isShown(Ui.id("search_result_song_title_text_view")) }
        Ui.until("the year page to settle") { songListCount() != null }
        val titles = songListTitles()
        measure("the year page lists ${titles.size} songs")
        assertEquals("the songs of the years 1965 to 1975", ORCHARD_SONGS.toSet(), titles.toSet())
        assertEquals("the count of the year page", ORCHARD_SONGS.size, songListCount())
        assertNotNull(album)
    }

    /** TC-LIB-07-E: the album page's year link opens the year page (1965 to 1975: the six songs of 1965). */
    @Test
    fun lib07_yearPageListsTheSongsOfTheYears() {
        skipWhereOpen(Findings.F15, "F-15", "lib07_yearPageListsTheSongsOfTheYearsOnAServerThatIgnoresTheFilter")
        checkYearPage()
    }

    /**
     * Twin of [lib07_yearPageListsTheSongsOfTheYears] for a server that ignores the year range (F-15, LMS): the app
     * keeps the songs of the asked years out of a random sample (REM-003), so the page may list fewer than the six
     * songs of 1965, or none, and then shows the standard empty state. What it lists is never a song of another year.
     */
    @Test
    fun lib07_yearPageListsTheSongsOfTheYearsOnAServerThatIgnoresTheFilter() {
        runOnlyWhereOpen(Findings.F15, "F-15")
        val album = openYearPage()
        val empty = Ui.string(R.string.section_empty)
        Ui.until("the year page to list songs or show the empty state") {
            Ui.isShown(Ui.id("search_result_song_title_text_view")) ||
                Ui.device.findObject(Ui.id("song_list_message_text_view"))?.text == empty
        }
        val titles = songListTitles()
        measure("the year page lists ${titles.size} songs")
        assertTrue("a song of another year is listed: ${titles - ORCHARD_SONGS.toSet()}", ORCHARD_SONGS.containsAll(titles))
        assertNotNull(album)
    }

    /**
     * TC-LIB-08-E: the album page of a multi-disc album and of a compilation: title, artist, year, the tracks
     * in disc and track order, and the header counts from the album.
     */
    @Test
    fun lib08_albumPageShowsTheAlbumAndItsTracks() {
        startSignedIn()
        val library = LibraryRobot().open()

        // Harbour Lights: two discs in one folder, 1978, six tracks.
        val harbour = facts.albumNamed(HARBOUR_ALBUM)
        val expected = facts.songsOf(harbour.id!!)
        assertEquals("the server's track order of $HARBOUR_ALBUM", HARBOUR_SONGS, expected.map { it.title })
        val album = LibraryNav.openAlbum(HARBOUR_ALBUM)
        assertEquals("the artist line", ARTIST_LUMEN, album.artist())
        assertEquals("the year", "1978", Ui.textOf("the year", Ui.id("album_release_year_label")))
        // The details: the counts come from the album's header (read before the page is scrolled).
        Ui.tap("the details of the album", Ui.id("album_other_info_button"))
        val summary = Ui.textOf("the song count line", Ui.id("album_song_count_duration_textview"))
        assertTrue("the count line says '$summary', not ${HARBOUR_SONGS.size} songs", summary.contains(HARBOUR_SONGS.size.toString()))
        val shown = Pages.collectTexts(Ui.id("song_recycler_view"), Ui.id("search_result_song_title_text_view"))
        assertEquals("the tracks, in disc and track order", HARBOUR_SONGS, shown)
        step("multi disc")
        Ui.back()
        Ui.back()
        library.waitForLoaded()

        // Summer Tape: a compilation by Various Artists, four tracks.
        val compilation = LibraryNav.openAlbum(COMPILATION_ALBUM)
        assertEquals("the compilation's artist line", "Various Artists", compilation.artist())
        // The tracks the server lists for the compilation, in its order (a server may leave one out: Ampache has no
        // 'Beach Radio' in it); they are the dataset's four on the servers that list all.
        val listedByServer = facts.songsOf(facts.albumNamed(COMPILATION_ALBUM).id!!).sortedWith(compareBy({ it.discNumber ?: 0 }, { it.track ?: 0 })).map { it.title }
        if (listedByServer != COMPILATION_SONGS) measure("the server lists $listedByServer for $COMPILATION_ALBUM")
        assertTrue("the server lists no track of $COMPILATION_ALBUM", listedByServer.size >= 3)
        assertEquals("the compilation's tracks", listedByServer, Pages.collectTexts(Ui.id("song_recycler_view"), Ui.id("search_result_song_title_text_view")))
        step("compilation")
    }

    /**
     * TC-LIB-09-E: Play on the album page queues the tracks in album order and plays; Shuffle queues the same
     * tracks in an order of their own.
     */
    @Test
    fun lib09_albumPagePlaysAndShuffles() {
        startSignedIn(withPlayer = true)
        val album = openAlbumFromLibrary(DUO_ALBUM)

        album.play()
        val (_, queue) = playingQueue()
        assertEquals("the queue is the album in album order", DUO_SONGS, queue.titles)
        assertEquals("the first track plays", 0, queue.index)
        player.assertAdvancing()
        step("play")

        album.shuffle()
        val (shuffled, shuffledQueue) = playingQueue()
        assertEquals("the shuffled queue holds the album's tracks", DUO_SONGS.toSet(), shuffledQueue.titles.filterNotNull().toSet())
        assertEquals("tracks in the shuffled queue", DUO_SONGS.size, shuffledQueue.items.size)
        assertEquals("the player reported an error", null, shuffled.errorName)
    }

    /** TC-LIB-10-E: the artist page lists the artist's albums, and "Appears on" the albums that are another artist's. */
    @Test
    fun lib10_artistPageListsTheAlbumsOfTheArtist() {
        startSignedIn()
        val artist = facts.artistNamed(ARTIST_LUMEN)
        val listed = facts.ok("getArtist", App.getSubsonicClientInstance(false).browsingClient.getArtist(artist.id!!)).artist?.albums.orEmpty()
        val own = listed.filter { it.artistId == artist.id }.mapNotNull { it.name }
        val other = listed.filter { it.artistId != artist.id }.mapNotNull { it.name }
        measure("the artist page: own albums $own, other albums $other")
        assertTrue("the server lists the artist's own albums: $own", own.containsAll(listOf(HARBOUR_ALBUM, LYRICS_ALBUM)))

        val page = openArtistFromLibrary(ARTIST_LUMEN)
        for (name in own) page.waitForAlbum(name)
        step("own albums")
        if (other.isNotEmpty()) {
            for (name in other) page.waitForAlbum(name)
            Ui.scrollTo("the Appears on section", Ui.id("fragment_artist_page_nested_scroll_view"), Ui.id("artist_page_appears_on_sector"))
            step("appears on")
        } else {
            assertFalse("the artist page has an Appears on section but the server lists no other album", Ui.isShown(Ui.id("artist_page_appears_on_sector")))
        }

        // The album opens from the artist page, and the artist opens from the album page.
        val albumPage = page.openAlbum(HARBOUR_ALBUM)
        albumPage.openArtist()
        step("album and back to the artist")
    }

    /**
     * TC-LIB-11-E: the artist page's Top songs: the section shows the first five of what the server answers for
     * the artist (hidden when it answers none); "show all" opens the list of up to 50 and a song plays.
     */
    @Test
    fun lib11_artistPageShowsTheTopSongs() {
        startSignedIn(withPlayer = true)
        val artist = facts.artistNamed(ARTIST_LUMEN)
        val byId = e2e.config.server.declaresExtension("topSongsByArtistId")
        val top = facts.topSongs(artist, 20, byId).mapNotNull { it.title }
        measure("the server's top songs of $ARTIST_LUMEN: ${top.size}")

        val page = openArtistFromLibrary(ARTIST_LUMEN)
        val pageScroll = Ui.id("fragment_artist_page_nested_scroll_view")
        if (top.isEmpty()) {
            // Nothing to show: the section is hidden (the albums are shown, so the page has loaded).
            page.waitForAlbum(HARBOUR_ALBUM)
            assertFalse("Top songs is shown but the server has none", Ui.isShown(Ui.id("artist_page_top_songs_sector")))
            return
        }
        Ui.scrollTo("the Top songs", pageScroll, Ui.id("most_streamed_song_recycler_view"))
        val shown = Ui.textsOf(Ui.id("search_result_song_title_text_view"))
        assertTrue("the Top songs rows are not the first five of the server's list: $shown", shown.isNotEmpty() && shown.size <= 5 && top.containsAll(shown))
        if (top.size > 5) {
            Ui.tap("show all", Ui.id("most_streamed_song_text_view_clickable"))
            awaitPageTitle(Ui.string(R.string.song_list_page_top, ARTIST_LUMEN))
            Ui.until("the list to show songs") { Ui.isShown(Ui.id("search_result_song_title_text_view")) }
        } else {
            Ui.tap("a top song", Ui.id("search_result_song_title_text_view", shown.first()))
            playingQueue()
        }
    }

    /**
     * TC-LIB-12-E: the artist page's About and Similar artists: shown when the server has a biography or similar
     * artists, hidden when it has none; the biography expands and collapses.
     */
    @Test
    fun lib12_artistPageShowsTheBiographyAndSimilarArtists() {
        startSignedIn()
        val artist = facts.artistNamed(ARTIST_LUMEN)
        val info = facts.ok("getArtistInfo2", App.getSubsonicClientInstance(false).browsingClient.getArtistInfo2(artist.id!!)).artistInfo2
        val biography = info?.biography?.takeIf { it.isNotBlank() }
        val similar = info?.similarArtists.orEmpty()
        measure("getArtistInfo2: biography ${biography != null}, similar artists ${similar.size}")

        val page = openArtistFromLibrary(ARTIST_LUMEN)
        page.waitForAlbum(HARBOUR_ALBUM)
        val pageScroll = Ui.id("fragment_artist_page_nested_scroll_view")
        if (biography == null) {
            assertFalse("About is shown but the server sends no biography", Ui.isShown(Ui.id("artist_page_bio_sector")))
        } else {
            Ui.scrollTo("the biography", pageScroll, Ui.id("bio_text_view"))
            val toggle = Ui.id("bio_toggle_text_view")
            if (Ui.isShown(toggle)) {
                val before = Ui.textOf("the biography toggle", toggle)
                Ui.tap("the biography toggle", toggle)
                Ui.until("the toggle to change") { Ui.textOf("the biography toggle", toggle) != before }
            }
        }
        if (similar.isEmpty()) {
            assertFalse("Similar artists is shown but the server sends none", Ui.isShown(Ui.id("similar_artist_sector")))
        } else {
            Ui.scrollTo("the similar artists", pageScroll, Ui.id("similar_artists_recycler_view"))
        }
    }

    /** The songs the artist page's Play queues: the artist's own albums by year (no year last), disc, track, kept when they are the artist's. */
    private class ArtistSongs(val own: List<String?>, val others: List<String?>) {
        val all: List<String?> get() = own + others
    }

    /**
     * The artist's songs as the app collects them: it reads every album `getArtist` lists and keeps the songs that
     * are the artist's. [ArtistSongs.own] are those of the albums that carry the artist's id, by year, disc and track
     * (first in the queue); [ArtistSongs.others] those of the other albums listed (a compilation with a song by the
     * artist: Gonic lists one), which come after them.
     */
    private fun artistSongsInPlayOrder(artist: ArtistID3): ArtistSongs {
        val listed = facts.ok("getArtist", App.getSubsonicClientInstance(false).browsingClient.getArtist(artist.id!!)).artist?.albums.orEmpty()
        fun songsOf(albums: List<com.gesaracino.cithara.subsonic.models.AlbumID3>) = albums
            .sortedWith(compareBy({ if (it.year == 0) Int.MAX_VALUE else it.year }, { it.name }))
            .flatMap { album ->
                facts.songsOf(album.id!!)
                    .filter { it.artistId == artist.id || sameIgnoringCase(it.artist, artist.name) }
                    .sortedWith(compareBy({ it.discNumber ?: 0 }, { it.track ?: 0 }))
                    .map { it.title }
            }
        return ArtistSongs(songsOf(listed.filter { it.artistId == artist.id }), songsOf(listed.filter { it.artistId != artist.id }))
    }

    /** TC-LIB-13-E: the artist page's Play queues the whole discography, the oldest album first. */
    @Test
    fun lib13_artistPagePlaysTheWholeDiscography() {
        startSignedIn(withPlayer = true)
        val artist = facts.artistNamed(ARTIST_LUMEN)
        val expected = artistSongsInPlayOrder(artist)
        assertTrue("the artist has songs", expected.own.size >= 11)

        openArtistFromLibrary(ARTIST_LUMEN).play()

        val (_, queue) = playingQueue()
        assertEquals("the queue starts with the artist's own albums, oldest first", expected.own, queue.titles.take(expected.own.size))
        assertEquals("the rest of the queue", expected.others.toSet(), queue.titles.drop(expected.own.size).toSet())
        assertEquals("the first song plays", 0, queue.index)
    }

    /** TC-LIB-14-E: the artist page's Shuffle plays a shuffled selection of the artist's songs (all of them, there being fewer than 50). */
    @Test
    fun lib14_artistPageShufflesTheSongsOfTheArtist() {
        startSignedIn(withPlayer = true)
        val artist = facts.artistNamed(ARTIST_LUMEN)
        val own = artistSongsInPlayOrder(artist).all

        openArtistFromLibrary(ARTIST_LUMEN).shuffle()

        val (_, queue) = playingQueue()
        assertTrue("songs in the queue: ${queue.items.size}", queue.items.size in 1..50)
        assertEquals("the shuffled queue holds the artist's songs", own.toSet(), queue.titles.filterNotNull().toSet())
        assertEquals("songs in the shuffled queue", own.size, queue.items.size)
    }

    /**
     * TC-LIB-15-E: the album list pages. Recently added's list holds the server's newest albums and counts
     * them; the starred albums page (a starred album) can be sorted by name.
     */
    @Test
    fun lib15_albumListPagesListTheAlbums() {
        startSignedIn { star(albumId = facts.albumNamed(STAR_ALBUM).id) }
        HomeRobot().waitForLoaded()
        refreshHome()
        Ui.until("the starred albums to show content", Ui.SCREEN_TIMEOUT_MS) {
            HomeParts.scrollTo(HomePart.STARRED_ALBUMS)
            HomeParts.shows(HomePart.STARRED_ALBUMS) == SectionShows.CONTENT
        }

        HomeParts.seeAll(HomePart.RECENTLY_ADDED)
        Ui.await("the recently added list", Ui.id("album_list_recycler_view"))
        val rows = Ui.textsOf(Ui.id("album_title_text_view"))
        assertTrue("the recently added list shows no album", rows.isNotEmpty())
        step("recently added")
        Ui.back()
        HomeRobot().waitForLoaded()

        HomeParts.seeAll(HomePart.STARRED_ALBUMS)
        Ui.await("the starred albums list", Ui.id("album_list_recycler_view"))
        Ui.scrollTo("the starred album", Ui.id("album_list_recycler_view"), Ui.id("album_title_text_view", STAR_ALBUM))
        val sort = Ui.id("album_list_sort_image_view")
        Ui.tap("the sort button", sort)
        Ui.tap("the sort entry Name", By.clazz("android.widget.TextView").text(Ui.string(R.string.menu_sort_name)))
        Ui.until("the sort button to say Name") { Ui.textOf("the sort button", sort) == Ui.string(R.string.menu_sort_name) }
        val names = Ui.textsOf(Ui.id("album_title_text_view"))
        assertEquals("the starred albums sorted by name", names.sorted(), names)
        step("starred")
    }

    /**
     * TC-LIB-16-E: Go to artist (from a track of the album page) and Go to album (from a song of the search
     * results) open the artist's and the album's pages.
     */
    @Test
    fun lib16_goToAlbumAndGoToArtistOpenTheirPages() {
        startSignedIn()
        val library = LibraryRobot().open()
        val album = LibraryNav.openAlbum(HARBOUR_ALBUM)

        // Go to artist, from the song's menu.
        Pages.scrollTo("the track $SLACK_WATER", Ui.id("song_recycler_view"), Ui.id("search_result_song_title_text_view", SLACK_WATER)).longClick()
        Ui.tap("Go to artist", Ui.id("go_to_artist_text_view"))
        ArtistRobot().waitForLoaded().waitForAlbum(HARBOUR_ALBUM)
        step("go to artist")
        Ui.back()
        album.waitForLoaded(HARBOUR_ALBUM)
        assertNotNull(library)

        // Go to album, from a song found by the search.
        val search = SearchRobot().open().submit(SLACK_WATER).waitForTrack(SLACK_WATER)
        Ui.device.findObject(Ui.id("search_result_song_title_text_view", SLACK_WATER)).longClick()
        Ui.tap("Go to album", Ui.id("go_to_album_text_view"))
        AlbumRobot().waitForLoaded(HARBOUR_ALBUM)
        search.isShown()
        step("go to album")
    }

    private fun openFolderIndex(folderName: String) {
        val library = LibraryRobot().open()
        tapScrolled("the music folder $folderName", libraryPage, Ui.id("music_folder_title_text_view", folderName))
        Ui.await("the folder index", Ui.id("index_recycler_view"))
        assertNotNull(library)
    }

    /** The entries `getIndexes` lists for a folder and the songs it lists at the root, as the app reads them. */
    private fun indexOf(folderId: String): Pair<List<com.gesaracino.cithara.subsonic.models.Artist>, List<String>> {
        val indexes = facts.ok("getIndexes", App.getSubsonicClientInstance(false).browsingClient.getIndexes(folderId, null)).indexes
        val entries = indexes?.indices.orEmpty().flatMap { it.artists.orEmpty() }
        val rootSongs = indexes?.children.orEmpty().filter { !it.isDir }.mapNotNull { it.title }
        return entries to rootSongs
    }

    /**
     * TC-LIB-17-E: the Music folders section lists the server's folders and a folder opens its index: the
     * entries `getIndexes` lists, by name.
     */
    @Test
    fun lib17_musicFoldersOpenTheirIndex() {
        startSignedIn()
        val folders = facts.musicFolders().filter { !it.id.isNullOrBlank() && !it.name.isNullOrBlank() }
        assertTrue("the server lists no music folder", folders.isNotEmpty())

        for (folder in folders) {
            val (entries, _) = indexOf(folder.id!!)
            measure("music folder: ${entries.size} entries")
            openFolderIndex(folder.name!!)
            if (entries.isNotEmpty()) {
                val shown = Pages.collectTexts(Ui.id("index_recycler_view"), Ui.id("music_index_title_text_view"))
                assertEquals("the index of folder ${folder.name}", entries.mapNotNull { it.name }.toSet(), shown.toSet())
            }
            Ui.back()
            LibraryRobot().waitForLoaded()
        }
    }

    /**
     * TC-LIB-17-E, TC-LIB-18-E (F-20, fixed by LIB-002): a song stored directly in the library root is listed on the
     * folder's index page where the server sends it under `child` (LMS, Nextcloud Music, Ampache).
     */
    @Test
    fun lib17_aSongAtTheRootOfTheLibraryIsListedInTheFolderIndex() {
        if (serverName !in Findings.ROOT_SONGS_IN_INDEX) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "$serverDisplay lists only folders in its folder index: the song in the library root is reached through its album")
        }
        startSignedIn(withPlayer = true)
        val folder = facts.musicFolders().first { folder -> indexOf(folder.id!!).second.contains(ROOT_SONG) }
        openFolderIndex(folder.name!!)

        val row = Ui.id("music_directory_title_text_view", ROOT_SONG)
        tapScrolled("the root song", Ui.id("index_recycler_view"), row)

        val (_, queue) = playingQueue()
        assertEquals("the root song plays", ROOT_SONG, queue.current?.title)
    }

    /** The id and name of the entry called [name] in the index of any music folder: where the folder walk starts. */
    private fun folderEntry(name: String): Triple<String, String, String> {
        for (folder in facts.musicFolders()) {
            val entry = indexOf(folder.id!!).first.firstOrNull { it.name == name } ?: continue
            return Triple(folder.name!!, entry.id!!, entry.name!!)
        }
        throw AssertionError("no music folder lists an entry '$name'")
    }

    private fun directoryChildren(id: String) =
        facts.ok("getMusicDirectory", App.getSubsonicClientInstance(false).browsingClient.getMusicDirectory(id)).directory

    /**
     * TC-LIB-18-E: from a folder's index into an artist's directory, into an album's directory, and a file
     * plays: directories first, the page titled with the directory's name, the files of the folder queued.
     */
    @Test
    fun lib18_directoryPagesBrowseDownToAFile() {
        startSignedIn(withPlayer = true)
        val (folderName, entryId, entryName) = folderEntry(ARTIST_LUMEN)
        val top = directoryChildren(entryId)!!
        val albumDirectory = top.children.orEmpty().first { it.title == HARBOUR_ALBUM }
        val files = directoryChildren(albumDirectory.id)!!.children.orEmpty().filter { !it.isDir }.mapNotNull { it.title }

        openFolderIndex(folderName)
        val entry = Ui.id("music_index_title_text_view", entryName)
        tapScrolled("the entry $entryName", Ui.id("index_recycler_view"), entry)
        awaitPageTitle(top.name ?: entryName)
        val directories = Ui.textsOf(Ui.id("music_directory_title_text_view"))
        assertTrue("the artist's directory does not list $HARBOUR_ALBUM first among its albums: $directories", directories.firstOrNull() in top.children.orEmpty().filter { it.isDir }.mapNotNull { it.title })
        step("artist directory")

        Ui.tap("the album directory", Ui.id("music_directory_title_text_view", HARBOUR_ALBUM))
        Ui.until("the album directory to list its files") { Ui.isShown(Ui.id("music_directory_title_text_view", SLACK_WATER)) }
        val shown = Ui.textsOf(Ui.id("music_directory_title_text_view"))
        assertEquals("the files of the album directory", files.toSet(), shown.toSet())
        step("album directory")

        Ui.tap("the file $SLACK_WATER", Ui.id("music_directory_title_text_view", SLACK_WATER))
        val (_, queue) = playingQueue()
        assertEquals("the file that was tapped plays", SLACK_WATER, queue.current?.title)
        assertEquals("the files of the folder are queued", files.toSet(), queue.titles.filterNotNull().toSet())
    }

    /**
     * TC-LIB-19-E: the Play button of a folder row collects every song below the folder, recursively, and plays
     * them from the first.
     */
    @Test
    fun lib19_playingAFolderQueuesEverySongBelowIt() {
        startSignedIn(withPlayer = true)
        val (folderName, entryId, entryName) = folderEntry(ARTIST_LUMEN)
        val expected = facts.songsBelow(entryId)
        assertTrue("the walk finds the artist's songs", expected.size >= 11)

        openFolderIndex(folderName)
        val title = Ui.id("music_index_title_text_view", entryName)
        Ui.scrollTo("the entry $entryName", Ui.id("index_recycler_view"), title)
        val play = Ui.device.findObject(title).parent.findObject(By.res(Ui.packageName, "music_index_play_button"))
            ?: Ui.fail("the folder row has no Play button")
        play.click()

        val (_, queue) = playingQueue()
        assertEquals("songs in the queue", expected.size, queue.items.size)
        assertEquals("the queue holds the songs below the folder", expected.map { it.id }.toSet(), queue.items.map { it.mediaId }.toSet())
        assertEquals("a song is queued twice", queue.items.size, queue.items.map { it.mediaId }.toSet().size)
    }

    /**
     * TC-LIB-20-E: Download in a directory with files downloads the files of that folder (not the folders
     * below it) and they appear on the Downloads tab.
     */
    @Test
    fun lib20_downloadingAFolderDownloadsItsFiles() {
        startSignedIn()
        val (folderName, entryId, entryName) = folderEntry(ARTIST_LUMEN)
        val lyricsDirectory = directoryChildren(entryId)!!.children.orEmpty().first { it.title == LYRICS_ALBUM }
        val files = directoryChildren(lyricsDirectory.id)!!.children.orEmpty().filter { !it.isDir }.mapNotNull { it.title }
        assertEquals("files of $LYRICS_ALBUM", LYRICS_SONGS.toSet(), files.toSet())

        openFolderIndex(folderName)
        val entry = Ui.id("music_index_title_text_view", entryName)
        tapScrolled("the entry $entryName", Ui.id("index_recycler_view"), entry)
        Ui.tap("the album directory", Ui.id("music_directory_title_text_view", LYRICS_ALBUM))
        Ui.until("the album directory to list its files") { Ui.isShown(Ui.id("music_directory_title_text_view", LYRICS_SONGS.first())) }

        Ui.tap("the overflow menu", By.desc(java.util.regex.Pattern.compile("(?i)more options")))
        Ui.tap("Download", By.text(Ui.string(R.string.menu_download_all_button)))
        Ui.tap("the download dialog's Download button", By.res("android", "button1"))
        step("requested")

        val downloads = DownloadsRobot().open()
        Ui.until("the downloaded files to show on the Downloads tab", DOWNLOAD_MS) {
            val titles = Ui.textsOf(Ui.id("downloaded_item_title_text_view"))
            titles.containsAll(LYRICS_SONGS) || titles.contains(LYRICS_ALBUM)
        }
        assertTrue("the Downloads tab is empty", !downloads.isEmpty())
    }

    /**
     * TC-LIB-21-E: the library chosen from the toolbar line. On a server with several libraries (Nextcloud
     * Music has two) the popup lists "All libraries" and one entry per library, and choosing one narrows the album
     * catalogue to that library's albums.
     */
    @Test
    fun lib21_theActiveLibraryIsChosenFromTheToolbar() {
        startSignedIn()
        val folders = facts.musicFolders().filter { !it.id.isNullOrBlank() && !it.name.isNullOrBlank() }
        if (folders.size < 2) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "$serverDisplay has ${folders.size} music folder: the toolbar offers no choice of library")
        }
        val folder = folders.first()
        val inFolder = facts.albums(folder.id).size
        val inAll = facts.albums().size
        measure("albums: all libraries $inAll, library 1 $inFolder")

        HomeRobot().waitForLoaded()
        val line = Ui.id("toolbar_music_library_text_view")
        undoLater("all libraries") { Preferences.setActiveMusicFolderId(Preferences.MUSIC_FOLDER_ALL) }
        Ui.tap("the library line", line)
        Ui.tap("the library ${folder.name}", By.text(folder.name!!))
        Ui.until("the library line to name the chosen library") { Ui.textOf("the library line", line) == folder.name }

        openAlbumCatalogue()
        assertEquals("albums in the chosen library", inFolder, albumCatalogue.waitForCount())
        Ui.back()
        Ui.tap("the library line", line)
        Ui.tap("All libraries", By.text(Ui.string(R.string.settings_music_library_all)))
        LibraryNav.openAlbumCatalogue()
        Ui.until("the catalogue to count every album again") { albumCatalogue.count() == inAll }
    }

    /**
     * TC-LIB-22-E: asset links. A `cithara://asset/...` link opens the album page, the artist page, the genre page
     * and the year page; a long press on the album page's artist name copies the artist's link.
     */
    @Test
    fun lib22_assetLinksOpenTheirPages() {
        startSignedIn()
        val album = facts.albumNamed(ORCHARD_ALBUM)
        val artist = facts.artistNamed(ARTIST_LUMEN)
        val context = instrumentation.targetContext

        // The link arrives as a VIEW intent of another app would: the running app (singleTop) gets it in onNewIntent.
        fun open(link: String?) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(checkNotNull(link) { "no asset link" }))
                .setPackage(context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        open(AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ALBUM, album.id))
        AlbumRobot().waitForLoaded(ORCHARD_ALBUM)
        step("album link")

        open(AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ARTIST, artist.id))
        ArtistRobot().waitForLoaded().waitForAlbum(HARBOUR_ALBUM)
        step("artist link")

        open(AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_GENRE, "Jazz"))
        Ui.await("the genre page", Ui.id("song_list_recycler_view"))
        awaitPageTitle("Jazz")
        step("genre link")

        open(AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_YEAR, "1965"))
        awaitPageTitle(Ui.string(R.string.song_list_page_year, 1965))
        step("year link")

        // Copy a link: a long press on the artist line of the album page.
        open(AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ALBUM, album.id))
        AlbumRobot().waitForLoaded(ORCHARD_ALBUM)
        Ui.await("the artist line", Ui.id("album_artist_label")).longClick()
        val copied = AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ARTIST, album.artistId)
        Ui.until("the artist's link to be on the clipboard") { clipboardText(context) == copied }
        step("copied link")
    }

    private fun clipboardText(context: Context): String? {
        var text: String? = null
        instrumentation.runOnMainSync {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            text = manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        }
        return text
    }

    /**
     * TC-LIB-23-E: the browsing screens with the server unreachable. After the albums and an album page were
     * loaded, the app's address is pointed at a port nobody listens on: the catalogue keeps its albums and says it
     * could not refresh, the album page opens from the saved copy, and Home does not go blank.
     */
    @Test
    @OfflineSuite
    fun lib23_browsingScreensKeepWhatWasLoadedWhenTheServerIsUnreachable() {
        startSignedIn()
        val albums = facts.albums()
        val library = LibraryRobot().open()
        LibraryNav.openAlbumCatalogue()
        assertEquals("albums in the catalogue", albums.size, albumCatalogue.waitForCount())
        val album = Ui.id("album_name_label", DUO_ALBUM)
        tapScrolled("the album $DUO_ALBUM", Ui.id("album_catalogue_recycler_view"), album)
        AlbumRobot().waitForLoaded(DUO_ALBUM)
        Ui.back()
        Ui.await("the album catalogue", Ui.id("album_catalogue_recycler_view"))
        step("loaded")

        // The server goes away: the address points at a closed port on the same host.
        // The screens ask through the session client (the address in the preferences); the library's sync asks
        // through the address of the server's row: both are moved.
        val address = Preferences.getServer()
        val row = checkNotNull(provisioning.server) { "no server is provisioned" }
        undoLater("the server address") {
            AppDatabase.getInstance().serverDao().insert(row)
            Preferences.setServer(address)
            App.getSubsonicClientInstance(true)
        }
        AppDatabase.getInstance().serverDao().insert(row.copy(address = UNREACHABLE_ADDRESS))
        Preferences.setServer(UNREACHABLE_ADDRESS)
        App.getSubsonicClientInstance(true)

        // Pull to refresh: the albums stay. (Out of offline mode the list says "Couldn't update"; once the app finds
        // the server unreachable it is in offline mode and the line is left to the offline indicator of the toolbar.)
        Pages.toTop(Ui.id("album_catalogue_recycler_view"))
        Pages.pullToRefresh(Ui.id("album_catalogue_recycler_view"))
        Thread.sleep(3_000)
        assertEquals("albums after the failed refresh", albums.size, albumCatalogue.count())
        assertTrue("the catalogue lost its rows", Ui.isShown(Ui.id("album_name_label")))
        step("catalogue")

        // The album page opens from the saved copy.
        tapScrolled("the album $DUO_ALBUM", Ui.id("album_catalogue_recycler_view"), album)
        val page = AlbumRobot().waitForLoaded(DUO_ALBUM)
        assertEquals("the saved tracks of the album", DUO_SONGS, page.visibleTrackTitles())
        Ui.back()
        step("album page")

        // Home does not go blank: its sections show a list or a notice, and the page is there.
        Ui.back()
        library.waitForLoaded()
        HomeRobot().open()
        val shown = HomeParts.settled(HomePart.RECENTLY_ADDED)
        assertTrue("Recently added shows $shown with the server unreachable", shown != SectionShows.ABSENT && shown != SectionShows.LOADING)
        Pages.toTop(homePage, HOME_TOP)
        // Whether the app has found the server unreachable (the offline indicator of the toolbar) depends on the
        // probe's timing: it is measured, not asserted; what the case asserts is that nothing went blank.
        val offlineChip = Ui.appears(Ui.id("toolbar_offline_chip"), 30_000L)
        measure("the toolbar's offline indicator after 30 s with the server unreachable: $offlineChip")
        step("home")
    }

    // ==== SRCH ===================================================================================

    private fun typeInSearchField(text: String) {
        SearchRobot().open()
        val field = Ui.id("open_search_view_edit_text")
        if (!Ui.appears(field)) Ui.tap("the search bar", Ui.id("search_bar"))
        Ui.type("the search field", field, text)
    }

    private fun suggestionTitles(): List<String> = Ui.textsOf(Ui.id("search_suggestion_title"))

    /**
     * TC-SRCH-02-E: suggestions while typing. One character asks for more; two characters bring the matching
     * artists, albums and songs (at most five of each); a later word of a name finds it.
     */
    @Test
    fun srch02_suggestionsShowWhileTyping() {
        skipWhereOpen(Findings.F27_LATER_WORD, "F-27", "srch02_suggestionsShowWhileTypingOnAServerThatMatchesTheStartOfANameOnly")
        startSignedIn()
        checkSuggestions(laterWord = true)
    }

    /** F-27 twin of [srch02_suggestionsShowWhileTyping]: Ampache matches the start of a name only, so a later word finds nothing. */
    @OpenFinding("F-27")
    @Test
    fun srch02_suggestionsShowWhileTypingOnAServerThatMatchesTheStartOfANameOnly() {
        runOnlyWhereOpen(Findings.F27_LATER_WORD, "F-27")
        startSignedIn()
        checkSuggestions(laterWord = true)
    }

    private fun checkSuggestions(laterWord: Boolean) {
        HomeRobot().waitForLoaded()
        typeInSearchField("H")
        Ui.await("the too short message", By.text(Ui.string(R.string.search_suggestion_too_short)), Ui.SCREEN_TIMEOUT_MS)

        // Two characters: the matching items, by type.
        Ui.type("the search field", Ui.id("open_search_view_edit_text"), "Harbour")
        Ui.await("the suggestion for the album", Ui.id("search_suggestion_title", HARBOUR_ALBUM))
        assertTrue("no suggestion offers all results", Ui.isShown(By.text(Ui.string(R.string.search_suggestion_see_all, "Harbour"))))
        step("harbour")

        // At most five songs for a query that matches six hundred.
        Ui.type("the search field", Ui.id("open_search_view_edit_text"), "Tick")
        Ui.await("the suggestions for Tick", By.text(Ui.string(R.string.search_suggestion_see_all, "Tick")))
        val songRows = Ui.textsOf(Ui.id("search_suggestion_subtitle")).count { it.startsWith(Ui.string(R.string.search_suggestion_song)) }
        assertTrue("suggestions of songs for 'Tick': $songRows", songRows in 1..5)
        step("tick")

        if (laterWord) {
            Ui.type("the search field", Ui.id("open_search_view_edit_text"), "Nocturne")
            Ui.await("the album found by a later word", Ui.id("search_suggestion_title", "Café Nocturne"))
        }
    }

    /**
     * TC-SRCH-02-E, TC-SRCH-03-E (F-27): names with accents, Cyrillic and Japanese typed as tagged are suggested.
     */
    @Test
    fun srch02_namesInOtherScriptsAreSuggestedByTheirFullText() {
        skipWhereOpen(Findings.F27_UNICODE, "F-27", "srch02_namesInOtherScriptsAreSuggestedByTheirFullTextOnAServerThatTransliterates")
        checkUnicodeSuggestions()
    }

    /** F-27 twin: Gonic keeps a transliterated form, so the title as tagged is not found. */
    @OpenFinding("F-27")
    @Test
    fun srch02_namesInOtherScriptsAreSuggestedByTheirFullTextOnAServerThatTransliterates() {
        runOnlyWhereOpen(Findings.F27_UNICODE, "F-27")
        checkUnicodeSuggestions()
    }

    private fun checkUnicodeSuggestions() {
        startSignedIn()
        HomeRobot().waitForLoaded()
        typeInSearchField("Café Nocturne")
        for (name in listOf("Café Nocturne", "Été à Montréal", "Тихие Огни", "Первый снег", "夜明けの地図", "星屑ラジオ")) {
            Ui.type("the search field", Ui.id("open_search_view_edit_text"), name)
            Ui.await("the suggestion for a name in another script", Ui.id("search_suggestion_title", name))
        }
    }

    /**
     * TC-SRCH-03-E: the results page. The query is submitted, the top result and the sections show, the chips
     * filter the sections, and names with reserved characters (`&`, `+`, `#`, `%`) are found by their full text.
     */
    @Test
    fun srch03_resultsPageShowsTheSectionsAndFiltersThem() {
        startSignedIn()
        HomeRobot().waitForLoaded()
        val search = SearchRobot().open().submit(HARBOUR_ALBUM)

        // The top result is the album named like the query; the album and the song of that name are in their sections.
        Ui.await("the top result", Ui.id("search_top_result_title", HARBOUR_ALBUM))
        search.waitForAlbum(HARBOUR_ALBUM).waitForTrack(HARBOUR_ALBUM)
        step("sections")

        // Chips: Songs shows songs only, Albums albums only, Artists none of them for this query.
        search.selectFilter(SearchFilterChip.SONGS)
        Ui.until("the Songs chip to hide the albums") { !Ui.isShown(Ui.id("album_title_text_view", HARBOUR_ALBUM)) }
        assertTrue("the song is not listed under Songs", Ui.isShown(Ui.id("search_result_song_title_text_view", HARBOUR_ALBUM)))
        search.selectFilter(SearchFilterChip.ALBUMS)
        Ui.until("the Albums chip to hide the songs") { !Ui.isShown(Ui.id("search_result_song_title_text_view", HARBOUR_ALBUM)) }
        assertTrue("the album is not listed under Albums", Ui.isShown(Ui.id("album_title_text_view", HARBOUR_ALBUM)))
        search.selectFilter(SearchFilterChip.ALL)
        step("chips")

        // Reserved characters, typed in full.
        for ((query, kind) in listOf(
            "Salt & Pepper" to "song", "Two + Two = Five" to "song", "Track #9 (Reprise)" to "song", "100% Sure" to "song",
            "Sparks & Embers + Ashes #3 (100% Live)" to "album", "Dust & Echoes" to "artist",
        )) {
            val results = search.submit(query)
            when (kind) {
                "song" -> results.waitForTrack(query)
                "album" -> results.waitForAlbum(query)
                else -> results.waitForArtist(query)
            }
        }
        step("reserved characters")

        // A query nothing matches says so.
        search.submit("Zzzz Qqqq Xxxx", orEnter = true).waitForNoResults()
    }

    private fun checkUnicodeResults() {
        startSignedIn()
        HomeRobot().waitForLoaded()
        val search = SearchRobot().open()
        for ((query, kind) in listOf(
            "Été à Montréal" to "song", "Señorita del Mañana" to "song", "Café Nocturne" to "album", "Renée Caillaux" to "artist",
            "Тихие Огни" to "album", "Северный Ветер" to "artist", "始発電車" to "song", "星屑ラジオ" to "artist",
        )) {
            val results = search.submit(query)
            when (kind) {
                "song" -> results.waitForTrack(query)
                "album" -> results.waitForAlbum(query)
                else -> results.waitForArtist(query)
            }
        }
    }

    /** TC-SRCH-03-E: names in other scripts, typed as tagged, are on the results page. */
    @Test
    fun srch03_namesInOtherScriptsAreFoundByTheirFullText() {
        skipWhereOpen(Findings.F27_UNICODE, "F-27", "srch03_namesInOtherScriptsAreFoundByTheirFullTextOnAServerThatTransliterates")
        checkUnicodeResults()
    }

    /** F-27 twin of [srch03_namesInOtherScriptsAreFoundByTheirFullText]. */
    @OpenFinding("F-27")
    @Test
    fun srch03_namesInOtherScriptsAreFoundByTheirFullTextOnAServerThatTransliterates() {
        runOnlyWhereOpen(Findings.F27_UNICODE, "F-27")
        checkUnicodeResults()
    }

    /** TC-SRCH-03-E (F-27): the name of an artist finds the artist's songs on servers that match songs on their artist too. */
    @Test
    fun srch03_theNameOfAnArtistFindsTheArtistsSongs() {
        skipWhereOpen(Findings.F27_SONGS_BY_ARTIST, "F-27", "srch03_theNameOfAnArtistFindsTheArtistsSongsOnAServerThatMatchesTitlesOnly")
        checkArtistNameFindsSongs()
    }

    /** F-27 twin: LMS, Gonic and Ampache match songs on the title only. */
    @OpenFinding("F-27")
    @Test
    fun srch03_theNameOfAnArtistFindsTheArtistsSongsOnAServerThatMatchesTitlesOnly() {
        runOnlyWhereOpen(Findings.F27_SONGS_BY_ARTIST, "F-27")
        checkArtistNameFindsSongs()
    }

    private fun checkArtistNameFindsSongs() {
        startSignedIn()
        HomeRobot().waitForLoaded()
        val results = SearchRobot().open().submit("Fenwick Lane")
        results.waitForArtist("Fenwick Lane")
        for (title in listOf("Beach Radio", "Neon Parking Lot")) results.waitForTrack(title)
    }

    /**
     * TC-SRCH-04-E: a result opens: the artist page, the album page, a song plays with the songs found as its
     * queue, and a playlist (created for the case) opens its page.
     */
    @Test
    fun srch04_resultsOpenTheirPagesAndPlay() {
        startSignedIn(withPlayer = true)
        val client = App.getSubsonicClientInstance(false)
        val playlistName = "$runId-playlist"
        val song = facts.songNamed(HARBOUR_ALBUM, SLACK_WATER)
        val created = facts.ok("createPlaylist", client.playlistClient.createPlaylist(null, playlistName, arrayListOf(song.id))).playlist?.id
        undoLater("deletePlaylist") {
            val id = created ?: facts.playlistNames().let { null }
            if (id != null) client.playlistClient.deletePlaylist(id).execute()
        }
        // The playlists are matched locally in the cache that the Library tab fills.
        LibraryRobot().open()
        Ui.scrollTo("the Playlists section", libraryPage, Ui.id("library_playlist_sector"))
        val search = SearchRobot().open()

        // An album.
        search.submit(HARBOUR_ALBUM).openAlbum(HARBOUR_ALBUM)
        Ui.back()
        step("album")
        // An artist.
        search.submit(ARTIST_LUMEN).openArtist(ARTIST_LUMEN)
        Ui.back()
        step("artist")
        // A playlist.
        search.submit(playlistName).selectFilter(SearchFilterChip.PLAYLISTS).openPlaylist(playlistName)
        Ui.back()
        step("playlist")
        // A song: it plays, the queue is the songs found.
        search.submit(SLACK_WATER).playTrack(SLACK_WATER)
        val (_, queue) = playingQueue(song.id)
        assertEquals("the song that was tapped plays", SLACK_WATER, queue.current?.title)
        assertTrue("the tapped song is not in the queue", SLACK_WATER in queue.titles)
        step("song")
    }

    /**
     * TC-SRCH-05-E: the top result's Play. An album plays in order; an artist plays a shuffled selection of its
     * songs.
     */
    @Test
    fun srch05_theTopResultPlays() {
        startSignedIn(withPlayer = true)
        HomeRobot().waitForLoaded()
        val search = SearchRobot().open()

        // The album named like the query is the top result; Play plays its tracks in order.
        search.submit(DUO_ALBUM)
        Ui.await("the top result", Ui.id("search_top_result_title", DUO_ALBUM))
        Ui.tap("Play on the top result", Ui.id("search_top_result_play"))
        val (_, albumQueue) = playingQueue()
        assertEquals("the album plays in album order", DUO_SONGS, albumQueue.titles)
        step("album")

        // The artist: its songs, shuffled.
        val own = artistSongsInPlayOrder(facts.artistNamed(ARTIST_LUMEN)).all
        search.submit(ARTIST_LUMEN)
        Ui.await("the top result", Ui.id("search_top_result_title", ARTIST_LUMEN))
        Ui.tap("Play on the top result", Ui.id("search_top_result_play"))
        Ui.until("the queue to be the artist's songs") { QueueReader.read().titles.filterNotNull().toSet() == own.toSet() }
        val (_, artistQueue) = playingQueue()
        assertEquals("songs in the artist's queue", own.size, artistQueue.items.size)
        step("artist")
    }

    /**
     * TC-SRCH-06-E: Play all on the Songs chip collects every song that matches, in pages, and plays them. 'Tick'
     * matches the dataset's 600 one-second tracks.
     */
    @Test
    fun srch06_playAllPlaysEverySongOfTheSearch() {
        startSignedIn(withPlayer = true)
        val client = App.getSubsonicClientInstance(false)
        // What the app's paging collects: pages of 1000 from offset 0, stopping after a page of fewer.
        var expected = 0
        while (true) {
            val page = facts.ok("search3", client.searchingClient.search3("Tick", 1000, expected, 0, 0, 0, 0)).searchResult3?.songs.orEmpty()
            expected += page.size
            if (page.size < 1000) break
        }
        measure("search3 Tick: $expected songs through the pages")
        assertTrue("the server finds fewer than a hundred songs for Tick", expected >= 100)

        HomeRobot().waitForLoaded()
        SearchRobot().open().submit("Tick").selectFilter(SearchFilterChip.SONGS)
        Ui.tap("Play all", Ui.id("search_play_all"))

        val (_, queue) = playingQueue()
        assertEquals("songs in the Play all queue", expected, queue.items.size)
        assertEquals("a song is queued twice", queue.items.size, queue.items.map { it.mediaId }.toSet().size)
    }

    private companion object {
        // The dataset (tools/api-compat/dataset/spec.yaml): the same names on every server.
        const val DUO_ALBUM = "Two Windows"
        val DUO_SONGS = listOf("Open Shutters", "Her Side of the Glass", "His Side of the Glass", "Curtains Drawn")
        const val HARBOUR_ALBUM = "Harbour Lights"
        val HARBOUR_SONGS = listOf("Foghorn Overture", "Salt on the Rail", "Gulls Over Pier Nine", "Lanterns on the Quay", "Slack Water", "Harbour Lights")
        const val SLACK_WATER = "Slack Water"
        const val ARTIST_LUMEN = "Lumen Fields"
        const val ARTIST_ACCENTS = "Renée Caillaux"
        const val LYRICS_ALBUM = "Words Without Music"
        val LYRICS_SONGS = listOf("Embedded Verse", "Timed Chorus", "Plain Page", "Both Ways", "Silent Page")
        const val COMPILATION_ALBUM = "Summer Tape"
        val COMPILATION_SONGS = listOf("Beach Radio", "Sunburn Sunday", "Ferry to Nowhere", "Lemonade Static")
        const val ORCHARD_ALBUM = "Orchard Suite"
        val ORCHARD_SONGS = listOf("Thaw", "First Blossom", "Rain Over Pruned Boughs", "Windfall", "Harvest Table", "Last Leaves")
        val JAZZ_SONGS = setOf("Open Shutters", "Her Side of the Glass", "His Side of the Glass", "Curtains Drawn", "Été à Montréal", "Señorita del Mañana", "Ångström Waltz")
        val SOUL_SONGS = setOf("Closing Shift", "Taxi Rank Blues", "Smørrebrød Blues", "Señorita del Mañana")
        const val ROOT_SONG = "Lone Single"

        // What the cases star or bookmark: dataset items that no other suite uses.
        const val MIX_ALBUM = "Words Without Music"
        const val MIX_SONG = "Plain Page"
        const val TILE_ARTIST = "Oriel Hart"
        const val STAR_ALBUM = "Long Road Home"
        const val STAR_SONG = "Short Way Home"
        const val STAR_ARTIST = "Test Pattern Orchestra"

        const val SAVED_POSITION_MS = 12_000L
        const val NOTHING_PLAYS_MS = 6_000L
        const val MIX_START_MS = 15_000L
        const val PLAY_START_MS = 45_000L
        const val DOWNLOAD_MS = 90_000L

        /** A port nobody listens on, on the host the emulator reaches the servers at: a refused connection. */
        const val UNREACHABLE_ADDRESS = "http://10.0.2.2:4699"
    }
}
