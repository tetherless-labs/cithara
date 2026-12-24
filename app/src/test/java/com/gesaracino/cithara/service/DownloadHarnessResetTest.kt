package com.gesaracino.cithara.service

import android.content.BroadcastReceiver
import android.content.Context
import android.os.Handler
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.util.DownloadUtil
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * [DownloadHarness] after a test that did not use it: many leave a download manager in `DownloadUtil`, and
 * Robolectric gives the next test another application. The two steps run in this order.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DownloadHarnessResetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun step1_aTestLeavesItsDownloadManagerBehind() {
        // As a screen does that shows whether a song is downloaded.
        left = DownloadUtil.getDownloadManager(context)
    }

    @Test
    fun step2_theHarnessOfTheNextTestReleasesIt() {
        val earlier = checkNotNull(left) { "the class runs as a whole" }
        val thread = (read(earlier, "internalHandler") as Handler).looper.thread
        val harness = DownloadHarness()

        harness.setUp()

        assertFalse("the earlier manager's thread is alive", thread.isAlive)
        assertNotSame(earlier, harness.manager)
        harness.tearDown()
    }

    @Test
    fun aFailingReleaseOfTheTestsOwnManagerIsNotHidden() {
        val harness = DownloadHarness()
        harness.setUp()
        // The same error from a manager of this application: its receiver is taken away first.
        val watcher = read(harness.manager, "requirementsWatcher")
        context.unregisterReceiver(read(watcher, "receiver") as BroadcastReceiver)

        assertThrows(IllegalArgumentException::class.java) { harness.processRestart() }

        harness.tearDown() // released already, so this returns at once
    }

    private fun read(owner: Any, name: String): Any =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!

    private companion object {
        var left: DownloadManager? = null
    }
}
