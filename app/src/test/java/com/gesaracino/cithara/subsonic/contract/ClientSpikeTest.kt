package com.gesaracino.cithara.subsonic.contract

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.ErrorCode
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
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
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Spike for TEST-001: Cithara's real client (`App.getSubsonicClientInstance(Server)`, so the real
 * `RetrofitClient`, its interceptors and the real Retrofit interface) talks to a local mock server
 * under Robolectric.
 *
 * What TEST-002 (`SubsonicClientRule`) should extract from it:
 * - `connectOnline()`: the connectivity shadow with `NET_CAPABILITY_INTERNET` and a transport, or
 *   `CacheUtil.offlineInterceptor` answers from the cache only;
 * - `emptyCache()`: the client's OkHttp `Cache` lives in `App.getContext().cacheDir`;
 * - the mock server bound to 127.0.0.1 and the base URL built from its port;
 * - `signedInServer(...)` (here `server(lowSecurity)`) and, for a client that must also read the
 *   preferences (media URLs, `Preferences.getUser()`), the preferences of a signed-in server;
 * - `okHttpLog` switched off: without it the saved test report holds every request line, query
 *   and credentials included (the debug client logs at HEADERS);
 * - `takeRequest()` and the query-parameter assertions below, kept free of secret values: only
 *   the shape of `t`, `s` and `p` is checked, and no request line (it carries the query) is ever
 *   put in a message.
 *
 * Nothing static has to be reset for this test: `getSubsonicClientInstance(Server)` returns a new
 * `Subsonic` and does not store it in `App.subsonic`. `NetworkGraph.serverReachability` is created
 * lazily on the first request and is not fed here, because 127.0.0.1 is not the active address.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class ClientSpikeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    // Held by a field: java.util.logging keeps loggers weakly. OkHttp's `Platform.log`, which the
    // debug build's HttpLoggingInterceptor (level HEADERS) writes through on the JVM, logs to
    // this one, and its INFO lines carry the whole URL with its query to the console, so into
    // the saved test report.
    private val okHttpLog = Logger.getLogger(OkHttpClient::class.java.name)
    private var okHttpLogLevel: Level? = null

    @Before
    fun setUp() {
        okHttpLogLevel = okHttpLog.level
        okHttpLog.level = Level.OFF
        connectOnline()
        emptyCache()
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        mock.shutdown()
        emptyCache()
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
        serverId = "spike",
        serverName = "Spike",
        username = "tester",
        password = TEST_PASSWORD,
        address = "http://127.0.0.1:${mock.port}",        timestamp = 0L,
        isLowSecurity = lowSecurity,
        clientCert = null,
    )

    private fun enqueueJson(body: String) {
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body(body)
                .build()
        )
    }

    private fun ping(lowSecurity: Boolean) =
        App.getSubsonicClientInstance(server(lowSecurity)).systemClient.ping().execute()

    private fun takeRequest(): RecordedRequest {
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    @Test
    fun pingSendsTheTokenParametersAndParsesTheAnswer() {
        enqueueJson(OK_PING)

        val response = ping(lowSecurity = false)

        val request = takeRequest()
        assertEquals("GET", request.method)
        val query = request.requestUrl!!
        assertEquals(listOf("rest", "ping"), query.pathSegments)
        assertEquals(setOf("u", "v", "c", "f", "t", "s"), query.queryParameterNames)
        assertEquals("tester", query.queryParameter("u"))
        assertEquals(App.getSubsonicClientInstance(server(false)).apiVersion.versionString, query.queryParameter("v"))
        assertEquals("Cithara", query.queryParameter("c"))
        assertEquals("json", query.queryParameter("f"))
        assertTrue("t is not a 32-digit hex token", Regex("[0-9a-f]{32}").matches(query.queryParameter("t").orEmpty()))
        assertFalse("s is empty", query.queryParameter("s").isNullOrEmpty())

        assertTrue(response.isSuccessful)
        val body = response.body()!!.subsonicResponse
        assertEquals(ResponseStatus.OK, body.status)
        assertEquals("1.16.1", body.version)
    }

    @Test
    fun lowSecurityPingSendsThePasswordInsteadOfTokenAndSalt() {
        enqueueJson(OK_PING)

        ping(lowSecurity = true)

        val query = takeRequest().requestUrl!!
        assertEquals(setOf("u", "v", "c", "f", "p"), query.queryParameterNames)
        assertFalse("p is empty", query.queryParameter("p").isNullOrEmpty())
    }

    @Test
    fun anErrorEnvelopeParsesIntoTheErrorModel() {
        enqueueJson(
            """{"subsonic-response":{"status":"failed","version":"1.16.1",""" +
                """"error":{"code":40,"message":"Wrong username or password"}}}"""
        )

        val response = ping(lowSecurity = false)
        takeRequest()

        assertTrue("an error envelope comes with HTTP 200", response.isSuccessful)
        val body = response.body()!!.subsonicResponse
        assertEquals(ResponseStatus.FAILED, body.status)
        assertEquals(ErrorCode.WRONG_USERNAME_OR_PASSWORD, body.error?.code)
        assertEquals("Wrong username or password", body.error?.message)
    }

    private companion object {
        // A test credential only.
        const val TEST_PASSWORD = "sesame"

        const val OK_PING =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"spike","openSubsonic":true}}"""
    }
}
