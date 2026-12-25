package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.Cache
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalOkHttpApi::class)
class OutboxWriteClientTest {
    private val server = MockWebServer()
    private val cacheDir = Files.createTempDirectory("outbox-write-test").toFile()
    private val cache = Cache(cacheDir, 1024 * 1024)
    private val http = OkHttpClient.Builder().cache(cache).build()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    private lateinit var client: Subsonic
    private lateinit var retrofit: Retrofit
    private var formPost = false
    private val redirects = mutableListOf<Pair<String, String>>()
    private val confirmed = mutableListOf<String>()
    private val sender by lazy {
        OutboxWriteClient({ client }, { formPost }, { retrofit }, io, { serverId, origin -> redirects += serverId to origin },
            { serverId -> confirmed += serverId })
    }

    @Before fun setup() {
        server.start()
        client = Subsonic(SubsonicPreferences().apply {
            serverUrl = server.url("/").toString().trimEnd('/')
            username = "synthetic-user"
        })
        retrofit = Retrofit.Builder().baseUrl(client.url).client(http)
            .addConverterFactory(GsonConverterFactory.create()).build()
    }
    @After fun cleanup() { server.shutdown(); cache.close(); cacheDir.deleteRecursively() }

    private fun answer(body: String, status: Int = 200) = MockResponse.Builder().code(status)
        .addHeader("Content-Type", "application/json")
        .addHeader("Cache-Control", "public, max-age=3600").body(body).build()
    private fun send(op: WriteOperation = WriteOperation.STAR, params: List<Pair<String, String>> = listOf("id" to "song")) =
        runBlocking { sender.send("server-a", "revision-1", op, params) }
    private fun request() = server.takeRequest(5, TimeUnit.SECONDS)!!

    @Test fun cachedOkCannotAcknowledgeARefusedWrite() {
        server.enqueue(answer(OK))
        val url = (client.url + "star").toHttpUrl().newBuilder().apply {
            client.params.forEach { (key, value) -> addQueryParameter(key, value) }
            addQueryParameter("id", "song")
        }.build()
        http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { assertTrue(it.isSuccessful); it.body.string() }
        request()
        server.enqueue(answer(FAILED))
        assertEquals(WriteResult.Refused("revision-1", "SUBSONIC_50"), send())
        assertEquals("no-cache, no-store", request().headers["Cache-Control"])
    }

    @Test fun sendsGetAndRequiresAnOkEnvelope() {
        server.enqueue(answer(OK))
        assertEquals(WriteResult.Confirmed("revision-1"), send())
        val request = request()
        assertEquals("GET", request.method)
        assertEquals("song", request.requestUrl!!.queryParameter("id"))
        assertEquals("no-cache, no-store", request.headers["Cache-Control"])
    }

    @Test fun supportedFormPostPreservesRepeatedFields() {
        formPost = true
        server.enqueue(answer(OK))
        assertEquals(WriteResult.Confirmed("revision-1"), send(WriteOperation.CREATE_PLAYLIST, listOf("songId" to "a", "songId" to "b")))
        val request = request()
        assertEquals("POST", request.method)
        assertEquals(null, request.requestUrl!!.query)
        val fields = request.body.snapshot().utf8()
        assertTrue(fields.contains("songId=a&songId=b"))
        assertEquals("no-cache, no-store", request.headers["Cache-Control"])
    }

    @Test fun missingFormPostCapabilityUsesGetWithoutFallback() {
        server.enqueue(answer(FAILED))
        assertEquals(WriteResult.Refused("revision-1", "SUBSONIC_50"), send(WriteOperation.CREATE_PLAYLIST, listOf("songId" to "a", "songId" to "b")))
        val request = request()
        assertEquals("GET", request.method)
        assertEquals(listOf("a", "b"), request.requestUrl!!.queryParameterValues("songId"))
        assertEquals(1, server.requestCount)
    }

    @Test fun aRedirectIsNotDeliveredAndOnlySchemeHostAndNonDefaultPortAreReported() {
        server.enqueue(MockResponse.Builder().code(301)
            .addHeader("Location", "https://music.example.test:8443/rest/star?u=alice&t=secret-token&s=salt").build())
        server.enqueue(answer(OK))
        assertEquals(WriteResult.Retryable("revision-1", "REDIRECT"), send())
        request()
        assertEquals(1, server.requestCount)
        assertEquals(listOf("server-a" to "https://music.example.test:8443"), redirects)
        assertTrue(redirects.none { (_, origin) -> "secret" in origin || "/rest" in origin || "?" in origin })
    }

    @Test fun theReportedOriginKeepsANonDefaultPortAndOmitsADefaultOne() {
        val request = "http://old.example.test:4533/rest/setRating".toHttpUrl()
        fun origin(location: String) = OutboxWriteClient.redirectOrigin(request, location)
        assertEquals("http://10.0.2.2:4601", origin("http://10.0.2.2:4601/rest/setRating?u=alice&t=secret"))
        assertEquals("https://music.example.test:8443", origin("https://music.example.test:8443/x"))
        assertEquals("http://music.example.test", origin("http://music.example.test:80/rest/x"))
        assertEquals("https://music.example.test", origin("https://music.example.test:443/rest/x"))
        assertEquals("https://music.example.test", origin("https://music.example.test/rest/x"))
        assertEquals("https://[::1]", origin("https://[::1]:443/rest/x"))
        assertEquals("http://[2001:db8::1]:4601", origin("http://[2001:db8::1]:4601/rest/x"))
        val withSecrets = origin("https://alice:secret@music.example.test:8443/rest/x?t=token#frag")!!
        assertEquals("https://music.example.test:8443", withSecrets)
        assertTrue(listOf("alice", "secret", "token", "frag", "/rest", "?", "@").none { it in withSecrets })
        assertEquals(null, origin("mailto:someone@example.test"))
        assertEquals(null, OutboxWriteClient.redirectOrigin(request, null))
    }

    @Test fun onlyAConfirmedWriteIsReportedAsConfirmedForItsServer() {
        server.enqueue(MockResponse.Builder().code(301).addHeader("Location", "https://music.example.test/rest/star").build())
        assertEquals(WriteResult.Retryable("revision-1", "REDIRECT"), send())
        request()
        server.enqueue(answer("<html>Bad gateway</html>", 502))
        send()
        request()
        assertEquals(emptyList<String>(), confirmed)

        server.enqueue(answer(OK))
        assertEquals(WriteResult.Confirmed("revision-1"), send())
        assertEquals(listOf("server-a"), confirmed)
    }

    // COR-46: the outbox writes go through the client of RetrofitClient, whose application interceptor records
    // a gateway error. A write answered 502 with HTML therefore records GatewayError(502) and a later 2xx clears it.
    @Test fun aGatewayAnswerToAWriteRecordsTheProblemThroughTheInterceptorAndA2xxClearsIt() {
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined)
        try {
            val reachability = com.gesaracino.cithara.core.network.ServerReachability(
                kotlinx.coroutines.flow.MutableStateFlow("server-a"), scope, { },
            )
            val recording = OkHttpClient.Builder().cache(cache)
                .addInterceptor(com.gesaracino.cithara.core.network.ServerReachabilityInterceptor(reachability, { true }, { true }))
                .build()
            val viaInterceptor = Retrofit.Builder().baseUrl(client.url).client(recording)
                .addConverterFactory(GsonConverterFactory.create()).build()
            val writer = OutboxWriteClient({ client }, { false }, { viaInterceptor }, io)
            server.enqueue(answer("<html>Bad gateway</html>", 502))
            assertEquals(WriteResult.Retryable("revision-1", "HTTP_502"),
                runBlocking { writer.send("server-a", "revision-1", WriteOperation.STAR, listOf("id" to "song")) })
            request()
            assertEquals(com.gesaracino.cithara.core.network.ServerProblem.GatewayError(502), reachability.condition.value.problem)
        } finally {
            scope.cancel()
        }
    }

    @Test fun aRelativeRedirectIsResolvedAgainstTheRequestAndAnUnusableOneReportsNothing() {
        server.enqueue(MockResponse.Builder().code(308).addHeader("Location", "/other/path?x=1").build())
        assertEquals(WriteResult.Retryable("revision-1", "REDIRECT"), send())
        request()
        assertEquals(1, redirects.size)
        assertEquals("http://${server.hostName}:${server.port}", redirects.single().second)
        server.enqueue(MockResponse.Builder().code(302).build())
        assertEquals(WriteResult.Retryable("revision-1", "REDIRECT"), send())
        request()
        assertEquals(1, redirects.size)
    }

    @Test fun gatewayErrorsWithoutASubsonicAnswerAreRetryable() {
        for (status in listOf(502, 503, 504)) {
            server.enqueue(answer("<html>Bad gateway</html>", status))
            assertEquals(WriteResult.Retryable("revision-1", "HTTP_$status"), send())
            request()
        }
    }

    @Test fun aGatewayStatusWithASubsonicAnswerAndOtherServerErrorsStayUncertain() {
        server.enqueue(answer("""{"subsonic-response":{"status":"failed","error":{"code":0}}}""", 502))
        assertEquals(WriteResult.Uncertain("revision-1", "HTTP_502"), send())
        request()
        server.enqueue(answer("""{"subsonic-response":{"status":"failed","error":{"code":0}}}""", 500))
        assertEquals(WriteResult.Uncertain("revision-1", "HTTP_500"), send())
        request()
        server.enqueue(answer("<html>boom</html>", 500))
        assertEquals(WriteResult.Uncertain("revision-1", "HTTP_500"), send())
        request()
    }

    @Test fun serverFailuresAfterDispatchAreUncertain() {
        server.enqueue(answer("server error", 500))
        assertEquals(WriteResult.Uncertain("revision-1", "HTTP_500"), send())
        request()
        server.enqueue(answer("""{"subsonic-response":{"status":"failed","error":{"code":0}}}"""))
        assertEquals(WriteResult.Uncertain("revision-1", "SUBSONIC_0"), send())
        request()
    }

    @Test fun anExpiredTrialIsAConclusiveRefusalWithItsCodeAndIsNotRepeated() {
        server.enqueue(answer("""{"subsonic-response":{"status":"failed","error":{"code":60}}}"""))
        assertEquals(WriteResult.Refused("revision-1", "SUBSONIC_60"), send())
        request()
        assertEquals(1, server.requestCount)
    }

    @Test fun aGatewayAnswerWithoutASubsonicBodyStaysRetryableForTheWriter() {
        // The podcast add decides for itself that a 502 or 504 after dispatch is ambiguous; the writer's classification is unchanged.
        for (status in listOf(502, 503, 504)) {
            server.enqueue(answer("<html>gateway</html>", status))
            assertEquals(WriteResult.Retryable("revision-1", "HTTP_$status"), send(WriteOperation.CREATE_PODCAST_CHANNEL, listOf("url" to "https://example.test/feed")))
            request()
        }
    }

    @Test fun retryAfterZeroCannotDispatchASecondWrite() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        server.enqueue(answer(OK))
        assertTrue(send() is WriteResult.Uncertain)
        request()
        assertEquals(1, server.requestCount)
    }

    /** One attempt is one write at the server, also for the answers the HTTP client would repeat or a lost connection. */
    @Test fun everyAttemptIsOneWriteAtTheServer() {
        val answers = listOf(
            "421" to MockResponse.Builder().code(421).build() to WriteResult.Retryable("revision-1", "HTTP_421"),
            "425" to MockResponse.Builder().code(425).build() to WriteResult.Retryable("revision-1", "HTTP_425"),
            "408" to MockResponse.Builder().code(408).build() to WriteResult.Uncertain("revision-1", "HTTP_408"),
            "503 with Retry-After 0" to MockResponse.Builder().code(503).addHeader("Retry-After", "0").build() to
                WriteResult.Uncertain("revision-1", "NETWORK"),
            "cut" to MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() to
                WriteResult.Uncertain("revision-1", "NETWORK"),
        )
        for ((answer, expected) in answers) {
            val (label, response) = answer
            val before = server.requestCount
            server.enqueue(response)
            assertEquals(label, expected, send())
            assertEquals(label, 1, server.requestCount - before)
            request()
        }
    }

    /**
     * The HTTP client repeats a 421 by itself on a shared HTTP/2 connection, which this server cannot offer. The repeat is
     * asked here by an interceptor of the same chain, so the guard that blocks it is the one in use.
     */
    @Test fun aBlockedRepeatAfter421WaitsAndOneAfterAnotherStatusStaysUnknown() {
        var status = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().code(status).build()
        }
        for ((code, expected) in listOf(421 to WriteResult.Retryable("revision-1", "HTTP_421"),
            500 to WriteResult.Uncertain("revision-1", "NETWORK"))) {
            val repeating = http.newBuilder().addInterceptor { chain ->
                chain.proceed(chain.request()).close()
                chain.proceed(chain.request())
            }.build()
            val repeated = OutboxWriteClient({ client }, { false }, { retrofit.newBuilder().client(repeating).build() }, io)
            val before = server.requestCount
            status = code
            assertEquals("$code", expected, runBlocking {
                repeated.send("server-a", "revision-1", WriteOperation.STAR, listOf("id" to "song"))
            })
            assertEquals("$code: the second request never reaches the server", 1, server.requestCount - before)
            request()
        }
    }

    @Test fun reservedMetadataCannotBeOverridden() {
        for (name in listOf("u", "p", "t", "s", "v", "c", "f", "apiKey")) {
            try {
                send(params = listOf(name to "replacement"))
                throw AssertionError("accepted reserved parameter $name")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(0, server.requestCount)
    }

    companion object {
        private const val OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
        private const val FAILED = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"not allowed"}}}"""
    }
}
