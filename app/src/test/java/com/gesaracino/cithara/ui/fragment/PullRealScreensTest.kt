package com.gesaracino.cithara.ui.fragment

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.view.animation.Animation
import com.gesaracino.cithara.library.LibraryGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkCallbackConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.DownloadGate
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.viewmodel.AlbumCatalogueViewModel
import com.gesaracino.cithara.viewmodel.LibraryViewModel
import android.widget.Button
import com.gesaracino.cithara.viewmodel.PodcastViewModel
import com.gesaracino.cithara.viewmodel.PullController
import com.gesaracino.cithara.viewmodel.PullMessage
import com.gesaracino.cithara.viewmodel.PullScreensHarness
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import retrofit2.Retrofit
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.favorites.FavoriteIntentBridge
import com.gesaracino.cithara.library.sync.LibrarySyncRunner
import com.gesaracino.cithara.model.Favorite
import kotlinx.coroutines.async

/**
 * The pull on the real activity and fragments of the Albums screen, the Podcasts tab and the Library tab, against a local
 * server, with the app's message bar: a server that is silent, a part that fails, leaving and rotation; the Retry of the
 * empty Albums page has its three seconds from the tap, and "No connection" is no longer said once the device has a
 * network again, without a request of its own. The screens get their answers on the main thread, as on Android.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PullRealScreensTest : RealScreenTest() {
    // ---- the screens

    /**
     * While frames are held back, a frame that waits to be drawn blocks what is posted to the main looper, the answers of
     * the server included, until the clock reaches it: waiting alone would not end.
     */
    private fun awaitPullEnd(screen: Screen) = server.await("the pull ends") {
        after(16)
        !screen.pull.state.value!!.running
    }

    private inner class Screen(
        val name: String,
        val pull: PullController,
        val view: View,
        private val swipeId: Int,
        private val emptyTextId: Int,
        private val retryId: Int,
        /** The lists that show the screen's content. */
        private val listIds: List<Int>,
        /** What one automatic reload of the screen asks. */
        val oneReload: Map<String, Int>,
    ) {
        val swipe: SwipeRefreshLayout get() = view.findViewById(swipeId)
        /** What the empty place says; nothing when it is not shown. */
        val emptyText: String
            get() = view.findViewById<TextView>(emptyTextId).let { if (it.isShown) it.text.toString() else "" }
        val retry: View get() = view.findViewById(retryId)

        fun gesture() {
            release()
            idle()
        }

        /** The gesture without running what it posts. */
        fun release() {
            swipe.isRefreshing = true
            ReflectionHelpers.getField<SwipeRefreshLayout.OnRefreshListener>(swipe, "mListener").onRefresh()
        }

        fun asked() = server.requests().filter { it in oneReload }.groupingBy { it }.eachCount()

        fun assertContentShown() = listIds.forEach { assertShown(it) }

        fun assertFirstListShown() = assertShown(listIds.first())

        private fun assertShown(id: Int) {
            val list = view.findViewById<RecyclerView>(id)
            assertTrue("$name: the content is on screen", list.isShown && (list.adapter?.itemCount ?: 0) > 0)
        }
    }

    private inline fun <reified F : Fragment> screenOf(): View =
        all(activity.supportFragmentManager).filterIsInstance<F>().single().requireView()

    private fun library(): Screen {
        start()
        activity.navController.navigate(R.id.libraryFragment)
        quiet()
        return Screen(
            "Library", ViewModelProvider(activity)[LibraryViewModel::class.java].pull,
            screenOf<LibraryFragment>(), R.id.swipe_library_to_refresh, R.id.library_pull_notice,
            R.id.library_pull_retry, listOf(R.id.album_recycler_view),
            mapOf(
                "getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2, "getArtists" to 1, "getGenres" to 1,
                "getPlaylists" to 1, "getMusicFolders" to 1,
            ),
        )
    }

    /** The user goes elsewhere: another destination, and for the Podcasts tab the other page of Home. */
    private fun leave(screen: Screen) {
        if (screen.name == "Podcasts") {
            screenOf<HomeFragment>().findViewById<ViewPager2>(R.id.homeViewPager).setCurrentItem(0, false)
        } else {
            activity.navController.navigate(R.id.homeFragment)
        }
        after(1_000)
    }

    private fun albums(): Screen {
        start()
        activity.navController.navigate(R.id.albumCatalogueFragment)
        quiet()
        return Screen(
            "Albums", ViewModelProvider(activity)[AlbumCatalogueViewModel::class.java].pull,
            screenOf<AlbumCatalogueFragment>(), R.id.album_catalogue_swipe_refresh, R.id.album_catalogue_empty_text_view,
            R.id.album_catalogue_empty_retry, listOf(R.id.album_catalogue_recycler_view),
            mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2),
        )
    }

    private fun podcasts(): Screen {
        start()
        screenOf<HomeFragment>().findViewById<ViewPager2>(R.id.homeViewPager).setCurrentItem(1, false)
        quiet()
        return Screen(
            "Podcasts", ViewModelProvider(activity)[PodcastViewModel::class.java].pull,
            screenOf<HomeTabPodcastFragment>(), R.id.home_podcast_swipe_refresh, R.id.podcast_channels_notice,
            R.id.podcast_channels_retry, listOf(R.id.podcast_channels_recycler_view, R.id.newest_podcasts_recycler_view),
            mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1),
        )
    }

    private fun tapTryAgain() {
        val button = inWindow(com.google.android.material.R.id.snackbar_action).single() as Button
        assertEquals(text(R.string.offline_sheet_try_again), button.text.toString())
        button.performClick()
        after(400)
    }

    /** Holds the answers of [operations] back until the latch is opened; with [fail] they then get none. */
    private fun hold(vararg operations: String, fail: Boolean = false): CountDownLatch = CountDownLatch(1).also { latch ->
        latches += latch
        server.otherwise = {
            if (it.substringBefore(':') in operations) {
                latch.await(20, TimeUnit.SECONDS)
                if (fail) server.dropped() else null
            } else {
                null
            }
        }
    }

    // ---- a change of the list as the finger leaves

    /**
     * The widget reports a gesture 200 ms after the release, at the end of an animation. A change of the catalogue that
     * reaches the screen in between must not take the gesture away.
     */
    @Test
    fun aChangeOfTheAlbumsBetweenTheReleaseAndTheGestureDoesNotDropThePull() {
        val screen = albums()
        screen.assertContentShown()
        val albums = ViewModelProvider(activity)[AlbumCatalogueViewModel::class.java]
        server.forget()

        // The release, as the widget does it: it keeps spinning and reports when its animation has ended.
        ReflectionHelpers.callInstanceMethod<Unit>(
            SwipeRefreshLayout::class.java, screen.swipe, "setRefreshing",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        runBlocking(Dispatchers.IO) {
            LibraryGraph.database.libraryAlbumDao().setStarred(subsonic.serverId, "al1", 7L)
        }
        server.await("the change reaches the screen") {
            after(100)
            albums.getAlbumList().value?.single()?.starred != null
        }
        ReflectionHelpers.getField<Animation.AnimationListener>(screen.swipe, "mRefreshListener").onAnimationEnd(null)
        idle()

        assertEquals(1, screen.pull.state.value!!.pull)
        awaitPullEnd(screen)
        assertEquals(screen.oneReload, screen.asked())
    }

    // ---- the Retry of the empty Albums page

    /** The empty Albums page after a load that failed; its Retry tapped now, and the answer held back. */
    private fun tappedRetryOfTheEmptyPage(): Pair<Screen, CountDownLatch> {
        server.serverAnswers = false
        val screen = albums()
        assertTrue(screen.retry.isShown)
        server.serverAnswers = true
        val latch = hold("getAlbumList2")
        ShadowChoreographer.setPaused(true)
        screen.retry.performClick()
        idle()
        return screen to latch
    }

    @Test
    fun theEmptyPagesRetryIsCalledSlowThreeSecondsAfterTheTapAndNotBefore() {
        val (screen, _) = tappedRetryOfTheEmptyPage()

        after(2_999)
        assertEquals("", screen.emptyText)
        after(1)

        assertEquals(text(R.string.pull_slow_title), screen.emptyText)
        assertFalse("no button while it goes on", screen.retry.isShown)
        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun theEmptyPagesRetryThatSucceedsAfter2800MillisSaysNothing() {
        val (screen, latch) = tappedRetryOfTheEmptyPage()
        after(2_800)

        latch.countDown()
        awaitPullEnd(screen)
        after(1_000)

        assertEquals("", screen.emptyText)
        assertEquals(emptyList<String>(), bars())
    }

    // ---- a silent server, on the three screens

    private val everything = arrayOf(
        "getScanStatus", "getAlbumList2", "getArtists", "getGenres", "getPlaylists", "getMusicFolders", "getPodcasts",
        "getNewestPodcasts",
    )

    /**
     * A pull of saved content that gets no answer: spinner for three seconds from the release, nothing said, the requests
     * go on; a second pull only shows the spinner again; then [fail] decides how they end.
     */
    private fun silentServer(open: () -> Screen, fail: Boolean) {
        val screen = open()
        screen.assertContentShown()
        server.forget()
        val latch = hold(*everything, fail = fail)
        ShadowChoreographer.setPaused(true)

        screen.gesture()

        assertTrue(screen.name, screen.swipe.isRefreshing)
        // Reported 200 ms after the release.
        after(2_799)
        assertFalse("${screen.name}: not slow before 3 s", screen.pull.state.value!!.slow)
        after(1)
        assertTrue(screen.name, screen.pull.state.value!!.slow)
        assertFalse("${screen.name}: the spinner is gone at 3 s", screen.swipe.isRefreshing)
        after(7_000)
        assertTrue(screen.name, screen.pull.state.value!!.running)
        assertEquals(screen.name, emptyList<String>(), bars())
        screen.assertContentShown()
        // The requests are sent on their own threads: under load they can be later than the virtual seconds above.
        server.awaitHeld()
        val asked = screen.asked()
        screen.gesture()
        assertTrue("${screen.name}: the second pull has its spinner", screen.swipe.isRefreshing)
        assertEquals("${screen.name}: and asks nothing again", asked, screen.asked())
        after(3_000)

        latch.countDown()
        awaitPullEnd(screen)
        after(1_000)

        assertEquals(
            screen.name, if (fail) listOf(text(R.string.offline_sheet_server_title_no_server)) else emptyList(), bars(),
        )
        assertFalse(screen.name, screen.swipe.isRefreshing)
        screen.assertContentShown()
    }

    @Test
    fun albumsSilentServerThenSuccess() = silentServer(::albums, fail = false)

    @Test
    fun albumsSilentServerThenFailure() = silentServer(::albums, fail = true)

    @Test
    fun podcastsSilentServerThenSuccess() = silentServer(::podcasts, fail = false)

    @Test
    fun podcastsSilentServerThenFailure() = silentServer(::podcasts, fail = true)

    @Test
    fun librarySilentServerThenSuccess() = silentServer(::library, fail = false)

    @Test
    fun librarySilentServerThenFailure() = silentServer(::library, fail = true)

    // ---- nothing saved

    /**
     * With nothing saved the page speaks: nothing for three seconds, then that the server takes longer, then what
     * happened with "Try again", which brings the content.
     */
    private fun emptyPage(open: () -> Screen) {
        server.serverAnswers = false
        val screen = open()
        server.serverAnswers = true
        val latch = hold(*everything, fail = true)
        ShadowChoreographer.setPaused(true)

        screen.gesture()
        after(2_799)
        assertEquals(screen.name, "", screen.emptyText)
        after(1)
        assertEquals(screen.name, text(R.string.pull_slow_title), screen.emptyText)
        assertFalse(screen.name, screen.retry.isShown)

        latch.countDown()
        awaitPullEnd(screen)
        after(1_000)
        assertEquals(screen.name, emptyList<String>(), bars())
        assertEquals(screen.name, text(R.string.offline_sheet_server_title_no_server), screen.emptyText)
        assertTrue(screen.name, screen.retry.isShown)

        server.otherwise = { null }
        // Frames run again: while they are held back, a frame that waits blocks what is posted to the main looper.
        ShadowChoreographer.setPaused(false)
        screen.retry.performClick()
        server.await("the tap's pull ends") { !screen.pull.state.value!!.running }
        quiet()
        screen.assertContentShown()
        assertEquals(screen.name, "", screen.emptyText)
    }

    @Test
    fun albumsEmptyPage() = emptyPage(::albums)

    @Test
    fun podcastsEmptyPage() = emptyPage(::podcasts)

    @Test
    fun libraryEmptyPage() = emptyPage(::library)

    // ---- a part fails

    private fun aPartFails(open: () -> Screen, part: String) {
        val screen = open()
        server.otherwise = { if (it.substringBefore(':') == part) server.dropped() else null }

        screen.gesture()
        awaitPullEnd(screen)
        after(400)

        assertEquals(screen.name, listOf(text(R.string.pull_partial_title)), bars())
        server.otherwise = { null }
        server.forget()
        tapTryAgain()
        server.await("the retry ends") { !screen.pull.state.value!!.running }
        after(1_000)
        assertEquals(screen.name, mapOf(part to 1), screen.asked())
        assertEquals(screen.name, emptyList<String>(), bars())
    }

    @Test
    fun podcastsAPartFails() = aPartFails(::podcasts, "getNewestPodcasts")

    @Test
    fun libraryAPartFails() = aPartFails(::library, "getGenres")

    private fun pulled(screen: Screen) {
        screen.gesture()
        awaitPullEnd(screen)
        after(1_000)
    }

    /** As [open], with a server that answers nothing: the screen has nothing saved. */
    private fun openWithNothingSaved(open: () -> Screen): Screen {
        server.serverAnswers = false
        val screen = open()
        server.serverAnswers = true
        return screen
    }

    // ---- nothing saved: the page speaks, not the bar as well

    private fun onlyThePageSpeaks(open: () -> Screen) {
        val screen = openWithNothingSaved(open)
        server.serverAnswers = false

        pulled(screen)

        assertEquals(screen.name, emptyList<String>(), bars())
        assertEquals(screen.name, text(R.string.offline_sheet_server_title_no_server), screen.emptyText)
        assertTrue(screen.name, screen.retry.isShown)
        controller!!.recreate()
        after(1_000)
        assertEquals("${screen.name}: nor on a new view", emptyList<String>(), bars())
    }

    @Test
    fun albumsWithNothingAtAllSaysItInThePageOnly() = onlyThePageSpeaks(::albums)

    @Test
    fun podcastsWithNothingAtAllSaysItInThePageOnly() = onlyThePageSpeaks(::podcasts)

    @Test
    fun libraryWithNothingAtAllSaysItInThePageOnly() = onlyThePageSpeaks(::library)

    /** Content arrives with the pull while another part fails: the bar speaks. */
    private fun contentThatArrivesLetsTheBarSpeak(open: () -> Screen, part: String) {
        val screen = openWithNothingSaved(open)
        server.otherwise = { if (it.substringBefore(':') == part) server.dropped() else null }

        pulled(screen)
        quiet()

        screen.assertFirstListShown()
        assertEquals(screen.name, listOf(text(R.string.pull_partial_title)), bars())
    }

    @Test
    fun podcastsContentThatArrivesLetsTheBarSpeak() = contentThatArrivesLetsTheBarSpeak(::podcasts, "getNewestPodcasts")

    @Test
    fun libraryContentThatArrivesLetsTheBarSpeak() = contentThatArrivesLetsTheBarSpeak(::library, "getGenres")

    @Test
    fun whatThePageSaidIsNotSaidByTheBarOnceItIsOutOfDate() {
        val screen = openWithNothingSaved(::podcasts)
        server.serverAnswers = false
        pulled(screen)

        // As a reconnect does: what the page said is out of date.
        screen.pull.forgetProblem()
        after(400)

        assertEquals(null, screen.pull.state.value!!.message)
        assertEquals(emptyList<String>(), bars())
    }

    // ---- a part that ends without a list

    private fun answeredWithoutList(vararg parts: String) {
        server.otherwise = {
            if (it.substringBefore(':') in parts) MockResponse.Builder().code(500).build() else null
        }
    }

    @Test
    fun podcastsAPartWithoutAListIsSaidAndAskedAgain() {
        val screen = podcasts()
        answeredWithoutList("getNewestPodcasts")

        pulled(screen)

        assertEquals(listOf(text(R.string.pull_partial_title)), bars())
        assertTrue("the section says it itself", screen.view.findViewById<View>(R.id.newest_podcasts_notice).isShown)
        server.otherwise = { null }
        server.forget()
        tapTryAgain()
        server.await("the retry ends") { !screen.pull.state.value!!.running }
        after(1_000)
        assertEquals(mapOf("getNewestPodcasts" to 1), screen.asked())
        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun podcastsBothListsWithoutAListOverShownContentAreSaidWithTryAgain() {
        val screen = podcasts()
        answeredWithoutList("getPodcasts", "getNewestPodcasts")

        pulled(screen)

        screen.assertContentShown()
        assertEquals(listOf(text(R.string.section_update_failed)), bars())
        server.otherwise = { null }
        server.forget()
        tapTryAgain()
        server.await("the retry ends") { !screen.pull.state.value!!.running }
        assertEquals(screen.oneReload, screen.asked())
    }

    @Test
    fun podcastsWithNothingAndNoListAtAllSaysItInThePageOnly() {
        val screen = openWithNothingSaved(::podcasts)
        answeredWithoutList("getPodcasts", "getNewestPodcasts")

        pulled(screen)

        assertEquals(emptyList<String>(), bars())
        assertTrue(screen.view.findViewById<View>(R.id.empty_podcast_retry).isShown || screen.retry.isShown)
    }

    // ---- what is published while the widget has not reported the gesture yet

    /** The release as the widget does it, then [meanwhile], then the widget's report 200 ms later. */
    private fun releaseSurvives(screen: Screen, what: String, meanwhile: () -> Unit) {
        val before = screen.pull.state.value!!.pull
        ReflectionHelpers.callInstanceMethod<Unit>(
            SwipeRefreshLayout::class.java, screen.swipe, "setRefreshing",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        meanwhile()
        ReflectionHelpers.getField<Animation.AnimationListener>(screen.swipe, "mRefreshListener").onAnimationEnd(null)
        idle()
        assertEquals("${screen.name}, $what: the pull is made", before + 1, screen.pull.state.value!!.pull)
        awaitPullEnd(screen)
        after(1_000)
        assertFalse("${screen.name}, $what: the spinner stops", screen.swipe.isRefreshing)
    }

    private fun aGestureIsNotDroppedBy(open: () -> Screen, what: String, publish: PullController.() -> Unit) {
        val screen = open()
        failedPull(screen)
        releaseSurvives(screen, what) { screen.pull.publish() }
    }

    private fun aGestureIsNotDroppedByTheNetworksReturn(open: () -> Screen) {
        val screen = open()
        deviceNetwork(false)
        quiet()
        screen.gesture()
        after(400)
        releaseSurvives(screen, "network") {
            deviceNetwork(true, delivered = false)
            screen.pull.checkNetwork()
        }
    }

    @Test
    fun albumsGestureAndForgottenProblem() = aGestureIsNotDroppedBy(::albums, "forgetProblem") { forgetProblem() }

    @Test
    fun podcastsGestureAndForgottenProblem() = aGestureIsNotDroppedBy(::podcasts, "forgetProblem") { forgetProblem() }

    @Test
    fun libraryGestureAndForgottenProblem() = aGestureIsNotDroppedBy(::library, "forgetProblem") { forgetProblem() }

    @Test
    fun albumsGestureAndSeenMessage() = aGestureIsNotDroppedBy(::albums, "messageShown") { messageShown() }

    @Test
    fun podcastsGestureAndSeenMessage() = aGestureIsNotDroppedBy(::podcasts, "messageShown") { messageShown() }

    @Test
    fun libraryGestureAndSeenMessage() = aGestureIsNotDroppedBy(::library, "messageShown") { messageShown() }

    @Test
    fun albumsGestureAndLeave() = aGestureIsNotDroppedBy(::albums, "leave") { leave() }

    @Test
    fun podcastsGestureAndLeave() = aGestureIsNotDroppedBy(::podcasts, "leave") { leave() }

    @Test
    fun libraryGestureAndLeave() = aGestureIsNotDroppedBy(::library, "leave") { leave() }

    @Test
    fun albumsGestureAndNetworkReturn() = aGestureIsNotDroppedByTheNetworksReturn(::albums)

    @Test
    fun podcastsGestureAndNetworkReturn() = aGestureIsNotDroppedByTheNetworksReturn(::podcasts)

    @Test
    fun libraryGestureAndNetworkReturn() = aGestureIsNotDroppedByTheNetworksReturn(::library)

    // ---- leaving and rotation

    private fun failedPull(screen: Screen) {
        server.serverAnswers = false
        screen.gesture()
        awaitPullEnd(screen)
        after(400)
        assertEquals(screen.name, listOf(text(R.string.offline_sheet_server_title_no_server)), bars())
    }

    private fun leavingTakesTheBarAway(open: () -> Screen) {
        val screen = open()
        failedPull(screen)

        leave(screen)

        assertEquals(screen.name, emptyList<String>(), bars())
        assertEquals(screen.name, null, screen.pull.state.value!!.message)
    }

    private fun nothingIsSaidAfterLeaving(open: () -> Screen) {
        val screen = open()
        val latch = hold(*everything, fail = true)
        screen.gesture()

        leave(screen)
        latch.countDown()
        awaitPullEnd(screen)
        after(1_000)

        assertEquals(screen.name, emptyList<String>(), bars())
        assertEquals(screen.name, null, screen.pull.state.value!!.message)
    }

    private fun aRotationShowsTheBarAgainOnce(open: () -> Screen) {
        val screen = open()
        failedPull(screen)

        controller!!.recreate()
        after(1_000)

        assertEquals(screen.name, listOf(text(R.string.offline_sheet_server_title_no_server)), bars())
        assertEquals(screen.name, PullMessage.NO_ANSWER, screen.pull.state.value!!.message)
        after(6_000)
        controller!!.recreate()
        after(1_000)
        assertEquals("${screen.name}: seen, not shown again", emptyList<String>(), bars())
    }

    @Test
    fun albumsLeaving() = leavingTakesTheBarAway(::albums)

    @Test
    fun podcastsLeaving() = leavingTakesTheBarAway(::podcasts)

    @Test
    fun libraryLeaving() = leavingTakesTheBarAway(::library)

    @Test
    fun albumsLeftWhileItRuns() = nothingIsSaidAfterLeaving(::albums)

    @Test
    fun podcastsLeftWhileItRuns() = nothingIsSaidAfterLeaving(::podcasts)

    @Test
    fun libraryLeftWhileItRuns() = nothingIsSaidAfterLeaving(::library)

    @Test
    fun albumsRotation() = aRotationShowsTheBarAgainOnce(::albums)

    @Test
    fun podcastsRotation() = aRotationShowsTheBarAgainOnce(::podcasts)

    @Test
    fun libraryRotation() = aRotationShowsTheBarAgainOnce(::library)

    // ---- what fails in the background says nothing on an open screen

    /** Every message the pull of [screen] has from here on, also one that another bar takes away at once. */
    private fun messagesOf(screen: Screen): List<PullMessage> = mutableListOf<PullMessage>().also { said ->
        screen.pull.state.observeForever { state -> state.message?.let(said::add) }
    }

    /** A pull's message, on the bar, waiting to be put on it, or [said] meanwhile. */
    private fun assertNoPullMessage(screen: Screen, said: List<PullMessage>) {
        assertEquals("${screen.name}: no message was made", emptyList<PullMessage>(), said)
        val words = PullMessage.entries.map { text(it.barText) }.toSet()
        assertEquals("${screen.name}: no pull message", emptyList<String>(), bars().filter { it in words })
        assertEquals("${screen.name}: none waits", null, screen.pull.state.value!!.message)
        assertFalse("${screen.name}: no spinner", screen.swipe.isRefreshing)
    }

    /** The periodic sync of the library, as its worker runs it, finds the server failing. */
    private fun thePeriodicSyncFails(open: () -> Screen) {
        val screen = open()
        // Nothing counts as read lately, so that each step asks the server.
        runBlocking(Dispatchers.IO) {
            LibraryGraph.database.openHelper.writableDatabase.execSQL("DELETE FROM library_sync_state")
        }
        server.otherwise = { if (it == "ping") null else server.dropped() }
        server.forget()
        val said = messagesOf(screen)
        val pass = AppCoroutines.applicationScope.async { LibraryGraph.syncRunner.run(subsonic.serverId) }
        server.await("the sync ends") {
            after(16)
            pass.isCompleted
        }
        quiet()
        assertEquals(screen.name, LibrarySyncRunner.RunResult.RETRY, runBlocking { pass.await() })
        assertFalse("${screen.name}: the sync asked", server.requests().isEmpty())
        assertEquals(screen.name, emptyList<String>(), bars())
        assertNoPullMessage(screen, said)
        screen.assertContentShown()
    }

    @Test
    fun albumsPeriodicSyncFails() = thePeriodicSyncFails(::albums)

    @Test
    fun podcastsPeriodicSyncFails() = thePeriodicSyncFails(::podcasts)

    @Test
    fun libraryPeriodicSyncFails() = thePeriodicSyncFails(::library)

    /** A like that waits in the outbox is sent in the background and gets [answer]; [left] is what stays of it. */
    private fun aQueuedChange(open: () -> Screen, answer: () -> MockResponse, left: (Favorite) -> Boolean) {
        val screen = open()
        server.otherwise = { if (it == "star") answer() else null }
        server.forget()
        val said = messagesOf(screen)
        FavoriteIntentBridge.enqueue("s1", null, null, true, null)
        LibraryGraph.requestFavoriteFlush()
        fun row() = runBlocking(Dispatchers.IO) {
            LibraryGraph.database.favoriteDao().getForServer(subsonic.serverId).singleOrNull()
        }
        server.await("the like is answered") {
            after(16)
            "star" in server.requests() && row()?.let(left) == true
        }
        quiet()
        assertNoPullMessage(screen, said)
        screen.assertContentShown()
    }

    private fun refusal() = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"x"}}}""").build()

    @Test
    fun albumsAQueuedChangeIsNotDelivered() = aQueuedChange(::albums, server::dropped) { it.refusalCode == null }

    @Test
    fun libraryAQueuedChangeIsNotDelivered() = aQueuedChange(::library, server::dropped) { it.refusalCode == null }

    @Test
    fun albumsAQueuedChangeIsRefused() = aQueuedChange(::albums, ::refusal) { it.refusalCode != null }

    @Test
    fun libraryAQueuedChangeIsRefused() = aQueuedChange(::library, ::refusal) { it.refusalCode != null }

    // ---- the network returns

    /** Saved content on the screen, the network gone, and a pull that says so. */
    private fun pulledWithoutANetwork(open: () -> Screen, saved: Boolean): Screen {
        val screen = if (saved) {
            open().also {
                it.assertContentShown()
                deviceNetwork(false)
            }
        } else {
            deviceNetwork(false)
            open()
        }
        quiet()
        screen.gesture()
        after(400)
        // With content on screen the bar speaks; with nothing saved the page alone.
        val said = if (saved) listOf(text(R.string.offline_sheet_network_title)) else emptyList()
        assertEquals(screen.name, said, bars())
        if (!saved) assertEquals(screen.name, text(R.string.offline_sheet_network_title), screen.emptyText)
        server.forget()
        return screen
    }

    private fun assertNoConnectionIsNoLongerSaid(screen: Screen) {
        assertEquals("${screen.name}: the bar is gone", emptyList<String>(), bars())
        assertNotEquals(screen.name, text(R.string.offline_sheet_network_title), screen.emptyText)
        assertFalse(screen.name, screen.swipe.isRefreshing)
    }

    private fun theNetworkReturns(open: () -> Screen, saved: Boolean) {
        val screen = pulledWithoutANetwork(open, saved)

        deviceNetwork(true)
        quiet()

        assertNoConnectionIsNoLongerSaid(screen)
        screen.assertContentShown()
        // With the content on screen nothing is asked; with nothing saved the screen loads once, by the reconnect.
        assertEquals(screen.name, if (saved) emptyMap() else screen.oneReload, screen.asked())
        // Gone again: the message does not come back.
        deviceNetwork(false)
        quiet()
        assertEquals(screen.name, emptyList<String>(), bars())
    }

    @Test
    fun albumsWithSavedContent() = theNetworkReturns(::albums, saved = true)

    @Test
    fun albumsWithNothingSaved() = theNetworkReturns(::albums, saved = false)

    @Test
    fun podcastsWithSavedContent() = theNetworkReturns(::podcasts, saved = true)

    @Test
    fun podcastsWithNothingSaved() = theNetworkReturns(::podcasts, saved = false)

    /** The server is marked unreachable and stays so: no reconnect happens, and the device's network is what counts. */
    private fun theNetworkReturnsToAServerThatDoesNotAnswer(open: () -> Screen) {
        val screen = pulledWithoutANetwork(open, saved = false)
        server.serverAnswers = false
        NetworkGraph.serverReachability.recordUnreachable()
        quiet()
        assertEquals(screen.name, ConnectionStatus.NoNetwork, NetworkGraph.offlineMode.status.value)

        deviceNetwork(true)
        quiet()

        // The app stays offline: its status went from "no network" to "server unreachable".
        assertTrue(screen.name, NetworkGraph.offlineMode.status.value is ConnectionStatus.Unreachable)
        assertNoConnectionIsNoLongerSaid(screen)
        assertEquals(screen.name, emptyMap<String, Int>(), screen.asked())
        // What the page says now is true: the app is in offline mode and nothing is saved.
        assertEquals(screen.name, text(R.string.section_offline_nothing_saved), screen.emptyText)
        assertTrue("${screen.name}: with Retry", screen.retry.isShown)
    }

    @Test
    fun albumsAndAServerThatDoesNotAnswer() = theNetworkReturnsToAServerThatDoesNotAnswer(::albums)

    @Test
    fun podcastsAndAServerThatDoesNotAnswer() = theNetworkReturnsToAServerThatDoesNotAnswer(::podcasts)

    @Test
    fun aNetworkThatReturnedInTheBackgroundSaysNothingOnReturn() {
        val screen = pulledWithoutANetwork(::albums, saved = false)
        controller!!.pause().stop()

        deviceNetwork(true)
        quiet()
        controller!!.restart().start().resume()
        quiet()

        assertNoConnectionIsNoLongerSaid(screen)
    }

    /**
     * The network goes and returns, with a pull in between, before the main thread has looked: the offline status keeps
     * only its latest value and never changed for its observers. The reconnect is counted where the network is written.
     */
    @Test
    fun aNetworkThatReturnedBeforeItWasSeenGoneTakesNoConnectionBackToo() {
        val screen = albums()

        deviceNetwork(false, delivered = false)
        screen.release()
        assertEquals(PullMessage.NO_CONNECTION, screen.pull.state.value!!.message)
        deviceNetwork(true, delivered = false)
        quiet()

        assertNoConnectionIsNoLongerSaid(screen)
    }

    @Test
    fun tryAgainBeforeTheNetworkReturnsSaysItAgainAndSendsNothing() {
        val screen = pulledWithoutANetwork(::albums, saved = true)

        tapTryAgain()

        assertEquals(listOf(text(R.string.offline_sheet_network_title)), bars())
        assertEquals(emptyMap<String, Int>(), screen.asked())
    }
}
