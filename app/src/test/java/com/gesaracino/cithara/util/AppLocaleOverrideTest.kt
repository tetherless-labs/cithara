package com.gesaracino.cithara.util

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * REM-076 (F-085): the language override must carry the locale only. A full copy of the base
 * configuration is re-applied on every later change and froze night mode, orientation and font
 * scale of the application and service contexts on Android 7-12.
 */
@RunWith(AndroidJUnit4::class)
class AppLocaleOverrideTest {

    private val base: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [30])
    fun api30_theOverrideCarriesOnlyTheLocale() {
        var captured: Configuration? = null
        val spy = object : ContextWrapper(base) {
            override fun createConfigurationContext(overrideConfiguration: Configuration): Context {
                captured = Configuration(overrideConfiguration)
                return super.createConfigurationContext(overrideConfiguration)
            }
        }
        AppLocale.wrap(spy, "it-IT", 30)
        val override = captured
        assertNotNull(override)
        assertEquals("it", override!!.locales[0].language)
        assertEquals(0, override.uiMode)
        assertEquals(Configuration.ORIENTATION_UNDEFINED, override.orientation)
        assertEquals(0f, override.fontScale, 0f)
        assertEquals(0, override.screenWidthDp)
    }

    @Test
    @Config(sdk = [30])
    fun api30_italianStringsAndTheOtherFieldsEqualTheBase() {
        val wrapped = AppLocale.wrap(base, "it-IT", 30)
        assertEquals("Non in riproduzione", wrapped.getString(R.string.widget_not_playing))
        val b = base.resources.configuration
        val w = wrapped.resources.configuration
        assertEquals(b.uiMode, w.uiMode)
        assertEquals(b.orientation, w.orientation)
        assertEquals(b.fontScale, w.fontScale, 0f)
    }

    // REM-078 (F-086): on Android 7 Configuration() defaults fontScale to 1.0, so the override
    // forced the default font size over the system setting whenever a language was chosen.
    @Test
    @Config(sdk = [24])
    fun api24_aSystemFontScaleSurvivesTheLanguageOverride() {
        RuntimeEnvironment.setFontScale(1.3f)
        val wrapped = AppLocale.wrap(base, "it-IT", 24)
        assertEquals("Non in riproduzione", wrapped.getString(R.string.widget_not_playing))
        assertEquals(1.3f, base.resources.configuration.fontScale, 0f)
        assertEquals(1.3f, wrapped.resources.configuration.fontScale, 0f)
        assertEquals(
            base.resources.displayMetrics.scaledDensity,
            wrapped.resources.displayMetrics.scaledDensity,
            0f,
        )
    }

    @Test
    @Config(sdk = [30], qualifiers = "notnight")
    fun api30_aLaterNightModeChangeReachesTheWrappedContext() {
        val wrapped = AppLocale.wrap(base, "it-IT", 30)
        assertEquals(Configuration.UI_MODE_NIGHT_NO, wrapped.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        RuntimeEnvironment.setQualifiers("+night")
        assertEquals(
            Configuration.UI_MODE_NIGHT_YES,
            base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
        )
        assertEquals(
            Configuration.UI_MODE_NIGHT_YES,
            wrapped.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
        )
        assertEquals("it", wrapped.resources.configuration.locales[0].language)
    }
}
