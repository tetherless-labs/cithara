@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.util

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.network.AppRequests
import com.gesaracino.cithara.testutil.network.AppSockets
import com.gesaracino.cithara.testutil.network.LocalTls
import com.gesaracino.cithara.testutil.network.LocalWeb
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SystemServerConnectionChecker
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * BS-004-012 (004-5): the custom headers of a server go only to its own origin, at every step of a redirect chain.
 * Through the app's own clients for API requests and for covers, and local servers; the evidence is what they received.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class ServerHeadersRedirectClientTest {
    private val webs = ArrayList<LocalWeb>()
    private val server = web()
    private var address: () -> String = { server.url() }

    @get:Rule
    val subsonic = SubsonicClientRule({ address() })

    private val tls by lazy { LocalTls() }
    private val sockets = AppSockets()
    private var covers = 0

    @Before
    fun setUp() {
        Glide.tearDown()
    }

    @After
    fun tearDown() {
        Glide.tearDown()
        sockets.restore()
        webs.forEach { it.close() }
    }

    @Test
    fun apiRequestsCarryTheHeadersOnlyToTheServersOriginAtEveryStep() =
        headersStayAtTheOriginThroughAChain { ping() }

    @Test
    fun coversCarryTheHeadersOnlyToTheServersOriginAtEveryStep() =
        headersStayAtTheOriginThroughAChain { loadCover() }

    @Test
    fun apiRequestsCarryNoHeaderFromHttpsToHttpNorFromHttpToHttps() = headersDoNotChangeTheScheme { ping() }

    @Test
    fun coversCarryNoHeaderFromHttpsToHttpNorFromHttpToHttps() = headersDoNotChangeTheScheme { loadCover() }

    @Test
    fun anInvalidHeaderIsLeftOutAndTheRequestStillGoesOut() {
        signIn("$HEADERS\nBad Name: x\nno colon")

        ping()
        loadCover()

        assertEquals("both requests reach the server", 2, server.requests.size)
        for (request in server.requests) {
            assertEquals("the valid header", "yes", request.headers["X-Harness"])
            assertNull("the header with an invalid name", request.headers["Bad Name"])
        }
    }

    @Test
    fun aConnectionTestCarriesTheHeadersOfTheServerUnderTestAndOnlyThere() {
        val tested = web()
        val elsewhere = web()
        tested.redirect { elsewhere.url("/elsewhere") }
        signIn(HEADERS)
        var status: ServerStatus? = null

        SystemServerConnectionChecker().check(
            Server("T", "Tested", "tester", "secret", tested.url(), 0L, false, null, "X-Tested: yes"),
        ) { status = it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (status == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertTrue("the test of the connection ended", status != null)
        assertTrue("the server under test was asked", tested.requests.isNotEmpty())
        assertTrue("the redirect was followed", elsewhere.requests.isNotEmpty())
        for (request in tested.requests) {
            assertEquals("its own header", "yes", request.headers["X-Tested"])
            assertNull("the header of the server in use", request.headers["X-Harness"])
        }
        for (request in elsewhere.requests) {
            assertNull("the header of the server under test elsewhere", request.headers["X-Tested"])
            assertNull("the header of the server in use elsewhere", request.headers["X-Harness"])
        }
        assertEquals("nothing is asked of the server in use", 0, server.requests.size)
    }

    /** server, server, another port, another host, server again: the headers go to the server's steps only. */
    private fun headersStayAtTheOriginThroughAChain(request: () -> Unit) {
        val otherPort = web()
        val otherHost = web()
        server.redirect {
            when (it.path()) {
                "/moved" -> otherPort.url("/a")
                "/back" -> null
                else -> server.url("/moved")
            }
        }
        otherPort.redirect { otherHost.url("/b", host = "127.0.0.1") }
        otherHost.redirect { server.url("/back") }
        signIn(HEADERS)

        request()

        assertEquals("the chain was followed to its end", listOf("/a", "/b"), otherPort.paths() + otherHost.paths())
        assertEquals("the server's steps", 3, server.requests.size)
        assertEquals("the server's own origin, at every step", listOf("yes", "yes", "yes"), server.requests.map { it.headers["X-Harness"] })
        assertNothingOfTheHeaders("another port", otherPort.requests)
        assertNothingOfTheHeaders("another host", otherHost.requests)
    }

    private fun headersDoNotChangeTheScheme(request: () -> Unit) {
        sockets.use(tls.clientSockets)
        // From https to http.
        val secure = web(tls)
        val plain = web()
        secure.redirect { plain.url("/plain") }
        address = { secure.url() }
        signIn(HEADERS)
        request()
        assertEquals("the https server gets the headers", listOf("yes"), secure.requests.map { it.headers["X-Harness"] })
        assertNothingOfTheHeaders("http, from an https server", plain.requests)

        // From http to https.
        val secureElsewhere = web(tls)
        server.redirect { secureElsewhere.url("/secure") }
        address = { server.url() }
        signIn(HEADERS)
        request()
        assertEquals("the http server gets the headers", listOf("yes"), server.requests.map { it.headers["X-Harness"] })
        assertNothingOfTheHeaders("https, from an http server", secureElsewhere.requests)
    }

    private fun assertNothingOfTheHeaders(where: String, requests: List<RecordedRequest>) {
        for (request in requests) {
            assertNull("a custom header at $where", request.headers["X-Harness"])
            assertNull("an authorization header at $where", request.headers["Authorization"])
        }
    }

    private fun signIn(headers: String) {
        subsonic.signIn()
        Preferences.setCustomHeaders(headers)
        Glide.tearDown()
    }

    private fun ping() {
        AppRequests.onAnotherThread { App.getSubsonicClientInstance(false).systemClient.ping().execute() }
    }

    private fun loadCover() {
        AppRequests.loadCover(CustomGlideRequest.createUrl("cover-${covers++}", 300))
    }

    private fun web(tls: LocalTls? = null) = LocalWeb(tls).also { webs += it }

    private fun RecordedRequest.path() = requestUrl!!.encodedPath

    private companion object {
        const val HEADERS = "X-Harness: yes\nAuthorization: Basic aGFybmVzczpoYXJuZXNz"
    }
}
