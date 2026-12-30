package com.gesaracino.cithara.ui.fragment

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.viewmodel.MainViewModel
import com.google.android.material.snackbar.Snackbar
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkCallbackConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.favorites.FavoriteMutationVersion
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.DownloadGate
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.viewmodel.PodcastChannelPageViewModel
import com.gesaracino.cithara.viewmodel.PodcastViewModel
import com.gesaracino.cithara.viewmodel.PullScreensHarness
import com.gesaracino.cithara.viewmodel.RadioViewModel
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import retrofit2.Retrofit

/**
 * One of the screens with a pull to refresh.
 *
 * @param requests what one pull of the screen asks, each operation as often as given
 * @param swipe, [emptyText] and [retry]: the view ids by name
 * @param failing for a screen of several parts, one request whose failure leaves the others standing; null: a partial
 *   failure cannot occur, because the screen's pull is one part (Albums: one part of two requests)
 * @param page the page of Home the screen is, or null for a destination of its own
 * @param shows names that are on the screen once it shows the server's new answer
 * @param savedYears the usual case of a phone in use: its saved albums have a year
 * @param nothingSaved what "Try again" asks on a phone that saved nothing
 * @param ownPageSize the size of the screen's own album list, where Home under it asks for the same list and reloads it
 *   once the server answers again
 * @param userChange what the bar says when the user changed a heart, a playlist and a listening position while the pull
 *   ran; null: nothing on the screen is held back for them, and nothing is said
 * @param scanned whether the screen's pull reads the album catalogue, which a scanning server does not give whole
 * @param ownFailureWords the screen's own words, with nothing saved, where it says them for an answer that failed or
 *   has no list, in place of "Couldn't update" (the named exception of the page)
 */
class PulledScreen(
    private val name: String,
    val fragment: String,
    val swipe: String,
    val emptyText: String,
    val retry: String,
    val requests: Map<String, Int>,
    val failing: String? = null,
    val destination: Int = 0,
    val arguments: () -> Bundle = { Bundle() },
    val page: Int? = null,
    val shows: List<String> = emptyList(),
    val savedYears: Boolean = false,
    val nothingSaved: Map<String, Int> = requests,
    val ownPageSize: Int? = null,
    val userChange: Int? = null,
    val scanned: Boolean = false,
    val ownFailureWords: Int? = null,
    val ownRetry: String? = null,
    val ownFailureOutcomes: Set<String> = setOf("error answer", "unreadable answer", "malformed JSON", "answer without a list"),
) {
    override fun toString() = name
}

private fun args(set: Bundle.() -> Unit): () -> Bundle = { Bundle().apply(set) }

private fun one(operation: String) = mapOf(operation to 1)

/**
 * Every row of the agreed behaviour of a pull, on each of the eighteen screens, with the real activity, fragments and
 * view models against a local server. A gesture here is the screen's own refresh listener.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
class PullAllScreensTest(private val screen: PulledScreen) {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-all-${servers.incrementAndGet()}")

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private var controller: ActivityController<MainActivity>? = null
    private var followedBefore = false
    private val framesPausedBefore = ShadowChoreographer.isPaused()
    private val latches = mutableListOf<CountDownLatch>()

    /** What every request of the app fails with, before it leaves the process; null: it is sent. */
    private val fault = AtomicReference<IOException?>()

    private val followsDownloads by lazy {
        DownloadGate::class.java.getDeclaredField("started").apply { isAccessible = true }.get(null) as AtomicBoolean
    }

    /** A new process has no download manager: one of an earlier test's application cannot be driven by this one's. */
    private fun dropDownloadManager() {
        val manager = DownloadUtil::class.java.getDeclaredField("downloadManager").apply { isAccessible = true }
        try {
            (manager.get(null) as DownloadManager?)?.release()
        } catch (e: IllegalArgumentException) {
            // Robolectric dropped the receiver with that test's application.
            if (e.message?.startsWith("Receiver not registered") != true) throw e
        }
        for (name in listOf("downloadManager", "downloaderManager", "downloadNotificationHelper")) {
            DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, null)
        }
    }

    @Before
    fun setUp() {
        // No media session in this process: the screens' browser then never connects.
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(application).declareComponentUnbindable(ComponentName(application, MediaService::class.java))
        // The gate that holds downloads back is not what is tested, and it keeps the application it started with.
        followedBefore = followsDownloads.getAndSet(true)
        dropDownloadManager()
        server.setUp()
        // After the sign-in, which makes the client that the screens use.
        answerOnTheMainThread()
        deviceNetwork(true)
    }

    /**
     * On Android, Retrofit calls back on the main thread. It does not take Robolectric's virtual machine for Android, so
     * the clients of the podcasts and of the music folders would call back on the HTTP thread, where a screen's
     * `LiveData.setValue` throws and the answer is lost. The executor is set in each client's own call adapter factory, so
     * the change ends with the client.
     */
    private val failable = mutableSetOf<Retrofit>()

    private fun answerOnTheMainThread() {
        // The screens' client, and the one the library's own passes use for this server.
        val library = runBlocking(Dispatchers.IO) { LibraryGraph.remoteFactory.clientForServer(subsonic.serverId) }
        for ((subsonicClient, onMain) in listOfNotNull(App.getSubsonicClientInstance(false) to true, library?.let { it to false })) for (getter in subsonicClient.javaClass.methods.filter { it.parameterCount == 0 && it.name.endsWith("Client") }) {
            val client = getter.invoke(subsonicClient)!!
            client.javaClass.declaredFields.filter { it.name.endsWith("Service") }
                .forEach { answerOnTheMainThread(client, it.name, onMain) }
        }
    }

    /** @param onMain the screens' client; the library's passes are waited for by tests and keep their own threads */
    private fun answerOnTheMainThread(client: Any, serviceField: String, onMain: Boolean) {
        val service = client.javaClass.getDeclaredField(serviceField).apply { isAccessible = true }.get(client)!!
        val handler = Proxy.getInvocationHandler(service)
        val retrofit = handler.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }.get(handler) as Retrofit
        val factory = retrofit.callAdapterFactories().single { it.javaClass.simpleName == "DefaultCallAdapterFactory" }
        if (onMain) factory.javaClass.getDeclaredField("callbackExecutor").apply { isAccessible = true }
            .set(factory, Executor { Handler(Looper.getMainLooper()).post(it) })
        val calls = Retrofit::class.java.getDeclaredField("callFactory").apply { isAccessible = true }
        if (failable.add(retrofit)) {
            calls.set(retrofit, (calls.get(retrofit) as OkHttpClient).newBuilder()
                .addInterceptor { chain -> fault.get()?.let { throw it }; chain.proceed(chain.request()) }.build())
        }
    }

    @After
    fun tearDown() {
        latches.forEach { it.countDown() }
        server.otherwise = { null }
        // A screen left open would go on following the connection during the tests that come after.
        controller?.pause()?.stop()?.destroy()
        deviceNetwork(true)
        ShadowChoreographer.setPaused(framesPausedBefore)
        server.tearDown()
        dropDownloadManager()
        followsDownloads.set(followedBefore)
        dropCachedClients()
        com.gesaracino.cithara.testutil.forgetOutstandingPings()
    }

    /**
     * The library keeps one client for each server id, for the whole process, and a client keeps the application it was
     * made in, with that application's screens. Each test here has its own server id, so without this every screen of
     * every test would stay in memory and the run of the whole unit suite would have no memory left.
     */
    private fun dropCachedClients() {
        val factory = (LibraryGraph::class.java.getDeclaredField("remoteFactory\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value!!
        val cache = factory.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(factory) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }

    // ---- the device's network, through the callback the app registers

    /** @param delivered false: the main thread does not run before this returns, so nothing has been told of it yet */
    private fun deviceNetwork(has: Boolean, delivered: Boolean = true) {
        val manager = ApplicationProvider.getApplicationContext<Application>()
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (has) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        val network = manager.activeNetwork!!
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        NetworkGraph.networkSnapshot // builds the monitor
        val monitor = (NetworkGraph::class.java.getDeclaredField("connectivityMonitor\$delegate")
            .apply { isAccessible = true }.get(NetworkGraph) as Lazy<*>).value
        val callback = NetworkCallbackConnectivityMonitor::class.java.getDeclaredField("callback")
            .apply { isAccessible = true }.get(monitor) as ConnectivityManager.NetworkCallback
        callback.onCapabilitiesChanged(network, capabilities)
        if (delivered) idle()
    }

    // ---- the screen under test

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun after(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun quiet() {
        server.awaitQuiet()
        after(400)
        server.awaitQuiet()
    }

    private val activity get() = controller!!.get()

    private fun all(manager: FragmentManager): List<Fragment> =
        manager.fragments.flatMap { listOf(it) + all(it.childFragmentManager) }

    private fun fragments(name: String) = all(activity.supportFragmentManager).filter { it.javaClass.simpleName == name }

    private fun pager(page: Int) {
        fragments("HomeFragment").single().requireView().findViewById<ViewPager2>(R.id.homeViewPager)
            .setCurrentItem(page, false)
        quiet()
    }

    private fun open() {
        server.albumsHaveAYear = screen.savedYears
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        quiet()
        if (screen.page != null) {
            if (screen.page != 0) pager(screen.page)
        } else {
            activity.navController.navigate(screen.destination, screen.arguments())
            quiet()
        }
        if (screen.savedYears) {
            runBlocking { LibraryGraph.albumRepository.refreshCatalogue(true) }
            quiet()
        }
        server.forget()
        // From here the clock moves only when a test moves it: a turning spinner would else run past a message.
        ShadowChoreographer.setPaused(true)
    }

    /** The user goes elsewhere. Nothing is waited for: the pull's answers are still held back. */
    private fun leave() {
        if (screen.page != null) {
            fragments("HomeFragment").single().requireView().findViewById<ViewPager2>(R.id.homeViewPager)
                .setCurrentItem(if (screen.page == 0) 1 else 0, false)
        } else {
            activity.navController.navigate(R.id.homeFragment)
        }
        after(1_000)
    }

    private val root: View get() = fragments(screen.fragment).single().requireView()

    private fun id(name: String): Int =
        activity.resources.getIdentifier(name, "id", activity.packageName).also { check(it != 0) { "no view id $name" } }

    private val swipe: SwipeRefreshLayout get() = root.findViewById(id(screen.swipe))

    private fun emptyText(): String =
        root.findViewById<TextView>(id(screen.emptyText)).let { if (it.isShown) it.text.toString() else "" }

    private val retry: View get() = root.findViewById(id(screen.retry))

    private fun gesture() {
        val layout = swipe
        layout.isRefreshing = true
        ReflectionHelpers.getField<SwipeRefreshLayout.OnRefreshListener>(layout, "mListener").onRefresh()
        idle()
    }

    private fun views(view: View): List<View> = listOf(view) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun inWindow(id: Int) = views(activity.window.decorView).filter { it.id == id && it.isShown }

    private fun bars() = inWindow(com.google.android.material.R.id.snackbar_text).map { (it as TextView).text.toString() }

    /** A sync may try again after a moment: the clock goes on until the bar is there. */
    private fun awaitBar() = server.await("the bar; ${page()}") {
        after(100)
        bars().isNotEmpty()
    }

    private fun tapTryAgain() {
        val button = inWindow(com.google.android.material.R.id.snackbar_action).single() as Button
        assertEquals(text(R.string.offline_sheet_try_again), button.text.toString())
        button.performClick()
        after(400)
    }

    private fun text(id: Int) = activity.getString(id)

    private fun asked() = server.named().filterNot { it.startsWith("getCoverArt") }.groupingBy { it }.eachCount()

    /** The operation of a request, without what it names. */
    private fun operation(request: String) = request.substringBefore('(').substringBefore(':')

    private fun failed(): MockResponse = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""").build()

    /** Holds the answers of the pull back until the latch is opened; with [fail] they then get none. */
    private fun hold(fail: Boolean = false, only: Set<String>? = null): CountDownLatch = CountDownLatch(1).also { latch ->
        latches += latch
        server.otherwise = {
            // [only]: the page the user goes to and the reachability check are answered.
            if (only == null || only.any { asked -> operation(asked) == it }) {
                latch.await(20, TimeUnit.SECONDS)
                if (fail) server.dropped() else null
            } else {
                null
            }
        }
    }

    private fun page() = "page shows " +
        views(root).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun assertSilent() {
        assertEquals("no message", emptyList<String>(), bars())
        assertFalse("no spinner", swipe.isRefreshing)
    }

    private fun texts() = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun assertShowsTheAnswer() {
        // Room delivers on its own threads, which [quiet] does not see: the screen is waited for, then asserted.
        runCatching {
            server.await("the answer on the screen") {
                after(100)
                texts().let { texts -> screen.shows.all { name -> texts.any { it.contains(FRESH + name, ignoreCase = true) } } }
            }
        }
        val texts = texts()
        screen.shows.forEach { name ->
            assertTrue("'$FRESH$name' is shown: $texts", texts.any { it.contains(FRESH + name, ignoreCase = true) })
        }
    }

    /** A second loading sign beside the spinner. */
    private fun otherSigns() =
        views(root).filter { it is android.widget.ProgressBar && it.isShown }.map { "progress" } +
            texts().filter { it == text(R.string.section_loading) }

    private fun assertOneSignWhileThePullRuns() {
        assertFalse("no Retry while it runs", retry.isShown)
        assertEquals("one loading sign", emptyList<String>(), otherSigns())
        after(3_100)
        assertEquals(page(), text(R.string.pull_slow_title), emptyText())
        assertFalse("no Retry while it runs", retry.isShown)
        assertEquals("one loading sign", emptyList<String>(), otherSigns())
        assertSilent()
    }

    /** The user goes to another screen and comes back: the view of this one is shown, or made, again. */
    private fun leaveAndComeBack() {
        leave()
        if (screen.page != null) {
            fragments("HomeFragment").single().requireView().findViewById<ViewPager2>(R.id.homeViewPager)
                .setCurrentItem(screen.page, false)
        } else {
            activity.navController.navigateUp()
        }
        after(1_000)
    }

    // ---- the rows

    /** What the user can change while a pull runs: a heart, a playlist and a listening position. */
    private fun userChanges() {
        FavoriteMutationVersion.changed(subsonic.serverId)
        runBlocking(Dispatchers.IO) { LibraryGraph.playlistRevision.mutate(subsonic.serverId) { } }
        val point = Preferences.saveResumePoint("s9", 1_000L, "Saved", null, null, null, null, null, 9_000L)!!
        Preferences.acknowledgeResumePoint(subsonic.serverId, point)
    }

    private fun scanning() = server.ok(""","scanStatus":{"scanning":true,"count":1}""")

    private fun slowWithNothingSaved() {
        val latch = CountDownLatch(1).also { latches += it }
        server.otherwise = { latch.await(20, TimeUnit.SECONDS); null }
        gesture()
        server.awaitHeld()
        assertOneSignWhileThePullRuns()
        latch.countDown()
        quiet()
        assertEquals(page(), "", emptyText())
    }

    @Test
    fun withNothingSavedAfterNoAnswerASlowPullSaysTheServerIsTakingLonger() {
        server.otherwise = { server.dropped() }
        open()
        slowWithNothingSaved()
    }

    @Test
    fun withNothingSavedAfterAnErrorASlowPullSaysTheServerIsTakingLonger() {
        server.otherwise = { if (it == "ping") null else failed() }
        open()
        slowWithNothingSaved()
    }

    @Test
    fun aPullDuringTheOpeningLoadShowsNoSecondSign() {
        controller = Robolectric.buildActivity(MainActivity::class.java)
        val latch = CountDownLatch(1).also { latches += it }
        server.otherwise = { latch.await(20, TimeUnit.SECONDS); null }
        controller!!.setup()
        server.awaitHeld()
        if (screen.page == null) {
            activity.navController.navigate(screen.destination, screen.arguments())
        } else if (screen.page != 0) {
            fragments("HomeFragment").single().requireView().findViewById<ViewPager2>(R.id.homeViewPager)
                .setCurrentItem(screen.page, false)
        }
        server.awaitHeld()
        ShadowChoreographer.setPaused(true)
        gesture()
        server.awaitHeld()
        assertEquals("during", emptyList<String>(), otherSigns())
        after(3_100)
        assertEquals("after three seconds", emptyList<String>(), otherSigns())
    }

    @Test
    fun aReconnectTakesThePullsWordsOffThePage() {
        server.otherwise = { if (it == "ping") null else server.dropped() }
        open()
        gesture()
        quiet()
        val said = emptyText()
        assertEquals(page(), text(R.string.offline_sheet_server_title_no_server), said)
        deviceNetwork(false)
        quiet()
        deviceNetwork(true)
        quiet()
        assertFalse(page(), emptyText() == said)
    }

    @Test
    fun tryAgainWithoutANetworkSaysThereIsNoConnection() {
        open()
        val failing = screen.failing ?: screen.requests.keys.last()
        server.otherwise = { if (it == operation(failing)) failed() else null }
        gesture()
        quiet()
        awaitBar()
        deviceNetwork(false)
        quiet()
        server.forget()
        tapTryAgain()
        assertEquals(page(), listOf(text(R.string.offline_sheet_network_title)), bars())
        assertEquals(emptyMap<String, Int>(), asked())
        // Back online, a new pull says nothing. That "Try again" asks only what failed is checked in
        // [aPartThatFailsIsSaidAndTryAgainAsksOnlyThatOne]; the network's return takes this message and its button away.
        server.otherwise = { null }
        deviceNetwork(true)
        quiet()
        server.forget()
        gesture()
        quiet()
        assertSilent()
    }

    @Test
    fun theAnswerIsShownWhenTheUserComesBackBeforeIt() {
        open()
        server.mark = FRESH
        val latch = hold(only = screen.requests.keys)
        gesture()
        server.awaitHeld()
        leaveAndComeBack()
        server.awaitHeld()
        latch.countDown()
        quiet()
        assertShowsTheAnswer()
        assertEquals("nothing is asked a second time", screen.requests, asked().filterKeys { it in screen.requests })
    }

    @Test
    fun anOpeningAnswerThatComesAfterAFailedPullIsShown() {
        // Nothing is saved: the screen is opened before the server has answered anything.
        server.mark = FRESH
        controller = Robolectric.buildActivity(MainActivity::class.java)
        val latch = CountDownLatch(1).also { latches += it }
        val pulled = AtomicBoolean()
        server.otherwise = {
            when {
                it == "ping" -> null
                // What the pull sends by itself gets no answer.
                pulled.get() && latch.count > 0 -> server.dropped()
                else -> { latch.await(20, TimeUnit.SECONDS); null }
            }
        }
        controller!!.setup()
        server.awaitHeld()
        if (screen.page == null) {
            activity.navController.navigate(screen.destination, screen.arguments())
        } else if (screen.page != 0) {
            fragments("HomeFragment").single().requireView().findViewById<ViewPager2>(R.id.homeViewPager)
                .setCurrentItem(screen.page, false)
        }
        server.awaitHeld()
        ShadowChoreographer.setPaused(true)
        pulled.set(true)
        gesture()
        after(500)
        server.awaitHeld()
        latch.countDown()
        quiet()
        after(400)
        assertShowsTheAnswer()
    }

    @Test
    fun aPullThatSucceedsAsksEachThingOnceShowsTheAnswerAndSaysNothing() {
        open()
        server.mark = FRESH
        gesture()
        quiet()
        assertEquals("the HTTP cache may not answer a pull", emptyList<String>(), server.cacheable().filter { it in screen.requests })
        assertShowsTheAnswer()
        assertEquals(screen.requests, asked())
        assertEquals(page(), "", emptyText())
        assertSilent()
    }

    @Test
    fun afterTheUserLeftNothingIsSaid() {
        open()
        val latch = hold(fail = true, only = screen.requests.keys)
        gesture()
        server.awaitHeld()
        leave()
        latch.countDown()
        quiet()
        after(400)
        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun anAutomaticRefreshThatFailsIsQuiet() {
        server.serverAnswers = false
        open()
        quiet()
        assertEquals("after opening", emptyList<String>(), bars())
        // The network returns: the app checks the server again, and that fails too.
        deviceNetwork(false)
        deviceNetwork(true)
        quiet()
        assertEquals("after a reconnect", emptyList<String>(), bars())
        assertFalse("no spinner", swipe.isRefreshing)
        leaveAndComeBack()
        quiet()
        assertEquals("after a return", emptyList<String>(), bars())
        assertFalse("no spinner", swipe.isRefreshing)

        // While the server counts as unreachable the app sends the check alone, so most screens have refreshed nothing
        // yet. Now the check is answered and every read fails: the screen's content is asked for again.
        server.serverAnswers = true
        val latch = CountDownLatch(1).also { latches += it }
        server.otherwise = { if (it == "ping") null else { latch.await(20, TimeUnit.SECONDS); failed() } }
        server.forget()
        deviceNetwork(false)
        deviceNetwork(true)
        server.await("the screen's content is asked for again; ${page()}") {
            after(100)
            asked().keys.any { it in screen.requests }
        }
        assertFalse("no spinner while it runs", swipe.isRefreshing)
        latch.countDown()
        quiet()
        assertEquals("after a refresh that failed; ${page()}", emptyList<String>(), bars())
        assertFalse("no spinner", swipe.isRefreshing)
        leaveAndComeBack()
        quiet()
        assertEquals("after another return", emptyList<String>(), bars())
        assertFalse("no spinner", swipe.isRefreshing)
        assertEquals("no dialog", emptyList<Any>(), ShadowDialog.getShownDialogs())
    }

    /**
     * The row above has nothing saved. Here the content is on the screen and saved when the refreshes that nobody asked
     * for get no answer, an error or an unreadable one.
     */
    @Test
    fun anAutomaticRefreshThatFailsLeavesTheSavedContentInPlace() {
        // A mark that no heading or button has: what is looked for is the content itself.
        server.mark = SAVED
        open()
        assertSavedContent("before any failure")
        val rows = savedRows()
        val failures = listOf<Pair<String, () -> MockResponse>>(
            "no answer" to { server.dropped() },
            "error answer" to { failed() },
            "unreadable answer" to { unreadable() },
        )
        for ((kind, answer) in failures) {
            server.otherwise = { if (it == "ping") null else answer() }
            val asked = mutableSetOf<String>()
            fun after(refresh: String, trigger: () -> Unit) {
                ageSavedReads()
                server.forget()
                trigger()
                quiet()
                asked += asked().keys.filter { it in screen.requests }
                assertSavedContent("$kind, $refresh")
                assertEquals("$kind, $refresh: no bar", emptyList<String>(), bars())
                assertFalse("$kind, $refresh: no spinner", swipe.isRefreshing)
            }
            after("the network's return") {
                deviceNetwork(false)
                quiet()
                deviceNetwork(true)
            }
            after("the return to the screen") { if (screen.page == null) leaveByNavigationAndComeBack() else leaveAndComeBack() }
            afterAChange()?.let { change -> after("the read after a change", change) }
            // What has no copy in the database is not on a new screen before its answer.
            if (screen.toString() !in WITHOUT_A_SAVED_COPY) after("a new opening") { openAnew() }
            assertFalse("$kind: nothing was refreshed; ${page()}", asked.isEmpty())
            rows.forEach { (table, count) ->
                assertTrue("$kind: rows of $table were deleted", savedRows().getValue(table) >= count)
            }
            // What is saved, read by a new screen without a network. A list kept in the HTTP cache alone does not
            // survive every failed answer: see [FailedOpeningKeepsSavedListsTest].
            if (screen.toString() !in WITHOUT_A_SAVED_COPY || kind == "no answer") {
                deviceNetwork(false)
                quiet()
                openAnew()
                assertSavedContent("$kind, then opened without a network")
            }
            server.otherwise = { null }
            deviceNetwork(false)
            quiet()
            deviceNetwork(true)
            quiet()
        }
    }

    /** The content is shown, nothing covers it, and each entry can be tapped. */
    private fun assertSavedContent(case: String) {
        // Room delivers on its own threads, which [quiet] does not see: the screen is waited for, then asserted.
        runCatching { server.await("the saved content") { after(100); screen.shows.all { SAVED + it in texts() } } }
        for (name in screen.shows) {
            val entries = views(root).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() == SAVED + name }
            assertTrue("$case: '$SAVED$name' is shown; ${page()}", entries.isNotEmpty())
            assertTrue(
                "$case: '$SAVED$name' can be tapped",
                entries.any { entry ->
                    generateSequence<View>(entry) { it.parent as? View }.takeWhile { it !== root }
                        .any { it.isEnabled && it.hasOnClickListeners() }
                },
            )
        }
        // The place where a screen says what happened holds nothing, or the quiet line over the content.
        assertTrue("$case: ${emptyText()}", emptyText() in listOf("", text(R.string.section_update_failed)))
    }

    /** The rows the app saved, counted table by table; the server's own where a table has the column. */
    private fun savedRows(): Map<String, Int> = runBlocking(Dispatchers.IO) {
        val database = LibraryGraph.database.openHelper.writableDatabase
        fun names(sql: String, column: String) = database.query(sql).use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(cursor.getColumnIndexOrThrow(column)) else null }.toList()
        }
        names("SELECT name FROM sqlite_master WHERE type = 'table'", "name").associateWith { table ->
            val own = "server_id" in names("PRAGMA table_info(`$table`)", "name")
            database.query(
                "SELECT COUNT(*) FROM `$table`" + if (own) " WHERE server_id = ?" else "",
                if (own) arrayOf<Any>(subsonic.serverId) else arrayOf(),
            ).use { it.moveToFirst(); it.getInt(0) }
        }
    }

    /** The saved reads are as old as after some days away: the app reads them again by itself. */
    private fun ageSavedReads() = runBlocking(Dispatchers.IO) {
        LibraryGraph.database.openHelper.writableDatabase.execSQL(
            "UPDATE library_sync_state SET last_success_at = 0, last_attempt_at = 0, last_full_pass_at = 0, " +
                "change_token = NULL WHERE server_id = ?",
            arrayOf<Any>(subsonic.serverId),
        )
    }

    /**
     * The read a screen makes by itself after a change of the user, for the screens whose loaded content neither the
     * network's return nor a return to them reads again.
     */
    private fun afterAChange(): (() -> Unit)? {
        val owner = { fragments(screen.fragment).single() }
        return when (screen.toString()) {
            "Podcasts" -> ({
                ViewModelProvider(activity)[PodcastViewModel::class.java].run {
                    refreshPodcastChannelsAfterWrite()
                    refreshNewestPodcastEpisodesAfterWrite()
                }
            })
            "Radio" -> ({ ViewModelProvider(activity)[RadioViewModel::class.java].reloadInternetRadioStations() })
            "Channel" -> ({ ViewModelProvider(owner())[PodcastChannelPageViewModel::class.java].refreshAfterWrite() })
            else -> null
        }
    }

    /** The screen as a new opening of the app's window makes it: new view models, which read what is saved. */
    private fun openAnew() {
        ShadowChoreographer.setPaused(framesPausedBefore)
        controller!!.pause().stop().destroy()
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        quiet()
        if (screen.page != null) {
            if (screen.page != 0) pager(screen.page)
        } else {
            activity.navController.navigate(screen.destination, screen.arguments())
            quiet()
        }
        ShadowChoreographer.setPaused(true)
    }

    /**
     * Choosing another music folder reloads by itself. The screens that do: those that observe the chosen folder, and of
     * the song lists those of a genre or a year (`SongListPageViewModel.folderDependent`), not the starred one.
     */
    @Test
    fun anotherMusicFolderWhileTheServerFailsIsQuiet() {
        if (screen.toString() !in FOLLOWS_THE_MUSIC_FOLDER) return
        open()
        val main = ViewModelProvider(activity)[MainViewModel::class.java]
        fun choose(folder: String?) {
            main.setActiveMusicFolderId(folder)
            quiet()
        }
        // The folder is visited once with a server that answers: what can be saved of it then is.
        choose("1")
        choose(null)
        val failures = listOf<Pair<String?, () -> Unit>>(
            "1" to { server.otherwise = { if (it == "ping") null else failed() } },
            null to { server.otherwise = { if (it == "ping") null else server.dropped() } },
        )
        for ((folder, fail) in failures) {
            fail()
            server.forget()
            choose(folder)
            val case = "folder $folder; ${page()}"
            assertFalse("$case: the server is asked", asked().isEmpty())
            assertEquals("$case: no bar", emptyList<String>(), bars())
            assertFalse("$case: no spinner", swipe.isRefreshing)
            // A genre's songs are a sample that is not saved, and the other folder's may not stay.
            if (screen.toString() != "Song list") assertContentStays(case)
        }
    }

    // ---- the one table: what each outcome of a pull says, on every screen

    /**
     * @param bar the words of the message bar, over saved content
     * @param page the words in the page, with nothing saved
     */
    private class Outcome(val name: String, val bar: Int, val page: Int, val arrange: () -> Unit)

    private fun said(title: Int, name: String, arrange: () -> Unit) = Outcome(name, title, title, arrange)

    private fun outcomes() = listOf(
        said(R.string.offline_sheet_network_title, "no network") { deviceNetwork(false); quiet() },
        said(R.string.pull_unreachable_title, "connection refused") { fault.set(ConnectException("Connection refused")) },
        said(R.string.offline_sheet_host_title_no_server, "host not found") { fault.set(UnknownHostException("host")) },
        said(R.string.offline_sheet_tls_title_no_server, "certificate") { fault.set(SSLHandshakeException("certificate")) },
        said(R.string.offline_sheet_server_title_no_server, "no answer") { fault.set(SocketTimeoutException("timeout")) },
        said(R.string.section_update_failed, "error answer") { server.otherwise = { if (it == "ping") null else failed() } },
        said(R.string.section_update_failed, "unreadable answer") { server.otherwise = { if (it == "ping") null else unreadable() } },
        said(R.string.section_update_failed, "malformed JSON") { server.otherwise = { if (it == "ping") null else malformed() } },
        said(R.string.section_update_failed, "answer without a list") { server.otherwise = { if (it == "ping") null else server.ok("") } },
    )

    private fun unreadable(): MockResponse =
        MockResponse.Builder().addHeader("Content-Type", "application/json").body("[1]").build()

    /** JSON that Gson's reader calls malformed: a name without its colon. */
    private fun malformed(): MockResponse =
        MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"subsonic-response" 1}""").build()

    private fun recover() {
        fault.set(null)
        server.otherwise = { null }
        deviceNetwork(true)
        quiet()
    }

    private fun actions() = inWindow(com.google.android.material.R.id.snackbar_action).map { (it as Button).text.toString() }

    private fun assertOneBar(case: String, words: Int, retry: Boolean = true) {
        assertEquals("$case; ${page()}", listOf(text(words)), bars())
        assertEquals("$case: its button", if (retry) listOf(text(R.string.offline_sheet_try_again)) else emptyList(), actions())
        assertFalse("$case: no spinner", swipe.isRefreshing)
        assertFalse("$case: the page offers nothing beside the bar", this.retry.isShown)
        var bar: View = inWindow(com.google.android.material.R.id.snackbar_text).single()
        while (bar !is Snackbar.SnackbarLayout) bar = bar.parent as View
        var place: View = activity.findViewById(R.id.player_bottom_sheet)
        while (place !is CoordinatorLayout) place = place.parent as View
        assertSame("$case: the bar is at the app's one place", place, bar.parent)
    }

    private fun assertContentStays(case: String) {
        val texts = texts()
        screen.shows.forEach { name ->
            assertTrue("$case: '$name' stays: $texts", texts.any { it.contains(name, ignoreCase = true) })
        }
    }

    /** The bar's time passes. */
    private fun barGone() {
        after(30_000)
        assertEquals("the bar has its time", emptyList<String>(), bars())
    }

    /** A gesture is reported 200 ms after the release, which the three seconds count from: 2.5 s and 3.1 s of them. */
    private fun assertSpinnerForThreeSeconds(case: String) {
        after(2_300)
        assertTrue("$case: the spinner is on at 2.5 s", swipe.isRefreshing)
        assertEquals("$case: nothing is said while it runs", emptyList<String>(), bars())
        after(600)
        assertFalse("$case: the spinner is gone at 3.1 s", swipe.isRefreshing)
        after(2_000)
        assertFalse("$case: it does not come back", swipe.isRefreshing)
        assertEquals("$case: nothing is said while it runs", emptyList<String>(), bars())
    }

    // ---- the rows

    @Test
    fun overSavedContentEachOutcomeIsOneBarWithItsWords() {
        open()
        for (outcome in outcomes()) {
            outcome.arrange()
            server.forget()
            gesture()
            awaitBar()
            quiet()
            assertOneBar(outcome.name, outcome.bar)
            assertContentStays(outcome.name)
            if (outcome.name == "no network") {
                assertEquals("nothing is sent", emptyMap<String, Int>(), asked())
                recover()
                assertEquals("the network's return takes the words away", emptyList<String>(), bars())
            } else {
                recover()
                barGone()
            }
        }
        // An answer: asked once, shown, and no message anywhere.
        server.forget()
        server.mark = FRESH
        gesture()
        quiet()
        assertEquals(screen.requests, asked())
        assertEquals("the HTTP cache may not answer a pull", emptyList<String>(), server.cacheable().filter { it in screen.requests })
        assertShowsTheAnswer()
        assertEquals(page(), "", emptyText())
        assertSilent()
    }

    @Test
    fun aPartThatFailsIsSaidAndTryAgainAsksOnlyThatOne() {
        open()
        val failing = screen.failing ?: screen.requests.keys.last()
        // A test's answer is asked by operation, without the list type.
        server.otherwise = { if (it == operation(failing)) failed() else null }
        gesture()
        quiet()
        awaitBar()
        // A screen of one part cannot be refreshed in part.
        assertOneBar("one part fails", if (screen.failing != null) R.string.pull_partial_title else R.string.section_update_failed)
        server.otherwise = { null }
        server.forget()
        tapTryAgain()
        quiet()
        // A part of two requests asks both again.
        val again = if (screen.failing != null) one(failing) else screen.requests
        assertEquals(again, asked())
        assertSilent()
    }

    @Test
    fun theUsersChangeAndAServerScanAreSaidAsTheyAre() {
        open()
        val latch = hold(only = screen.requests.keys)
        gesture()
        server.awaitHeld()
        userChanges()
        latch.countDown()
        quiet()
        val change = screen.userChange
        if (change == null) {
            assertSilent()
        } else {
            awaitBar()
            assertOneBar("the user's change", change)
            barGone()
        }

        server.otherwise = { if (it == "getScanStatus") scanning() else null }
        gesture()
        quiet()
        if (screen.scanned) {
            awaitBar()
            assertOneBar("a scan", R.string.pull_scanning_body, retry = false)
        } else {
            assertSilent()
        }
    }

    @Test
    fun theSpinnerHasThreeSecondsFromEachReleaseOrTap() {
        open()
        // A silent server; a second pull has three seconds again and sends nothing more.
        var latch = hold(fail = true, only = screen.requests.keys)
        server.forget()
        gesture()
        server.awaitHeld()
        assertSpinnerForThreeSeconds("the pull")
        val sent = asked()
        gesture()
        assertSpinnerForThreeSeconds("the second pull")
        assertEquals("the second pull sends nothing more", sent, asked())
        latch.countDown()
        awaitBar()
        quiet()
        assertOneBar("silent, then failed", R.string.offline_sheet_server_title_no_server)

        // The same from "Try again".
        latch = hold(only = screen.requests.keys)
        tapTryAgain()
        server.awaitHeld()
        after(2_100)
        assertTrue("Try again: the spinner is on at 2.5 s", swipe.isRefreshing)
        after(600)
        assertFalse("Try again: the spinner is gone at 3.1 s", swipe.isRefreshing)
        latch.countDown()
        quiet()
        assertSilent()

        // A quick answer: the spinner stops with it.
        latch = hold(only = screen.requests.keys)
        server.mark = FRESH
        server.forget()
        gesture()
        server.awaitHeld()
        gesture()
        server.awaitHeld()
        after(1_000)
        assertTrue("until the answer", swipe.isRefreshing)
        latch.countDown()
        quiet()
        assertFalse("with the answer", swipe.isRefreshing)
        assertEquals("one request each, also after a second pull", screen.requests, asked())
        assertShowsTheAnswer()
        assertSilent()

        // Nothing to wait for: the spinner stops and the words come at once.
        fault.set(ConnectException("Connection refused"))
        gesture()
        after(400)
        // The pass ends on a thread of its own: it is waited for, and the clock goes on 2 s at most.
        var waited = 0
        while (bars().isEmpty() && waited < 2_000) {
            for (turn in 1..50) if (bars().isEmpty()) { Thread.sleep(10); idle() }
            if (bars().isEmpty()) after(100).also { waited += 100 }
        }
        assertOneBar("refused", R.string.pull_unreachable_title)
        recover()
        barGone()

        // Without a network the gesture says so at once.
        deviceNetwork(false)
        quiet()
        gesture()
        after(400)
        assertOneBar("no network", R.string.offline_sheet_network_title)
        recover()
        barGone()

        // One part quick and one silent: the spinner the same, nothing said until the last one ended.
        val silent = screen.failing ?: return
        latch = hold(fail = true, only = setOf(silent))
        gesture()
        server.awaitHeld()
        assertSpinnerForThreeSeconds("one silent part")
        latch.countDown()
        awaitBar()
        quiet()
        assertOneBar("the last part failed", R.string.pull_partial_title)
    }

    @Test
    fun withNothingSavedEachOutcomeIsSaidInThePageOnly() {
        server.otherwise = { server.dropped() }
        open()
        server.otherwise = { null }
        for (outcome in outcomes()) {
            outcome.arrange()
            gesture()
            quiet()
            val own = screen.ownFailureWords?.takeIf { outcome.name in screen.ownFailureOutcomes }
            if (own == null) {
                assertEquals("${outcome.name}; ${page()}", text(outcome.page), emptyText())
            } else {
                assertTrue("${outcome.name}: the screen's own words; ${page()}", text(own) in texts())
                assertFalse("${outcome.name}: not both", text(outcome.page) in texts())
            }
            val offered = if (own != null && screen.ownRetry != null) root.findViewById<View>(id(screen.ownRetry!!)) else retry
            assertTrue("${outcome.name}: Try again is offered", offered.isShown)
            assertSilent()
            fault.set(null)
            deviceNetwork(true)
            server.otherwise = { server.dropped() }
            quiet()
        }

        // The user's own change, where it holds the whole answer back.
        if (screen.userChange == R.string.section_update_failed) {
            server.otherwise = { null }
            val held = hold(only = screen.requests.keys)
            gesture()
            server.awaitHeld()
            userChanges()
            held.countDown()
            quiet()
            assertEquals("the user's change; ${page()}", text(R.string.section_update_failed), emptyText())
            assertTrue("the user's change: Try again is offered", retry.isShown)
            assertSilent()
        }
        // The page as a server that does not answer leaves it. What "Retry" then asks is the next row's.
        server.otherwise = { server.dropped() }
        gesture()
        quiet()

        // "Retry": the same three seconds from the tap, and the sentence for a slow server only after them.
        val latch = CountDownLatch(1).also { latches += it }
        server.otherwise = { latch.await(20, TimeUnit.SECONDS); null }
        retry.performClick()
        idle()
        server.awaitHeld()
        assertEquals("one loading sign", emptyList<String>(), otherSigns())
        after(2_500) // a tap is its own release
        assertTrue("the spinner is on at 2.5 s", swipe.isRefreshing)
        assertFalse(page(), emptyText() == text(R.string.pull_slow_title))
        assertFalse("no Retry while it runs", retry.isShown)
        after(600)
        assertFalse("the spinner is gone at 3.1 s", swipe.isRefreshing)
        assertEquals(page(), text(R.string.pull_slow_title), emptyText())
        assertFalse("no Retry while it runs", retry.isShown)
        assertEquals("one loading sign", emptyList<String>(), otherSigns())
        assertSilent()
        latch.countDown()
        quiet()
        assertEquals("the sentence goes with the answer", false, emptyText() == text(R.string.pull_slow_title))
        assertSilent()
    }

    @Test
    fun withNothingSavedThePageSaysWhatHappenedAndOffersTryAgain() {
        server.otherwise = { server.dropped() }
        open()
        gesture()
        quiet()
        assertEquals(text(R.string.offline_sheet_server_title_no_server), emptyText())
        assertTrue("Try again is offered", retry.isShown)
        assertSilent()
        server.otherwise = { null }
        server.forget()
        retry.performClick()
        quiet()
        // The answer ends the unreachable state, so other screens reload too; this screen's requests are what counts.
        val size = screen.ownPageSize
        val mine = asked().filterKeys { it in screen.nothingSaved }
            .mapValues { (request, times) -> if (size == null) times else server.askedWithSize(request, size) }
        assertEquals(screen.nothingSaved, mine)
        assertFalse("Try again is gone", retry.isShown)
    }

    /** Where the screen is the catalogue only: in a screen of several parts the other parts leave something to show. */
    @Test
    fun aScanWithNothingSavedIsSaidInThePage() {
        if (!screen.scanned || screen.failing != null) return
        // A first scan that has read no album yet: nothing can be saved.
        server.otherwise = {
            when (it) {
                "getScanStatus" -> scanning()
                "getAlbumList2" -> server.ok(""","albumList2":{}""")
                else -> null
            }
        }
        open()
        gesture()
        quiet()
        assertEquals("a scan; ${page()}", text(R.string.pull_scanning_title), emptyText())
        assertTrue("Try again is offered", retry.isShown)
        assertSilent()
    }

    @Test
    fun theMessageFollowsTheScreenThroughItsLife() {
        open()
        fun fail() {
            server.otherwise = { if (it == "ping") null else failed() }
            gesture()
            awaitBar()
            quiet()
        }
        // A new pull takes the old bar away.
        fail()
        val latch = hold(only = screen.requests.keys)
        gesture()
        after(400)
        assertEquals("a new pull", emptyList<String>(), bars())
        latch.countDown()
        quiet()
        assertSilent()

        // A pull that ends in the background says it on the return.
        val away = hold(fail = true, only = screen.requests.keys)
        gesture()
        server.awaitHeld()
        controller!!.pause().stop()
        away.countDown()
        quiet()
        controller!!.start().resume()
        awaitBar()
        assertEquals("on the return", listOf(text(R.string.offline_sheet_server_title_no_server)), bars())
        recover()
        barGone()

        // Leaving takes the bar away, and nothing comes later.
        fail()
        server.otherwise = { null }
        leaveAndComeBack()
        quiet()
        after(1_000)
        assertEquals("after leaving and coming back", emptyList<String>(), bars())
        fail()
        server.otherwise = { null }
        leave()
        quiet()
        after(1_000)
        assertEquals("after leaving", emptyList<String>(), bars())
    }

    /**
     * The user goes to another screen and comes back while the pull runs, by navigation: also a page of Home, whose
     * tabs would keep its view, then has its view made again.
     */
    private fun leaveByNavigationAndComeBack() {
        val before = root
        activity.navController.navigate(if (screen.page != null) R.id.libraryFragment else R.id.homeFragment)
        after(1_000)
        activity.navController.navigateUp()
        after(1_000)
        assertNotSame("the view is made again", before, root)
    }

    /** What a page says of a load that failed: the common words, or the screen's own. */
    private fun failureWords() = listOfNotNull(R.string.section_update_failed, screen.ownFailureWords).map { text(it) }

    @Test
    fun aViewMadeAgainWhileThePullRunsSaysNoFailureOnceItSucceeds() {
        server.otherwise = { if (it == "ping") null else failed() }
        open()
        server.mark = FRESH
        val latch = hold(only = screen.requests.keys)
        gesture()
        server.awaitHeld()
        leaveByNavigationAndComeBack()
        server.awaitHeld()
        latch.countDown()
        quiet()
        after(400)
        assertShowsTheAnswer()
        assertEquals("no failure is said; ${page()}", emptyList<String>(), texts().filter { it in failureWords() })
        assertEquals("nothing loads any more; ${page()}", emptyList<String>(), otherSigns())
        assertSilent()
    }

    @Test
    fun aViewMadeAgainWhileThePullRunsSaysTheFailureOfOpeningAndPull() {
        // Nothing is saved: the screen is opened before the server has answered anything.
        controller = Robolectric.buildActivity(MainActivity::class.java)
        val latch = CountDownLatch(1).also { latches += it }
        server.otherwise = { if (it == "ping") null else { latch.await(20, TimeUnit.SECONDS); failed() } }
        controller!!.setup()
        server.awaitHeld()
        if (screen.page == null) {
            activity.navController.navigate(screen.destination, screen.arguments())
        } else if (screen.page != 0) {
            fragments("HomeFragment").single().requireView().findViewById<ViewPager2>(R.id.homeViewPager)
                .setCurrentItem(screen.page, false)
        }
        server.awaitHeld()
        ShadowChoreographer.setPaused(true)
        gesture()
        server.awaitHeld()
        leaveByNavigationAndComeBack()
        server.awaitHeld()
        latch.countDown()
        quiet()
        after(400)
        assertEquals("nothing loads any more; ${page()}", emptyList<String>(), otherSigns())
        assertFalse("no spinner", swipe.isRefreshing)
        assertTrue("the failure is said; ${page()}", texts().any { it in failureWords() })
        assertEquals("no bar", emptyList<String>(), bars())
    }

    @Test
    fun aRotationShowsAnUnseenBarOnce() {
        open()
        server.otherwise = { if (it == "ping") null else failed() }
        gesture()
        awaitBar()
        quiet()
        idle()
        // Robolectric ends recreate() by giving the focus to the window, which it does not find for MainActivity: the
        // activity is recreated by then, and is shown here.
        val before = activity
        runCatching { controller!!.recreate() }
        assertNotSame("recreated", before, activity)
        controller!!.visible()
        quiet()
        assertEquals(page(), listOf(text(R.string.section_update_failed)), bars())
        barGone()
    }

    companion object {
        private val FOLLOWS_THE_MUSIC_FOLDER =
            setOf("Home", "Home with saved years", "Library", "Albums", "Artists", "Song list")

        private val servers = AtomicInteger()
        private const val FRESH = "Fresh "
        private const val SAVED = "Saved "

        /** Kept in the HTTP cache alone, or not saved at all (a genre's songs are a sample). */
        private val WITHOUT_A_SAVED_COPY = setOf("Podcasts", "Song list", "Folders", "Subfolder", "Podcast catalogue", "Channel")

        private val HOME_SHOWS = listOf("List", "Song", "Album")
        private val HOME_REQUESTS = mapOf(
            "getPlaylists" to 1, "getRandomSongs" to 1, "getAlbumList2:recent" to 1, "getAlbumList2:frequent" to 1,
            "getAlbumList2:newest" to 1, "getAlbumList2:byYear" to 3, "getStarred2" to 1, "getBookmarks" to 1, "getShares" to 1,
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun screens(): List<Array<Any>> = listOf(
            PulledScreen(
                "Home", "HomeTabMusicFragment", "home_music_swipe_refresh", "home_music_pull_notice", "home_music_pull_retry",
                HOME_REQUESTS, failing = "getBookmarks", page = 0, shows = HOME_SHOWS,
                userChange = R.string.pull_partial_title,
            ),
            PulledScreen(
                "Podcasts", "HomeTabPodcastFragment", "home_podcast_swipe_refresh", "podcast_channels_notice", "podcast_channels_retry",
                mapOf("getPodcasts" to 1, "getNewestPodcasts" to 1), failing = "getNewestPodcasts", page = 1, shows = listOf("Show", "Episode"),
                ownFailureWords = R.string.podcast_list_missing, ownRetry = "empty_podcast_retry",
                // What it cannot read it says as every screen does.
                ownFailureOutcomes = setOf("error answer", "answer without a list"),
            ),
            PulledScreen(
                "Radio", "HomeTabRadioFragment", "home_radio_swipe_refresh", "internet_radio_station_message_text_view", "internet_radio_station_message_retry",
                one("getInternetRadioStations"), page = 2, shows = listOf("Radio"),
                ownFailureWords = R.string.radio_list_unavailable_nothing_saved,
            ),
            PulledScreen(
                "Library", "LibraryFragment", "swipe_library_to_refresh", "library_pull_notice", "library_pull_retry",
                mapOf(
                    "getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2, "getArtists" to 1, "getGenres" to 1,
                    "getPlaylists" to 1, "getMusicFolders" to 1,
                ), failing = "getGenres", destination = R.id.libraryFragment, shows = listOf("Album", "Artist", "Rock", "List"),
                userChange = R.string.pull_partial_title, scanned = true,
            ),
            PulledScreen(
                "Albums", "AlbumCatalogueFragment", "album_catalogue_swipe_refresh", "album_catalogue_empty_text_view", "album_catalogue_empty_retry",
                mapOf("getScanStatus" to 1, "getAlbumList2:alphabeticalByName" to 2), destination = R.id.albumCatalogueFragment, shows = listOf("Album"),
                scanned = true,
            ),
            PulledScreen(
                "Artists", "ArtistCatalogueFragment", "artist_catalogue_swipe_refresh", "artist_catalogue_empty_text_view", "artist_catalogue_empty_retry",
                one("getArtists"), destination = R.id.artistCatalogueFragment, shows = listOf("Artist"),
            ),
            PulledScreen(
                "Genres", "GenreCatalogueFragment", "genre_catalogue_swipe_refresh", "genre_catalogue_message_text_view", "genre_catalogue_empty_retry",
                one("getGenres"), destination = R.id.genreCatalogueFragment, shows = listOf("Rock"),
            ),
            PulledScreen(
                "Playlists", "PlaylistCatalogueFragment", "playlist_catalogue_swipe_refresh", "playlist_catalogue_message_text_view", "playlist_catalogue_empty_retry",
                one("getPlaylists"), destination = R.id.playlistCatalogueFragment, arguments = args { putString(Constants.PLAYLIST_ALL, Constants.PLAYLIST_ALL) }, shows = listOf("List"),
                userChange = R.string.section_update_failed,
            ),
            PulledScreen(
                "Album list", "AlbumListPageFragment", "album_list_swipe_refresh", "album_list_message_text_view", "album_list_empty_retry",
                one("getStarred2"), destination = R.id.albumListPageFragment, arguments = args { putString(Constants.ALBUM_STARRED, Constants.ALBUM_STARRED) }, shows = listOf("Album"),
                userChange = R.string.section_update_failed,
            ),
            PulledScreen(
                "Artist list", "ArtistListPageFragment", "artist_list_swipe_refresh", "artist_list_message_text_view", "artist_list_empty_retry",
                one("getStarred2"), destination = R.id.artistListPageFragment, arguments = args { putString(Constants.ARTIST_STARRED, Constants.ARTIST_STARRED) }, shows = listOf("Artist"),
                userChange = R.string.section_update_failed,
            ),
            PulledScreen(
                "Song list", "SongListPageFragment", "swipe_song_list_to_refresh", "song_list_message_text_view", "song_list_empty_retry",
                one("getRandomSongs(Rock)"), destination = R.id.songListPageFragment, arguments = args { putString(Constants.MEDIA_BY_GENRE, Constants.MEDIA_BY_GENRE); putParcelable(Constants.GENRE_OBJECT, Genre("Rock")) }, shows = listOf("Song"),
            ),
            PulledScreen(
                "Album", "AlbumPageFragment", "album_page_swipe_refresh", "album_tracks_message_text_view", "album_tracks_retry",
                mapOf("getAlbum(al1)" to 1, "getAlbumInfo2(al1)" to 1), failing = "getAlbumInfo2(al1)", destination = R.id.albumPageFragment, arguments = args { putParcelable(Constants.ALBUM_OBJECT, AlbumID3(id = "al1", name = "Album")) }, shows = listOf("Song"),
                userChange = R.string.pull_partial_title,
            ),
            PulledScreen(
                "Artist", "ArtistPageFragment", "artist_page_swipe_refresh", "artist_page_pull_notice", "artist_page_pull_retry",
                mapOf("getArtist(ar1)" to 1, "getArtistInfo2(ar1)" to 1, "getTopSongs(Artist)" to 1), failing = "getTopSongs(Artist)", destination = R.id.artistPageFragment, arguments = args { putParcelable(Constants.ARTIST_OBJECT, ArtistID3(id = "ar1", name = "Artist")) }, shows = listOf("Album", "Song"),
                userChange = R.string.pull_partial_title,
            ),
            PulledScreen(
                "Playlist", "PlaylistPageFragment", "playlist_page_swipe_refresh", "playlist_tracks_message_text_view", "playlist_tracks_retry",
                one("getPlaylist(p1)"), destination = R.id.playlistPageFragment, arguments = args { putParcelable(Constants.PLAYLIST_OBJECT, Playlist("p1", "List")) }, shows = listOf("Song"),
            ),
            PulledScreen(
                "Folders", "IndexFragment", "index_swipe_refresh", "index_message_text_view", "index_empty_retry",
                one("getIndexes(1)"), destination = R.id.indexFragment, arguments = args { putParcelable(Constants.MUSIC_FOLDER_OBJECT, MusicFolder("1", "Music")) }, shows = listOf("Artist"),
            ),
            PulledScreen(
                "Subfolder", "DirectoryFragment", "directory_swipe_refresh", "directory_message_text_view", "directory_empty_retry",
                one("getMusicDirectory(d1)"), destination = R.id.directoryFragment, arguments = args { putString(Constants.MUSIC_DIRECTORY_ID, "d1") }, shows = listOf("Song"),
            ),
            PulledScreen(
                "Podcast catalogue", "PodcastChannelCatalogueFragment", "podcast_channel_catalogue_swipe_refresh", "podcast_channel_catalogue_message_text_view", "podcast_channel_catalogue_retry_button",
                one("getPodcasts"), destination = R.id.podcastChannelCatalogueFragment, shows = listOf("Show"),
                ownFailureWords = R.string.podcast_list_missing, ownFailureOutcomes = setOf("error answer", "answer without a list"),
            ),
            PulledScreen(
                "Channel", "PodcastChannelPageFragment", "podcast_channel_page_swipe_refresh", "podcast_episodes_message_text_view", "podcast_episodes_retry_button",
                one("getPodcasts(ch1)"), destination = R.id.podcastChannelPageFragment, arguments = args { putParcelable(Constants.PODCAST_CHANNEL_OBJECT, PodcastChannel(id = "ch1", title = "Show")) }, shows = listOf("Episode"),
                ownFailureWords = R.string.podcast_episode_list_missing, ownFailureOutcomes = setOf("error answer", "answer without a list"),
            ),
            // The same screens in another of their states.
            PulledScreen(
                "Home with saved years", "HomeTabMusicFragment", "home_music_swipe_refresh", "home_music_pull_notice", "home_music_pull_retry",
                HOME_REQUESTS + ("getAlbumList2:byYear" to 1), failing = "getBookmarks", page = 0, shows = HOME_SHOWS, savedYears = true,
                // Nothing saved means no saved years either: Flashback asks as on Home.
                nothingSaved = HOME_REQUESTS,
                userChange = R.string.pull_partial_title,
            ),
            PulledScreen(
                "Album list of an artist", "AlbumListPageFragment", "album_list_swipe_refresh", "album_list_message_text_view", "album_list_empty_retry",
                one("getArtist(ar1)"), destination = R.id.albumListPageFragment, shows = listOf("Album"),
                arguments = args { putString(Constants.ALBUM_FROM_ARTIST, Constants.ALBUM_FROM_ARTIST); putParcelable(Constants.ARTIST_OBJECT, ArtistID3(id = "ar1", name = "Artist")) },
                userChange = R.string.section_update_failed,
            ),
            PulledScreen(
                "Album list recently added", "AlbumListPageFragment", "album_list_swipe_refresh", "album_list_message_text_view", "album_list_empty_retry",
                one("getAlbumList2:newest"), destination = R.id.albumListPageFragment, shows = listOf("Album"),
                arguments = args { putString(Constants.ALBUM_RECENTLY_ADDED, Constants.ALBUM_RECENTLY_ADDED) }, ownPageSize = 500,
            ),
            PulledScreen(
                "Starred song list", "SongListPageFragment", "swipe_song_list_to_refresh", "song_list_message_text_view", "song_list_empty_retry",
                one("getStarred2"), destination = R.id.songListPageFragment, shows = listOf("Song"),
                arguments = args { putString(Constants.MEDIA_STARRED, Constants.MEDIA_STARRED) },
                userChange = R.string.section_update_failed,
            ),
        ).map { arrayOf<Any>(it) }
    }
}
