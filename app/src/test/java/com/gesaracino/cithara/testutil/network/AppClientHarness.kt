@file:OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.testutil.network

import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.fail
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The API client that the app builds, signed in to a local server, with the process-wide reachability and offline state
 * that this client writes. Failures are the ones the client really meets: nothing here makes an exception by hand.
 */
class AppClientHarness : TestRule {
    val server = MockWebServer()

    /** How many checks (`ping`) the server has received. */
    val pings = AtomicInteger()

    /** What the server does with a check. */
    @Volatile
    var ping: () -> MockResponse = { answered() }

    /** What the server does with every other request. */
    @Volatile
    var answer: (RecordedRequest) -> MockResponse = { answered() }

    /** The address the app is signed in to. */
    lateinit var address: String
        private set

    val serverAddress: String get() = "http://127.0.0.1:${server.port}"

    private val release = CountDownLatch(1)
    private val opened = ArrayList<Closeable>()
    private val offlineState = OfflineModeState()
    private val subsonic = SubsonicClientRule({ address })

    fun answered(code: Int = 200): MockResponse =
        MockResponse.Builder().code(code).body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()

    /** An answer that the server holds back until [letAnswer]. */
    fun held(): MockResponse {
        release.await(30, TimeUnit.SECONDS)
        return answered()
    }

    fun letAnswer() = release.countDown()

    /** Signs in to the same server at another [address]. */
    fun signIn(address: String) {
        this.address = address
        subsonic.signIn()
    }

    /** The client the app builds for the signed-in server; [configure] shortens its limits and nothing else. */
    fun client(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient {
        val built = RetrofitClient(App.getSubsonicClientInstance(false)).retrofit.callFactory() as OkHttpClient
        return built.newBuilder().apply(configure).build()
    }

    fun request(operation: String, address: String = this.address): Request =
        Request.Builder().url("$address/rest/$operation").build()

    /** Sends [request] and gives the failure the client reports. */
    fun failureOf(client: OkHttpClient, request: Request): IOException {
        try {
            client.newCall(request).execute().use { fail("the request was answered with ${it.code}") }
        } catch (e: IOException) {
            return e
        }
        throw IllegalStateException("not reached")
    }

    val state get() = NetworkGraph.serverReachability.state.value
    val cause get() = NetworkGraph.serverReachability.condition.value.cause
    val isOffline get() = NetworkGraph.offlineMode.current()

    /** Waits for the one check that a failed request can have started. */
    fun awaitCheck() = offlineState.awaitConfirmingProbe()

    /** The phone loses its network, or gets it back. It also makes the reachability unknown again. */
    fun phoneNetwork(present: Boolean) {
        offlineState.restore()
        offlineState.establish(online = present)
    }

    /** An address where nothing listens: the connection is refused. */
    fun refusingAddress(): String =
        "http://127.0.0.1:${ServerSocket(0, 1, loopback()).use { it.localPort }}"

    /**
     * An address whose attempts to connect are not answered: a listening socket that nothing accepts from, with its queue
     * full. Nothing leaves this machine.
     */
    fun unansweringAddress(): String {
        val listener = ServerSocket(0, 1, loopback()).also { opened += it }
        val target = InetSocketAddress(loopback(), listener.localPort)
        repeat(64) {
            val filler = Socket().also { socket -> opened += socket }
            try {
                filler.connect(target, 500)
            } catch (_: SocketTimeoutException) {
                return "http://127.0.0.1:${listener.localPort}"
            }
        }
        throw AssertionError("the queue of the listening socket did not fill up")
    }

    override fun apply(base: Statement, description: Description): Statement = subsonic.apply(
        object : Statement() {
            override fun evaluate() {
                start()
                try {
                    base.evaluate()
                } finally {
                    stop()
                }
            }
        },
        description,
    )

    private fun loopback() = InetAddress.getByName("127.0.0.1")

    private fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.requestUrl?.pathSegments?.last() == "ping") {
                    pings.incrementAndGet()
                    ping()
                } else {
                    answer(request)
                }
        }
        server.start(loopback(), 0)
        // Signed in before the reachability is first asked for, so that the server's id is not new to it.
        signIn(serverAddress)
        NetworkGraph.offlineMode
        offlineState.establish(online = true)
        // The check after a failed request is made at most once in 30 s; an earlier test must not use it up.
        ServerReachability::class.java.getDeclaredField("lastConfirmAtMillis")
            .apply { isAccessible = true }
            .set(NetworkGraph.serverReachability, null)
    }

    private fun stop() {
        letAnswer()
        try {
            offlineState.awaitConfirmingProbe()
        } finally {
            offlineState.restore()
            opened.forEach { it.close() }
            server.shutdown()
        }
    }
}
