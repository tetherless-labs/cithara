package com.gesaracino.cithara.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * AUTH-011 (F-31, APP-SEC-001): the HTTP logging interceptor of [RetrofitClient] never writes a
 * credential. On the JVM it writes through java.util.logging, logger `okhttp3.OkHttpClient`;
 * this test attaches a handler to it and keeps the lines in memory only (nothing reaches the
 * console, so nothing reaches the saved test report).
 *
 * The lines are never put in an assertion message: they carry the query of the request.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class RetrofitClientLoggingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    // Held by a field: java.util.logging keeps loggers weakly.
    private val okHttpLog = Logger.getLogger(OkHttpClient::class.java.name)
    private var okHttpLogLevel: Level? = null
    private var okHttpLogUsesParentHandlers = true
    private val lines = mutableListOf<String>()
    private val capture = object : Handler() {
        override fun publish(record: LogRecord) {
            synchronized(lines) { lines += record.message.orEmpty() }
        }

        override fun flush() = Unit

        override fun close() = Unit
    }

    @Before
    fun setUp() {
        okHttpLogLevel = okHttpLog.level
        okHttpLogUsesParentHandlers = okHttpLog.useParentHandlers
        okHttpLog.level = Level.ALL
        okHttpLog.useParentHandlers = false // no console output
        okHttpLog.addHandler(capture)
        connectOnline()
        emptyCache()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        mock.shutdown()
        emptyCache()
        okHttpLog.removeHandler(capture)
        okHttpLog.useParentHandlers = okHttpLogUsesParentHandlers
        okHttpLog.level = okHttpLogLevel
    }

    private fun connectOnline() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    private fun emptyCache() {
        App.getContext().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun server(lowSecurity: Boolean) = Server(
        serverId = "logging",
        serverName = "Logging",
        username = USER,
        password = PASSWORD,
        address = "http://127.0.0.1:${mock.port}",        timestamp = 0L,
        isLowSecurity = lowSecurity,
        clientCert = null,
    )

    private fun enqueuePing() {
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                .build()
        )
    }

    private fun takeRequest(): RecordedRequest {
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    private fun captured(): List<String> = synchronized(lines) { lines.toList() }

    /** What a log line must not hold: [secrets], or a credential parameter with a value other than the marker. */
    private fun assertNoCredentialLogged(secrets: List<String>) {
        val all = captured()
        assertTrue("the logger captured no request line", all.any { it.startsWith("--> GET ") })
        assertTrue("the logger captured no response line", all.any { it.startsWith("<-- 200 ") })
        for (secret in secrets) {
            assertTrue("a secret is empty", secret.isNotEmpty())
            assertFalse("a log line holds a secret", all.any { it.contains(secret) })
        }
        val unredacted = all.any { line ->
            CREDENTIAL_PARAMETER.findAll(line).any { it.groupValues[2] != REDACTED }
        }
        assertFalse("a log line holds a credential parameter with a value", unredacted)
        assertTrue("the redaction marker is not in the log", all.any { it.contains(REDACTED) })
    }

    @SpecRequirement("APP-SEC-001")
    @Test
    fun tokenModeRequestLogsNoCredential() {
        enqueuePing()

        App.getSubsonicClientInstance(server(lowSecurity = false)).systemClient.ping().execute()

        val query = takeRequest().requestUrl!!
        assertEquals(setOf("u", "v", "c", "f", "t", "s"), query.queryParameterNames)
        assertNoCredentialLogged(
            listOf(USER, PASSWORD, query.queryParameter("t").orEmpty(), query.queryParameter("s").orEmpty())
        )
    }

    @SpecRequirement("APP-SEC-001")
    @Test
    fun legacyModeRequestLogsNoPassword() {
        enqueuePing()

        App.getSubsonicClientInstance(server(lowSecurity = true)).systemClient.ping().execute()

        val query = takeRequest().requestUrl!!
        assertEquals(setOf("u", "v", "c", "f", "p"), query.queryParameterNames)
        assertNoCredentialLogged(listOf(USER, PASSWORD, query.queryParameter("p").orEmpty()))
    }

    @Test
    fun everyCredentialParameterIsRedactedAtEveryLevelThatPrintsTheUrl() {
        for (level in listOf(HttpLoggingInterceptor.Level.BASIC, HttpLoggingInterceptor.Level.HEADERS, HttpLoggingInterceptor.Level.BODY)) {
            synchronized(lines) { lines.clear() }
            enqueuePing()
            val client = OkHttpClient.Builder()
                .addInterceptor(RetrofitClient.createLoggingInterceptor(level))
                .build()
            val url = mock.url("/rest/ping").newBuilder()
                .addQueryParameter("u", USER)
                .addQueryParameter("p", PASSWORD)
                .addQueryParameter("t", TOKEN)
                .addQueryParameter("s", SALT)
                .addQueryParameter("apiKey", API_KEY)
                .addQueryParameter("v", "1.16.1")
                .addQueryParameter("c", "Cithara")
                .build()

            client.newCall(Request.Builder().url(url).build()).execute().close()

            takeRequest()
            assertNoCredentialLogged(listOf(USER, PASSWORD, TOKEN, SALT, API_KEY))
            // Only the credentials go: the other parameters stay readable.
            assertTrue("a harmless parameter was redacted", captured().any { it.contains("v=1.16.1") && it.contains("c=Cithara") })
        }
    }

    /**
     * FU-11: a redirect's `Location` response header can carry the credentials in its query. At
     * HEADERS and BODY level the interceptor writes the response headers, so `Location` is redacted
     * like any other place a credential could be logged.
     */
    @Test
    fun aRedirectLocationWithCredentialsIsNotLogged() {
        for (level in listOf(HttpLoggingInterceptor.Level.HEADERS, HttpLoggingInterceptor.Level.BODY)) {
            synchronized(lines) { lines.clear() }
            val target = mock.url("/rest/ping").newBuilder()
                .addQueryParameter("u", USER)
                .addQueryParameter("t", TOKEN)
                .addQueryParameter("s", SALT)
                .build()
            mock.enqueue(
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", target.toString())
                    .build()
            )
            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .addInterceptor(RetrofitClient.createLoggingInterceptor(level))
                .build()

            client.newCall(Request.Builder().url(mock.url("/rest/ping")).build()).execute().close()

            takeRequest()
            val all = captured()
            assertTrue("the logger captured no redirect response", all.any { it.startsWith("<-- 302 ") })
            assertTrue("the Location header was not logged at all", all.any { it.startsWith("Location:") })
            for (secret in listOf(USER, TOKEN, SALT)) {
                assertFalse("a log line holds a secret", all.any { it.contains(secret) })
            }
        }
    }

    private companion object {
        // Test credentials only.
        const val USER = "tester"
        const val PASSWORD = "sesame"
        const val TOKEN = "0123456789abcdef0123456789abcdef"
        const val SALT = "pepper8"
        const val API_KEY = "key-4f2a9c"

        /** What [HttpLoggingInterceptor] puts in place of a redacted value: its marker "██", percent-encoded in the URL. */
        const val REDACTED = "%E2%96%88%E2%96%88"

        /** `u`, `p`, `t`, `s` or `apiKey` as a query parameter: group 2 is its value. */
        val CREDENTIAL_PARAMETER = Regex("""(?<![A-Za-z0-9_])(u|p|t|s|apiKey)=([^&\s]*)""")
    }
}
