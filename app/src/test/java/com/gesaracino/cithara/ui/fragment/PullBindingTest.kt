package com.gesaracino.cithara.ui.fragment

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Insets
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.map
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.ui.feedback.RefreshFeedback
import com.gesaracino.cithara.util.DownloadGate
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.viewmodel.PullController
import com.gesaracino.cithara.viewmodel.PullEnd
import com.gesaracino.cithara.viewmodel.PullEnvironment
import com.gesaracino.cithara.viewmodel.PullMessage
import com.gesaracino.cithara.viewmodel.PullPart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/** The screen's state that outlives its views, as a screen's view model holds its controller. */
class PullHostModel : ViewModel() {
    val starts = mutableListOf<Consumer<PullEnd>>()
    /** The parts that were started, by name, in order. */
    val asked = mutableListOf<String>()
    /** When each of them was. */
    val askedAt = mutableListOf<Long>()
    val pull = PullController(
        List(parts) { "part$it" }.map { name ->
            PullPart(name, {
                asked.add(name)
                askedAt.add(SystemClock.uptimeMillis())
                starts.add(it)
            })
        },
        PullEnvironment(Handler(Looper.getMainLooper()), { SystemClock.uptimeMillis() }, { network }, { "account" }, { }),
    )

    companion object {
        var network = true
        var parts = 1

        /** Stands for the device's network as the app publishes it: a value is a change of it. */
        var networkChanges = MutableLiveData<Unit>()
    }
}

/** The real widget; it counts the calls that hide the spinner. */
class RecordingSwipeRefresh(context: Context) : SwipeRefreshLayout(context) {
    var hides = 0

    override fun setRefreshing(refreshing: Boolean) {
        if (!refreshing) hides++
        super.setRefreshing(refreshing)
    }
}

/** The bottom of a window that the system keeps for its gestures, in pixels. More than the mini player and the bar below it take. */
private const val GESTURE_AREA = 500

/** A phone with gesture navigation: Robolectric reports no gesture area of its own. */
@Implements(WindowInsets::class)
class GestureAreaWindowInsets {
    @Implementation
    protected fun getMandatorySystemGestureInsets(): Insets = Insets.of(0, 0, 0, GESTURE_AREA)
}

/** A screen with a pull, bound as the screens bind it. */
class PullHostFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        RecordingSwipeRefresh(requireContext()).apply { addView(ScrollView(context)) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val model = ViewModelProvider(requireActivity())[PullHostModel::class.java]
        PullBinding.bind(
            this, view as SwipeRefreshLayout, model.pull,
            requireActivity().intent.getBooleanExtra(PullHostActivity.PAGER, false),
            network = PullHostModel.networkChanges,
        )
    }
}

/** An activity with the screen alone, or as the first page of a pager. */
class PullHostActivity : AppCompatActivity() {
    var pager: ViewPager2? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme)
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(PAGER, false)) {
            val view = ViewPager2(this).apply { id = android.R.id.list }
            setContentView(view)
            view.offscreenPageLimit = 1
            view.adapter = object : FragmentStateAdapter(this as FragmentActivity) {
                override fun getItemCount() = 2
                override fun createFragment(position: Int): Fragment = if (position == 0) PullHostFragment() else Fragment()
            }
            pager = view
        } else if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().add(android.R.id.content, PullHostFragment()).commitNow()
        }
    }

    companion object {
        const val PAGER = "pager"
    }
}

/**
 * How a pull's message bar and spinner follow the life of their screen: one bar, taken away by a new pull, a success, the
 * return of the network and by leaving; shown again on a new view only when it was not seen to its end. The bar is the
 * app's real one, on the real main activity; a pager is tried on an activity of its own, where the message is a toast.
 */
@RunWith(AndroidJUnit4::class)
class PullBindingTest {
    private var controller: ActivityController<out AppCompatActivity>? = null
    private val offlineBefore = OfflineNotice.offlineSource
    private val framesPausedBefore = ShadowChoreographer.isPaused()
    private var followedBefore = false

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
        OfflineNotice.offlineSource = { false }
        // No media session in this process: the screens' browser then never connects.
        val application = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(application).declareComponentUnbindable(ComponentName(application, MediaService::class.java))
        followedBefore = followsDownloads.getAndSet(true)
        dropDownloadManager()
    }

    @After
    fun tearDown() {
        controller?.close()
        OfflineNotice.offlineSource = offlineBefore
        PullHostModel.network = true
        PullHostModel.parts = 1
        PullHostModel.networkChanges = MutableLiveData()
        ShadowChoreographer.setPaused(framesPausedBefore)
        // What the closed activity posted has to run here. Robolectric empties the looper between tests, and Compose's
        // dispatcher, one for the whole process, then waits for good for the run it asked for: no later screen's
        // composition ends, and every later activity of the run stays in memory.
        idle(1_000)
        dropDownloadManager()
        followsDownloads.set(followedBefore)
    }

    /** The screen on the main activity, whose message bar is the app's. */
    private fun open() {
        ShadowDialog.reset()
        ShadowToast.reset()
        val opened = Robolectric.buildActivity(MainActivity::class.java)
        controller = opened
        opened.setup()
        idle()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, PullHostFragment()).commitNow()
        idle()
    }

    private fun openPager() {
        ShadowToast.reset()
        val opened = Robolectric.buildActivity(
            PullHostActivity::class.java, Intent().putExtra(PullHostActivity.PAGER, true),
        )
        controller = opened
        opened.setup()
        idle()
    }

    private val activity get() = controller!!.get() as FragmentActivity
    private val model get() = ViewModelProvider(activity)[PullHostModel::class.java]

    private fun idle(millis: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun screen() = activity.supportFragmentManager.fragments.flatMap { listOf(it) + it.childFragmentManager.fragments }
        .filterIsInstance<PullHostFragment>().single()

    private fun swipe() = screen().requireView() as RecordingSwipeRefresh

    /** The gesture, as the view reports it: the widget spins by itself and calls its listener. */
    private fun gesture() {
        swipe().isRefreshing = true
        ReflectionHelpers.getField<SwipeRefreshLayout.OnRefreshListener>(swipe(), "mListener").onRefresh()
        idle()
    }

    private fun end(end: PullEnd) {
        model.starts.last().accept(end)
        idle(1_000)
    }

    private fun refused() = end(PullEnd.NoAnswer(FailureCause.CONNECT_REFUSED))

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun inWindow(id: Int) = views(activity.window.decorView).filter { it.id == id && it.isShown }

    /** What the bars on screen say. */
    private fun bars() = inWindow(com.google.android.material.R.id.snackbar_text).map { (it as TextView).text.toString() }

    private fun action() = inWindow(com.google.android.material.R.id.snackbar_action).singleOrNull() as Button?

    private fun tapTryAgain() {
        assertEquals(text(R.string.offline_sheet_try_again), action()!!.text.toString())
        action()!!.performClick()
        idle(1_000)
    }

    private fun text(id: Int) = activity.getString(id)

    private fun recreate() {
        controller!!.recreate()
        idle(1_000)
    }

    private fun leaveForAnotherScreen() {
        activity.supportFragmentManager.beginTransaction()
            .remove(screen()).commit()
        idle(1_000)
    }

    // ---- the bar

    @Test
    fun theAppsOwnPullAsksForTheDeliveryOfWaitingChanges() {
        val before = RefreshFeedback.onServerAnswered
        var deliveries = 0
        RefreshFeedback.onServerAnswered = { deliveries++ }
        try {
            PullEnvironment.production().serverAnswered.run()
        } finally {
            RefreshFeedback.onServerAnswered = before
        }

        assertEquals(1, deliveries)
    }

    @Test
    fun aFailureIsOneBarWithTryAgainAndNoDialog() {
        open()
        gesture()

        refused()

        assertEquals(listOf(text(R.string.pull_unreachable_title)), bars())
        assertEquals(0, ShadowDialog.getShownDialogs().size)
        tapTryAgain()
        assertEquals("asked again", 2, model.starts.size)
        assertEquals(emptyList<String>(), bars())
        refused()
        assertEquals(listOf(text(R.string.pull_unreachable_title)), bars())
    }

    @Test
    fun theLibraryThatIsChangingIsSaidWithoutTryAgain() {
        open()
        gesture()

        end(PullEnd.Incomplete)

        assertEquals(listOf(text(R.string.pull_scanning_body)), bars())
        assertNull(action())
    }

    @Test
    fun nothingIsSaidWhileThePullRunsAndALateSuccessSaysNothing() {
        open()
        gesture()

        idle(10_000)
        assertEquals(emptyList<String>(), bars())
        end(PullEnd.Success)

        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun theBarStaysAsLongAsUndoAndRetryAndIsNotShownAgainOnceSeen() {
        assertEquals(ActionFeedback.UNDO_DURATION_MS, ActionFeedback.durationFor(R.string.offline_sheet_try_again))
        open()
        gesture()
        refused()

        idle(6_000)

        assertEquals("gone by itself", emptyList<String>(), bars())
        assertNull(model.pull.state.value!!.message)
        recreate()
        assertEquals("seen to its end", emptyList<String>(), bars())
    }

    @Test
    fun aRotationShowsTheUnseenBarAgainOnceAndItsTryAgainWorks() {
        open()
        gesture()
        refused()

        recreate()

        assertEquals(listOf(text(R.string.pull_unreachable_title)), bars())
        tapTryAgain()
        assertEquals(2, model.starts.size)
        recreate()
        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun aNewPullTakesTheBarAway() {
        open()
        gesture()
        refused()

        gesture()
        idle(1_000)

        assertEquals(emptyList<String>(), bars())
        end(PullEnd.Success)
        assertEquals(emptyList<String>(), bars())
    }

    /** The device has a network, or none, and the app publishes the change. */
    private fun network(has: Boolean) {
        PullHostModel.network = has
        PullHostModel.networkChanges.value = Unit
        idle(1_000)
    }

    @Test
    fun noConnectionGoesWhenTheNetworkReturnsAndDoesNotComeBack() {
        open()
        PullHostModel.network = false
        gesture()
        assertEquals(listOf(text(R.string.offline_sheet_network_title)), bars())

        network(true)

        assertEquals(emptyList<String>(), bars())
        assertEquals("nothing was asked", 0, model.starts.size)
        network(false)
        recreate()
        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun anotherMessageStaysWhenTheNetworkChanges() {
        open()
        gesture()
        refused()

        network(false)
        network(true)

        assertEquals(listOf(text(R.string.pull_unreachable_title)), bars())
    }

    @Test
    fun leavingTheScreenTakesTheBarAwayAndATapOnItDoesNothing() {
        open()
        gesture()
        refused()
        val tryAgain = action()!!
        val pull = model.pull

        leaveForAnotherScreen()

        assertEquals(emptyList<String>(), bars())
        tryAgain.performClick()
        idle()
        assertEquals(1, model.starts.size)
        assertNull(pull.state.value!!.message)
    }

    @Test
    fun nothingIsSaidOfAPullWhoseScreenWasLeft() {
        open()
        gesture()
        val pull = model.pull
        leaveForAnotherScreen()

        model.starts.last().accept(PullEnd.NoAnswer(FailureCause.CONNECT_REFUSED))
        idle(1_000)

        assertEquals(emptyList<String>(), bars())
        assertEquals(0, ShadowToast.shownToastCount())
        assertNull(pull.state.value!!.message)
    }

    @Test
    fun inTheBackgroundTheMessageWaitsForTheReturn() {
        open()
        gesture()
        controller!!.pause().stop()
        refused()
        assertEquals(emptyList<String>(), bars())

        controller!!.restart().start().resume()
        idle(1_000)

        assertEquals(listOf(text(R.string.pull_unreachable_title)), bars())
        assertFalse(swipe().isRefreshing)
    }

    @Test
    fun aRotationInTheBackgroundIsNotLeaving() {
        open()
        gesture()
        controller!!.pause().stop()
        refused()

        controller!!.recreate()
        controller!!.restart().start().resume()
        idle(1_000)

        assertEquals(listOf(text(R.string.pull_unreachable_title)), bars())
    }

    // ---- the whole text of the bar

    /** The languages that have the texts of a pull, as resource qualifiers; English is the default. */
    private fun languages(): List<String> {
        val res = listOf(".", "app").map { File(it, "src/main/res") }.first { it.isDirectory }
        return res.listFiles { dir -> dir.name == "values" || dir.name.startsWith("values-") }!!
            .filter { dir -> dir.listFiles()!!.any { "name=\"pull_scanning_body\"" in it.readText() } }
            .map { if (it.name == "values") "en" else it.name.removePrefix("values-") }
            .sorted()
    }

    /** Ends a new pull so that it says [message]. */
    private fun pullThatSays(message: PullMessage) {
        fun both(first: PullEnd, second: PullEnd = first) {
            val (one, two) = model.starts.takeLast(2)
            one.accept(first)
            two.accept(second)
            idle(1_000)
        }
        fun unanswered(cause: FailureCause) = both(PullEnd.NoAnswer(cause))
        if (message == PullMessage.NO_CONNECTION) {
            PullHostModel.network = false
            gesture()
            idle(1_000)
            PullHostModel.network = true
            return
        }
        gesture()
        when (message) {
            PullMessage.NO_CONNECTION -> Unit
            PullMessage.UNREACHABLE -> unanswered(FailureCause.CONNECT_REFUSED)
            PullMessage.HOST_NOT_FOUND -> unanswered(FailureCause.HOST_NOT_FOUND)
            PullMessage.CERTIFICATE -> unanswered(FailureCause.TLS)
            PullMessage.NO_ANSWER -> unanswered(FailureCause.OTHER)
            PullMessage.PARTLY -> both(PullEnd.Success, PullEnd.Error)
            PullMessage.FAILED -> both(PullEnd.Error)
            PullMessage.LIBRARY_BUSY -> both(PullEnd.Incomplete)
        }
    }

    /** What is wrong with the one bar on screen, or null when all of its text is drawn inside it. */
    private fun cutOff(): String? {
        val text = inWindow(com.google.android.material.R.id.snackbar_text).single() as TextView
        val bar = text.parent.parent as View
        val layout = text.layout
        val lines = 0 until layout.lineCount
        // A measured line may exceed the width it was broken to by a fraction of a pixel (seen in Japanese).
        val width = text.width - text.compoundPaddingLeft - text.compoundPaddingRight + 1
        val inBar = Rect(0, 0, text.width, text.height).also { (bar as ViewGroup).offsetDescendantRectToMyCoords(text, it) }
        val screenWidth = activity.resources.displayMetrics.widthPixels
        return when {
            lines.any { layout.getEllipsisCount(it) > 0 } || layout.lineCount > text.maxLines ||
                layout.getLineEnd(layout.lineCount - 1) != text.text.length -> "shortened at ${text.maxLines} lines"
            lines.any { layout.getLineLeft(it) < 0 || layout.getLineRight(it) > width } -> "a line is wider than its view"
            layout.height > text.height - text.compoundPaddingTop - text.compoundPaddingBottom -> "a line is below its view"
            inBar.left < 0 || inBar.top < 0 || inBar.right > bar.width || inBar.bottom > bar.height -> "outside the bar"
            bar.width > screenWidth -> "the bar is wider than the screen"
            else -> null
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the legacy shadows measure every string as 0
    fun theBarShowsTheWholeTextOfEveryMessageInEveryLanguage() {
        PullHostModel.parts = 2
        val languages = languages()
        assertTrue("found the languages ($languages)", languages.size >= 20)
        var english = ""
        val failures = mutableListOf<String>()
        for (language in listOf("en") + (languages - "en")) {
            for (fontScale in listOf(1.0f, 2.0f)) {
                RuntimeEnvironment.setQualifiers("$language-w360dp-h640dp-xhdpi")
                RuntimeEnvironment.setFontScale(fontScale)
                open()
                assertEquals(fontScale, activity.resources.configuration.fontScale)
                val body = text(R.string.pull_scanning_body)
                if (language == "en") english = body else assertTrue("$language is read", body != english)
                for (message in PullMessage.entries) {
                    pullThatSays(message)
                    assertEquals(listOf(text(message.barText)), bars())
                    cutOff()?.let { failures.add("$language $fontScale $message: $it") }
                }
                controller!!.close()
                controller = null
                idle(1_000)
            }
        }
        assertEquals(failures.joinToString("\n"), 0, failures.size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anyOtherMessageKeepsItsTwoLines() {
        RuntimeEnvironment.setQualifiers("de-w360dp-h640dp-xhdpi")
        RuntimeEnvironment.setFontScale(2.0f)
        open()
        val long = text(R.string.pull_scanning_body)
        fun lines() = (inWindow(com.google.android.material.R.id.snackbar_text).single() as TextView)
            .let { it.maxLines to it.layout.lineCount }

        ActionFeedback.show(activity, long)
        idle(1_000)
        assertEquals("without an action", 2 to 2, lines())

        ActionFeedback.show(activity, long, R.string.offline_sheet_try_again) {}
        idle(1_000)
        assertEquals("with an action", 2 to 2, lines())
    }

    // ---- the gesture area and a split screen

    /** Where the one bar on screen is, in its window. */
    private fun barInWindow(): Rect {
        val bar = inWindow(com.google.android.material.R.id.snackbar_text).single().parent.parent as View
        val at = IntArray(2).also(bar::getLocationInWindow)
        return Rect(at[0], at[1], at[0] + bar.width, at[1] + bar.height)
    }

    private val windowHeight get() = activity.window.decorView.height

    private fun openWithAGestureArea(multiWindow: Boolean) {
        RuntimeEnvironment.setQualifiers("w360dp-h640dp-xhdpi")
        open()
        shadowOf(activity).setInMultiWindowMode(multiWindow)
    }

    /** The window as the lower pane of a split screen: it starts one window's height down the screen. */
    private fun moveToTheLowerHalf() {
        val height = windowHeight
        activity.window.attributes = activity.window.attributes.also {
            it.gravity = Gravity.TOP
            it.y = height
            it.height = height
        }
        idle(1_000)
        assertEquals(height, IntArray(2).also(activity.window.decorView::getLocationOnScreen)[1])
    }

    @Test
    @Config(shadows = [GestureAreaWindowInsets::class])
    fun inTheLowerHalfOfASplitScreenThePullsBarIsInsideTheWindow() {
        openWithAGestureArea(multiWindow = true)
        moveToTheLowerHalf()
        gesture()

        refused()

        val bar = barInWindow()
        assertTrue("the bar $bar in a window $windowHeight high", bar.height() > 0 && bar.top >= 0 && bar.bottom <= windowHeight)
    }

    @Test
    @Config(shadows = [GestureAreaWindowInsets::class])
    fun inAFullWindowThePullsBarKeepsClearOfTheGestureArea() {
        openWithAGestureArea(multiWindow = false)
        gesture()

        refused()

        val bar = barInWindow()
        assertTrue("the bar $bar in a window $windowHeight high", bar.bottom <= windowHeight - GESTURE_AREA)
    }

    @Test
    @Config(shadows = [GestureAreaWindowInsets::class])
    fun inMultiWindowAnyOtherMessageStillKeepsClearOfTheGestureArea() {
        openWithAGestureArea(multiWindow = true)

        ActionFeedback.show(activity, text(R.string.pull_unreachable_title))
        idle(1_000)

        val bar = barInWindow()
        assertTrue("the bar $bar in a window $windowHeight high", bar.bottom <= windowHeight - GESTURE_AREA)
    }

    // ---- a page of a pager

    @Test
    fun anotherPageOfThePagerDropsTheMessageOfThePull() {
        openPager()
        gesture()

        (activity as PullHostActivity).pager!!.setCurrentItem(1, false)
        idle(100)
        refused()
        (activity as PullHostActivity).pager!!.setCurrentItem(0, false)
        idle(100)

        assertNull(model.pull.state.value!!.message)
        assertEquals(0, ShadowToast.shownToastCount())
    }

    @Test
    fun aPagerPageSentToTheBackgroundIsNotLeftAndAMessageThatCannotBeABarIsSaidOnce() {
        openPager()
        gesture()
        controller!!.pause()
        idle()
        controller!!.stop()
        refused()

        controller!!.restart().start().resume()
        idle()

        assertEquals(1, ShadowToast.shownToastCount())
        assertEquals(text(R.string.pull_unreachable_title), ShadowToast.getTextOfLatestToast())
        recreate()
        assertEquals(1, ShadowToast.shownToastCount())
    }

    // ---- one spinner from the gesture to the end

    /** A screen whose spinner has not been hidden since the test began to look. */
    private fun openAndWatchTheSpinner(): RecordingSwipeRefresh {
        clockMovesOnlyAsTold()
        open()
        return swipe().also { it.hides = 0 }
    }

    private fun assertSpinnerNeverHidden(swipe: RecordingSwipeRefresh) {
        assertEquals("never hidden", 0, swipe.hides)
        assertTrue(swipe.isRefreshing)
    }

    private fun assertSpinnerHiddenOnce(swipe: RecordingSwipeRefresh) {
        assertEquals("hidden once, at its end", 1, swipe.hides)
        assertFalse(swipe.isRefreshing)
    }

    @Test
    fun oneSpinnerFromTheGestureUntilThreeSecondsAreNearlyOver() {
        val swipe = openAndWatchTheSpinner()

        val reported = reportedGesture()
        idleUntil(reported + 2_499)
        assertSpinnerNeverHidden(swipe)
        idleUntil(reported + 2_500)

        assertSpinnerHiddenOnce(swipe)
    }

    @Test
    fun aSecondPullThatJoinsDoesNotHideTheSpinner() {
        val swipe = openAndWatchTheSpinner()
        gesture()
        idle(1_000)

        gesture()

        assertSpinnerNeverHidden(swipe)
        end(PullEnd.Success)
        assertSpinnerHiddenOnce(swipe)
    }

    @Test
    fun anAnswerAtOnceStopsTheSpinnerOnce() {
        val swipe = openAndWatchTheSpinner()
        gesture()
        assertSpinnerNeverHidden(swipe)

        end(PullEnd.Success)

        assertSpinnerHiddenOnce(swipe)
    }

    @Test
    fun aNewPullAfterOneThatFailedDoesNotHideItsSpinner() {
        open()
        gesture()
        refused()
        val swipe = swipe().also { it.hides = 0 }

        gesture()

        assertSpinnerNeverHidden(swipe)
    }

    @Test
    fun tryAgainDoesNotHideItsSpinnerBeforeItsEnd() {
        val swipe = openAndWatchTheSpinner()
        gesture()
        refused()
        swipe.hides = 0

        action()!!.performClick()
        idle()

        assertEquals("asked again", 2, model.asked.size)
        assertSpinnerNeverHidden(swipe)
        end(PullEnd.Success)
        assertSpinnerHiddenOnce(swipe)
    }

    // ---- the gesture

    @Test
    fun theGestureStartsOnePullAndTheSpinnerFollowsIt() {
        open()

        gesture()

        assertEquals(1, model.starts.size)
        assertTrue(swipe().isRefreshing)
        idle(3_000)
        assertFalse(swipe().isRefreshing)
        assertEquals(emptyList<String>(), bars())
    }

    @Test
    fun withoutANetworkTheSpinnerStopsAtOnceAndTheBarSaysSo() {
        open()
        PullHostModel.network = false

        gesture()
        idle(1_000)

        assertFalse(swipe().isRefreshing)
        gesture()
        idle(1_000)
        assertFalse("also when nothing changed", swipe().isRefreshing)
        assertEquals("never two bars", listOf(text(R.string.offline_sheet_network_title)), bars())
    }

    /** Otherwise the frames of the spinner's animation move the looper's clock on their own. */
    private fun clockMovesOnlyAsTold() = ShadowChoreographer.setPaused(true)

    /** A gesture, and the time it was reported to the pull: the finger left 200 ms before. */
    private fun reportedGesture(): Long = SystemClock.uptimeMillis().also { gesture() }

    /** Waits until the clock shows [time]; it must not be past it. */
    private fun idleUntil(time: Long) {
        idle(time - SystemClock.uptimeMillis())
        assertEquals("the clock is where the test says", time, SystemClock.uptimeMillis())
    }
}
