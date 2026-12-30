@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.core.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.network.AppClientHarness
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * BS-001-010: one request that gets no answer in time, or whose connection breaks, does not make the app offline; the
 * app asks the server once whether it is there. The requests and the check go through the client that the app builds.
 */
@RunWith(AndroidJUnit4::class)
class OneFailedRequestTest {
    @get:Rule
    val app = AppClientHarness()

    @Test
    fun aRequestWithNoAnswerInTimeLeavesTheAppOnlineAndAsksOnce() {
        val error = failsWhileTheCheckIsAnswered(silent(), app.client { readTimeout(300, TimeUnit.MILLISECONDS) })

        assertEquals("$error", FailureCause.MID_EXCHANGE, FailureCause.of(error))
    }

    @Test
    fun aRequestWhoseConnectionBreaksLeavesTheAppOnlineAndAsksOnce() {
        val broken = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

        val error = failsWhileTheCheckIsAnswered(broken, app.client())

        assertEquals("$error", FailureCause.MID_EXCHANGE, FailureCause.of(error))
    }

    @Test
    fun aRequestThatUsesUpItsWholeTimeLeavesTheAppOnlineAndAsksOnce() {
        val error = failsWhileTheCheckIsAnswered(silent(), app.client { callTimeout(300, TimeUnit.MILLISECONDS) })

        assertTrue("$error", FailureCause.isCallTimeout(error))
    }

    @Test
    fun aBrokenRequestFollowedByARefusedCheckMakesTheAppOffline() {
        // A server that stops listening and then drops the one connection it had.
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val dying = thread {
            listener.accept().use { connection ->
                val lines = connection.getInputStream().bufferedReader()
                while (!lines.readLine().isNullOrEmpty()) Unit
                listener.close()
            }
        }
        app.signIn("http://127.0.0.1:${listener.localPort}")

        val error = app.failureOf(app.client(), app.request("getAlbum"))
        app.awaitCheck()
        dying.join(10_000)

        assertEquals("$error", FailureCause.MID_EXCHANGE, FailureCause.of(error))
        assertEquals(FailureCause.CONNECT_REFUSED, app.cause)
        assertTrue(app.isOffline)
    }

    private fun silent() = MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()

    private fun failsWhileTheCheckIsAnswered(failure: MockResponse, client: OkHttpClient): IOException {
        app.answer = { failure }
        app.ping = { app.held() }

        val error = app.failureOf(client, app.request("getAlbum"))

        // The check is still waiting for its answer: the failed request alone changes nothing.
        assertNotEquals(Reachability.UNREACHABLE, app.state)
        assertFalse(app.isOffline)
        app.letAnswer()
        app.awaitCheck()
        assertEquals("one check", 1, app.pings.get())
        assertEquals(Reachability.REACHABLE, app.state)
        assertFalse(app.isOffline)
        return error
    }
}
