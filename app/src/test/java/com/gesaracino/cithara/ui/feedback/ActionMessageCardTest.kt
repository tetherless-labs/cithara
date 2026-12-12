package com.gesaracino.cithara.ui.feedback

import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ActionMessageCardTest {
    @Test
    fun rebindingShowsOnlyCurrentActionsAndKeepsLongMessage() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        val activity = controller.create().get()
        val card = ActionMessageCard(activity)
        var clicks = 0
        val longMessage = "The matching station response needs review.\n\nhttps://example.invalid/stream"

        card.bind("Confirm matching station", longMessage,
            ActionMessageCard.Action("Use this match", Runnable { clicks++ }),
            ActionMessageCard.Action("Keep waiting", Runnable { clicks += 10 }))

        assertEquals(View.VISIBLE, card.visibility)
        assertEquals(longMessage, card.findViewById<android.widget.TextView>(R.id.action_message_description).text)
        card.findViewById<View>(R.id.action_message_primary).performClick()
        assertEquals(1, clicks)

        card.bind("Server station changed", "The saved edit is kept.")
        assertEquals(View.GONE, card.findViewById<View>(R.id.action_message_primary).visibility)
        assertEquals(View.GONE, card.findViewById<View>(R.id.action_message_secondary).visibility)
        assertFalse(card.findViewById<View>(R.id.action_message_primary).hasOnClickListeners())
    }

    @Test
    fun radioConflictCardAddsItsHeightBelowTheStationRowWithoutCenteringTheCover() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        val activity = controller.create().get()
        val row = activity.layoutInflater.inflate(R.layout.item_home_internet_radio_station, FrameLayout(activity), false)
        val card = row.findViewById<ActionMessageCard>(R.id.internet_radio_station_conflict_card)
        card.bind("Server station changed", "The saved edit is kept on this device for review.")

        val density = activity.resources.displayMetrics.density
        val width = (320 * density).toInt()
        row.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)

        assertTrue(card.top >= row.findViewById<View>(R.id.internet_radio_station_cover_image_view).bottom)
        assertTrue(row.measuredHeight <= (52 * density).toInt() + card.measuredHeight + (32 * density).toInt())
        assertTrue(card.width <= width)
    }
}
