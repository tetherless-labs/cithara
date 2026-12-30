@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.DownloadRetryWork
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * BS-011-006: what the server receives for one failed download into the app's storage, with the retries the app's
 * download manager really has: one request after an HTTP 404, 400 or 410 without a Subsonic code. A request for a part
 * of the song (a `Range` header) would not be a repeat; a bare error gives none. The download into a chosen folder has
 * no such setting: [DownloadStatusAnswerTest] counts its one request.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class DownloadRequestCountTest {
    @get:Rule
    val specification = SpecificationRule()

    private val x = DownloadHarness()
    private val host by lazy { x.host("host") }

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        x.recordRefusals()
        x.oneRequestEachAttempt = false
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext(),
            androidx.work.Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        val entry = x.server("S", host.address)
        x.insert(entry)
        x.signIn(entry)
        x.run()
    }

    @After
    fun tearDown() {
        retryWorkSettled()
        WorkManager.getInstance(x.context).cancelAllWork().result.get()
        x.restoreRefusalReporter()
        x.tearDown()
        OfflineModeState().establish(online = true)
    }

    @Test
    @KnownDeviation("BS-011-006", "app storage, HTTP 404: requests for one failed download expected:<1> but was:<6>")
    fun aBare404IsAskedForOnce() = oneRequest(404)

    @Test
    @KnownDeviation("BS-011-006", "app storage, HTTP 400: requests for one failed download expected:<1> but was:<6>")
    fun aBare400IsAskedForOnce() = oneRequest(400)

    @Test
    @KnownDeviation("BS-011-006", "app storage, HTTP 410: requests for one failed download expected:<1> but was:<6>")
    fun aBare410IsAskedForOnce() = oneRequest(410)

    private fun oneRequest(status: Int) {
        host.answers = MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()
        x.download("S", "s1")
        x.awaitState("S", "s1", Download.STATE_FAILED)
        x.afterWrites()

        val sent = x.seen.filter { it.id == "s1" }
        assertTrue("the server was not asked", sent.isNotEmpty())
        assertEquals("a part of the song was asked for", emptyList<String>(), sent.mapNotNull { it.range })
        assertEquals("app storage, HTTP $status: requests for one failed download", 1, sent.size)
    }

    private fun retryWorkSettled() {
        val executor = DownloadRetryWork::class.java.getDeclaredField("executor").apply { isAccessible = true }.get(null)
        (executor as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
    }
}
