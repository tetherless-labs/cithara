package com.gesaracino.cithara.ui.fragment

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.GraphicsMode

/** "Make this playlist public?" on narrow screens with large text: every word readable, both choices reachable. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths and heights
class PlaylistPublishConfirmationLayoutTest {

    @Test
    fun german() = check("de")

    @Test
    fun french() = check("fr")

    @Test
    fun russian() = check("ru")

    @Test
    fun basque() = check("eu")

    @Test
    fun english() = check("en")

    @Test
    fun everyOtherLanguageOfTheApp() = check(
        "az", "b+es+419", "ca", "es-rES", "it", "ja", "ko", "pl", "pt", "ro", "sv", "tr", "zh", "zh-rCN", "zh-rTW",
    )

    private fun check(vararg languages: String) {
        val faults = mutableListOf<String>()
        for (language in languages) {
            for (width in listOf(320, 360)) {
                for (font in listOf(1.0f, 1.3f, 2.0f)) {
                    RuntimeEnvironment.setQualifiers("$language-w${width}dp-h640dp-mdpi")
                    RuntimeEnvironment.setFontScale(font)
                    faults += faultsNow().map { "$language, $width dp, font $font: $it" }
                }
            }
        }
        assertEquals("", faults.joinToString("\n"))
    }

    private fun open(): Pair<ActivityController<AppCompatActivity>, AlertDialog> {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java).also { it.get().setTheme(R.style.AppTheme) }.setup()
        val dialog = PlaylistPublishConfirmation.show(controller.get(), "Road trip") {}
        shadowOf(Looper.getMainLooper()).idle()
        return controller to dialog
    }

    private fun faultsNow(): List<String> {
        val (controller, dialog) = open()
        val decor = dialog.window!!.decorView
        val density = decor.resources.displayMetrics.density
        val faults = mutableListOf<String>()
        val title = dialog.findViewById<TextView>(R.id.playlist_publish_title)!!
        val positive = dialog.findViewById<Button>(R.id.playlist_publish_apply_button)!!
        val negative = dialog.findViewById<Button>(R.id.playlist_publish_cancel_button)!!
        val message = dialog.findViewById<TextView>(R.id.playlist_publish_message)!!
        val scroll = title.parent.parent as NestedScrollView
        /** Inside the dialog, at once or after scrolling to it. */
        fun inside(view: View, what: String) {
            val top = view.top
            val bottom = top + view.height
            val content = scroll.getChildAt(0)
            scroll.scrollTo(0, minOf(top, maxOf(0, content.height - scroll.height)))
            val shownPart = Rect()
            val whole = view.getGlobalVisibleRect(shownPart) && shownPart.width() == view.width &&
                shownPart.height() == minOf(view.height, scroll.height)
            if (!whole || bottom > content.height || shownPart.bottom > decor.height) faults += "$what outside the dialog"
            scroll.scrollTo(0, 0)
        }
        for ((view, what) in listOf(title to "title", message to "message", positive to "positive", negative to "cancel")) {
            val layout = view.layout
            if ((0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }) faults += "$what ellipsized"
            if (layout.getLineEnd(layout.lineCount - 1) < view.text.length) faults += "$what: not all of the text is laid out"
            if ((0 until layout.lineCount).any { layout.getLineMax(it) > view.width - view.paddingLeft - view.paddingRight + 1 }) {
                faults += "$what wider than its view"
            }
            if (layout.height > view.height - view.paddingTop - view.paddingBottom) faults += "$what higher than its view"
            // A word broken in two over a line end.
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                if (end in 1 until view.text.length && view.text[end - 1].breaksOnlyAtWords() && view.text[end].breaksOnlyAtWords()) {
                    faults += "$what: a word is broken"
                }
            }
            inside(view, what)
        }
        for (button in listOf(positive, negative)) {
            if (button.height < (48 * density).toInt()) faults += "${button.text}: under 48 dp"
            if (button.visibility != View.VISIBLE) faults += "${button.text}: hidden"
        }
        if (scroll.height < (48 * density).toInt()) faults += "no room to read"
        if (positive.top + positive.height > negative.top) faults += "the buttons are not one below the other"
        if (positive.isFocused || positive.isSelected || negative.isSelected) faults += "a choice is preselected"
        dialog.dismiss()
        controller.pause().stop().destroy()
        return faults
    }

    @Test
    fun aSmallLandscapeWindowScrollsToBothButtons() {
        RuntimeEnvironment.setQualifiers("de-w640dp-h320dp-land-mdpi")
        RuntimeEnvironment.setFontScale(2.0f)
        val (_, dialog) = open()
        val title = dialog.findViewById<TextView>(R.id.playlist_publish_title)!!
        val scroll = title.parent.parent as NestedScrollView
        assertTrue("higher than the window", scroll.canScrollVertically(1))
        for (id in listOf(R.id.playlist_publish_apply_button, R.id.playlist_publish_cancel_button)) {
            val button = dialog.findViewById<Button>(id)!!
            scroll.scrollTo(0, button.bottom)
            val shownPart = Rect()
            assertTrue(button.getGlobalVisibleRect(shownPart))
            assertEquals("${button.text} is wholly reachable", button.height, shownPart.height())
        }
    }

    @Test
    fun theDialogHasAnAccessibleTitle() {
        val (_, dialog) = open()
        val expected = dialog.context.getString(R.string.playlist_visibility_confirm_title)
        assertEquals(expected, dialog.window!!.attributes.title.toString())
        assertTrue(ViewCompat.isAccessibilityHeading(dialog.findViewById(R.id.playlist_publish_title)!!))
    }

    /** Chinese, Japanese and Korean lines may break between any two characters. */
    private fun Char.breaksOnlyAtWords() = isLetter() && this < '\u2E80'
}
