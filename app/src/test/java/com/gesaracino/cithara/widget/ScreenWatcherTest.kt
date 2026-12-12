package com.gesaracino.cithara.widget

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class ScreenWatcherTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val reports = mutableListOf<Boolean>()

    private fun screen(on: Boolean) {
        shadowOf(context.getSystemService(PowerManager::class.java)).turnScreenOn(on)
    }

    private fun broadcast(action: String) {
        context.sendBroadcast(Intent(action))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun itReportsTheScreenStateWhenStarted() {
        screen(false)
        val watcher = ScreenWatcher(context) { reports += it }

        watcher.start()
        // Idempotent: a second start reports nothing more.
        watcher.start()

        assertEquals(listOf(false), reports)
        watcher.stop()

        reports.clear()
        screen(true)
        val again = ScreenWatcher(context) { reports += it }
        again.start()
        assertEquals(listOf(true), reports)
        again.stop()
    }

    @Test
    fun itReportsScreenOffAndOn() {
        screen(true)
        val watcher = ScreenWatcher(context) { reports += it }
        watcher.start()
        reports.clear()

        broadcast(Intent.ACTION_SCREEN_OFF)
        broadcast(Intent.ACTION_SCREEN_ON)

        assertEquals(listOf(false, true), reports)
        watcher.stop()
    }

    @Test
    fun afterStopNothingIsReported() {
        screen(true)
        val watcher = ScreenWatcher(context) { reports += it }
        watcher.start()
        watcher.stop()
        // Idempotent too.
        watcher.stop()
        reports.clear()

        broadcast(Intent.ACTION_SCREEN_OFF)
        broadcast(Intent.ACTION_SCREEN_ON)

        assertEquals(emptyList<Boolean>(), reports)
    }
}
