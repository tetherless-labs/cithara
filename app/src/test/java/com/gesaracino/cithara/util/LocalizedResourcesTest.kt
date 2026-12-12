package com.gesaracino.cithara.util

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.lan.LanReceiverService
import com.gesaracino.cithara.service.BaseMediaService
import com.gesaracino.cithara.service.DownloaderService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File

/**
 * REM-073: the language chosen in Settings reaches the application context and every service on
 * Android 7-12 (where AppCompat localizes activities only). System locale is English throughout.
 */
@RunWith(AndroidJUnit4::class)
class LocalizedResourcesTest {

    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = PreferenceManager.getDefaultSharedPreferences(app)

    private fun choose(value: String) {
        prefs.edit().putString("language", value).commit()
    }

    @After
    fun reset() = choose("default")

    private fun text(context: Context) = context.getString(R.string.widget_not_playing)

    @Test
    @Config(sdk = [30])
    fun api30_theApplicationContextFollowsALanguageChosenAtRuntime() {
        assertEquals("Not playing", text(App.getContext()))
        choose("it-IT")
        assertEquals("Non in riproduzione", text(App.getContext()))
        choose("default")
        assertEquals("Not playing", text(App.getContext()))
    }

    @Test
    @Config(sdk = [30])
    fun api30_theApplicationAttachedWithAChosenLanguageStartsInIt() {
        choose("it-IT")
        val helper = LocalizedResources()
        assertEquals("Non in riproduzione", text(helper.attach(app)))
    }

    @Test
    @Config(sdk = [30])
    fun api30_theHelperSwitchesItsResourcesAndReportsTheChange() {
        val helper = LocalizedResources()
        val base = helper.attach(app)
        assertEquals("Not playing", text(base))
        choose("it-IT")
        assertTrue(helper.reapply())
        assertEquals("Non in riproduzione", helper.resourcesOr { base.resources }.getString(R.string.widget_not_playing))
        assertFalse(helper.reapply())
    }

    @Test
    @Config(sdk = [30])
    fun api30_theHelperListenerCallsBackOnALanguageWrite() {
        val helper = LocalizedResources()
        helper.attach(app)
        val seen = mutableListOf<Boolean>()
        helper.start(prefs) { seen += it }
        choose("it-IT")
        choose("fr-FR")
        // "System language" again: only the language setting reports, and as a change.
        prefs.edit().putBoolean("other", true).commit()
        choose("default")
        helper.stop(prefs)
        choose("it-IT")
        assertEquals(listOf(true, true, true), seen)
    }

    @Test
    @Config(sdk = [30])
    fun api30_everyServiceReadsTheChosenLanguage() {
        choose("it-IT")
        listOf(DownloaderService(), LanReceiverService(), BaseMediaService()).forEach {
            // What the system does first when it creates a service.
            ReflectionHelpers.callInstanceMethod<Unit>(
                it, "attachBaseContext", ReflectionHelpers.ClassParameter.from(Context::class.java, app))
            assertEquals(it.javaClass.simpleName, "Non in riproduzione", text(it))
        }
    }

    @Test
    @Config(sdk = [33])
    fun api33_nothingIsWrapped() {
        choose("it-IT")
        assertEquals("Not playing", text(LocalizedResources().attach(app)))
    }

    @Test
    fun sourceAppAndEveryServiceUseTheHelper() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/java").isDirectory }
        fun src(path: String) = File(root, "app/src/main/java/com/gesaracino/cithara/$path").readText()
        val app = src("App.java")
        assertTrue(app.contains("attachBaseContext"))
        assertTrue(app.contains("Resources getResources()"))
        assertTrue(app.contains("LocalizedResources"))
        listOf("service/DownloaderService.java", "lan/LanReceiverService.kt", "service/BaseMediaService.kt").forEach {
            val s = src(it)
            assertTrue("$it attaches", s.contains("localizedResources.attach("))
            assertTrue("$it getResources", s.contains("localizedResources.resourcesOr"))
        }
    }
}
