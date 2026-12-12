package com.gesaracino.cithara.helper.recyclerview

import android.content.Context
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * A plain list of rows, as tall as the test wants, that can give the bubble a letter.
 */
internal class RowsAdapter(var count: Int, private val rowHeightPx: Int) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>(), FastScrollbar.BubbleTextGetter {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val row = TextView(parent.context)
        row.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeightPx)
        return object : RecyclerView.ViewHolder(row) {}
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        (holder.itemView as TextView).text = "Row $position"
    }

    override fun getItemCount() = count

    override fun getTextToShowInBubble(pos: Int) = "A"
}

/**
 * A RecyclerView with its FastScrollbar in a sized parent, laid out the way the screens do: the
 * scrollbar is the last child, so it is on top of the list.
 */
internal class ScrollbarFixture(val root: View, val recycler: RecyclerView, val scrollbar: FastScrollbar) {
    private val density = root.resources.displayMetrics.density
    val widthPx = (WIDTH_DP * density).toInt()
    val heightPx = (HEIGHT_DP * density).toInt()

    init {
        relayout()
    }

    fun dp(value: Int) = (value * density).toInt()

    fun relayout() {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)
    }

    val handle: View get() = scrollbar.findViewById(R.id.fastscroller_handle)

    /** The user or a fling moves the list. */
    fun scroll(dy: Int = 200) = recycler.scrollBy(0, dy)

    /** Lets the clock run, and the animations with it. */
    fun idle(millis: Long) = ShadowLooper.idleMainLooper(millis, TimeUnit.MILLISECONDS)

    /** The scrollbar's own coordinates of the middle of the handle. */
    fun handleCentre(): Pair<Float, Float> =
        (handle.x + handle.width / 2f) to (handle.y + handle.height / 2f)

    fun event(action: Int, x: Float, y: Float): MotionEvent {
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(now, now, action, x, y, 0)
    }

    fun down(x: Float, y: Float) = event(MotionEvent.ACTION_DOWN, x, y)

    companion object {
        const val WIDTH_DP = 360
        const val HEIGHT_DP = 640
    }
}

@RunWith(AndroidJUnit4::class)
class FastScrollbarTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun fixture(rows: Int): Pair<ScrollbarFixture, RowsAdapter> {
        val density = context.resources.displayMetrics.density
        val adapter = RowsAdapter(rows, (56 * density).toInt())
        val recycler = RecyclerView(context)
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = adapter
        val scrollbar = FastScrollbar(context)
        scrollbar.setRecyclerView(recycler)
        scrollbar.setViewsToUse(R.layout.layout_fast_scrollbar, R.id.fastscroller_bubble, R.id.fastscroller_handle)
        val frame = FrameLayout(context)
        frame.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        frame.addView(
            scrollbar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, -1, Gravity.END),
        )
        return ScrollbarFixture(frame, recycler, scrollbar) to adapter
    }

    private fun longList() = fixture(100).first

    @Test
    fun theHandleIsHiddenAtRestEvenOnALongList() {
        val f = longList()

        assertTrue(f.recycler.canScrollVertically(1))
        assertFalse(f.scrollbar.isHandleShown)
        assertEquals(0f, f.handle.alpha, 0f)

        f.idle(5000)

        assertFalse(f.scrollbar.isHandleShown)
        assertEquals(0f, f.handle.alpha, 0f)
    }

    @Test
    fun theHandleAppearsWhenTheListScrolls() {
        val f = longList()

        f.scroll()
        f.idle(400)

        assertTrue(f.scrollbar.isHandleShown)
        assertEquals(1f, f.handle.alpha, 0.001f)
    }

    @Test
    fun theHandleFadesOutAboutOneAndAHalfSecondsAfterTheListIsIdle() {
        val f = longList()
        f.scroll()
        f.idle(400)

        f.idle(1000) // 1.4 s since the scroll

        assertTrue(f.scrollbar.isHandleShown)

        f.idle(300) // 1.7 s

        assertFalse(f.scrollbar.isHandleShown)

        f.idle(500)

        assertEquals(0f, f.handle.alpha, 0.001f)
    }

    @Test
    fun everyScrollStartsTheIdleTimeAgain() {
        val f = longList()
        f.scroll()
        f.idle(1200)
        f.scroll()
        f.idle(1200)

        assertTrue(f.scrollbar.isHandleShown)

        f.idle(600)

        assertFalse(f.scrollbar.isHandleShown)
    }

    @Test
    fun theHandleComesBackWhenTheListScrollsAgain() {
        val f = longList()
        f.scroll()
        f.idle(3000)
        assertFalse(f.scrollbar.isHandleShown)

        f.scroll()
        f.idle(400)

        assertTrue(f.scrollbar.isHandleShown)
        assertEquals(1f, f.handle.alpha, 0.001f)
    }

    @Test
    fun theHandleStaysWhileItIsDraggedAndFadesOutAfterItIsReleased() {
        val f = longList()
        f.scroll()
        f.idle(400)
        val (x, y) = f.handleCentre()

        assertTrue(f.scrollbar.onTouchEvent(f.down(x, y)))
        f.idle(5000)

        assertTrue(f.scrollbar.isHandleShown)
        assertEquals(1f, f.handle.alpha, 0.001f)

        assertTrue(f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_MOVE, x, y + 100)))
        f.idle(5000)

        assertTrue(f.scrollbar.isHandleShown)

        assertTrue(f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_UP, x, y + 100)))
        f.idle(1400)

        assertTrue(f.scrollbar.isHandleShown)

        f.idle(300)

        assertFalse(f.scrollbar.isHandleShown)
    }

    @Test
    fun theHandleNeverShowsOnAListThatFitsTheScreen() {
        val (f, _) = fixture(3)

        f.scroll()
        f.recycler.scrollBy(0, -50)
        f.idle(400)

        assertFalse(f.recycler.canScrollVertically(1))
        assertFalse(f.scrollbar.isHandleShown)
        assertEquals(0f, f.handle.alpha, 0f)
    }

    @Test
    fun theHandleGoesAwayWhenTheDataShrinksToFitTheScreen() {
        val (f, adapter) = fixture(100)
        f.scroll()
        f.idle(400)
        assertTrue(f.scrollbar.isHandleShown)

        adapter.count = 3
        adapter.notifyDataSetChanged()
        f.relayout()

        assertFalse(f.scrollbar.isHandleShown)
        assertEquals(0f, f.handle.alpha, 0f)

        f.scroll()
        f.idle(400)

        assertFalse(f.scrollbar.isHandleShown)
    }

    @Test
    fun theHandleCanShowOnceTheDataGrowsPastTheScreen() {
        val (f, adapter) = fixture(3)
        f.scroll()
        assertFalse(f.scrollbar.isHandleShown)

        adapter.count = 100
        adapter.notifyDataSetChanged()
        f.relayout()
        f.scroll()
        f.idle(400)

        assertTrue(f.scrollbar.isHandleShown)
    }

    @Test
    fun aTouchDownIsNotTakenWhileTheHandleIsHidden() {
        val f = longList()
        val (x, y) = f.handleCentre()

        assertFalse(f.scrollbar.onTouchEvent(f.down(x, y)))
        assertFalse(f.scrollbar.onTouchEvent(f.down(1f, 1f)))
        assertFalse(f.scrollbar.onTouchEvent(f.down(f.scrollbar.width - 1f, f.scrollbar.height - 1f)))
    }

    @Test
    fun aTouchDownOffTheHandleIsNotTakenWhileItIsShown() {
        val f = longList()
        f.scroll()
        f.idle(400)
        assertTrue(f.scrollbar.isHandleShown)
        val (x, y) = f.handleCentre()

        // To the left of the handle, in the strip the bubble is in.
        assertFalse(f.scrollbar.onTouchEvent(f.down(f.handle.x - 5f, y)))
        // Under it and over it, past the slop.
        assertFalse(f.scrollbar.onTouchEvent(f.down(x, f.handle.y + f.handle.height + f.dp(40))))
        assertFalse(f.scrollbar.onTouchEvent(f.down(x, f.handle.y - f.dp(40))))
        // The moves and the end of a touch that was not taken do not drag anything.
        assertFalse(f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_MOVE, x, y + 50)))
        assertFalse(f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_UP, x, y + 50)))
    }

    @Test
    fun aTouchDownOnTheHandleIsTaken() {
        val f = longList()
        f.scroll()
        f.idle(400)
        val (x, y) = f.handleCentre()

        assertTrue(f.scrollbar.onTouchEvent(f.down(x, y)))
        assertTrue(f.handle.isSelected)
        assertTrue(f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_UP, x, y)))
        assertFalse(f.handle.isSelected)
    }

    @Test
    fun theWholeWidthOfTheHandleGrabsIt() {
        val f = longList()
        f.scroll()
        f.idle(400)
        val y = f.handle.y + f.handle.height / 2f

        assertTrue(f.scrollbar.onTouchEvent(f.down(f.handle.x + 1f, y)))
        f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_CANCEL, f.handle.x + 1f, y))
        assertTrue(f.scrollbar.onTouchEvent(f.down(f.handle.x + f.handle.width - 1f, y)))
    }

    @Test
    fun aTouchOverTheHiddenHandleReachesTheListBelow() {
        val f = longList()
        var reached: MotionEvent? = null
        f.recycler.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) reached = MotionEvent.obtain(e)
            false
        }
        // Where a row's more button is: the right end of the strip, over the handle's place.
        val x = f.widthPx - f.dp(24).toFloat()
        val y = f.handle.y + f.handle.height / 2f

        f.root.dispatchTouchEvent(f.down(x, y))

        assertNotNull("the list got no touch", reached)
        assertEquals(x, reached!!.x, 0.5f)
    }

    @Test
    fun aTouchOverTheShownHandleDoesNotReachTheListBelow() {
        val f = longList()
        f.scroll()
        f.idle(400)
        var reached = false
        f.recycler.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) reached = true
            false
        }
        val x = f.widthPx - f.dp(24).toFloat()
        val y = f.handle.y + f.handle.height / 2f

        assertTrue(f.root.dispatchTouchEvent(f.down(x, y)))

        assertFalse(reached)
    }

    @Test
    fun aTouchInTheStripOffTheShownHandleReachesTheListBelow() {
        val f = longList()
        f.scroll()
        f.idle(400)
        var reached = false
        f.recycler.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) reached = true
            false
        }
        val x = f.widthPx - f.dp(24).toFloat()
        val y = f.handle.y + f.handle.height + f.dp(80)

        f.root.dispatchTouchEvent(f.down(x, y))

        assertTrue(reached)
    }

    @Test
    fun theHandleIsFortyEightDpWideAndTheVisiblePillIsEightByFortyEight() {
        val f = longList()
        val handle = f.handle as android.widget.ImageView

        assertEquals(f.dp(48), handle.width)
        assertEquals(f.dp(48), handle.height)
        // The pill is what is left of the 48 dp after the padding, 4 dp from the edge.
        assertEquals(f.dp(4), handle.paddingEnd)
        assertEquals(f.dp(8), handle.width - handle.paddingStart - handle.paddingEnd)
        assertEquals(f.dp(48), handle.height - handle.paddingTop - handle.paddingBottom)
        assertEquals(f.widthPx - f.dp(4), f.scrollbar.right - handle.paddingEnd)
        assertEquals(f.dp(48), handle.drawable.intrinsicHeight)
        assertEquals(f.dp(8), handle.drawable.intrinsicWidth)
    }

    @Test
    fun theLetterBubbleStillShowsWhileTheHandleIsDragged() {
        val f = longList()
        f.scroll()
        f.idle(400)
        val bubble = f.scrollbar.findViewById<TextView>(R.id.fastscroller_bubble)
        assertEquals(View.INVISIBLE, bubble.visibility)
        val (x, y) = f.handleCentre()

        f.scrollbar.onTouchEvent(f.down(x, y))

        assertEquals(View.VISIBLE, bubble.visibility)
        assertEquals("A", bubble.text.toString())

        f.scrollbar.onTouchEvent(f.event(MotionEvent.ACTION_UP, x, y))
        f.idle(400)

        assertEquals(View.INVISIBLE, bubble.visibility)
    }

    @Test
    fun withAnimationsTurnedOffTheHandleStillShowsAndHides() {
        setAnimatorDurationScale(0f)
        try {
            val f = longList()

            f.scroll()
            f.idle(10)

            assertTrue(f.scrollbar.isHandleShown)
            assertEquals(1f, f.handle.alpha, 0f)

            f.idle(1600)

            assertFalse(f.scrollbar.isHandleShown)
            assertEquals(0f, f.handle.alpha, 0f)
        } finally {
            setAnimatorDurationScale(1f)
        }
    }

    private fun setAnimatorDurationScale(scale: Float) {
        android.animation.ValueAnimator::class.java
            .getMethod("setDurationScale", Float::class.javaPrimitiveType)
            .invoke(null, scale)
    }
}
