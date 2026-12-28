package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.Context
import android.os.Looper
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.databinding.FragmentAlbumCatalogueBinding
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding
import com.gesaracino.cithara.databinding.FragmentLibraryBinding
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.favorites.FavoriteMutationVersion
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.fragment.AlbumCatalogueViews
import com.gesaracino.cithara.ui.fragment.LibraryViews
import com.gesaracino.cithara.ui.fragment.PodcastTabViews
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * The pull to refresh of the Podcasts tab, the Albums screen and the Library tab (ADR-005), through their production view
 * models, repositories and HTTP client against a local server: what is asked, what the spinner and message say, and
 * what the empty places show. The only time of the pull is the main looper's clock.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PullScreensBehaviourTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-behaviour-${servers.incrementAndGet()}")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(application, R.style.AppTheme)
    private val observed = mutableListOf<Pair<LiveData<Any?>, Observer<Any?>>>()
    private val models = ViewModelStore()
    private val latches = mutableListOf<CountDownLatch>()

    @Before
    fun setUp() = server.setUp()

    @After
    fun tearDown() {
        latches.forEach { it.countDown() }
        server.otherwise = { null }
        observed.forEach { (data, observer) -> data.removeObserver(observer) }
        models.clear()
        server.tearDown()
    }

    // ---- the screens

    @Suppress("UNCHECKED_CAST")
    private fun <T> watch(data: LiveData<T>) {
        val observer = Observer<Any?> { }
        (data as LiveData<Any?>).observeForever(observer)
        observed += data to observer
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : ViewModel> held(model: T): T = ViewModelProvider(
        models,
        object : ViewModelProvider.Factory {
            override fun <V : ViewModel> create(modelClass: Class<V>): V = model as V
        },
    )[T::class.java]

    private fun podcastsUnopened(): PodcastViewModel {
        val model = held(PodcastViewModel(application))
        watch(model.channelsState); watch(model.newestState); watch(model.podcastChannels); watch(model.newestPodcastEpisodes)
        watch(model.pull.state)
        return model
    }

    private fun podcasts(): PodcastViewModel = podcastsUnopened().also { model ->
        model.loadPodcasts()
        server.awaitQuiet()
        server.forget()
    }

    private fun albumsUnopened(): AlbumCatalogueViewModel {
        val model = held(AlbumCatalogueViewModel(application))
        watch(model.getState()); watch(model.getUiState()); watch(model.getSwipeRefreshing()); watch(model.getAlbumList())
        watch(model.pull.state)
        return model
    }

    private fun albums(): AlbumCatalogueViewModel = albumsUnopened().also {
        it.loadAlbums()
        quiet()
        server.forget()
    }

    private fun libraryUnopened(): LibraryViewModel {
        val model = held(LibraryViewModel(application))
        watch(model.musicFolderState); watch(model.albumState); watch(model.artistState); watch(model.genreState)
        watch(model.playlistState); watch(model.getMusicFolders(server.owner)); watch(model.getAlbumSample(server.owner))
        watch(model.getArtistSample(server.owner)); watch(model.getGenreSample(server.owner))
        watch(model.getPlaylistSample(server.owner)); watch(model.pull.state)
        return model
    }

    private fun library(): LibraryViewModel = libraryUnopened().also {
        quiet()
        server.forget()
    }

    /** Nothing is at work any more, and the catalogue's debounce (on the main looper's clock) has passed. */
    private fun quiet() {
        server.awaitQuiet()
        after(400)
        server.awaitQuiet()
    }

    private val PullController.now: PullState get() = state.value!!

    private fun PullController.ended() {
        server.await("the pull ends") { !now.running }
        quiet()
    }

    private fun after(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun hold(): CountDownLatch = CountDownLatch(1).also { latches += it }

    /** Holds the answers of [operations] back until the latch is opened; [reply] then answers, null as usual. */
    private fun holding(vararg operations: String, reply: (String) -> MockResponse? = { null }): CountDownLatch {
        val latch = hold()
        server.otherwise = { operation ->
            if (operation.substringBefore(':') in operations) {
                latch.await(20, TimeUnit.SECONDS)
                reply(operation)
            } else {
                null
            }
        }
        return latch
    }

    private fun counted() = server.requests().groupingBy { it }.eachCount()

    /** The next value of the reconnect count: the count belongs to the process, so earlier tests have raised it. */
    private fun reconnected() = NetworkGraph.offlineMode.currentReconnects() + 1

    private fun podcastAnswers(title: String) = server.ok(
        ""","podcasts":{"channel":[{"id":"ch1","title":"$title","status":"completed"}]}""",
    )

    private fun PodcastViewModel.titles() = podcastChannels.value?.map { it.title }

    private fun assertQuiet(pull: PullController) {
        assertNull(pull.now.message)
        assertFalse(pull.now.spinner)
    }

    // ---- every outcome on both screens

    private class Case(val name: String, val open: () -> PullController, val oneRead: Map<String, Int>)

    private fun cases() = listOf(
        Case("Podcasts", { podcasts().pull }, mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1)),
        Case("Albums", { albums().pull }, mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2)),
        Case("Library", { library().pull }, LIBRARY_READ),
    )

    @Test
    fun aPullThatSucceedsSaysNothing() {
        for (case in cases()) {
            val pull = case.open()
            server.forget()

            pull.pull()
            pull.ended()

            assertEquals(case.name, case.oneRead, counted())
            assertQuiet(pull)
            assertNull(case.name, pull.now.problem)
        }
    }

    @Test
    fun aPullWithoutADeviceNetworkSaysSoAtOnceAndSendsNothing() {
        for (case in cases()) {
            server.deviceHasNetwork(true)
            val pull = case.open()
            server.deviceHasNetwork(false)
            server.forget()

            pull.pull()

            assertEquals(case.name, PullMessage.NO_CONNECTION, pull.now.message)
            assertFalse(case.name, pull.now.spinner)
            assertEquals(case.name, emptyList<String>(), server.requests())
        }
    }

    @Test
    fun aServerThatRefusesTheConnectionIsSaidToBeOutOfReachAtOnce() {
        val pulls = cases().map { it.name to it.open() }
        server.refuseConnections()

        for ((name, pull) in pulls) {
            pull.pull()
            pull.ended()

            assertEquals(name, PullMessage.UNREACHABLE, pull.now.message)
        }
    }

    @Test
    fun aServerThatGivesNoAnswerIsNotCalledOffline() {
        for (case in cases()) {
            server.serverAnswers = true
            val pull = case.open()
            server.serverAnswers = false

            pull.pull()
            pull.ended()

            assertEquals(case.name, PullMessage.NO_ANSWER, pull.now.message)
        }
    }

    @Test
    fun anAnswerThatIsAnErrorIsNotASuccess() {
        val errors = listOf(
            { MockResponse.Builder().code(500).build() },
            { server.ok("").newBuilder().body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0}}}""").build() },
        )
        for (error in errors) {
            server.otherwise = { null }
            models.clear()
            val podcasts = podcasts()
            val albums = albums()
            server.otherwise = { error() }

            podcasts.pull.pull()
            podcasts.pull.ended()
            albums.pull.pull()
            albums.pull.ended()
            val library = library()
            server.otherwise = { error() }
            library.pull.pull()
            library.pull.ended()
            assertEquals(PullMessage.FAILED, library.pull.now.message)

            // The server answered: every screen has its message, also the one whose sections say it too.
            assertEquals(PullMessage.FAILED, albums.pull.now.message)
            assertEquals(PullMessage.FAILED, podcasts.pull.now.message)
            assertEquals(PullMessage.FAILED, podcasts.pull.now.problem)
            assertTrue(podcasts.pull.ends.values.all { it == PullEnd.NoList })
        }
    }

    @Test
    fun aLibraryThatIsBeingScannedIsNotASuccess() {
        val albums = albums()
        server.otherwise = { if (it == "getScanStatus") server.ok(""","scanStatus":{"scanning":true}""") else null }

        albums.pull.pull()
        albums.pull.ended()

        assertEquals(PullMessage.LIBRARY_BUSY, albums.pull.now.message)
        assertEquals(mapOf("albums" to PullEnd.Incomplete), albums.pull.ends)
    }

    @Test
    fun aForcedPullIsAskedAfterASuccessAndAfterAFailureWhateverThePolicyWouldSkip() {
        server.serverAnswers = false
        val albums = albums()
        server.serverAnswers = true
        for (round in 1..2) {
            server.forget()

            albums.pull.pull()
            albums.pull.ended()

            assertEquals("round $round", mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2), counted())
            assertEquals(mapOf("albums" to PullEnd.Success), albums.pull.ends)
        }
    }

    // ---- a slow server

    @Test
    fun aSlowServerIsNeitherCutOffNorCalledOfflineAndItsAnswerIsApplied() {
        val podcasts = podcasts()
        val latch = holding("getPodcasts", "getNewestPodcasts") { if (it == "getPodcasts") podcastAnswers("new") else null }

        podcasts.pull.pull()
        server.await("both requests arrive") { server.requests().size == 2 }
        after(2_000)
        assertTrue(podcasts.pull.now.spinner)
        assertFalse(podcasts.pull.now.slow)
        after(1_000)
        assertFalse(podcasts.pull.now.spinner)
        assertNull("nothing is said while it runs", podcasts.pull.now.message)
        assertTrue(podcasts.pull.now.slow)
        assertTrue(podcasts.pull.now.running)
        after(15_000)

        latch.countDown()
        podcasts.pull.ended()

        assertEquals(listOf("new"), podcasts.titles())
        assertEquals("nothing was cancelled or sent again", mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1), counted())
        assertQuiet(podcasts.pull)
    }

    @Test
    fun aSlowPullThatFailsSaysItOnceWhenItEnds() {
        val albums = albums()
        val latch = holding("getAlbumList2") { server.dropped() }

        albums.pull.pull()
        after(3_000)
        assertNull(albums.pull.now.message)
        latch.countDown()
        albums.pull.ended()

        assertEquals(PullMessage.NO_ANSWER, albums.pull.now.message)
        albums.pull.messageShown()
        assertQuiet(albums.pull)
    }

    // ---- one spinner from the gesture to the end

    /** What the Albums spinner is told from now on. */
    @Suppress("UNCHECKED_CAST")
    private fun spinnerOf(albums: AlbumCatalogueViewModel): List<Boolean> {
        val told = mutableListOf<Boolean>()
        val observer = Observer<Any?> { told += it as Boolean }
        val data = albums.getSwipeRefreshing() as LiveData<Any?>
        data.observeForever(observer)
        observed += data to observer
        told.clear()
        return told
    }

    /** On until it stops, and not on again. */
    private fun assertOneSpinner(told: List<Boolean>) {
        assertEquals(told.toString(), true, told.firstOrNull())
        assertEquals(told.toString(), false, told.last())
        assertTrue(told.toString(), told.dropWhile { it }.none { it })
    }

    /** A pass of the library's own, which no screen asked for. */
    private fun automaticPass() {
        AppCoroutines.applicationScope.launch(Dispatchers.IO) { LibraryGraph.albumRepository.refreshCatalogue(force = true) }
    }

    @Test
    fun theAlbumsSpinnerIsOnFromThePullUntilItsEnd() {
        val albums = albums()
        val told = spinnerOf(albums)

        albums.pull.pull()
        albums.pull.ended()

        assertOneSpinner(told)
    }

    @Test
    fun anAutomaticPassThatRunsDoesNotTakeTheAlbumsSpinnerAway() {
        val albums = albums()
        server.await("the saved albums show") { albums.getAlbumList().value?.isNotEmpty() == true }
        val latch = holding("getAlbumList2")
        automaticPass()
        server.awaitHeld()
        after(400) // the catalogue's debounce
        server.await("the pass shows its spinner") { albums.getSwipeRefreshing().value == true }
        val told = spinnerOf(albums)

        albums.pull.pull()
        server.awaitHeld()
        assertEquals(told.toString(), listOf(true), told.distinct())
        latch.countDown()
        albums.pull.ended()

        assertOneSpinner(told)
    }

    @Test
    fun anAutomaticPassThatStartsWhileThePullRunsDoesNotTakeTheAlbumsSpinnerAway() {
        val albums = albums()
        val latch = holding("getAlbumList2")
        val told = spinnerOf(albums)

        albums.pull.pull()
        server.await("the pull asks") { server.requests().any { it.startsWith("getAlbumList2") } }
        automaticPass()
        albums.loadAlbums()
        server.awaitHeld()
        after(400)
        server.awaitHeld()
        assertEquals(told.toString(), listOf(true), told.distinct())
        latch.countDown()
        albums.pull.ended()

        assertOneSpinner(told)
    }

    // ---- one pull at a time

    @Test
    fun twoQuickPullsAskOnceAndTheSecondGetsTheSpinnerAgain() {
        for (case in cases()) {
            val pull = case.open()
            server.forget()
            val latch = holding("getPodcasts", "getNewestPodcasts", "getAlbumList2", "getGenres")

            pull.pull()
            after(2_000)
            pull.pull()
            after(2_000)
            assertTrue(case.name, pull.now.spinner)
            assertNull(case.name, pull.now.message)
            latch.countDown()
            pull.ended()

            assertEquals(case.name, case.oneRead, counted())
            assertQuiet(pull)
            server.otherwise = { null }
        }
    }

    @Test
    fun aPullDuringTheAutomaticPassJoinsIt() {
        val latch = holding("getAlbumList2")
        val albums = albumsUnopened()
        albums.loadAlbums()
        server.await("the automatic pass asks") { server.requests().any { it.startsWith("getAlbumList2") } }

        albums.pull.pull()
        server.awaitHeld()
        latch.countDown()
        albums.pull.ended()

        assertEquals(mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2), counted())
        assertEquals(mapOf("albums" to PullEnd.Success), albums.pull.ends)
    }

    /**
     * Answers the two requests of the channels with [first] and [second], each when its own latch opens, so that the
     * older answer can be the first to arrive.
     */
    private fun channelsAnsweredInTurn(first: String, second: String): Triple<AtomicInteger, CountDownLatch, CountDownLatch> {
        val asked = AtomicInteger()
        val older = hold()
        val newer = hold()
        server.otherwise = { operation ->
            when {
                operation != "getPodcasts" -> null
                asked.incrementAndGet() == 1 -> {
                    older.await(20, TimeUnit.SECONDS)
                    podcastAnswers(first)
                }
                else -> {
                    newer.await(20, TimeUnit.SECONDS)
                    podcastAnswers(second)
                }
            }
        }
        return Triple(asked, older, newer)
    }

    @Test
    fun aPullReplacesAPlainPodcastReadAndItsLateAnswerIsNotShown() {
        val (asked, plain, pulls) = channelsAnsweredInTurn("old", "new")
        val podcasts = podcastsUnopened()
        podcasts.loadPodcasts()
        server.await("the plain read asks") { asked.get() == 1 }

        podcasts.pull.pull()
        server.await("the pull asks its own") { asked.get() == 2 }
        plain.countDown()
        server.awaitHeld()

        assertNull("the replaced read's answer is dropped", podcasts.titles())
        pulls.countDown()
        podcasts.pull.ended()
        assertEquals(listOf("new"), podcasts.titles())
        assertEquals(2, asked.get())
    }

    @Test
    fun aReadAfterAChangeTakesThePlaceOfThePullsReadWhoseAnswerIsNotShown() {
        val podcasts = podcasts()
        val (asked, pulls, newer) = channelsAnsweredInTurn("before the change", "after the change")
        podcasts.pull.pull()
        server.await("the pull asks") { asked.get() == 1 }

        podcasts.refreshPodcastChannelsAfterWrite()
        server.await("the read after the change asks") { asked.get() == 2 }
        pulls.countDown()
        server.awaitHeld()

        assertEquals("the older answer is not shown", listOf("Show"), podcasts.titles())
        assertTrue("the part waits for the newer read", podcasts.pull.now.running)
        newer.countDown()
        podcasts.pull.ended()
        assertEquals("the pull ends with the newer read", listOf("after the change"), podcasts.titles())
        assertEquals(PullEnd.Success, podcasts.pull.ends["channels"])
    }

    @Test
    fun whatTheScreenShowsIsNotReplacedByAnOlderAnswerAfterAFailedPull() {
        val podcasts = podcasts()
        // A read fails over the list on screen; the reconnect then asks again, and that answer is held back.
        server.otherwise = { if (it == "getPodcasts") server.dropped() else null }
        podcasts.refreshPodcastChannelsAfterWrite()
        server.await("the read fails") { podcasts.channelsFailed.value == true }
        val held = hold()
        val asked = AtomicInteger()
        server.otherwise = { operation ->
            when {
                operation != "getPodcasts" -> null
                asked.incrementAndGet() == 1 -> {
                    held.await(20, TimeUnit.SECONDS)
                    podcastAnswers("old")
                }
                else -> server.dropped()
            }
        }
        podcasts.onReconnects(reconnected())
        server.await("the reconnect asks") { asked.get() == 1 }

        podcasts.pull.pull()
        server.await("the pull fails") { !podcasts.pull.now.running }
        held.countDown()
        server.awaitQuiet()

        assertEquals(listOf("Show"), podcasts.titles())
        assertEquals(true, podcasts.channelsFailed.value)
    }

    /** The harness's own rule: an answer that the server holds back is not quiet. */
    @Test
    fun aCallWhoseAnswerIsHeldBackIsNotQuiet() {
        val latch = holding("getPodcasts")
        podcastsUnopened().loadPodcasts()
        server.await("the request arrives") { "getPodcasts" in server.requests() }
        val release = thread {
            Thread.sleep(1_000)
            latch.countDown()
        }

        server.awaitQuiet()

        assertEquals("quiet only after the answer was given", 0L, latch.count)
        release.join()
    }

    @Test
    fun aRatingAndAStarConfirmedWhileTheJoinedPassRunsStay() {
        val albums = albums()
        val latch = holding("getAlbumList2")
        server.forget()
        // A folder change runs a forced pass of its own, as the app's.
        albums.onMusicFolderChanged("1")
        server.await("the pass asks") { server.requests().any { it.startsWith("getAlbumList2") } }
        albums.pull.pull()
        server.awaitHeld()

        runBlocking(Dispatchers.IO) {
            LibraryGraph.database.libraryAlbumDao().setStarred(subsonic.serverId, "al1", 7L)
            LibraryGraph.database.userItemStateDao().confirm(subsonic.serverId, "ALBUM", "al1", 5, 7L)
        }
        latch.countDown()
        albums.pull.ended()

        assertEquals(mapOf("albums" to PullEnd.Success), albums.pull.ends)
        assertEquals(mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2), counted())
        runBlocking(Dispatchers.IO) {
            assertEquals(5, LibraryGraph.database.userItemStateDao().get(subsonic.serverId, "ALBUM", "al1")?.rating)
        }
        server.await("the saved album shows") { albums.getAlbumList().value?.isNotEmpty() == true }
        assertEquals(7L, albums.getAlbumList().value!!.single().starred?.time)
    }

    // ---- one part fails

    @Test
    fun theListThatCameShowsAtOnceAndRetryAsksOnlyTheOtherOne() {
        val podcasts = podcasts()
        val latch = hold()
        server.otherwise = { operation ->
            when (operation) {
                "getPodcasts" -> podcastAnswers("new")
                "getNewestPodcasts" -> {
                    latch.await(20, TimeUnit.SECONDS)
                    server.dropped()
                }
                else -> null
            }
        }

        podcasts.pull.pull()
        server.await("the channels show") { podcasts.titles() == listOf("new") }
        assertTrue(podcasts.pull.now.running)
        // While the part runs, the section's Retry sends nothing.
        server.awaitHeld()
        assertEquals(mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1), counted())
        podcasts.retryNewest()
        server.awaitHeld()
        assertEquals(mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1), counted())
        after(3_000)
        latch.countDown()
        podcasts.pull.ended()
        assertEquals(PullMessage.PARTLY, podcasts.pull.now.message)

        server.otherwise = { null }
        server.forget()
        podcasts.pull.retry()
        podcasts.pull.ended()

        assertEquals(mapOf("getNewestPodcasts" to 1), counted())
        assertQuiet(podcasts.pull)
    }

    @Test
    fun aPartOfTheLibraryThatFailsIsSaidAndOnlyItIsAskedAgain() {
        val library = library()
        server.otherwise = { if (it == "getGenres") server.dropped() else null }

        library.pull.pull()
        library.pull.ended()

        assertEquals(PullMessage.PARTLY, library.pull.now.message)
        server.otherwise = { null }
        server.forget()
        library.pull.retry()
        library.pull.ended()
        assertEquals(mapOf("getGenres" to 1), counted())
        assertQuiet(library.pull)
    }

    // ---- the user's own change while the pull runs

    private fun home(): HomeViewModel {
        Preferences.setHomeSectorList(
            listOf(Constants.HOME_SECTOR_CONTINUE_LISTENING, Constants.HOME_SECTOR_STARRED_TRACKS, Constants.HOME_SECTOR_SHARED)
                .mapIndexed { index, id -> HomeSector(id, id, true, index) },
        )
        val model = held(HomeViewModel(application))
        model.setPullOwner(server.owner)
        watch(model.getStarredTracks(server.owner)); watch(model.starredTracksState)
        watch(model.getShares(server.owner)); watch(model.sharesState)
        watch(model.continueListening); watch(model.continueListeningState)
        watch(model.pull.state)
        quiet()
        server.forget()
        return model
    }

    private fun starredSongs(): AlbumListPageViewModel {
        val model = held(AlbumListPageViewModel(application))
        model.title = Constants.ALBUM_STARRED
        watch(model.albumsSectionState); watch(model.albumList); watch(model.pull.state)
        model.openList()
        quiet()
        server.forget()
        return model
    }

    /** Pulls, lets [change] happen while the answer to [operation] is held back, and lets the pull end. */
    private fun pullAcross(pull: PullController, operation: String, change: () -> Unit) {
        val latch = holding(operation)
        pull.pull()
        server.awaitHeld()
        change()
        latch.countDown()
        pull.ended()
        server.otherwise = { null }
    }

    /** The bar says [message] with "Try again", which asks [operation] and nothing else. */
    private fun assertSaysAndAsksAgain(pull: PullController, message: PullMessage, operation: String) {
        assertEquals(message, pull.now.message)
        assertEquals(message, pull.now.problem)
        assertTrue(pull.now.message!!.offersRetry)
        server.forget()
        pull.retry()
        pull.ended()
        assertEquals(mapOf(operation to 1), counted())
        assertQuiet(pull)
    }

    private fun heart() = FavoriteMutationVersion.changed(subsonic.serverId)

    @Test
    fun aHeartDuringThePullOfAStarredListIsNotCalledAScan() {
        val starred = starredSongs()

        pullAcross(starred.pull, "getStarred2") { heart() }

        assertSaysAndAsksAgain(starred.pull, PullMessage.FAILED, "getStarred2")
    }

    @Test
    fun aHeartDuringThePullOfHomeLeavesOnlyTheStarredPartToAskAgain() {
        val home = home()

        pullAcross(home.pull, "getStarred2") { heart() }

        assertSaysAndAsksAgain(home.pull, PullMessage.PARTLY, "getStarred2")
    }

    @Test
    fun aPlaylistEditedDuringThePullIsNotCalledAScan() {
        val model = held(PlaylistCatalogueViewModel(application))
        watch(model.state); watch(model.sortedPlaylistList); watch(model.pull.state)
        quiet()
        server.forget()

        pullAcross(model.pull, "getPlaylists") {
            runBlocking(Dispatchers.IO) { LibraryGraph.playlistRevision.mutate(subsonic.serverId) { } }
        }

        assertSaysAndAsksAgain(model.pull, PullMessage.FAILED, "getPlaylists")
    }

    @Test
    fun aListeningPositionConfirmedDuringThePullOfHomeIsNotCalledAScan() {
        val home = home()
        val point = Preferences.saveResumePoint("s1", 1_000L, "Song", null, null, null, null, null, 9_000L)!!

        pullAcross(home.pull, "getBookmarks") { Preferences.acknowledgeResumePoint(subsonic.serverId, point) }

        assertSaysAndAsksAgain(home.pull, PullMessage.PARTLY, "getBookmarks")
    }

    @Test
    fun aListeningPositionRemovedDuringThePullOfHomeIsSaidToo() {
        val home = home()

        pullAcross(home.pull, "getBookmarks") { Preferences.clearResumePointFor(subsonic.serverId, "s1", null) }

        assertSaysAndAsksAgain(home.pull, PullMessage.PARTLY, "getBookmarks")
    }

    // ---- the account and the folder

    @Test
    fun aPullOfAnotherAccountSaysNothing() {
        for (case in cases()) {
            val pull = case.open()
            val latch = holding("getPodcasts", "getNewestPodcasts", "getAlbumList2", "getGenres") { server.dropped() }

            pull.pull()
            after(3_000)
            Preferences.setUser("someone-else")
            latch.countDown()
            pull.ended()

            assertQuiet(pull)
            assertNull(case.name, pull.now.problem)
            server.otherwise = { null }
            subsonic.signIn()
        }
    }

    @Test
    fun aPullOfAnotherMusicFolderSaysNothing() {
        val albums = albums()
        val latch = holding("getAlbumList2") { server.dropped() }

        albums.pull.pull()
        after(3_000)
        albums.onMusicFolderChanged("2")

        assertQuiet(albums.pull)
        assertFalse(albums.pull.now.running)
        latch.countDown()
        server.awaitQuiet()
        assertQuiet(albums.pull)
    }

    // ---- the network-only catalogue

    @Test
    fun aNetworkOnlyCatalogueEndsItsPullWithItsReadAndKeepsItsAlbumsWhenItFails() {
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().delete(subsonic.server()) }
        val albums = albums()
        server.await("the albums show") { albums.getAlbumList().value?.isNotEmpty() == true }
        val latch = holding("getAlbumList2")

        albums.pull.pull()
        assertTrue("not done before its read", albums.pull.now.running)
        latch.countDown()
        albums.pull.ended()

        assertEquals(mapOf("getAlbumList2:alphabeticalByName" to 2), counted())
        assertEquals(mapOf("albums" to PullEnd.Success), albums.pull.ends)

        server.otherwise = { server.dropped() }
        albums.pull.pull()
        albums.pull.ended()

        assertEquals(PullMessage.NO_ANSWER, albums.pull.now.message)
        assertEquals(1, albums.getAlbumList().value?.size)
    }

    @Test
    fun aFolderChangeWhileANetworkOnlyPullRunsReadsTheNewFolder() {
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().delete(subsonic.server()) }
        val albums = albums()
        server.await("the albums show") { albums.getAlbumList().value?.isNotEmpty() == true }
        val latch = hold()
        val pages = AtomicInteger()
        // Only the pull's first page waits.
        server.otherwise = { operation ->
            if (operation.startsWith("getAlbumList2") && pages.incrementAndGet() == 1) latch.await(20, TimeUnit.SECONDS)
            null
        }
        albums.pull.pull()
        server.await("the pull asks") { pages.get() == 1 }

        try {
            Preferences.setActiveMusicFolderId("2")
            albums.onMusicFolderChanged("2")
            server.await("the albums of the new folder show") { albums.getAlbumList().value?.isNotEmpty() == true }
            latch.countDown()
            quiet()

            assertEquals(1, albums.getAlbumList().value?.size)
            assertEquals(mapOf("getAlbumList2:alphabeticalByName" to 4), counted())
            assertQuiet(albums.pull)
        } finally {
            Preferences.setActiveMusicFolderId(null)
        }
    }

    @Test
    fun aNetworkOnlyCatalogueIsNotReadAgainForTheReconnectItsPullCauses() {
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().delete(subsonic.server()) }
        server.markServerUnreachable()
        val albums = albumsUnopened()
        albums.loadAlbums()
        quiet()
        server.forget()
        // The second page is held back: the first one already ends the offline state, while the pull runs.
        val latch = hold()
        val pages = AtomicInteger()
        server.otherwise = { operation ->
            if (operation.startsWith("getAlbumList2") && pages.incrementAndGet() == 2) latch.await(20, TimeUnit.SECONDS)
            null
        }

        albums.pull.pull()
        server.await("the server counts as reachable") { !NetworkGraph.offlineMode.isOffline.value }
        server.awaitHeld()
        latch.countDown()
        albums.pull.ended()

        assertEquals(mapOf("getAlbumList2:alphabeticalByName" to 2), counted())
        assertEquals(1, albums.getAlbumList().value?.size)
    }

    // ---- refreshes nobody asked for

    @Test
    fun anAutomaticRefreshThatFailsIsQuiet() {
        server.serverAnswers = false
        val podcasts = podcastsUnopened()
        val albums = albumsUnopened()
        val library = libraryUnopened()
        podcasts.loadPodcasts()
        albums.loadAlbums()
        quiet()

        library.onReconnects(server.owner, reconnected())
        podcasts.onReconnects(reconnected())
        albums.onReconnects(reconnected())
        albums.onMusicFolderChanged("2")
        quiet()
        // A pass of the library's own, which no screen asked for.
        runBlocking(Dispatchers.IO) { LibraryGraph.albumRepository.refreshCatalogue(force = true) }
        quiet()

        assertQuiet(podcasts.pull)
        assertQuiet(albums.pull)
        assertQuiet(library.pull)
        assertNull(library.pull.now.problem)
        assertNull(podcasts.pull.now.problem)
        assertNull(albums.pull.now.problem)
        assertEquals(false, albums.getSwipeRefreshing().value)
    }

    @Test
    fun aReconnectAsksNothingForAListThePullIsAsking() {
        server.serverAnswers = false
        val podcasts = podcastsUnopened()
        podcasts.loadPodcasts()
        server.awaitQuiet()
        server.serverAnswers = true
        server.forget()
        val latch = holding("getNewestPodcasts")

        podcasts.pull.pull()
        // As in the app: the first answer of the pull ends the offline state while the other list is still asked for.
        server.await("the channels answer") {
            podcasts.titles() != null && !NetworkGraph.offlineMode.isOffline.value
        }
        server.awaitHeld()
        podcasts.onReconnects(reconnected())
        server.awaitHeld()
        latch.countDown()
        podcasts.pull.ended()

        assertEquals(mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1), counted())
    }

    // ---- nothing saved

    private fun podcastViews(model: PodcastViewModel) =
        FragmentHomeTabPodcastBinding.inflate(LayoutInflater.from(context), FrameLayout(context), false).also {
            PodcastTabViews.apply(
                it, model.channelsState.value!!, model.newestState.value!!,
                model.channelsAnsweredWithoutList.value == true, model.newestAnsweredWithoutList.value == true,
                model.channelsFailed.value == true, model.newestFailed.value == true, model.pull.now,
            )
        }

    private fun albumViews(model: AlbumCatalogueViewModel) =
        FragmentAlbumCatalogueBinding.inflate(LayoutInflater.from(context), FrameLayout(context), false).also {
            // As the fragment: the state first, then what it adds for nothing saved.
            ScreenViews.apply(
                model.getState().value!!, it.albumCatalogueRecyclerView, it.albumCatalogueEmptyLayout,
                it.albumCatalogueEmptyTextView, it.albumCatalogueNoticeTextView, R.string.section_empty, true,
            )
            AlbumCatalogueViews.apply(it, model.getState().value!!, model.getUiState().value!!, model.pull.now)
        }

    private fun libraryViews(model: LibraryViewModel) =
        FragmentLibraryBinding.inflate(withoutToolbar(), FrameLayout(context), false).also {
            LibraryViews.apply(
                it, model.musicFolderState.value, model.albumState.value, model.artistState.value, model.genreState.value,
                model.playlistState.value, model.pull.now,
            )
        }

    /** The layout's toolbar is a fragment, which only an activity can inflate; it is not what is looked at. */
    private fun withoutToolbar() = LayoutInflater.from(context).cloneInContext(context).also {
        it.factory2 = object : LayoutInflater.Factory2 {
            override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet) =
                if (name == "fragment") View(context, attrs) else null

            override fun onCreateView(name: String, context: Context, attrs: AttributeSet) =
                onCreateView(null, name, context, attrs)
        }
    }

    private fun assertEmptyPlaces(
        podcasts: PodcastViewModel, albums: AlbumCatalogueViewModel, library: LibraryViewModel, text: Int,
    ) {
        val page = libraryViews(library)
        assertEquals(View.VISIBLE, page.libraryPullRetry.visibility)
        assertEquals(context.getString(text), page.libraryPullNotice.text.toString())
        assertEquals("one thing is said", View.GONE, page.albumNotice.visibility)
        val tab = podcastViews(podcasts)
        assertEquals(View.VISIBLE, tab.podcastChannelsRetry.visibility)
        assertEquals(context.getString(text), tab.podcastChannelsNotice.text.toString())
        val screen = albumViews(albums)
        assertEquals(View.VISIBLE, screen.albumCatalogueEmptyLayout.visibility)
        assertEquals(View.VISIBLE, screen.albumCatalogueEmptyRetry.visibility)
        assertEquals(context.getString(text), screen.albumCatalogueEmptyTextView.text.toString())
    }

    private fun pulledAll(podcasts: PodcastViewModel, albums: AlbumCatalogueViewModel, library: LibraryViewModel) {
        library.pull.pull()
        library.pull.ended()
        podcasts.pull.pull()
        podcasts.pull.ended()
        albums.pull.pull()
        albums.pull.ended()
    }

    @Test
    fun withNothingSavedTheEmptyPlaceSaysWhatHappenedAndOffersRetry() {
        server.serverAnswers = false
        val podcasts = podcasts()
        val albums = albums()
        val library = library()

        pulledAll(podcasts, albums, library)

        assertEmptyPlaces(podcasts, albums, library, R.string.offline_sheet_server_title_no_server)
    }

    @Test
    fun withNothingSavedRetryIsOfferedAlsoWhenTheServerIsMarkedUnreachable() {
        server.serverAnswers = false
        val podcasts = podcasts()
        val albums = albums()
        val library = library()
        server.markServerUnreachable()

        assertEquals(View.VISIBLE, podcastViews(podcasts).podcastChannelsRetry.visibility)
        assertEquals(View.VISIBLE, albumViews(albums).albumCatalogueEmptyRetry.visibility)
        // Library has said nothing yet: its sections offer their own lines until a pull ended.
        library.pull.pull()
        library.pull.ended()
        assertEquals(View.VISIBLE, libraryViews(library).libraryPullRetry.visibility)
    }

    @Test
    fun withNothingSavedAPullWithoutANetworkIsSaidInTheEmptyPlace() {
        server.deviceHasNetwork(false)
        val podcasts = podcastsUnopened()
        val albums = albumsUnopened()
        podcasts.loadPodcasts()
        albums.loadAlbums()
        val library = libraryUnopened()
        quiet()

        pulledAll(podcasts, albums, library)

        assertEmptyPlaces(podcasts, albums, library, R.string.offline_sheet_network_title)
    }

    @Test
    fun withSavedContentNoEmptyStateAppears() {
        val podcasts = podcasts()
        val albums = albums()
        val library = library()
        server.await("the saved albums show") { albums.getState().value == SectionState.DATA }
        server.serverAnswers = false

        pulledAll(podcasts, albums, library)

        val tab = podcastViews(podcasts)
        assertEquals(View.VISIBLE, tab.podcastChannelsRecyclerView.visibility)
        assertEquals(View.GONE, tab.podcastChannelsRetry.visibility)
        val screen = albumViews(albums)
        assertEquals(View.GONE, screen.albumCatalogueEmptyLayout.visibility)
        assertEquals(View.VISIBLE, screen.albumCatalogueRecyclerView.visibility)
        val page = libraryViews(library)
        assertEquals(View.GONE, page.libraryPullRetry.visibility)
        assertEquals(View.VISIBLE, page.albumRecyclerView.visibility)
    }

    companion object {
        private val servers = AtomicInteger()

        private val LIBRARY_READ = mapOf(
            "getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2, "getArtists" to 1, "getGenres" to 1,
            "getPlaylists" to 1, "getMusicFolders" to 1,
        )
    }
}
