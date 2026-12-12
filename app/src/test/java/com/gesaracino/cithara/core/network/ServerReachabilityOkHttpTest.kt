package com.gesaracino.cithara.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The evidence rules against a real OkHttp client, a real [ServerReachabilityInterceptor] and a
 * MockWebServer, so the exceptions are the ones OkHttp really throws (RT-21, RT-35).
 */
@OptIn(ExperimentalOkHttpApi::class)
class ServerReachabilityOkHttpTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pings = AtomicInteger()

    /** What the server does for a path; "/ping" and the rest answer 200 by default. */
    @Volatile
    private var behaviour: (String) -> MockResponse = { ok() }

    private lateinit var reachability: ServerReachability
    private lateinit var client: OkHttpClient

    private fun ok() = MockResponse.Builder().code(200).body("{}").build()

    private fun silent() = MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty().substringBefore('?')
                if (path.endsWith("/ping")) pings.incrementAndGet()
                return behaviour(path)
            }

            // DisconnectAtStart is decided when the connection opens, before any request is read.
            override fun peek(): MockResponse =
                behaviour("").takeIf { it.socketPolicy == SocketPolicy.DisconnectAtStart } ?: super.peek()
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        reachability = ServerReachability(MutableStateFlow("a"), scope, ::probe)
        client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .addInterceptor(ServerReachabilityInterceptor(reachability, { true }, { true }))
            .build()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    /** The ping, as the app sends it: tagged. Its failure is swallowed, the interceptor records it. */
    @Suppress("UNUSED_PARAMETER")
    private fun probe(profile: ProbeProfile) {
        try {
            client.newCall(request("/rest/ping", probe = true)).execute().close()
        } catch (_: IOException) {
        }
    }

    private fun request(path: String, probe: Boolean = false): Request =
        Request.Builder().url(server.url(path)).apply {
            if (probe) tag(ReachabilityProbe::class.java, ReachabilityProbe)
        }.build()

    private fun fails(path: String) {
        try {
            client.newCall(request(path)).execute().close()
            throw AssertionError("expected a failure")
        } catch (_: IOException) {
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("timed out waiting for $what")
            Thread.sleep(20)
        }
    }

    @Test
    fun aReadTimeoutIsNotUnreachableUntilTheConfirmingProbeFails() {
        behaviour = { silent() }

        fails("/rest/getAlbum")

        // The request failed mid-exchange: nothing recorded yet, one probe in flight.
        assertNotEquals(Reachability.UNREACHABLE, reachability.state.value)
        waitFor("the probe to fail") { reachability.state.value == Reachability.UNREACHABLE }
        assertEquals(FailureCause.NO_ANSWER, reachability.condition.value.cause)
        assertEquals(1, pings.get())
    }

    @Test
    fun aClosedConnectionIsRecordedAsUnreachable() {
        behaviour = { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build() }

        fails("/rest/getAlbum")

        waitFor("UNREACHABLE") { reachability.state.value == Reachability.UNREACHABLE }
        assertTrue(reachability.condition.value.cause != null)
    }

    @Test
    fun aRefusedConnectionIsRecordedAtOnceWithoutAProbe() {
        val url = server.url("/rest/getAlbum")
        server.shutdown()

        try {
            client.newCall(Request.Builder().url(url).build()).execute().close()
            throw AssertionError("expected a failure")
        } catch (_: IOException) {
        }

        assertEquals(Reachability.UNREACHABLE, reachability.state.value)
        assertEquals(FailureCause.CONNECT_REFUSED, reachability.condition.value.cause)
        assertEquals(0, pings.get())
        // tearDown shuts the server down again.
    }

    @Test
    fun aStalledRequestWhileAnotherAnswersLeavesTheServerReachable() {
        behaviour = { path ->
            if (path.endsWith("/getAlbum")) {
                MockResponse.Builder().code(200).headersDelay(3, TimeUnit.SECONDS).body("{}").build()
            } else {
                ok()
            }
        }

        client.newCall(request("/rest/getArtist")).execute().close()
        fails("/rest/getAlbum") // the read timeout; the probe then answers

        waitFor("the probe to answer") { pings.get() == 1 && reachability.state.value == Reachability.REACHABLE }
        Thread.sleep(200)
        assertEquals(Reachability.REACHABLE, reachability.state.value)
        assertEquals(null, reachability.condition.value.cause)
    }

    @Test
    fun aProbeWhoseCallTimeoutExpiresRecordsNoAnswer() {
        behaviour = { silent() }
        val call = OkHttpClient.Builder()
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(ServerReachabilityInterceptor(reachability, { true }, { true }))
            .build()
            .newCall(request("/rest/ping", probe = true))
        call.timeout().timeout(200, TimeUnit.MILLISECONDS)

        try {
            call.execute().close()
            throw AssertionError("expected a failure")
        } catch (_: IOException) {
        }

        assertEquals(Reachability.UNREACHABLE, reachability.state.value)
        assertEquals(FailureCause.NO_ANSWER, reachability.condition.value.cause)
    }

    @Test
    fun aUserCancellationRecordsNothing() {
        behaviour = { silent() }
        val call = client.newCall(request("/rest/ping", probe = true))
        Thread { Thread.sleep(100); call.cancel() }.start()

        try {
            call.execute().close()
            throw AssertionError("expected a failure")
        } catch (_: IOException) {
        }

        Thread.sleep(200)
        assertEquals(Reachability.UNKNOWN, reachability.state.value)
        assertTrue("no confirming probe", pings.get() <= 1) // at most the cancelled call itself
    }
}
