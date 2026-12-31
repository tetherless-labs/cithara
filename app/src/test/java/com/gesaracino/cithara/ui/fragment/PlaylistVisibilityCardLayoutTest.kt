package com.gesaracino.cithara.ui.fragment

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card with its three choices at 320 dp and font scale 2.0, in the longest languages. */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths and heights
class PlaylistVisibilityCardLayoutTest : VisibilityScreenTest() {

    /** [view] is as wide and as high as its text needs: nothing is cut off. */
    private fun whole(view: TextView) {
        val layout = view.layout
        val what = view.text.toString()
        assertTrue("$what: height", layout.height <= view.height - view.paddingTop - view.paddingBottom)
        for (line in 0 until layout.lineCount) {
            assertEquals("$what: ellipsis", 0, layout.getEllipsisCount(line))
            assertTrue("$what: width", layout.getLineMax(line) <= view.width - view.paddingLeft - view.paddingRight + 1)
        }
    }

    private fun theCardFits() {
        openTheList("ampache", true)
        rename("Renamed")
        val card = inWindow(R.id.playlist_conflict_card).single() as ViewGroup
        val density = card.resources.displayMetrics.density
        assertEquals(320, (activity.window.decorView.width / density).toInt())
        assertEquals(2.0f, card.resources.configuration.fontScale)
        val buttons = buttons()
        assertEquals(3, buttons.size)
        var below = card.findViewById<View>(R.id.action_message_description).let { it.bottom }
        for (button in buttons) {
            val container = button.parent as View
            val what = button.text.toString()
            assertTrue("$what: 48 dp", button.height >= (48 * density).toInt())
            assertTrue("$what: inside", button.left >= 0 && button.right <= container.width && container.right <= card.width)
            assertTrue("$what: under what is before it", container.top + button.top >= below)
            below = container.top + button.bottom
            whole(button)
        }
        assertTrue("the last button is inside the card", below <= card.height)
        whole(card.findViewById(R.id.action_message_description))
        // The card is part of the header that scrolls away, so what is below the window can be reached.
        val header = generateSequence(card as View) { it.parent as? View }
            .first { it.id == R.id.playlist_info_sector }
        val params = header.layoutParams as com.google.android.material.appbar.AppBarLayout.LayoutParams
        assertTrue(params.scrollFlags and com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL != 0)
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp", fontScale = 2.0f)
    fun german() = theCardFits()

    @Test
    @Config(qualifiers = "fr-w320dp-h640dp", fontScale = 2.0f)
    fun french() = theCardFits()

    @Test
    @Config(qualifiers = "ru-w320dp-h640dp", fontScale = 2.0f)
    fun russian() = theCardFits()

    @Test
    @Config(qualifiers = "eu-w320dp-h640dp", fontScale = 2.0f)
    fun basque() = theCardFits()
}
