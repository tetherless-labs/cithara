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

/**
 * The real activity of the app over a local server, for the tests of what its screens show: the screens get their
 * answers on the main thread, as on Android.
 */
@OptIn(ExperimentalOkHttpApi::class)
abstract class RealScreenTest internal constructor() {
    protected val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-real-${servers.incrementAndGet()}")

    internal val server by lazy { PullScreensHarness(mock, subsonic) }
    protected var controller: ActivityController<MainActivity>? = null
    protected var followedBefore = false
    protected val framesPausedBefore = ShadowChoreographer.isPaused()
    protected val latches = mutableListOf<CountDownLatch>()

    protected val followsDownloads by lazy {
        DownloadGate::class.java.getDeclaredField("started").apply { isAccessible = true }.get(null) as AtomicBoolean
    }

    /** A new process has no download manager: one of an earlier test's application cannot be driven by this one's. */
    protected fun dropDownloadManager() {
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
    protected fun answerOnTheMainThread() {
        val subsonicClient = App.getSubsonicClientInstance(false)
        answerOnTheMainThread(subsonicClient.podcastClient, "podcastService")
        answerOnTheMainThread(subsonicClient.browsingClient, "browsingService")
    }

    protected fun answerOnTheMainThread(client: Any, serviceField: String) {
        val service = client.javaClass.getDeclaredField(serviceField).apply { isAccessible = true }.get(client)!!
        val handler = Proxy.getInvocationHandler(service)
        val retrofit = handler.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }.get(handler) as Retrofit
        val factory = retrofit.callAdapterFactories().single { it.javaClass.simpleName == "DefaultCallAdapterFactory" }
        factory.javaClass.getDeclaredField("callbackExecutor").apply { isAccessible = true }
            .set(factory, Executor { Handler(Looper.getMainLooper()).post(it) })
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
        com.gesaracino.cithara.testutil.forgetOutstandingPings()
    }

    // ---- the device's network, through the callback the app registers

    /** @param delivered false: the main thread does not run before this returns, so nothing has been told of it yet */
    protected fun deviceNetwork(has: Boolean, delivered: Boolean = true) {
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

    /** Runs what is due; the clock does not move. */
    protected fun idle() = shadowOf(Looper.getMainLooper()).idle()

    protected fun after(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    protected fun quiet() {
        server.awaitQuiet()
        after(400)
        server.awaitQuiet()
    }

    protected fun all(manager: FragmentManager): List<Fragment> =
        manager.fragments.flatMap { listOf(it) + all(it.childFragmentManager) }

    protected val activity get() = controller!!.get()

    protected fun start() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        quiet()
    }

    protected fun views(view: View): List<View> = listOf(view) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    protected fun inWindow(id: Int) = views(activity.window.decorView).filter { it.id == id && it.isShown }

    /** What the message bars on screen say. */
    protected fun bars() = inWindow(com.google.android.material.R.id.snackbar_text).map { (it as TextView).text.toString() }

    protected fun text(id: Int) = activity.getString(id)

    companion object {
        private val servers = AtomicInteger()
    }
}
