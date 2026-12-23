package com.gesaracino.cithara.ui.server

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.subsonic.NotSubsonicAnswerException
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AUTH-006 with the real client (Retrofit, the real sign-in transport) and a mock server that replays the recorded
 * answers: the status a failed sign-in becomes, with the hint that goes with it. The answers are the wrong-secret
 * error 40 of LMS, Ampache, Nextcloud Music and, as controls, Navidrome and Gonic; and what the Nextcloud Music
 * address fixtures and a few made-up answers give when the address is not the server's. The error 40 of each server
 * is the one of the account password (`quirk-*account-password*`) where it was recorded, else of a wrong password.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@SpecRequirement("OS-AUTH-003", "SUB-REQ-007")
class SignInHintContractTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = "a test password", serverId = "hint-server")

    // The offline-mode state is process-wide: each test states it (online, server not known to be down) and puts it back.
    private val offlineMode = OfflineModeState()

    @Before
    fun startServer() {
        offlineMode.establish(online = true)
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        offlineMode.restore()
        mock.shutdown()
    }

    private fun replay(server: String, version: String, scenario: String) {
        mock.dispatcher = FixtureDispatcher().add(server, version, "ping", scenario)
    }

    private fun check(server: Server = subsonic.server(lowSecurity = false)): ServerStatus {
        val answered = CountDownLatch(1)
        var status: ServerStatus? = null
        SystemServerConnectionChecker().check(server) {
            status = it
            answered.countDown()
        }
        assertTrue("the check did not answer", answered.await(10, TimeUnit.SECONDS))
        return status!!
    }

    // ---- error 40: which secret the server expects

    @Test
    fun lmsAsksForItsApiKeyInBothMethods() {
        // LMS refuses anything but the key in token and in plain-password mode alike
        for ((scenario, legacy) in listOf("wrong-password" to false, "quirk-account-password-token" to false, "quirk-account-password-legacy" to true)) {
            replay("lms", "3.82.0", scenario)
            assertEquals(scenario, ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY), check(subsonic.server(lowSecurity = legacy)))
        }
    }

    @Test
    fun ampacheAsksForItsSubsonicPasswordForATokenOnly() {
        for (scenario in listOf("wrong-password", "quirk-token-account-password")) {
            replay("ampache", "8.4.0", scenario)
            assertEquals(scenario, ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), check())
        }
    }

    @Test
    fun ampacheGivesNoHintWhenThePasswordMethodWasRefused() {
        // Plain `p` sign-in accepts the account password on Ampache (recorded below), so error 40 there is a wrong password.
        // There is no recorded 40 for the password method: the recorded token 40 is replayed to a client in Legacy mode.
        replay("ampache", "8.4.0", "quirk-token-account-password")
        assertEquals(ServerStatus.WrongCredentials(), check(subsonic.server(lowSecurity = true)))
        replay("ampache", "8.4.0", "quirk-password-method-account-password")
        assertTrue(check(subsonic.server(lowSecurity = true)) is ServerStatus.Online)
    }

    @Test
    fun nextcloudMusicAsksForItsApiPasswordInPlainMode() {
        // A token is answered 41 there; the account password in plain mode is answered 40. The token-mode check is the fixture's too.
        replay("nextcloud-music", "3.3.1", "quirk-account-password-legacy")
        assertEquals(ServerStatus.WrongCredentials(SignInHint.NEXTCLOUD_API_PASSWORD), check(subsonic.server(lowSecurity = true)))
        replay("nextcloud-music", "3.3.1", "wrong-password")
        assertEquals(ServerStatus.WrongCredentials(SignInHint.NEXTCLOUD_API_PASSWORD), check(subsonic.server(lowSecurity = true)))
    }

    @Test
    fun navidromeAndGonicGiveNoHint() {
        replay("navidrome", "0.64.2", "wrong-password")
        assertEquals(ServerStatus.WrongCredentials(), check())
        replay("gonic", "0.23.0", "wrong-password")
        assertEquals(ServerStatus.WrongCredentials(), check())
    }

    @Test
    fun theSignInOfTheServerListGetsTheSameStatus() {
        // The path of a tap on a card: SystemRepository with a SignInCallback, not the connection check
        replay("lms", "3.82.0", "quirk-account-password-token")
        val answered = CountDownLatch(1)
        var status: ServerStatus? = null
        subsonic.signIn(lowSecurity = false)
        SystemRepository({ true }, { }).checkUserCredential(object : SystemCallback {
            override fun onError(exception: Exception) {
                status = ServerStatus.fromError(exception)
                answered.countDown()
            }
        })
        assertTrue("no answer", answered.await(10, TimeUnit.SECONDS))
        assertEquals(ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY), status)
    }

    // ---- the address: a page or a 404 that is no Subsonic answer

    @Test
    fun theHostsHtml404GetsTheAddressHint() {
        // The bare host of a Nextcloud install: /rest/ping is the host's own HTML 404 page (2 recorded answers)
        for (scenario in listOf("quirk-address-host-root", "quirk-address-host-root-check")) {
            replay("nextcloud-music", "3.3.1", scenario)
            assertEquals(scenario, ServerStatus.Failed("404", SignInHint.ADDRESS_INCOMPLETE), check())
        }
    }

    @Test
    fun theTwoWorkingAddressFormsGetNoHint() {
        for (scenario in listOf("quirk-address-full", "quirk-address-pretty-url")) {
            replay("nextcloud-music", "3.3.1", scenario)
            val status = check()
            assertTrue("$scenario: $status", status is ServerStatus.Online)
            assertEquals(null, status.hint)
        }
    }

    @Test
    fun aWebPageWithStatus200GetsTheAddressHintAndIsNoNetworkFailure() {
        mock.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "text/html; charset=UTF-8")
                .body("<!DOCTYPE html><html><head><title>Welcome</title></head><body>Hello</body></html>").build()
        )
        assertEquals(ServerStatus.Failed(null, SignInHint.ADDRESS_INCOMPLETE), check())
    }

    @Test
    fun aPlainTextBodyWithStatus200GetsTheAddressHint() {
        mock.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/plain").body("It works!").build())
        assertEquals(ServerStatus.Failed(null, SignInHint.ADDRESS_INCOMPLETE), check())
    }

    @Test
    fun the404WithNoBodyGetsTheAddressHint() {
        mock.enqueue(MockResponse.Builder().code(404).build())
        assertEquals(ServerStatus.Failed("404", SignInHint.ADDRESS_INCOMPLETE), check())
    }

    @Test
    fun theTransportCarriesTheMarkerNotAMessageOfTheReader() {
        val answered = CountDownLatch(1)
        var error: Exception? = null
        mock.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<html></html>").build())
        subsonic.signIn(lowSecurity = false)
        SystemRepository({ true }, { }).checkUserCredential(object : SystemCallback {
            override fun onError(exception: Exception) {
                error = exception
                answered.countDown()
            }
        })
        assertTrue("no answer", answered.await(10, TimeUnit.SECONDS))
        assertTrue("${error?.javaClass}", error is NotSubsonicAnswerException)
        assertEquals(null, error!!.message)
    }

    @Test
    fun aJsonErrorEnvelopeWithStatus404GetsNoAddressHint() {
        // A Subsonic answer on a 404 is the server speaking: the address is right
        mock.enqueue(
            MockResponse.Builder().code(404).addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"gone"}}}""").build()
        )
        val status = check()
        assertEquals(null, status.hint)
        assertEquals(ServerStatus.Failed("404"), status)
    }

    @Test
    fun aJsonErrorEnvelopeWithStatus404AndPlainError0GetsNoAddressHint() {
        mock.enqueue(
            MockResponse.Builder().code(404).addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""").build()
        )
        assertEquals(null, check().hint)
    }

    @Test
    fun aProxysErrorPageOrALoginWallGetsNoAddressHint() {
        // The server or a proxy in front of it is there and refuses or is down: that is not a wrong address
        for (code in listOf(401, 403, 500, 502, 503)) {
            mock.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "text/html").body("<html>$code</html>").build())
            val status = check()
            assertEquals("HTTP $code", ServerStatus.Failed(code.toString()), status)
        }
    }

    @Test
    fun noAnswerAtAllNeverGetsTheAddressHint() {
        mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
        assertTrue(check() is ServerStatus.Unreachable)
    }

    @Test
    fun aJsonAnswerCutShortIsANetworkFailureNotAWrongAddress() {
        // Gson reads the start of a Subsonic answer, then the connection ends: the end of the input, no markup
        mock.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","vers""").socketPolicy(SocketPolicy.DisconnectDuringResponseBody).build()
        )
        val status = check()
        assertNotEquals(SignInHint.ADDRESS_INCOMPLETE, status.hint)
        assertTrue(status is ServerStatus.Unreachable)
    }
}
