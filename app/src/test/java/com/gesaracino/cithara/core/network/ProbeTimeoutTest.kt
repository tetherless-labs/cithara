package com.gesaracino.cithara.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The probe profiles against a real OkHttp client: the deadline of a tagged request is its connect
 * and read timeout, whatever the client's own timeouts are, and its expiry is recorded.
 */
@OptIn(ExperimentalOkHttpApi::class)
class ProbeTimeoutTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var reachability: ServerReachability

    private fun client(readTimeoutMillis: Long) = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(readTimeoutMillis, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .addInterceptor(ProbeTimeoutInterceptor())
        .addInterceptor(ServerReachabilityInterceptor(reachability, { true }, { true }))
        .build()

    @Before
    fun setUp() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        reachability = ServerReachability(MutableStateFlow("a"), scope, { })
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun ping(client: OkHttpClient, deadlineMillis: Long) {
        val request = Request.Builder().url(server.url("/rest/ping"))
            .tag(ReachabilityProbe::class.java, ReachabilityProbe)
            .tag(ProbeDeadline::class.java, ProbeDeadline(deadlineMillis))
            .build()
        try {
            client.newCall(request).execute().close()
        } catch (_: IOException) {
        }
    }

    @Test
    fun aBackgroundProbeThatGetsNoAnswerInTimeRecordsUnreachableNoAnswer() {
        server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build())
        val started = System.nanoTime()

        // The client would wait 30 s; the probe's own 200 ms deadline ends it.
        ping(client(readTimeoutMillis = 30_000), deadlineMillis = 200)

        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
        assertEquals(Reachability.UNREACHABLE, reachability.state.value)
        assertEquals(FailureCause.NO_ANSWER, reachability.condition.value.cause)
    }

    @Test
    fun aUserProbeAnsweredAfterOneSecondRecordsReachable() {
        server.enqueue(MockResponse.Builder().code(200).body("{}").headersDelay(1, TimeUnit.SECONDS).build())

        // The client's own read timeout (300 ms) would give up; the USER deadline does not.
        ping(client(readTimeoutMillis = 300), deadlineMillis = ProbeProfile.USER.timeoutMillis(2))

        assertEquals(Reachability.REACHABLE, reachability.state.value)
    }

    @Test
    fun theProfilesGiveTheDocumentedDeadlines() {
        // BACKGROUND: min(2t, 10) seconds; USER: 12 s whatever the setting.
        assertEquals(4_000L, ProbeProfile.BACKGROUND.timeoutMillis(2))
        assertEquals(10_000L, ProbeProfile.BACKGROUND.timeoutMillis(5))
        assertEquals(10_000L, ProbeProfile.BACKGROUND.timeoutMillis(8))
        assertEquals(12_000L, ProbeProfile.USER.timeoutMillis(2))
        assertEquals(12_000L, ProbeProfile.USER.timeoutMillis(8))
    }
}
