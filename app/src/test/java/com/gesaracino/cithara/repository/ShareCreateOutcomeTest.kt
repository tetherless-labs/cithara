package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * OUX-2.03: what `createShare` reports for each answer, over the real client and a mock server:
 * the result is told apart (DONE, NOT_SUPPORTED, FAILED) and the request is never answered from
 * the HTTP cache (`Cache-Control: no-store`).
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class ShareCreateOutcomeTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private lateinit var sharing: SharingRepository

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        sharing = SharingRepository(ServerOperations.forServer("srv-a", ServerProfileStore(FakeSharedPreferences())))
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private class Created {
        var result: ActionResult? = null
        var share: Share? = null
        var posted = false
    }

    private fun create(): Created {
        val created = Created()
        sharing.createShare("al-1", "Album", null) { created.result = it }
            .observeForever { created.share = it; created.posted = true }
        waitFor("the share answer") { created.posted }
        return created
    }

    @Test
    fun aShareInTheAnswerIsDone() {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(
            """{"subsonic-response":{"status":"ok","version":"1.16.1","shares":{"share":[{"id":"s1","url":"http://x/share/s1"}]}}}""").build())

        val created = create()

        assertEquals(ActionResult.DONE, created.result)
        assertNotNull(created.share)
        val request = mock.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("no-store", request.headers["Cache-Control"])
    }

    @Test
    fun aDisconnectFails() {
        mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())

        val created = create()

        assertEquals(ActionResult.FAILED, created.result)
        assertNull(created.share)
    }

    @Test
    fun aServerErrorFails() {
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        val created = create()

        assertEquals(ActionResult.FAILED, created.result)
        assertNull(created.share)
    }

    @Test
    fun anOkAnswerWithNoShareFails() {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(
            """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build())

        assertEquals(ActionResult.FAILED, create().result)
    }

    @Test
    fun http501IsAFailureAndTheNextShareIsSentAgain() {
        repeat(2) {
            mock.enqueue(MockResponse.Builder().code(501).addHeader("Content-Type", "text/plain").body("Not Implemented").build())

            val created = create()

            assertEquals(ActionResult.FAILED, created.result)
            assertNull(created.share)
        }
        assertEquals(2, mock.requestCount)
    }
}
