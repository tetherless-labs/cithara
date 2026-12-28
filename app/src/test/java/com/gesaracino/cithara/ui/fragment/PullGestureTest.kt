package com.gesaracino.cithara.ui.fragment

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.R
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.DownloadGate
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.viewmodel.AlbumCatalogueViewModel
import com.gesaracino.cithara.viewmodel.LibraryViewModel
import com.gesaracino.cithara.viewmodel.PodcastViewModel
import com.gesaracino.cithara.viewmodel.PullController
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The pull gesture of the Albums screen, of the Podcasts tab and of the Library tab, on the real activity and fragments: it starts the
 * screen's pull once, and the screen says what the pull says.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PullGestureTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-gesture")

    private val offlineMode = OfflineModeState()
    private var followedBefore = false
    private var controller: ActivityController<MainActivity>? = null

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
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        // A screen left open would go on following the connection during the tests that come after.
        controller?.pause()?.stop()?.destroy()
        // The screens' flows go on collecting for a few seconds without an observer.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        offlineMode.restore()
        dropDownloadManager()
        followsDownloads.set(followedBefore)
        mock.shutdown()
        com.gesaracino.cithara.testutil.forgetOutstandingPings()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

    private fun all(manager: FragmentManager): List<Fragment> =
        manager.fragments.flatMap { listOf(it) + all(it.childFragmentManager) }

    private inline fun <reified F : Fragment> MainActivity.screen(): F =
        all(supportFragmentManager).filterIsInstance<F>().single()

    private fun gesture(swipe: SwipeRefreshLayout) {
        swipe.isRefreshing = true
        ReflectionHelpers.getField<SwipeRefreshLayout.OnRefreshListener>(swipe, "mListener").onRefresh()
        idle()
    }

    /** Without a device network the pull ends at once: one pull, said once, no spinner: nothing is saved, so the page says it. */
    private fun assertOnePull(activity: MainActivity, pull: PullController, swipe: SwipeRefreshLayout) {
        offlineMode.restore()
        offlineMode.establish(online = false)
        idle()

        gesture(swipe)

        assertEquals(1, pull.state.value!!.pull)
        assertFalse(swipe.isRefreshing)
        val said = views(activity.window.decorView)
            .filter { it is TextView && it.isShown && it.text == activity.getString(R.string.offline_sheet_network_title) }
        assertEquals("said once, not also in the bar", 1, said.size)
        assertFalse(said.single().id == com.google.android.material.R.id.snackbar_text)
    }

    private fun views(view: View): List<View> = listOf(view) +
        ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun activity(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).also { controller = it }.setup().get().also { idle() }

    @Test
    fun theAlbumsScreensGestureStartsItsPullOnce() {
        val activity = activity()
        activity.navController.navigate(R.id.albumCatalogueFragment)
        idle()
        val screen = activity.screen<AlbumCatalogueFragment>()

        assertOnePull(
            activity,
            ViewModelProvider(activity)[AlbumCatalogueViewModel::class.java].pull,
            screen.requireView().findViewById(R.id.album_catalogue_swipe_refresh),
        )
    }

    @Test
    fun thePodcastsTabsGestureStartsItsPullOnce() {
        val activity = activity()
        activity.screen<HomeFragment>().requireView().findViewById<ViewPager2>(R.id.homeViewPager).setCurrentItem(1, false)
        idle()
        val screen = activity.screen<HomeTabPodcastFragment>()

        assertOnePull(
            activity,
            ViewModelProvider(activity)[PodcastViewModel::class.java].pull,
            screen.requireView().findViewById(R.id.home_podcast_swipe_refresh),
        )
    }

    @Test
    fun theLibraryTabsGestureStartsItsPullOnce() {
        val activity = activity()
        activity.navController.navigate(R.id.libraryFragment)
        idle()
        val screen = activity.screen<LibraryFragment>()

        assertOnePull(
            activity,
            ViewModelProvider(activity)[LibraryViewModel::class.java].pull,
            screen.requireView().findViewById(R.id.swipe_library_to_refresh),
        )
    }
}
