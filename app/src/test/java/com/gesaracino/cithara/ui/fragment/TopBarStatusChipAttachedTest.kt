package com.gesaracino.cithara.ui.fragment

import android.app.Activity
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.offline.TopBarStatusChip
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The chip in a window that draws frames: the margins are applied before a frame, outside the layout
 * pass, so a chip that appears (or changes mode) after the page was laid out still gets them.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class TopBarStatusChipAttachedTest {

    private fun frames() = repeat(6) { shadowOf(Looper.getMainLooper()).idle() }

    private fun top(view: View, root: View): Int {
        var y = 0
        var current: View? = view
        while (current != null && current !== root) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    private fun title(toolbar: Toolbar, text: String) =
        (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filterIsInstance<TextView>().first { it.text.toString() == text }

    private fun visibleTop(chip: Chip, root: View) = top(chip, root) + chip.chipDrawable.bounds.top

    private fun start(layout: Int, build: (Toolbar, Chip) -> TopBarStatusChip.Controller): Triple<View, Toolbar, Chip> {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.create().get()
        activity.setTheme(R.style.AppTheme)
        val root = LayoutInflater.from(activity).inflate(layout, null, false)
        val toolbarId = if (root.findViewById<View>(R.id.anim_toolbar) != null) R.id.anim_toolbar else R.id.toolbar
        val toolbar = root.findViewById<Toolbar>(toolbarId)
        val chip = root.findViewById<Chip>(R.id.offline_status_chip)
        build(toolbar, chip)
        activity.setContentView(root)
        controller.start().postCreate(null).resume().visible()
        frames()
        return Triple(root, toolbar, chip)
    }

    @Test
    fun aChipThatAppearsAfterTheFirstFrameGetsItsMargins() {
        val (root, toolbar, chip) = start(R.layout.fragment_album_catalogue) { tb, c ->
            tb.title = "Albums"
            TopBarStatusChip.attach(tb, c)
        }
        assertTrue("the window is drawing", chip.isAttachedToWindow)
        assertEquals("the chip is gone while online", View.GONE, chip.visibility)

        chip.setEnsureMinTouchTargetSize(true)
        chip.text = "Offline · Navidrome"
        chip.visibility = View.VISIBLE
        frames()

        val title = title(toolbar, "Albums")
        assertEquals("the chip starts where the title starts", title.left, chip.left)
        val gap = visibleTop(chip, root) - (top(toolbar, root) + title.bottom)
        val twoDp = (2 * root.resources.displayMetrics.density).toInt()
        assertTrue("the visible chip is ${gap}px under the title", gap in 0..twoDp)
    }

    @Test
    fun aModeChangeAfterTheFirstFrameMovesTheChip() {
        lateinit var controller: TopBarStatusChip.Controller
        val (root, toolbar, chip) = start(R.layout.fragment_album_page) { tb, c ->
            chip(c)
            TopBarStatusChip.attachScrolled(tb, c).also { controller = it }
        }
        assertEquals(TopBarStatusChip.Mode.IN_TITLE_SLOT, controller.currentMode)
        val slotTop = chip.top

        toolbar.title = "Abbey Road"
        controller.setNameInBar(true)
        frames()

        val title = title(toolbar, "Abbey Road")
        assertEquals(TopBarStatusChip.Mode.UNDER_TITLE, controller.currentMode)
        assertEquals("the chip starts at the title", title.left, chip.left)
        val gap = visibleTop(chip, root) - (top(toolbar, root) + title.bottom)
        val twoDp = (2 * root.resources.displayMetrics.density).toInt()
        assertTrue("the visible chip is ${gap}px under the title", gap in 0..twoDp)
        assertTrue("the chip moved down from the slot", chip.top > slotTop)
    }

    private fun chip(chip: Chip) {
        chip.setEnsureMinTouchTargetSize(true)
        chip.text = "Offline · Navidrome"
        chip.visibility = View.VISIBLE
    }
}
