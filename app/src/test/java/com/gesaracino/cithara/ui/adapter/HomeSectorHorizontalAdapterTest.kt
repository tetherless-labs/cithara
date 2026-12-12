package com.gesaracino.cithara.ui.adapter

import android.content.Context
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.model.HomeSector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The Reorganize dialog: the handle starts the drag, and every row can also be moved from the accessibility menu. */
@RunWith(AndroidJUnit4::class)
class HomeSectorHorizontalAdapterTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
    private lateinit var adapter: HomeSectorHorizontalAdapter
    private lateinit var recycler: RecyclerView

    @Before
    fun setUp() {
        adapter = HomeSectorHorizontalAdapter()
        adapter.setItems(
            mutableListOf(
                HomeSector("a", "A", true, 0),
                HomeSector("b", "B", true, 1),
                HomeSector("c", "C", true, 2),
            ),
        )
        recycler = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            this.adapter = this@HomeSectorHorizontalAdapterTest.adapter
        }
    }

    private fun holder(position: Int): RecyclerView.ViewHolder {
        val holder = adapter.createViewHolder(recycler, 0)
        adapter.bindViewHolder(holder, position)
        return holder
    }

    private fun handleTouch(holder: RecyclerView.ViewHolder, action: Int) {
        val handle = holder.itemView.findViewById<android.view.View>(R.id.home_sector_rearranger_image_view)
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, 5f, 5f, 0)
        handle.dispatchTouchEvent(event)
        event.recycle()
    }

    @Test
    fun touchingTheHandleStartsTheDragOfThatRow() {
        var started: RecyclerView.ViewHolder? = null
        adapter.setDragStarter { started = it }
        val row = holder(1)

        handleTouch(row, MotionEvent.ACTION_DOWN)

        assertEquals(row, started)
    }

    @Test
    fun releasingTheHandleDoesNotStartAnotherDrag() {
        var starts = 0
        adapter.setDragStarter { starts++ }
        val row = holder(0)

        handleTouch(row, MotionEvent.ACTION_UP)

        assertEquals(0, starts)
    }

    @Test
    fun withoutADragStarterTheTouchIsHarmless() {
        handleTouch(holder(0), MotionEvent.ACTION_DOWN)
    }

    @Test
    fun theHandleHasALabelAndAFortyEightDpTarget() {
        val handle = holder(0).itemView.findViewById<android.view.View>(R.id.home_sector_rearranger_image_view)
        val dp = context.resources.displayMetrics.density

        assertEquals("Drag to reorder", handle.contentDescription.toString())
        assertTrue(handle.layoutParams.width >= 48 * dp - 0.5f)
        assertTrue(handle.layoutParams.height >= 48 * dp - 0.5f)
    }

    private fun actionLabels(holder: RecyclerView.ViewHolder): List<String> =
        holder.itemView.createAccessibilityNodeInfo().actionList.mapNotNull { it.label?.toString() }

    @Test
    fun everyRowOffersMoveUpAndMoveDown() {
        val labels = actionLabels(holder(1))

        assertTrue(labels.toString(), "Move up" in labels)
        assertTrue(labels.toString(), "Move down" in labels)
    }

    @Test
    fun theMoveActionsChangeTheOrder() {
        assertTrue(adapter.move(1, -1))
        assertEquals(listOf("b", "a", "c"), adapter.items.map { it.id })
        assertTrue(adapter.move(1, 1))
        assertEquals(listOf("b", "c", "a"), adapter.items.map { it.id })
    }

    @Test
    fun theFirstRowCannotGoUpAndTheLastCannotGoDown() {
        assertFalse(adapter.move(0, -1))
        assertFalse(adapter.move(2, 1))
        assertFalse(adapter.move(-1, 1))
        assertEquals(listOf("a", "b", "c"), adapter.items.map { it.id })
    }
}
