@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.core.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.network.AppClientHarness
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * BS-006-004 (and the last clause of BS-001-011): an answer from the network means reachable, whatever its status; an
 * answer from the HTTP cache, a cancelled request, a request without a phone network and one to another server change
 * nothing. Everything goes through the client that the app builds.
 */
@RunWith(AndroidJUnit4::class)
class OnlyRealAnswersChangeReachabilityTest {
    @get:Rule
    val app = AppClientHarness()

    @Test
    fun anAnswerWithAnErrorStatusIsReachableAndNotOffline() {
        for (status in listOf(401, 403, 404, 500, 502, 503, 504)) {
            app.answer = { app.answered(status) }
            NetworkGraph.serverReachability.recordUnreachable(FailureCause.CONNECT_REFUSED)
            assertTrue(app.isOffline)

            app.client().newCall(app.request("getAlbum")).execute().use { assertEquals(status, it.code) }

            assertEquals("status $status", Reachability.REACHABLE, app.state)
            assertFalse("status $status", app.isOffline)
        }
    }

    @Test
    fun anAnswerFromTheCacheChangesNothing() {
        app.client().newCall(app.request("getMusicFolders")).execute().use { it.body.string() }
        NetworkGraph.serverReachability.recordUnreachable(FailureCause.CONNECT_REFUSED)
        val before = app.server.requestCount

        // The stored list, and a list with no stored copy (the client's own 504).
        app.client().newCall(app.request("getMusicFolders")).execute().use {
            assertNull("from the cache", it.networkResponse)
            assertEquals(200, it.code)
        }
        app.client().newCall(app.request("getPodcasts")).execute().use {
            assertNull("no network answer", it.networkResponse)
            assertEquals(504, it.code)
        }

        assertEquals(before, app.server.requestCount)
        assertEquals(Reachability.UNREACHABLE, app.state)
        assertEquals(FailureCause.CONNECT_REFUSED, app.cause)
        assertNull(NetworkGraph.serverReachability.condition.value.problem)
    }

    @Test
    fun aCancelledRequestChangesNothing() {
        val received = CountDownLatch(1)
        app.answer = {
            received.countDown()
            silent()
        }
        NetworkGraph.serverReachability.recordReachable()
        val pending = Pending(app.client().newCall(app.request("getAlbum")))
        assertTrue(received.await(10, TimeUnit.SECONDS))

        pending.call.cancel()
        pending.failure()

        assertTrue(pending.call.isCanceled())
        assertUnchangedAndUnasked(Reachability.REACHABLE)
    }

    @Test
    fun aRequestThatBreaksAfterThePhoneLostItsNetworkChangesNothing() {
        val received = CountDownLatch(1)
        val drop = CountDownLatch(1)
        app.answer = {
            received.countDown()
            drop.await(10, TimeUnit.SECONDS)
            MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
        }
        val pending = Pending(app.client().newCall(app.request("getAlbum")))
        assertTrue(received.await(10, TimeUnit.SECONDS))

        app.phoneNetwork(present = false)
        NetworkGraph.serverReachability.recordReachable()
        drop.countDown()
        pending.failure()

        assertUnchangedAndUnasked(Reachability.REACHABLE)
    }

    @Test
    fun aRefusedConnectionWithoutAPhoneNetworkChangesNothing() {
        app.signIn(app.refusingAddress())
        app.phoneNetwork(present = false)
        NetworkGraph.serverReachability.recordReachable()
        // Never answered from the cache, so it is really attempted.
        val request = app.request("getAlbum").newBuilder().cacheControl(CacheControl.Builder().noStore().build()).build()

        val error = app.failureOf(app.client(), request)

        assertEquals("$error", FailureCause.CONNECT_REFUSED, FailureCause.of(error))
        assertUnchangedAndUnasked(Reachability.REACHABLE)
    }

    @Test
    fun requestsToAnotherServerChangeNothing() {
        val other = MockWebServer()
        other.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            other.enqueue(app.answered())
            NetworkGraph.serverReachability.recordUnreachable(FailureCause.CONNECT_REFUSED)
            app.client().newCall(app.request("getAlbum", "http://127.0.0.1:${other.port}")).execute().use {
                assertEquals(200, it.code)
            }
            assertEquals(Reachability.UNREACHABLE, app.state)

            NetworkGraph.serverReachability.recordReachable()
            app.failureOf(app.client(), app.request("getAlbum", app.refusingAddress()))
            assertUnchangedAndUnasked(Reachability.REACHABLE)
        } finally {
            other.shutdown()
        }
    }

    private fun silent() = MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()

    private fun assertUnchangedAndUnasked(expected: Reachability) {
        app.awaitCheck()
        assertEquals(expected, app.state)
        assertNull(app.cause)
        assertEquals(0, app.pings.get())
    }

    /** A request on its own thread; its failure can be waited for. */
    private class Pending(val call: Call) {
        private val ended = CountDownLatch(1)
        private val error = AtomicReference<IOException?>()

        init {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    error.set(e)
                    ended.countDown()
                }

                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    ended.countDown()
                }
            })
        }

        fun failure(): IOException {
            assertTrue("the request did not end", ended.await(30, TimeUnit.SECONDS))
            return error.get() ?: throw AssertionError("the request was answered")
        }
    }
}
