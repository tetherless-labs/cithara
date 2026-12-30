package com.gesaracino.cithara.library.outbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import retrofit2.Retrofit
import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * BS-000-412 and BS-003-001 on the wire: one attempt of the outbox is one request at the server. The write client runs
 * on the client that the app builds ([RetrofitClient]); a test adds to it only a counter, a shorter time limit or the
 * trust in the certificate of the test server. Each fault hits a connection that was used before: only there, or on a
 * shared HTTP/2 connection, would the HTTP client try again by itself.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class OutboxWriteWireTest {
    private val server = MockWebServer()
    private var scheme = "http"

    @get:Rule
    val subsonic = SubsonicClientRule({ "$scheme://127.0.0.1:${server.port}" })

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var client: Subsonic
    private lateinit var retrofit: Retrofit
    private var formPost = false
    private val redirects = mutableListOf<Pair<String, String>>()

    /** How often the HTTP client set out to put a request on a connection, counted before the guard of the write client. */
    private val attempts = AtomicInteger()

    /** For each such attempt, the protocol of its connection and the host that connection was opened for. */
    private val connections = CopyOnWriteArrayList<Pair<Protocol, String>>()

    private val sender by lazy {
        OutboxWriteClient({ client }, { formPost }, { retrofit }, DefaultDispatcherProvider,
            { serverId, origin -> redirects += serverId to origin })
    }

    @Before
    fun setUp() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    /** The app's client for the server, as the write client builds it, with [change] and the counter of attempts. */
    private fun useAppClient(change: OkHttpClient.Builder.() -> Unit = {}) {
        client = subsonic.client()
        val app = RetrofitClient(client).retrofit
        val http = (app.callFactory() as OkHttpClient).newBuilder().apply(change)
            .addNetworkInterceptor { chain ->
                attempts.incrementAndGet()
                val connection = chain.connection()!!
                connections += connection.protocol() to connection.route().address.url.host
                chain.proceed(chain.request())
            }.build()
        retrofit = app.newBuilder().client(http).build()
    }

    private fun send(
        operation: WriteOperation = WriteOperation.STAR,
        parameters: List<Pair<String, String>> = listOf("id" to "song"),
    ): WriteResult = runBlocking { sender.send("server-a", "revision-1", operation, parameters) }

    private fun answer(status: Int = 200) = MockResponse.Builder().code(status)
        .addHeader("Content-Type", "application/json").body(OK)

    private fun recorded() {
        assertNotNull("no request reached the server", server.takeRequest(5, TimeUnit.SECONDS))
    }

    /** A confirmed write, so that the connection of the next one has been used before. */
    private fun useTheConnection() {
        server.enqueue(answer().build())
        assertEquals("set-up: the first write", WriteResult.Confirmed("revision-1"), send())
        recorded()
        attempts.set(0)
    }

    /**
     * Sends [operation] on a used connection that [fault] breaks. The server gets it once, the client does not set out a
     * second time, and the outcome is unknown. A second answer is ready, so that a repeat would be counted and confirmed.
     */
    private fun assertOneRequestAndUnknown(
        label: String,
        fault: MockResponse,
        operation: WriteOperation = WriteOperation.STAR,
        parameters: List<Pair<String, String>> = listOf("id" to "song"),
    ) {
        useTheConnection()
        val before = server.requestCount
        server.enqueue(fault)
        server.enqueue(answer().build())
        val result = send(operation, parameters)
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("$label: set-up, the operation", "/rest/${operation.path}", request.requestUrl!!.encodedPath)
        assertTrue("$label: set-up, a used connection", request.sequenceNumber > 0)
        assertEquals("$label: requests at the server", 1, server.requestCount - before)
        assertEquals("$label: attempts of the HTTP client", 1, attempts.get())
        assertEquals(label, WriteResult.Uncertain("revision-1", "NETWORK"), result)
        // The second answer was not used; take it so that the next case starts with an empty queue.
        assertEquals("$label: set-up, the spare answer", WriteResult.Confirmed("revision-1"), send())
        recorded()
    }

    private val cutAfterTheRequest = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    @Test
    fun aReadTimeOutLeavesTheOutcomeUnknownAndTheServerHasTheWriteOnce() {
        // The app's limit is 20 seconds; the rule does not depend on its length.
        useAppClient { readTimeout(1, TimeUnit.SECONDS) }
        assertOneRequestAndUnknown("read time-out", MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build())
    }

    @Test
    fun aConnectionCutAfterTheRequestLeavesTheOutcomeUnknownAndTheServerHasTheWriteOnce() {
        useAppClient()
        assertOneRequestAndUnknown("cut after the request", cutAfterTheRequest)
    }

    @Test
    fun aConnectionCutWhileTheBodyIsSentLeavesTheOutcomeUnknownAndTheServerGetsOneWrite() {
        useAppClient()
        formPost = true
        useTheConnection()
        val before = server.requestCount
        server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectDuringRequestBody).build())
        server.enqueue(answer().build())
        // Large enough that the client is still writing when the server goes away.
        val songs = List(300_000) { "songId" to "song-$it" }

        val result = send(WriteOperation.CREATE_PLAYLIST, songs)

        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("set-up: a form POST", "POST", request.method)
        assertTrue("set-up: a used connection", request.sequenceNumber > 0)
        assertTrue("set-up: the body was cut", request.bodySize < request.headers["Content-Length"]!!.toLong())
        assertEquals("requests at the server", 1, server.requestCount - before)
        assertEquals("attempts of the HTTP client", 1, attempts.get())
        assertEquals(WriteResult.Uncertain("revision-1", "NETWORK"), result)
    }

    /**
     * The server closes the connection after an answer, and the client does not see it before it writes the next one.
     * The app cannot know what arrived, so the outcome is unknown, and the client does not try on a new connection.
     */
    @Test
    fun aUsedConnectionThatTheServerHadClosedIsNotReplacedByTheClient() {
        useAppClient()
        server.enqueue(answer().socketPolicy(SocketPolicy.DisconnectAtEnd).build())
        assertEquals("set-up: the first write", WriteResult.Confirmed("revision-1"), send())
        recorded()
        attempts.set(0)
        server.enqueue(answer().build())

        val result = send()

        assertEquals("attempts of the HTTP client", 1, attempts.get())
        assertEquals("the server never read it", 1, server.requestCount)
        assertEquals(WriteResult.Uncertain("revision-1", "NETWORK"), result)
    }

    /** The five operations that must not be repeated blindly, each on a used connection that breaks after the request. */
    @Test
    fun aWriteThatMustNotBeSentTwiceIsNotSentAgainByTheClientAfterABrokenConnection() {
        useAppClient()
        val operations = listOf(
            WriteOperation.CREATE_PLAYLIST to listOf("name" to "Road", "songId" to "a"),
            WriteOperation.UPDATE_PLAYLIST to listOf("playlistId" to "p", "songIdToAdd" to "a"),
            WriteOperation.SCROBBLE to listOf("id" to "a", "submission" to "true", "time" to "123"),
            WriteOperation.CREATE_PODCAST_CHANNEL to listOf("url" to "https://example.test/feed"),
            WriteOperation.CREATE_INTERNET_RADIO_STATION to
                listOf("streamUrl" to "https://example.test/live", "name" to "Live"),
        )
        for ((operation, parameters) in operations) {
            assertOneRequestAndUnknown(operation.path, cutAfterTheRequest, operation, parameters)
        }
    }

    @Test
    fun aRefusedConnectionSendsNothingAndTheChangeWaits() {
        useAppClient()
        server.shutdown()

        val result = send()

        assertEquals("no request was put on a connection", 0, attempts.get())
        assertEquals(WriteResult.Retryable("revision-1", "NETWORK_BEFORE_DISPATCH"), result)
    }

    @Test
    fun aFailedTlsHandshakeSendsNothingAndTheChangeWaits() {
        scheme = "https"
        server.useHttps(certificate().server)
        useAppClient() // Trusts the system's certificates only, not the one of this server.
        server.enqueue(answer().build())

        val result = send()

        assertEquals("requests at the server", 0, server.requestCount)
        assertEquals("no request was put on a connection", 0, attempts.get())
        assertEquals(WriteResult.Retryable("revision-1", "NETWORK_BEFORE_DISPATCH"), result)
    }

    /**
     * The one case where the HTTP client repeats a 421 by itself: an HTTP/2 connection that was opened for another host
     * name of the same certificate (`localhost` here) is used for the server's address.
     */
    @Test
    fun aMisdirectedAnswerOnASharedHttp2ConnectionWaitsAndTheServerHasTheWriteOnce() {
        scheme = "https"
        val (serverSide, clientSide, trust) = certificate()
        server.useHttps(serverSide)
        server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
        useAppClient { sslSocketFactory(clientSide, trust) }
        server.enqueue(answer().build())
        (retrofit.callFactory() as OkHttpClient)
            .newCall(Request.Builder().url("https://localhost:${server.port}/rest/ping").build())
            .execute().use { assertEquals("set-up: the other host", 200, it.code) }
        recorded()
        assertEquals("set-up", Protocol.HTTP_2, connections.single().first)
        attempts.set(0)
        connections.clear()
        val before = server.requestCount
        server.enqueue(MockResponse.Builder().code(421).build())
        server.enqueue(answer().build())

        val result = send()

        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("set-up: the write", "/rest/star", request.requestUrl!!.encodedPath)
        assertTrue("set-up: the shared connection", request.sequenceNumber > 0)
        assertEquals("requests at the server", 1, server.requestCount - before)
        assertEquals("set-up: the connection of the other host", "localhost", connections.first().second)
        assertEquals("set-up: the client set out to repeat it", 2, attempts.get())
        assertEquals(WriteResult.Retryable("revision-1", "HTTP_421"), result)
    }

    /** A 408 and a 503 that asks to repeat at once are answers that the HTTP client would repeat by itself. */
    @Test
    fun anAnswerThatAsksForARepeatAtOnceIsNotRepeatedByTheClient() {
        useAppClient()
        val cases = listOf(
            "408" to MockResponse.Builder().code(408).build() to WriteResult.Uncertain("revision-1", "HTTP_408"),
            "503 with Retry-After 0" to MockResponse.Builder().code(503).addHeader("Retry-After", "0").build() to null,
        )
        for ((case, expected) in cases) {
            val (label, response) = case
            useTheConnection()
            val before = server.requestCount
            server.enqueue(response)
            server.enqueue(answer().build())
            val result = send()
            recorded()
            assertEquals("$label: requests at the server", 1, server.requestCount - before)
            if (expected != null) assertEquals(label, expected, result)
            else assertTrue("$label: not confirmed, was $result", result !is WriteResult.Confirmed)
            assertEquals("$label: set-up, the spare answer", WriteResult.Confirmed("revision-1"), send())
            recorded()
        }
    }

    @Test
    fun aRedirectIsNotFollowedAndTheNewAddressIsNamed() {
        val target = MockWebServer()
        target.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            useAppClient()
            for (status in listOf(301, 302, 303, 307, 308)) {
                useTheConnection()
                redirects.clear()
                val before = server.requestCount
                server.enqueue(MockResponse.Builder().code(status)
                    .addHeader("Location", "http://127.0.0.1:${target.port}/rest/star").build())
                target.enqueue(answer().build())
                val result = send()
                recorded()
                assertEquals("$status: requests at the server", 1, server.requestCount - before)
                assertEquals("$status: requests at the new address", 0, target.requestCount)
                val code = if (status == 303) "HTTP_303" else "REDIRECT"
                assertEquals("$status", WriteResult.Retryable("revision-1", code), result)
                assertEquals("$status", listOf("server-a" to "http://127.0.0.1:${target.port}"), redirects)
            }
        } finally {
            target.shutdown()
        }
    }

    private data class Certificate(val server: SSLSocketFactory, val client: SSLSocketFactory, val trust: X509TrustManager)

    /** A certificate for localhost and 127.0.0.1, made for this run: the server's factory and a client that trusts it. */
    private fun certificate(): Certificate {
        val file = File(temporaryFolder.newFolder(), "synthetic.p12")
        val pass = "synthetic-password"
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home")!!, "bin/keytool").path, "-genkeypair", "-alias", "synthetic", "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", pass, "-keypass", pass,
        ).redirectErrorStream(true).start()
        check(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "no certificate" }
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, pass.toCharArray()) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(store, pass.toCharArray()) }
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("synthetic", store.getCertificate("synthetic"))
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
        fun factory(init: SSLContext.() -> Unit) = SSLContext.getInstance("TLS").apply(init).socketFactory
        return Certificate(
            factory { init(keys.keyManagers, null, null) },
            factory { init(null, arrayOf(trust), null) },
            trust,
        )
    }

    private companion object {
        const val OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
