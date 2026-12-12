package com.gesaracino.cithara.ui

import android.view.LayoutInflater
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * What the theme gives a view that asks for nothing: a plain Button is the filled Material3
 * button (text buttons are asked for by name), and the AMOLED theme keeps its outlines and
 * dividers visible on black.
 */
@RunWith(AndroidJUnit4::class)
class ThemeDefaultsTest {

    private val enabled = intArrayOf(android.R.attr.state_enabled)

    private fun activity(amoled: Boolean = false): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        if (amoled) controller.get().theme.applyStyle(R.style.AppTheme_Amoled_SurfacesOnly, true)
        return controller.create().get()
    }

    /** A Button with no style of its own (crash screen), inflated by the given inflater. */
    private fun plainButton(inflater: LayoutInflater): Button =
        inflater.inflate(R.layout.fragment_crash_export, null).findViewById(R.id.crashExportButtonCopy)

    private fun assertFilled(button: Button, primary: Int) {
        assertTrue("a plain Button is a MaterialButton", button is MaterialButton)
        assertEquals(
            "a plain Button is filled with the primary colour",
            primary, (button as MaterialButton).backgroundTintList!!.getColorForState(enabled, 0)
        )
    }

    private fun primaryOf(activity: AppCompatActivity): Int =
        MaterialColors.getColor(activity, com.google.android.material.R.attr.colorPrimary, 0)

    @Test
    fun aPlainButtonIsFilledInTheLightTheme() {
        val a = activity()
        assertFilled(plainButton(a.layoutInflater), primaryOf(a))
    }

    @Test
    @Config(qualifiers = "night")
    fun aPlainButtonIsFilledInTheDarkTheme() {
        val a = activity()
        assertFilled(plainButton(a.layoutInflater), primaryOf(a))
    }

    @Test
    fun aPlainButtonInABottomSheetIsFilledToo() {
        val a = activity()
        val sheet = BottomSheetDialog(a)
        assertFilled(plainButton(LayoutInflater.from(sheet.context)), primaryOf(a))
    }

    @Test
    @Config(qualifiers = "night")
    fun aPlainButtonInAnAmoledBottomSheetIsFilledToo() {
        val a = activity(amoled = true)
        val sheet = BottomSheetDialog(a)
        assertFilled(plainButton(LayoutInflater.from(sheet.context)), primaryOf(a))
    }

    @Test
    @Config(qualifiers = "night")
    fun theAmoledThemeKeepsItsOutlinesVisible() {
        val a = activity(amoled = true)
        val black = 0xFF000000.toInt()
        val outline = MaterialColors.getColor(a, com.google.android.material.R.attr.colorOutline, black)
        val variant = MaterialColors.getColor(a, com.google.android.material.R.attr.colorOutlineVariant, black)
        assertNotEquals("colorOutline is black", black, outline)
        assertNotEquals("colorOutlineVariant is black", black, variant)
        assertEquals(0xFF938F99.toInt(), outline)
        assertEquals(0xFF49454F.toInt(), variant)
    }

    @Test
    fun theTwoMaterialTextStylesOutsideTheScaleAreBroughtInside() {
        val a = activity()
        val sizes = intArrayOf(android.R.attr.textSize)
        fun sizeOf(attr: Int): Float {
            val value = android.util.TypedValue()
            assertTrue(a.theme.resolveAttribute(attr, value, true))
            val array = a.obtainStyledAttributes(value.resourceId, sizes)
            val px = array.getDimension(0, 0f)
            array.recycle()
            return px / a.resources.displayMetrics.density // font scale is 1 here, so sp == dp
        }
        assertEquals(22f, sizeOf(com.google.android.material.R.attr.textAppearanceHeadlineSmall), 0.01f)
        assertEquals(12f, sizeOf(com.google.android.material.R.attr.textAppearanceLabelSmall), 0.01f)
    }
}
