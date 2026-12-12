package com.gesaracino.cithara.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * F-031: on Android 7-12 the language chosen in Settings reaches activities only, so a service's
 * own strings stayed in the system language. BaseMediaService.attachBaseContext hands its base to
 * [AppLocale.wrap]; these tests check what wrap does at API 30 and 33. The service itself is not
 * built here: its onCreate starts the player, the equalizer and the network listener, and
 * attachBaseContext is protected.
 */
@RunWith(AndroidJUnit4::class)
class AppLocaleTest {

    private val base: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [30])
    fun api30_baseContextFollowsTheChosenLanguage() {
        val wrapped = AppLocale.wrap(base, "it-IT", sdk = 30)
        assertEquals("it", wrapped.resources.configuration.locales[0].language)
        assertEquals("IT", wrapped.resources.configuration.locales[0].country)
    }

    @Test
    @Config(sdk = [30])
    fun api30_theWrappedContextReadsTheItalianString() {
        val wrapped = AppLocale.wrap(base, "it-IT", sdk = 30)
        assertEquals("Lingua di sistema", wrapped.getString(com.gesaracino.cithara.R.string.settings_system_language))
    }

    @Test
    @Config(sdk = [30])
    fun api30_noChosenLanguageLeavesTheContextAlone() {
        assertSame(base, AppLocale.wrap(base, null, sdk = 30))
        assertSame(base, AppLocale.wrap(base, "", sdk = 30))
    }

    @Test
    @Config(sdk = [33])
    fun api33_theSystemAlreadyAppliesIt_contextIsUntouched() {
        assertSame(base, AppLocale.wrap(base, "it-IT", sdk = 33))
    }

    @Test
    fun reapply_belowApi33_onlyWhenTheLanguageChanged() {
        assertTrue(AppLocale.shouldReapply(null, "it-IT", sdk = 24))
        assertTrue(AppLocale.shouldReapply("it-IT", null, sdk = 32))
        assertTrue(AppLocale.shouldReapply("it-IT", "fr-FR", sdk = 30))
        assertFalse(AppLocale.shouldReapply("it-IT", "it-IT", sdk = 30))
        assertFalse(AppLocale.shouldReapply(null, null, sdk = 24))
        assertFalse(AppLocale.shouldReapply(null, "", sdk = 24))
    }

    @Test
    fun reapply_api33AndLater_neverBecauseTheSystemDoesIt() {
        assertFalse(AppLocale.shouldReapply(null, "it-IT", sdk = 33))
        assertFalse(AppLocale.shouldReapply("it-IT", "fr-FR", sdk = 36))
    }

    @Test
    @Config(sdk = [30])
    fun api30_aLanguageChangedLaterGivesTheNewTextFromTheSameBase() {
        val id = com.gesaracino.cithara.R.string.settings_system_language
        assertEquals("Lingua di sistema", AppLocale.wrap(base, "it-IT", sdk = 30).getString(id))
        assertEquals(base.getString(id), AppLocale.wrap(base, null, sdk = 30).getString(id))
    }

    @Test
    @Config(sdk = [30])
    fun api30_storedSettingIsUsedWhenAppCompatHasNone() {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(base)
            .edit().putString("language", "fr-FR").commit()
        assertEquals("fr-FR", AppLocale.chosenTag(base))
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(base)
            .edit().putString("language", "default").commit()
        assertEquals(null, AppLocale.chosenTag(base))
    }
}
