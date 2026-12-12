package com.gesaracino.cithara.ui.components

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.appbar.AppBarLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * When a pull may start a refresh on a page with a collapsing header and one or two lists. Runs on
 * the JVM with Robolectric, with the page attached to an activity and laid out.
 */
@RunWith(AndroidJUnit4::class)
class PageSwipeRefreshLayoutTest {
    /** A scrolling view whose position the test decides. */
    private class FakeScroller(context: Context) : View(context) {
        var canScrollUp = false

        override fun canScrollVertically(direction: Int): Boolean = direction < 0 && canScrollUp
    }

    /** The page: [layout] around a coordinator with an app bar that can collapse and the scrollers. */
    private class Page(val activity: Activity) {
        val themed = ContextThemeWrapper(activity, R.style.AppTheme)
        val layout = PageSwipeRefreshLayout(themed)
        val coordinator = CoordinatorLayout(themed)
        val appBar = AppBarLayout(themed)
        val scroller = FakeScroller(themed)
        val second = FakeScroller(themed)

        init {
            val header = View(themed)
            appBar.addView(
                header,
                AppBarLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 300).apply {
                    scrollFlags = AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL
                },
            )
            coordinator.addView(appBar, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            coordinator.addView(scroller, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 500))
            coordinator.addView(second, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 500))
            layout.addView(coordinator, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            activity.setContentView(layout, FrameLayout.LayoutParams(400, 800))
            relayout()
        }

        fun relayout() {
            shadowOf(Looper.getMainLooper()).idle()
            layout.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            )
            layout.layout(0, 0, 400, 800)
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** Collapses or expands the app bar, which makes it report its new offset. */
        fun collapse(collapsed: Boolean) {
            appBar.setExpanded(!collapsed, false)
            relayout()
        }

        fun touch(action: Int) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, 100f, 100f, 0)
            layout.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private lateinit var page: Page

    @Before
    fun setUp() {
        page = Page(Robolectric.buildActivity(Activity::class.java).setup().get())
    }

    // ---- the answer for each input

    @Test
    fun withoutTargetsTheContentIsAtItsTop() {
        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun nullTargetsAreIgnored() {
        page.layout.setScrollTargets(null, null, null)

        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun anExpandedAppBarAndScrollersAtTheirTopLetThePullStart() {
        page.layout.setScrollTargets(page.appBar, page.scroller, page.second)

        assertEquals(0, page.layout.appBarOffset)
        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun aCollapsedAppBarBlocksThePull() {
        page.layout.setScrollTargets(page.appBar, page.scroller)

        page.collapse(true)

        assertNotEquals(0, page.layout.appBarOffset)
        assertTrue(page.layout.canChildScrollUp())
    }

    @Test
    fun expandingTheAppBarAgainLetsThePullStart() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.collapse(true)

        page.collapse(false)

        assertEquals(0, page.layout.appBarOffset)
        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun aScrollerThatCanScrollUpBlocksThePull() {
        page.layout.setScrollTargets(null, page.scroller)
        page.scroller.canScrollUp = true

        assertTrue(page.layout.canChildScrollUp())
    }

    @Test
    fun anyOfTheScrollersCanBlockThePull() {
        page.layout.setScrollTargets(page.appBar, page.scroller, page.second)
        page.second.canScrollUp = true

        assertTrue(page.layout.canChildScrollUp())
    }

    @Test
    fun aScrollerThatCannotScrollUpDoesNotBlockThePull() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.scroller.canScrollUp = false

        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun aHiddenScrollerIsNotAsked() {
        page.layout.setScrollTargets(null, page.scroller, page.second)
        page.scroller.canScrollUp = true
        page.scroller.visibility = View.GONE
        page.second.canScrollUp = true
        page.second.visibility = View.INVISIBLE

        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun aScrollerInsideAHiddenPaneIsNotAsked() {
        val pane = FrameLayout(page.themed)
        val inner = FakeScroller(page.themed).apply { canScrollUp = true }
        pane.addView(inner)
        page.coordinator.addView(pane)
        page.layout.setScrollTargets(null, inner)
        assertTrue(page.layout.canChildScrollUp())

        pane.visibility = View.GONE

        assertFalse(page.layout.canChildScrollUp())
    }

    // ---- a gesture decides at its start

    @Test
    fun aGestureThatStartsBlockedStaysBlockedWhenTheContentReachesTheTop() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.scroller.canScrollUp = true

        page.touch(MotionEvent.ACTION_DOWN)
        page.scroller.canScrollUp = false
        page.touch(MotionEvent.ACTION_MOVE)

        assertTrue("the content is at its top now, the gesture started when it was not", page.layout.canChildScrollUp())
    }

    @Test
    fun aGestureThatStartsOnACollapsedHeaderDoesNotRefreshWhenTheHeaderOpens() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.collapse(true)

        page.touch(MotionEvent.ACTION_DOWN)
        page.collapse(false)
        page.touch(MotionEvent.ACTION_MOVE)

        assertEquals(0, page.layout.appBarOffset)
        assertTrue(page.layout.canChildScrollUp())
    }

    @Test
    fun aBlockedGestureStaysBlockedAfterItEndsUntilTheNextDown() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.scroller.canScrollUp = true
        page.touch(MotionEvent.ACTION_DOWN)
        page.scroller.canScrollUp = false

        page.touch(MotionEvent.ACTION_UP)
        assertTrue(page.layout.canChildScrollUp())
        page.touch(MotionEvent.ACTION_CANCEL)
        assertTrue(page.layout.canChildScrollUp())

        page.touch(MotionEvent.ACTION_DOWN)
        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun aGestureThatStartsAtTheTopFollowsTheContentAfterwards() {
        page.layout.setScrollTargets(page.appBar, page.scroller)

        page.touch(MotionEvent.ACTION_DOWN)
        assertFalse(page.layout.canChildScrollUp())

        page.scroller.canScrollUp = true
        assertTrue(page.layout.canChildScrollUp())
    }

    // ---- the targets

    @Test
    fun replacingTheTargetsForgetsTheEarlierOnes() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.scroller.canScrollUp = true
        assertTrue(page.layout.canChildScrollUp())

        page.layout.setScrollTargets(null, page.second)

        assertFalse(page.layout.canChildScrollUp())
    }

    @Test
    fun replacingTheTargetsRemovesTheEarlierOffsetListener() {
        val other = AppBarLayout(page.themed)
        page.layout.setScrollTargets(page.appBar, page.scroller)

        page.layout.setScrollTargets(other, page.scroller)
        // The first app bar is no longer followed: it collapses and the layout does not hear it.
        page.collapse(true)

        assertEquals(0, page.layout.appBarOffset)
        assertFalse(page.layout.canChildScrollUp())
        assertEquals(0, offsetListeners(page.appBar))
        assertEquals(1, offsetListeners(other))
    }

    @Test
    fun replacingTheTargetsWithNoAppBarRemovesTheListener() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        assertEquals(1, offsetListeners(page.appBar))

        page.layout.setScrollTargets(null, page.scroller)

        assertEquals(0, offsetListeners(page.appBar))
    }

    @Test
    fun settingTheSameAppBarAgainLeavesOneListener() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        page.layout.setScrollTargets(page.appBar, page.scroller)

        assertEquals(1, offsetListeners(page.appBar))
    }

    @Test
    fun nothingIsLeftOnTheAppBarAfterThePageIsDetached() {
        page.layout.setScrollTargets(page.appBar, page.scroller)
        assertEquals(1, offsetListeners(page.appBar))

        (page.layout.parent as ViewGroup).removeView(page.layout)

        assertEquals(0, offsetListeners(page.appBar))
    }

    @Test
    fun theListenerIsBackWhenThePageIsAttachedAgain() {
        val parent = page.layout.parent as ViewGroup
        page.layout.setScrollTargets(page.appBar, page.scroller)
        parent.removeView(page.layout)

        parent.addView(page.layout)

        assertEquals(1, offsetListeners(page.appBar))
    }

    @Test
    fun targetsSetBeforeThePageIsAttachedAddTheirListenerWhenItIs() {
        val loose = Page(Robolectric.buildActivity(Activity::class.java).setup().get())
        val parent = loose.layout.parent as ViewGroup
        parent.removeView(loose.layout)
        loose.layout.setScrollTargets(loose.appBar, loose.scroller)
        assertEquals(0, offsetListeners(loose.appBar))

        parent.addView(loose.layout)

        assertEquals(1, offsetListeners(loose.appBar))
    }

    /**
     * How many offset listeners [appBar] holds: its list is private, so it is read by reflection
     * (the field is null until the first listener is added).
     */
    private fun offsetListeners(appBar: AppBarLayout): Int {
        val field = AppBarLayout::class.java.getDeclaredField("listeners")
        field.isAccessible = true
        return (field.get(appBar) as List<*>?)?.size ?: 0
    }
}
