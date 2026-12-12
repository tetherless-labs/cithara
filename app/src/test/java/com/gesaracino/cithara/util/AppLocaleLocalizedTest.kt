package com.gesaracino.cithara.util

import android.content.Context
import android.widget.FrameLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.widget.WidgetViewsFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * REM-071 (F-031): on Android 7-12 the application context ignores the language chosen in Settings,
 * so texts built from it (widget, car browse titles, errors raised off the UI) showed the system
 * language. [AppLocale.localized] is what they read from now on.
 */
@RunWith(AndroidJUnit4::class)
class AppLocaleLocalizedTest {

    private val base: Context get() = ApplicationProvider.getApplicationContext()

    private fun choose(value: String) {
        PreferenceManager.getDefaultSharedPreferences(base).edit().putString("language", value).commit()
    }

    @After
    fun reset() = choose("default")

    @Test
    @Config(sdk = [30])
    fun api30_chosenItalian_theHelperReadsItalian() {
        choose("it-IT")
        assertEquals("Non in riproduzione", AppLocale.localized(base).getString(R.string.widget_not_playing))
    }

    @Test
    @Config(sdk = [30])
    fun api30_systemLanguage_theHelperReadsEnglishAndReturnsTheBase() {
        choose("default")
        assertSame(base, AppLocale.localized(base))
        assertEquals("Not playing", AppLocale.localized(base).getString(R.string.widget_not_playing))
    }

    @Test
    @Config(sdk = [30])
    fun api30_aLanguageChangeIsPickedUpAndTheWrappedContextIsReused() {
        choose("it-IT")
        val first = AppLocale.localized(base)
        assertSame(first, AppLocale.localized(base))
        choose("fr-FR")
        assertFalse(first === AppLocale.localized(base))
        assertEquals("fr", AppLocale.localized(base).resources.configuration.locales[0].language)
    }

    @Test
    @Config(sdk = [33])
    fun api33_theSystemAlreadyDidIt_baseIsReturned() {
        choose("it-IT")
        assertSame(base, AppLocale.localized(base))
    }

    @Test
    @Config(sdk = [30])
    fun api30_widgetPlaceholderFollowsTheChosenLanguage() {
        fun title(): String = WidgetViewsFactory.buildCompact(base)
            .apply(base, FrameLayout(base)).findViewById<TextView>(R.id.title).text.toString()
        choose("it-IT")
        assertEquals("Non in riproduzione", title())
        choose("default")
        assertEquals("Not playing", title())
    }

    /**
     * No user-visible text in the files REM-071 fixed may be read from the bare application
     * context again. Receivers `appContext`, `appCtx`, `ctx` and `App.getContext()` are the bare ones.
     */
    @Test
    fun theFixedFilesDoNotReadStringsFromTheBareApplicationContext() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val files = listOf(
            "src/full/java/com/gesaracino/cithara/service/MediaBrowserTree.kt",
            "src/full/java/com/gesaracino/cithara/repository/AutomotiveRepository.java",
            "src/full/java/com/gesaracino/cithara/repository/ResponseClassifier.java",
            "src/main/java/com/gesaracino/cithara/widget/WidgetUpdateManager.java",
            "src/main/java/com/gesaracino/cithara/widget/WidgetViewsFactory.java",
        )
        val bare = Regex("""\b(appContext|appCtx|ctx|App\.getContext\(\))\s*\.getString\(\s*R\.string""")
        for (path in files) {
            val text = File(root, path).readText()
            assertFalse("$path reads a string from the bare application context", bare.containsMatchIn(text))
        }
    }
}
