package com.gesaracino.cithara.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.util.DownloadUtil
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [DownloadHarness] after a test that did not use it: many leave a download manager in `DownloadUtil`, and
 * Robolectric gives the next test another application.
 */
@RunWith(AndroidJUnit4::class)
class DownloadHarnessResetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theManagerThatAnEarlierTestLeftBehindIsReleased() {
        // As a screen of that test does that shows whether a song is downloaded.
        val earlier = DownloadUtil.getDownloadManager(EarlierApplication(context))
        val thread = (read(earlier, "internalHandler") as Handler).looper.thread
        // What Robolectric does between two tests: the application is replaced, and its receivers are gone.
        unregisterReceiver(earlier)
        val harness = DownloadHarness()

        harness.setUp()

        assertFalse("the earlier manager's thread is alive", thread.isAlive)
        assertNotSame(earlier, harness.manager)
        harness.tearDown()
    }

    /** The application of another test: not the one this test has. */
    private class EarlierApplication(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
    }

    @Test
    fun aFailingReleaseOfTheTestsOwnManagerIsNotHidden() {
        val harness = DownloadHarness()
        harness.setUp()
        // The same error from a manager of this application: its receiver is taken away first.
        unregisterReceiver(harness.manager)

        assertThrows(IllegalArgumentException::class.java) { harness.processRestart() }

        harness.tearDown() // released already, so this returns at once
    }

    private fun read(owner: Any, name: String): Any =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!

    private fun unregisterReceiver(manager: DownloadManager) =
        context.unregisterReceiver(read(read(manager, "requirementsWatcher"), "receiver") as BroadcastReceiver)
}
