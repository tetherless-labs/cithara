package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.subsonic.NotSubsonicAnswerException
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/** How the answer of a ping becomes the status of a server. */
class ServerStatusTest {
    @Test
    fun aSuccessNamesTheSoftwareAndItsVersionWhenThePingAnswerDoes() {
        assertEquals(ServerStatus.Online("Navidrome 0.64.2"), ServerStatus.fromSuccess("navidrome", "0.64.2"))
        assertEquals(ServerStatus.Online("Navidrome 0.64.2"), ServerStatus.fromSuccess("Navidrome", "0.64.2"))
    }

    @Test
    fun aBuildNumberInBracketsAfterTheVersionIsLeftOut() {
        // What Navidrome 0.64.2 answers.
        assertEquals(ServerStatus.Online("Navidrome 0.64.2"), ServerStatus.fromSuccess("navidrome", "0.64.2 (10114574)"))
        assertEquals(ServerStatus.Online("Gonic 0.16.4"), ServerStatus.fromSuccess("gonic", "0.16.4"))
    }

    @Test
    fun aSuccessWithOnlyOneOfThemShowsThatOne() {
        assertEquals(ServerStatus.Online("Gonic"), ServerStatus.fromSuccess("gonic", null))
        assertEquals(ServerStatus.Online("1.16.1"), ServerStatus.fromSuccess(null, "1.16.1"))
        assertEquals(ServerStatus.Online("Gonic"), ServerStatus.fromSuccess("gonic", "  "))
    }

    @Test
    fun aSuccessWithNeitherIsJustOnline() {
        assertEquals(ServerStatus.Online(null), ServerStatus.fromSuccess(null, null))
        assertEquals(ServerStatus.Online(null), ServerStatus.fromSuccess("", ""))
    }

    @Test
    fun error40IsWrongCredentials() {
        assertEquals(ServerStatus.WrongCredentials(), ServerStatus.fromError(SubsonicApiException(40, "Wrong username or password")))
    }

    // ---- AUTH-006: hints (the answer's own `type` decides; the three rules of ServerPolicies say who refuses the account password)

    private fun error40(type: String?) = ServerStatus.fromError(SubsonicApiException(40, "Wrong username or password", type))

    @Test
    fun error40OfLmsAmpacheAndNextcloudMusicGivesTheirHint() {
        assertEquals(ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY), error40("lms"))
        assertEquals(ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), error40("ampache"))
        assertEquals(ServerStatus.WrongCredentials(SignInHint.NEXTCLOUD_API_PASSWORD), error40("nextcloud music"))
    }

    private fun error40(type: String?, method: SignInMethod?) =
        ServerStatus.fromError(SubsonicApiException(40, "Wrong username or password", type, method))

    @Test
    fun ampacheGivesItsHintForATokenButNoneForThePasswordMethod() {
        // Plain `p` sign-in accepts the account password on Ampache: error 40 there is a wrong password
        assertEquals(ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), error40("ampache", SignInMethod.TOKEN))
        assertEquals(ServerStatus.WrongCredentials(), error40("ampache", SignInMethod.PASSWORD))
        assertEquals(ServerStatus.WrongCredentials(), error40("Ampache", SignInMethod.PASSWORD))
        // The method is not known (a caller that did not say): the hint, as before
        assertEquals(ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), error40("ampache", null))
    }

    @Test
    fun lmsAndNextcloudMusicKeepTheirHintForThePasswordMethod() {
        for (method in SignInMethod.entries) {
            assertEquals(ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY), error40("lms", method))
            assertEquals(ServerStatus.WrongCredentials(SignInHint.NEXTCLOUD_API_PASSWORD), error40("nextcloud music", method))
        }
    }

    @Test
    fun theMethodNeverGivesAHintToAServerWithoutARule() {
        for (method in SignInMethod.entries) {
            assertEquals(ServerStatus.WrongCredentials(), error40("navidrome", method))
            assertEquals(ServerStatus.WrongCredentials(), error40("gonic", method))
            assertEquals(ServerStatus.WrongCredentials(), error40(null, method))
        }
    }

    @Test
    fun theTypeIsMatchedIgnoringCase() {
        assertEquals(ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY), error40("LMS"))
        assertEquals(ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), error40("Ampache"))
        assertEquals(ServerStatus.WrongCredentials(SignInHint.NEXTCLOUD_API_PASSWORD), error40("Nextcloud Music"))
    }

    @Test
    fun error40OfNavidromeAndGonicGivesNoHint() {
        assertEquals(ServerStatus.WrongCredentials(), error40("navidrome"))
        assertEquals(ServerStatus.WrongCredentials(), error40("gonic"))
    }

    @Test
    fun error40WithNoOrAnUnknownTypeGivesNoHint() {
        for (type in listOf(null, "", " ", "something else", "nextcloud", "owncloud music")) {
            assertEquals("type '$type'", ServerStatus.WrongCredentials(), error40(type))
        }
        // An exception made without a type, as every caller did before
        assertEquals(ServerStatus.WrongCredentials(), ServerStatus.fromError(SubsonicApiException(40, "x")))
    }

    @Test
    fun onlyError40GetsAPasswordHint() {
        // Nextcloud Music answers 41 to a token: the method is the problem, not the secret
        assertEquals(ServerStatus.MethodRefused, ServerStatus.fromError(SubsonicApiException(41, "x", "nextcloud music")))
        assertEquals(ServerStatus.Failed("x"), ServerStatus.fromError(SubsonicApiException(70, "x", "lms")))
        assertEquals(ServerStatus.AuthConflict("x"), ServerStatus.fromError(SubsonicApiException(44, "x", "lms")))
        assertEquals(ServerStatus.DeviceOffline, ServerStatus.fromError(SubsonicApiException(40, "x", "lms"), connected = false))
    }

    @Test
    fun anAnswerThatIsNoSubsonicAnswerGetsTheAddressHint() {
        assertEquals(
            ServerStatus.Failed("404", SignInHint.ADDRESS_INCOMPLETE),
            ServerStatus.fromError(NotSubsonicAnswerException("404")),
        )
        assertEquals(
            ServerStatus.Failed(null, SignInHint.ADDRESS_INCOMPLETE),
            ServerStatus.fromError(NotSubsonicAnswerException(null)),
        )
        assertEquals(ServerStatus.DeviceOffline, ServerStatus.fromError(NotSubsonicAnswerException("404"), connected = false))
    }

    @Test
    fun noOtherFailureGetsTheAddressHint() {
        // A plain exception (HTTP code as text, a transport message), a Subsonic error of any code: no hint
        assertEquals(ServerStatus.Failed("404"), ServerStatus.fromError(Exception("404")))
        assertEquals(ServerStatus.Failed("502"), ServerStatus.fromError(Exception("502")))
        assertEquals(ServerStatus.Failed("Not found"), ServerStatus.fromError(SubsonicApiException(70, "Not found", "lms")))
        for (status in listOf(ServerStatus.Unreachable(), ServerStatus.CertificateRefused, ServerStatus.DeviceOffline, ServerStatus.MethodRefused, ServerStatus.Checking, ServerStatus.Online("x"))) {
            assertEquals(status.toString(), null, status.hint)
        }
    }

    @Test
    fun theHintIsReadableFromTheStatus() {
        assertEquals(SignInHint.LMS_API_KEY, error40("lms").hint)
        assertEquals(null, error40("navidrome").hint)
        assertEquals(SignInHint.ADDRESS_INCOMPLETE, ServerStatus.fromError(NotSubsonicAnswerException("404")).hint)
    }

    @Test
    fun errors41And42AreARefusedMethodNotWrongCredentials() {
        // Nextcloud Music answers 41 to a token: the password is not the problem
        assertEquals(ServerStatus.MethodRefused, ServerStatus.fromError(SubsonicApiException(41, "Token auth not supported")))
        assertEquals(ServerStatus.MethodRefused, ServerStatus.fromError(SubsonicApiException(42, "Provided authentication mechanism not supported")))
        assertNotEquals(ServerStatus.WrongCredentials(), ServerStatus.fromError(SubsonicApiException(41, "x")))
    }

    @Test
    fun errors43And44AreAnAuthConflictWithTheServersMessage() {
        assertEquals(ServerStatus.AuthConflict("Multiple conflicting authentication mechanisms"), ServerStatus.fromError(SubsonicApiException(43, "Multiple conflicting authentication mechanisms")))
        assertEquals(ServerStatus.AuthConflict("Invalid API key"), ServerStatus.fromError(SubsonicApiException(44, "Invalid API key")))
        assertEquals(ServerStatus.AuthConflict(null), ServerStatus.fromError(SubsonicApiException(44, null)))
    }

    @Test
    fun withNoNetworkAtAllTheSignInErrorsAreTheDeviceBeingOfflineToo() {
        for (code in 40..44) {
            assertEquals("code $code", ServerStatus.DeviceOffline,ServerStatus.fromError(SubsonicApiException(code, "x"), connected = false))
        }
    }

    @Test
    fun anotherSubsonicErrorIsTheServersOwnMessage() {
        assertEquals(ServerStatus.Failed("Not found"), ServerStatus.fromError(SubsonicApiException(70, "Not found")))
        assertEquals(ServerStatus.Failed(null), ServerStatus.fromError(SubsonicApiException(0, null)))
    }

    @Test
    fun anErrorThatIsNotFromTheSubsonicApiIsItsMessage() {
        assertEquals(ServerStatus.Failed("404"), ServerStatus.fromError(Exception("404")))
        assertEquals(ServerStatus.Failed("Empty response"), ServerStatus.fromError(Exception("Empty response")))
    }

    @Test
    fun withNoNetworkAtAllAnErrorIsTheDeviceBeingOffline() {
        // The cache answers a 504 of its own then: it says nothing about the server.
        assertEquals(ServerStatus.DeviceOffline, ServerStatus.fromError(Exception("504"), connected = false))
        assertEquals(ServerStatus.DeviceOffline, ServerStatus.fromError(SubsonicApiException(40, "x"), connected = false))
    }

    // ---- OUX-2.08: the cause of a failed connection

    @Test
    fun anUnknownHostIsAWrongAddress() {
        assertEquals(ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.HOST_NOT_FOUND), ServerStatus.fromNetworkFailure(UnknownHostException("nope.invalid")))
    }

    @Test
    fun aRefusedConnectionIsRefused() {
        assertEquals(
            ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.REFUSED),
            ServerStatus.fromNetworkFailure(ConnectException("Failed to connect: ECONNREFUSED (Connection refused)")),
        )
    }

    @Test
    fun aTlsFailureIsACertificateRefusedNotAnUnreachableServer() {
        assertEquals(ServerStatus.CertificateRefused, ServerStatus.fromNetworkFailure(SSLHandshakeException("Unsupported or unrecognized SSL message")))
        assertEquals(ServerStatus.CertificateRefused, ServerStatus.fromNetworkFailure(SSLException("handshake failed")))
    }

    @Test
    fun noAnswerInTimeIsATimeout() {
        val timeout = ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.TIMEOUT)
        assertEquals(timeout, ServerStatus.fromNetworkFailure(SocketTimeoutException("failed to connect to /10.0.2.2 after 10000ms")))
        assertEquals(timeout, ServerStatus.fromNetworkFailure(SocketTimeoutException("timeout")))
        assertEquals(timeout, ServerStatus.fromNetworkFailure(InterruptedIOException("timeout")))
    }

    @Test
    fun anyOtherTransportFailureIsUnreachableWithNoReason() {
        assertEquals(ServerStatus.Unreachable(), ServerStatus.fromNetworkFailure(IOException("unexpected end of stream")))
        assertEquals(ServerStatus.Unreachable(), ServerStatus.fromNetworkFailure(NoRouteToHostException("no route")))
    }

    @Test
    fun theCauseIsFoundInsideAWrappedException() {
        assertEquals(
            ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.HOST_NOT_FOUND),
            ServerStatus.fromError(RuntimeException("wrapped", UnknownHostException("x"))),
        )
    }

    @Test
    fun withNoDeviceNetworkEveryNetworkFailureIsDeviceOffline() {
        for (error in listOf(UnknownHostException("x"), ConnectException("refused"), SSLException("x"), SocketTimeoutException("timeout"))) {
            assertEquals(error.toString(), ServerStatus.DeviceOffline, ServerStatus.fromNetworkFailure(error, connected = false))
        }
    }

    @Test
    fun noStatusKeepsTheTextOfAnIoException() {
        // The text of an IO exception holds the address: it must not reach the screen
        val status = ServerStatus.fromError(IOException("Unable to resolve host \"secret.example.com\""))
        assertEquals(ServerStatus.Unreachable(), status)
    }

    @Test
    fun theExceptionKeepsTheMessageThatWasAlwaysShown() {
        assertEquals("40 - Wrong username or password", SubsonicApiException(40, "Wrong username or password").message)
    }
}
