package com.gesaracino.cithara.subsonic.auth

import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * AUTH-003 (F-01, OS-AUTH-001, APP-SEC-002): the token method first; on error 41 or 42 the password
 * method at once over HTTPS and only after the user agreed over plain HTTP; error 40 and no answer are
 * never retried; two pings at most. The transport is a fake: nothing here sends a request, and no
 * value is a credential.
 */
@SpecRequirement("OS-AUTH-001", "OS-AUTH-002", "OS-AUTH-004", "SUB-AUTH-004")
class SignInNegotiatorTest {

    private class FakeTransport(vararg answers: SignInAnswer) : SignInTransport {
        private val queue = ArrayDeque(answers.toList())
        val pings = mutableListOf<SignInMethod>()

        override fun ping(method: SignInMethod, onAnswer: (SignInAnswer) -> Unit) {
            pings += method
            val answer = queue.removeFirstOrNull() ?: throw AssertionError("a ping was sent that the test did not expect: $method")
            onAnswer(answer)
        }
    }

    private fun accepted(type: String? = "navidrome", version: String? = "0.64.2") = SignInAnswer.Accepted(type, version)

    private fun refusedByCode(code: Int): SignInAnswer.Refused {
        val outcome = when (code) {
            40 -> ApiOutcome.WrongCredentials
            41, 42 -> ApiOutcome.MethodRefused(code)
            43, 44 -> ApiOutcome.AuthConflict(code)
            50 -> ApiOutcome.NotAuthorized
            else -> ApiOutcome.ServerError(code, "x")
        }
        return SignInAnswer.Refused(outcome, SubsonicApiException(code, "refused"))
    }

    private fun network() = SignInAnswer.Refused(ApiOutcome.Network(IOException("timeout")), Exception("timeout"))

    private fun negotiate(
        transport: FakeTransport,
        saved: SignInMethod = SignInMethod.TOKEN,
        secure: Boolean = true,
        startWith: SignInMethod = saved,
    ): SignInResult {
        val results = mutableListOf<SignInResult>()
        SignInNegotiator(transport).negotiate(saved, secure, startWith) { results += it }
        assertEquals("the result must arrive once", 1, results.size)
        return results.single()
    }

    private fun SignInResult.success(): SignInResult.Success =
        this as? SignInResult.Success ?: throw AssertionError("expected a success, got $this")

    private fun SignInResult.failure(): SignInResult.Failure =
        this as? SignInResult.Failure ?: throw AssertionError("expected a failure, got $this")

    // ---- the token method works ----

    @Test
    fun tokenAcceptedIsOnePingAndNoChange() {
        val transport = FakeTransport(accepted())

        val result = negotiate(transport).success()

        assertEquals(SignInMethod.TOKEN, result.method)
        assertFalse(result.changed)
        assertEquals(listOf(SignInMethod.TOKEN), transport.pings)
        assertEquals("navidrome", result.accepted.serverType)
        assertEquals("0.64.2", result.accepted.serverVersion)
    }

    @Test
    fun tokenAcceptedOverPlainHttpIsOnePingToo() {
        val transport = FakeTransport(accepted())

        val result = negotiate(transport, secure = false).success()

        assertEquals(SignInMethod.TOKEN, result.method)
        assertEquals(listOf(SignInMethod.TOKEN), transport.pings)
    }

    // ---- 41 and 42 over HTTPS: the password method, silently ----

    @Test
    fun error41OverHttpsThenAcceptedSignsInWithThePasswordAndSaysTheMethodChanged() {
        val transport = FakeTransport(refusedByCode(41), accepted("nextcloud music", "3.3.1"))

        val result = negotiate(transport, secure = true).success()

        assertEquals(SignInMethod.PASSWORD, result.method)
        assertTrue("the caller must be told the method changed", result.changed)
        assertEquals(listOf(SignInMethod.TOKEN, SignInMethod.PASSWORD), transport.pings)
        assertEquals("nextcloud music", result.accepted.serverType)
    }

    @Test
    fun error42OverHttpsAlsoTriesThePassword() {
        val transport = FakeTransport(refusedByCode(42), accepted())

        val result = negotiate(transport, secure = true).success()

        assertEquals(SignInMethod.PASSWORD, result.method)
        assertTrue(result.changed)
        assertEquals(listOf(SignInMethod.TOKEN, SignInMethod.PASSWORD), transport.pings)
    }

    @Test
    fun error41OverHttpsThenError40IsAFailureWithThePasswordAnswer() {
        val transport = FakeTransport(refusedByCode(41), refusedByCode(40))

        val result = negotiate(transport, secure = true).failure()

        assertEquals(ApiOutcome.WrongCredentials, result.outcome)
        assertTrue(result.error is SubsonicApiException && (result.error as SubsonicApiException).isWrongCredentials)
        assertEquals(listOf(SignInMethod.TOKEN, SignInMethod.PASSWORD), transport.pings)
    }

    @Test
    fun error41OverHttpsThenError41AgainIsAFailureAndNothingMoreIsSent() {
        val transport = FakeTransport(refusedByCode(41), refusedByCode(41))

        val result = negotiate(transport, secure = true).failure()

        assertEquals(ApiOutcome.MethodRefused(41), result.outcome)
        assertEquals(2, transport.pings.size)
    }

    @Test
    fun error41OverHttpsThenNoAnswerIsANetworkFailure() {
        val transport = FakeTransport(refusedByCode(41), network())

        val result = negotiate(transport, secure = true).failure()

        assertTrue(result.outcome is ApiOutcome.Network)
        assertEquals(2, transport.pings.size)
    }

    // ---- 41 and 42 over plain HTTP: ask first ----

    @Test
    fun error41OverPlainHttpNeedsConsentAndTheOnlyPingIsTheToken() {
        val refusal = refusedByCode(41)
        val transport = FakeTransport(refusal)

        val result = negotiate(transport, secure = false)

        assertTrue("got $result", result is SignInResult.NeedsPasswordConsent)
        assertSame("the refusal must be handed over for a caller that cannot ask", refusal.error, (result as SignInResult.NeedsPasswordConsent).refusal)
        assertEquals("the password must not be sent before the user agrees", listOf(SignInMethod.TOKEN), transport.pings)
    }

    @Test
    fun error42OverPlainHttpNeedsConsentToo() {
        val transport = FakeTransport(refusedByCode(42))

        val result = negotiate(transport, secure = false)

        assertTrue("got $result", result is SignInResult.NeedsPasswordConsent)
        assertEquals(listOf(SignInMethod.TOKEN), transport.pings)
    }

    @Test
    fun afterTheUserAgreedOnlyThePasswordIsSentAndTheMethodChanged() {
        val transport = FakeTransport(accepted("nextcloud music", "3.3.1"))

        val result = negotiate(transport, saved = SignInMethod.TOKEN, secure = false, startWith = SignInMethod.PASSWORD).success()

        assertEquals(SignInMethod.PASSWORD, result.method)
        assertTrue(result.changed)
        assertEquals("the token is not tried again", listOf(SignInMethod.PASSWORD), transport.pings)
    }

    @Test
    fun afterTheUserAgreedAnErrorIsAFailureAndIsNotRetried() {
        val transport = FakeTransport(refusedByCode(40))

        val result = negotiate(transport, secure = false, startWith = SignInMethod.PASSWORD).failure()

        assertEquals(ApiOutcome.WrongCredentials, result.outcome)
        assertEquals(listOf(SignInMethod.PASSWORD), transport.pings)
    }

    // ---- never retried ----

    @Test
    fun error40IsNeverRetriedOverHttps() {
        val transport = FakeTransport(refusedByCode(40))

        val result = negotiate(transport, secure = true).failure()

        assertEquals(ApiOutcome.WrongCredentials, result.outcome)
        assertEquals("a wrong password cannot be fixed by another method", listOf(SignInMethod.TOKEN), transport.pings)
    }

    @Test
    fun error40IsNeverRetriedOverPlainHttp() {
        val transport = FakeTransport(refusedByCode(40))

        val result = negotiate(transport, secure = false).failure()

        assertEquals(ApiOutcome.WrongCredentials, result.outcome)
        assertEquals(1, transport.pings.size)
    }

    @Test
    fun noAnswerIsNeverRetried() {
        for (secure in listOf(true, false)) {
            val transport = FakeTransport(network())

            val result = negotiate(transport, secure = secure).failure()

            assertTrue(result.outcome is ApiOutcome.Network)
            assertEquals("secure=$secure", listOf(SignInMethod.TOKEN), transport.pings)
        }
    }

    @Test
    fun otherRefusalsAreNeverRetried() {
        val answers = listOf(
            refusedByCode(43),
            refusedByCode(44),
            refusedByCode(50),
            refusedByCode(0),
            SignInAnswer.Refused(ApiOutcome.Http(500), Exception("500")),
            SignInAnswer.Refused(ApiOutcome.Malformed, Exception("Empty response")),
            SignInAnswer.Refused(ApiOutcome.CacheOnly, Exception("504")),
            SignInAnswer.Refused(ApiOutcome.NotSupported, Exception("501")),
        )
        for (answer in answers) {
            val transport = FakeTransport(answer)

            val result = negotiate(transport, secure = true).failure()

            assertSame(answer.outcome, result.outcome)
            assertSame("the exception of the ping reaches the caller unchanged", answer.error, result.error)
            assertEquals("${answer.outcome}", listOf(SignInMethod.TOKEN), transport.pings)
        }
    }

    // ---- a server saved as Legacy ----

    @Test
    fun aServerSavedWithThePasswordIsOnePingAndNoChange() {
        val transport = FakeTransport(accepted())

        val result = negotiate(transport, saved = SignInMethod.PASSWORD, secure = false).success()

        assertEquals(SignInMethod.PASSWORD, result.method)
        assertFalse(result.changed)
        assertEquals(listOf(SignInMethod.PASSWORD), transport.pings)
    }

    @Test
    fun aServerSavedWithThePasswordThatRefusesItIsAFailureAndTheTokenIsNotTried() {
        for (code in listOf(41, 42)) {
            val transport = FakeTransport(refusedByCode(code))

            val result = negotiate(transport, saved = SignInMethod.PASSWORD, secure = true).failure()

            assertEquals(ApiOutcome.MethodRefused(code), result.outcome)
            assertEquals(listOf(SignInMethod.PASSWORD), transport.pings)
        }
    }

    // ---- at most two requests, whatever the answers ----

    @Test
    fun noCombinationOfAnswersSendsMoreThanTwoPings() {
        val kinds = listOf(
            { accepted() },
            { refusedByCode(40) },
            { refusedByCode(41) },
            { refusedByCode(42) },
            { refusedByCode(43) },
            { refusedByCode(50) },
            { network() },
            { SignInAnswer.Refused(ApiOutcome.Malformed, Exception("x")) },
        )
        for (secure in listOf(true, false)) {
            for (saved in SignInMethod.entries) {
                for (startWith in SignInMethod.entries) {
                    for (first in kinds) {
                        for (second in kinds) {
                            val transport = FakeTransport(first(), second(), first(), second())
                            negotiate(transport, saved, secure, startWith)
                            assertTrue(
                                "more than two pings: secure=$secure saved=$saved start=$startWith ${transport.pings}",
                                transport.pings.size in 1..2,
                            )
                        }
                    }
                }
            }
        }
    }

    // ---- the negotiator's own safety ----

    @Test
    fun aTransportThatAnswersTwiceMakesOneResult() {
        val results = mutableListOf<SignInResult>()
        val twice = SignInTransport { _, onAnswer ->
            onAnswer(accepted())
            onAnswer(refusedByCode(40))
        }

        SignInNegotiator(twice).negotiate(SignInMethod.TOKEN, true) { results += it }

        assertEquals(1, results.size)
        assertTrue(results.single() is SignInResult.Success)
    }

    @Test
    fun aTransportThatCannotStartTheSecondPingIsAFailureAndAnErrorOfTheFirstPingStaysAnError() {
        var calls = 0
        val results = mutableListOf<SignInResult>()
        val transport = SignInTransport { _, onAnswer ->
            if (calls++ == 0) onAnswer(refusedByCode(41)) else throw IllegalStateException("client")
        }

        SignInNegotiator(transport).negotiate(SignInMethod.TOKEN, true) { results += it }

        assertEquals(ApiOutcome.Malformed, results.single().failure().outcome)

        val broken = SignInTransport { _, _ -> throw IllegalStateException("client") }
        try {
            SignInNegotiator(broken).negotiate(SignInMethod.TOKEN, true) { fail("no result expected") }
            fail("the first ping's exception must reach the caller")
        } catch (expected: IllegalStateException) {
            assertNotNull(expected)
        }
    }

    @Test
    fun anExceptionOfTheResultHandlerIsNotTurnedIntoASecondResult() {
        var delivered = 0
        val transport = FakeTransport(refusedByCode(41), accepted())

        try {
            SignInNegotiator(transport).negotiate(SignInMethod.TOKEN, true) {
                delivered++
                throw IllegalStateException("handler")
            }
            fail("the handler's exception must reach its caller")
        } catch (expected: IllegalStateException) {
            assertEquals("handler", expected.message)
        }
        assertEquals(1, delivered)
    }

    @Test
    fun noResultPrintsACredentialOrAnAddress() {
        val sent = SentCredentials("enc:73657361", "0123456789abcdef0123456789abcdef", "salt-value")
        val answer = SignInAnswer.Accepted("navidrome", "0.64.2", sent)

        val texts = listOf(
            sent.toString(),
            answer.toString(),
            SignInResult.Success(SignInMethod.PASSWORD, true, answer).toString(),
            SignInResult.NeedsPasswordConsent(Exception("http://203.0.113.9/rest/ping?u=a&t=b")).toString(),
            SignInResult.Failure(ApiOutcome.Network(IOException("http://203.0.113.9/rest/ping?u=a&t=b")), Exception("x")).toString(),
        )
        for (text in texts) {
            for (secret in listOf("enc:", "0123456789abcdef", "salt-value", "203.0.113.9", "t=b")) {
                assertFalse("a text holds $secret-like content", secret in text)
            }
        }
    }

    // ---- the methods and the address ----

    @Test
    fun theMethodComesFromTheLegacyFlag() {
        assertEquals(SignInMethod.PASSWORD, SignInMethod.of(true))
        assertEquals(SignInMethod.TOKEN, SignInMethod.of(false))
    }

    @Test
    fun onlyAnHttpsAddressIsSecure() {
        assertTrue(SignInNegotiator.isSecure("https://music.example.org"))
        assertTrue(SignInNegotiator.isSecure("https://music.example.org:8443/base/"))
        assertTrue(SignInNegotiator.isSecure("HTTPS://music.example.org/rest/"))
        assertFalse(SignInNegotiator.isSecure("http://music.example.org"))
        assertFalse(SignInNegotiator.isSecure("http://192.168.1.10:4533"))
        assertFalse(SignInNegotiator.isSecure("https.example.org"))
        assertFalse(SignInNegotiator.isSecure("music.example.org"))
        assertFalse(SignInNegotiator.isSecure(""))
        assertFalse(SignInNegotiator.isSecure(null))
    }
}
