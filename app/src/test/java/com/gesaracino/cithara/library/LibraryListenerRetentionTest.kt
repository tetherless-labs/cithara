package com.gesaracino.cithara.library

import android.content.SharedPreferences
import androidx.annotation.Keep
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.sync.SharedPreferencesSyncSettings
import com.gesaracino.cithara.library.sync.SyncSettings
import com.gesaracino.cithara.testutil.ClassFileAnnotations
import com.gesaracino.cithara.testutil.WeakListenerSharedPreferences
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.ref.WeakReference

/**
 * P7-D6. `SharedPreferences` holds its change listeners weakly, so a class that registers one must
 * keep it in a field. R8 removes a field that is written but never read, which makes the listener
 * collectable in release builds: the active server id and the background-sync settings then stop
 * updating until the next restart.
 *
 * The JVM cannot reproduce R8's field removal. These tests document the contract (listeners must
 * survive garbage collection while their owner lives) and guard the mechanism that makes R8 keep the
 * fields (`@Keep`). The real proof is the release `mapping.txt` and the device check.
 */
class LibraryListenerRetentionTest {

    /** Collects garbage until [sentinel] is cleared; fails the test if it never is (bounded). */
    private fun collectGarbage(sentinel: WeakReference<*>) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (sentinel.get() != null && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(10)
        }
        assertTrue("garbage collection did not run", sentinel.get() == null)
    }

    private fun forceGarbageCollection() = collectGarbage(WeakReference(Any()))

    @Test
    fun theFakeDropsAListenerThatNothingReferences() {
        val prefs = WeakListenerSharedPreferences()
        var calls = 0
        registerUnreferencedListener(prefs) { calls++ }

        forceGarbageCollection()
        prefs.edit().putString("k", "v").apply()

        assertEquals("the fake must behave like SharedPreferencesImpl", 0, calls)
        assertEquals(0, prefs.liveListenerCount)
    }

    /** Registers a listener and drops every reference to it (in its own frame). */
    private fun registerUnreferencedListener(prefs: SharedPreferences, onChange: () -> Unit) {
        prefs.registerOnSharedPreferenceChangeListener { _, _ -> onChange() }
    }

    @Test
    fun serverIdObserverKeepsFollowingThePreferenceAfterGarbageCollection() {
        val prefs = WeakListenerSharedPreferences()
        val observer = ServerIdObserver(prefs)

        forceGarbageCollection()
        assertEquals("the listener is still registered", 1, prefs.liveListenerCount)

        prefs.edit().putString(Preferences.SERVER_ID, "server-1").apply()
        assertEquals("server-1", observer.serverId.value)
        prefs.edit().putString(Preferences.SERVER_ID, "server-2").apply()
        assertEquals("server-2", observer.serverId.value)
    }

    @Test
    fun syncSettingsKeepFollowingTheirKeysAfterGarbageCollection() {
        val prefs = WeakListenerSharedPreferences()
        val settings = SharedPreferencesSyncSettings(prefs)

        forceGarbageCollection()
        assertEquals("the listener is still registered", 1, prefs.liveListenerCount)

        prefs.edit().putBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH_UNMETERED_ONLY, true).apply()
        assertEquals(SyncSettings(enabled = true, unmeteredOnly = true, dataSaving = false), settings.changes.value)
        prefs.edit().putBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH, false).apply()
        assertEquals(SyncSettings(enabled = false, unmeteredOnly = true, dataSaving = false), settings.changes.value)
    }

    @Test
    fun theListenerFieldOfServerIdObserverIsAnnotatedKeep() {
        assertListenerFieldIsKept(ServerIdObserver::class.java)
    }

    @Test
    fun theListenerFieldOfSharedPreferencesSyncSettingsIsAnnotatedKeep() {
        assertListenerFieldIsKept(SharedPreferencesSyncSettings::class.java)
    }

    /**
     * `@Keep` has `CLASS` retention, so reflection cannot see it: the annotation is read from the
     * class file. The `Keep` consumer rule of `androidx.annotation` (`-keepclasseswithmembers class *
     * { @androidx.annotation.Keep <fields>; }`) is what makes R8 keep the field.
     */
    private fun assertListenerFieldIsKept(owner: Class<*>) {
        val field = owner.getDeclaredField("listener")
        assertTrue(
            "${owner.simpleName}.listener must be of the listener type",
            SharedPreferences.OnSharedPreferenceChangeListener::class.java.isAssignableFrom(field.type),
        )
        val annotations = ClassFileAnnotations.fieldAnnotations(owner, "listener")
        val keep = "L" + Keep::class.java.name.replace('.', '/') + ";"
        assertTrue(
            "${owner.simpleName}.listener must carry @androidx.annotation.Keep, or R8 removes it from " +
                "release builds and SharedPreferences (weak listeners) stops calling it. Found: $annotations",
            keep in annotations,
        )
    }
}
