@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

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
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkCallbackConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.DownloadGate
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.viewmodel.PullScreensHarness
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import retrofit2.Retrofit
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BS-000-506 on the screen: with a saved profile that names the server LMS, whose `getRandomSongs` ignores the years and
 * the genre asked for, the decade and genre lists show only their own songs, after opening and after a pull, and a tap
 * and the shuffle button play only what is shown. The real activity, fragment and view model; the test puts nothing in
 * but the server's profile and its answers. The play is read where the screen hands it to `MediaManager`.
 */
@RunWith(AndroidJUnit4::class)
class LmsDecadeAndGenreScreenTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "lms-screen-${System.nanoTime()}")

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private var controller: ActivityController<MainActivity>? = null
    private var followedBefore = false

    /** What the server answers: the years of getRandomSongs, and the songs of the genre. */
    @Volatile private var years = listOf<Int?>(1989, 1990, 1995, 1999, 2001, null)
    @Volatile private var ofTheGenre = listOf("jazz-1", "jazz-2")

    private val followsDownloads by lazy {
        DownloadGate::class.java.getDeclaredField("started").apply { isAccessible = true }.get(null) as AtomicBoolean
    }

    @Before
    fun setUp() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        // No media session in this process: the screens' browser then never connects.
        shadowOf(application).declareComponentUnbindable(ComponentName(application, MediaService::class.java))
        followedBefore = followsDownloads.getAndSet(true)
        dropDownloadManager()
        server.setUp()
        ServerProfileStore().put(subsonic.serverId, ServerProfile(type = "lms"))
        server.otherwise = { operation ->
            when (operation) {
                "getRandomSongs" -> server.ok(""","randomSongs":{"song":[${years.joinToString(",") { song("y${it ?: "none"}", it) }}]}""")
                "getSongsByGenre" -> server.ok(""","songsByGenre":{"song":[${ofTheGenre.joinToString(",") { song(it, 1995) }}]}""")
                else -> null
            }
        }
        answerOnTheMainThread()
        deviceHasNetwork()
    }

    @After
    fun tearDown() {
        server.otherwise = { null }
        controller?.pause()?.stop()?.destroy()
        ServerProfileStore().remove(subsonic.serverId)
        server.tearDown()
        dropDownloadManager()
        followsDownloads.set(followedBefore)
        dropCachedClients()
        com.gesaracino.cithara.testutil.forgetOutstandingPings()
    }

    @Test
    fun aDecadeShowsAndPlaysOnlyItsOwnSongs() {
        open(Bundle().apply {
            putString(Constants.MEDIA_BY_YEAR, Constants.MEDIA_BY_YEAR)
            putInt("year_object", 1990)
        })
        showsAndPlays("opened", listOf("y1990", "y1995", "y1999"))

        years = listOf(1985, 1991, 2007)
        pull()
        showsAndPlays("after a pull", listOf("y1991"))
    }

    @Test
    fun aGenreShowsAndPlaysOnlyItsOwnSongs() {
        open(Bundle().apply {
            putString(Constants.MEDIA_BY_GENRE, Constants.MEDIA_BY_GENRE)
            putParcelable(Constants.GENRE_OBJECT, Genre("Jazz"))
        })
        showsAndPlays("opened", listOf("jazz-1", "jazz-2"))

        ofTheGenre = listOf("jazz-3", "jazz-4")
        pull()
        showsAndPlays("after a pull", listOf("jazz-3", "jazz-4"))
    }

    private fun song(id: String, year: Int?) =
        """{"id":"$id","title":"$id","albumId":"al1"${if (year == null) "" else ""","year":$year"""}}"""

    private fun showsAndPlays(moment: String, expected: List<String>) {
        server.await("$moment: the list shows $expected") { shown().sorted() == expected }
        assertEquals("$moment: shown", expected, shown().sorted())

        val tapped = played {
            server.await("$moment: the first row is laid out") { list.findViewHolderForAdapterPosition(0) != null }
            list.findViewHolderForAdapterPosition(0)!!.itemView.performClick()
        }
        assertEquals("$moment: a tap on a song plays the songs shown", listOf(shown()), tapped)

        val shuffled = played { view("song_list_shuffle_image_view").performClick() }
        assertEquals("$moment: shuffle plays the songs shown", listOf(expected), shuffled.map { it.sorted() })
    }

    /** The queues that [action] asked to start. */
    private fun played(action: () -> Unit): List<List<String>> {
        val queues = mutableListOf<List<String>>()
        Mockito.mockStatic(MediaManager::class.java) { call ->
            if (call.method.name == "startQueue") {
                queues += (call.arguments[1] as List<*>).map { (it as Child).id }
                null
            } else {
                Mockito.RETURNS_DEFAULTS.answer(call)
            }
        }.use {
            action()
            shadowOf(Looper.getMainLooper()).idle()
        }
        return queues
    }

    // ---- the screen

    private val activity get() = controller!!.get()

    private fun open(arguments: Bundle) {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        server.awaitQuiet()
        activity.navController.navigate(R.id.songListPageFragment, arguments)
        server.awaitQuiet()
    }

    private fun all(manager: FragmentManager): List<Fragment> =
        manager.fragments.flatMap { listOf(it) + all(it.childFragmentManager) }

    private val root: View
        get() = all(activity.supportFragmentManager).single { it.javaClass.simpleName == "SongListPageFragment" }.requireView()

    private fun view(name: String): View =
        root.findViewById(activity.resources.getIdentifier(name, "id", activity.packageName).also { check(it != 0) { name } })

    private val list: RecyclerView get() = view("song_list_recycler_view") as RecyclerView

    private fun shown(): List<String> {
        val adapter = list.adapter as SongHorizontalAdapter
        return (0 until adapter.itemCount).map { adapter.getItem(it).id }
    }

    private fun pull() {
        val layout = view("swipe_song_list_to_refresh") as SwipeRefreshLayout
        layout.isRefreshing = true
        ReflectionHelpers.getField<SwipeRefreshLayout.OnRefreshListener>(layout, "mListener").onRefresh()
        server.awaitQuiet()
    }

    // ---- the process, as in `PullAllScreensTest`

    /** The screens' clients call back on the main thread, as on Android. */
    private fun answerOnTheMainThread() {
        val client = App.getSubsonicClientInstance(false)
        for (getter in client.javaClass.methods.filter { it.parameterCount == 0 && it.name.endsWith("Client") }) {
            val api = getter.invoke(client)!!
            for (field in api.javaClass.declaredFields.filter { it.name.endsWith("Service") }) {
                val service = field.apply { isAccessible = true }.get(api)!!
                val handler = Proxy.getInvocationHandler(service)
                val retrofit = handler.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }.get(handler) as Retrofit
                val factory = retrofit.callAdapterFactories().single { it.javaClass.simpleName == "DefaultCallAdapterFactory" }
                factory.javaClass.getDeclaredField("callbackExecutor").apply { isAccessible = true }
                    .set(factory, Executor { Handler(Looper.getMainLooper()).post(it) })
            }
        }
    }

    /** The device's network, through the callback the app registers. */
    private fun deviceHasNetwork() {
        val manager = ApplicationProvider.getApplicationContext<Application>()
            .getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        val network = manager.activeNetwork!!
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        NetworkGraph.networkSnapshot // builds the monitor
        val monitor = (NetworkGraph::class.java.getDeclaredField("connectivityMonitor\$delegate")
            .apply { isAccessible = true }.get(NetworkGraph) as Lazy<*>).value
        val callback = NetworkCallbackConnectivityMonitor::class.java.getDeclaredField("callback")
            .apply { isAccessible = true }.get(monitor) as ConnectivityManager.NetworkCallback
        callback.onCapabilitiesChanged(network, capabilities)
        shadowOf(Looper.getMainLooper()).idle()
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

    /** The library keeps one client for each server id for the whole process, and with it this test's screens. */
    private fun dropCachedClients() {
        val factory = (LibraryGraph::class.java.getDeclaredField("remoteFactory\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value!!
        val cache = factory.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(factory) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }
}
