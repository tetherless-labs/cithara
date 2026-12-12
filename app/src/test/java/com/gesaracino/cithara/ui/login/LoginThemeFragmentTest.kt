package com.gesaracino.cithara.ui.login

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The theme editor: no dead colour controls before Android 12, and a swatch turns dynamic colour off. */
@RunWith(RobolectricTestRunner::class)
class LoginThemeFragmentTest {

    @Before
    fun resetPreferences() {
        App.getInstance().preferences.edit { clear() }
    }

    /** AppCompat refuses to start without an AppCompat theme, and it must be set before onCreate. */
    class HostActivity : AppCompatActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme)
            super.onCreate(savedInstanceState)
        }
    }

    private fun open(): Pair<AppCompatActivity, View> {
        val activity = Robolectric.buildActivity(HostActivity::class.java).create().start().resume().get()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, LoginThemeFragment.newInstance())
            .commitNow()
        return activity to activity.findViewById<View>(R.id.main)
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid12NoColourControlIsShown() {
        val (_, root) = open()

        assertEquals(View.GONE, root.findViewById<View>(R.id.defaultDynamicSwitch).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.chooseAccentColorContainer).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.colorsUnavailableNote).visibility)
        // Mode and true black still work there.
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.themesListContainer).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.trueBlackSwitch).visibility)
    }

    @Test
    @Config(sdk = [33])
    fun fromAndroid12TheColourControlsAreShown() {
        val (_, root) = open()

        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.defaultDynamicSwitch).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.chooseAccentColorContainer).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.colorsUnavailableNote).visibility)
    }

    @Test
    @Config(sdk = [33])
    fun aSwatchWhileDynamicIsOnStoresTheColourAndTurnsDynamicOff() {
        assertTrue(Preferences.isDynamicColorAccent())
        val (_, root) = open()
        val switch = root.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.defaultDynamicSwitch)
        assertTrue(switch.isChecked)

        // The tap stores the choice and flips the switch first, then applies the theme. Robolectric cannot
        // apply Material's dynamic-colour resource overlay and throws there; that is after what is checked.
        runCatching { root.findViewById<View>(R.id.card_coral).performClick() }

        assertEquals("HEX:#FF5722", Preferences.getColorAccent())
        assertFalse(Preferences.isDynamicColorAccent())
        assertFalse(switch.isChecked)
        // Dynamic is off now, so the first card is the colour in use.
        assertEquals(context().getString(R.string.la_theme_current_colour), label(root))
    }

    private fun context() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun label(root: View) =
        (root.findViewById<View>(R.id.cardFlirtLabel) as android.widget.TextView).text.toString()

    @Test
    @Config(sdk = [33])
    fun theFirstCardSaysCustomColourWhileDynamicIsOn() {
        val (_, root) = open()

        assertEquals(context().getString(R.string.settings_theme_source_custom), label(root))
    }

    @Test
    @Config(sdk = [33])
    fun theFirstCardSaysCurrentColourWhileDynamicIsOff() {
        Preferences.setDynamicColorAccent(false)
        val (_, root) = open()

        assertEquals(context().getString(R.string.la_theme_current_colour), label(root))
    }

    @Test
    @Config(sdk = [33])
    fun theLabelFollowsTheDynamicSwitch() {
        val (_, root) = open()
        val switch = root.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.defaultDynamicSwitch)

        runCatching { switch.performClick() } // on to off
        assertFalse(switch.isChecked)
        assertEquals(context().getString(R.string.la_theme_current_colour), label(root))

        runCatching { switch.performClick() } // off to on; applying the overlay may throw in Robolectric
        assertTrue(switch.isChecked)
        assertEquals(context().getString(R.string.settings_theme_source_custom), label(root))
    }
}
