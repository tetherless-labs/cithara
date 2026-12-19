@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.support

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * INTEG-020: the shared live route ([LiveRoute]) that every integration suite uses. Runs in the gated package, so
 * only with `-PserverIt=<server>`. The cases that need a server use the real one under test (a `ping` through the
 * route); the cases about media, a long request, a server that closes connections and a recorder that fails use a
 * small fake "live" server of their own, so they test the route and not a server. Recording goes into a temporary
 * folder, never into the source tree.
 *
 * Nothing prints a credential or a request line.
 */
@RunWith(AndroidJUnit4::class)
class LiveRouteSelfTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val sut = ServerUnderTest.current()

    // Not recording, whatever the run's switch says: the cases that record build their own route.
    private val live = LiveRoute(sut, recording = false, withLedger = false)

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SkipLedger()).around(live)

    // ---- helpers ---------------------------------------------------------------------------------------------

    private fun runRoute(route: LiveRoute, body: () -> Unit): Throwable? = try {
        route.apply(
            object : Statement() {
                override fun evaluate() = body()
            },
            Description.createTestDescription(LiveRouteSelfTest::class.java, "inner"),
        ).evaluate()
        null
    } catch (t: Throwable) {
        t
    }

    /** A route that records into the temporary folder, forwarding to [liveBaseUrl] (the server's own by default). */
    private fun recordingRoute(liveBaseUrl: String = sut.baseUrl) =
        LiveRoute(sut, liveBaseUrl = liveBaseUrl, recording = true, outputRoot = { temp.root }, withLedger = false)

    private fun fixtureFile(operation: String, scenario: String): File =
        File(temp.root, "${LiveRoute.fixtureFolderName(sut)}-${LiveRoute.fixtureVersion(sut)}/$operation/$scenario.json")

    private fun fakeLive(handler: (RecordedRequest) -> MockResponse): MockWebServer {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handler(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return server
    }

    private fun addressOf(server: MockWebServer) = "http://127.0.0.1:${server.port}"

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // ---- the route to the real server --------------------------------------------------------------------------

    @Test
    fun theClientIsAimedAtTheMockServerAndThePingReachesTheLiveServerThroughIt() {
        val account = sut.assumeAccount(AccountRole.USER)
        live.scenario("ping", "selftest", expected = "ok")

        val response = live.client(account).systemClient.ping().execute()

        assertTrue("ping answered HTTP ${response.code()}", response.isSuccessful)
        assertEquals(ResponseStatus.OK, response.body()!!.subsonicResponse.status)
        assertTrue("the client is not aimed at the mock server", live.baseUrl.startsWith("http://127.0.0.1:"))
        assertFalse("the client is aimed at the live server", live.baseUrl == sut.baseUrl)
        assertEquals("the live path is kept", sut.baseUrl.substringAfter("//").substringAfter('/', ""), live.baseUrl.substringAfter("//").substringAfter('/', ""))
        assertEquals(1, live.requestCount)
        val sent = live.takeRequests().single()
        assertTrue(sent.requestUrl!!.encodedPath.endsWith("/rest/ping"))
        assertTrue("a second take must give nothing new", live.takeRequests().isEmpty())
        assertTrue("every request was an operation", live.recorder.notCaptured.isEmpty())
        live.recorder.assertNoProblems()
    }

    @Test
    fun withoutTheRecordSwitchNothingIsWritten() {
        val account = sut.assumeAccount(AccountRole.USER)
        val folder = temp.newFolder("not-recorded")
        val route = LiveRoute(sut, recording = false, outputRoot = { folder }, withLedger = false)

        val failure = runRoute(route) {
            route.scenario("ping", "selftest", expected = "ok")
            assertTrue(route.client(account).systemClient.ping().execute().isSuccessful)
        }

        assertEquals(null, failure)
        assertTrue("a run without the switch wrote files", folder.walkTopDown().none { it.isFile })
    }

    @Test
    fun withTheRecordSwitchAFixtureIsWrittenUnderTheNamedScenarioAndHoldsNoSecret() {
        val account = sut.assumeAccount(AccountRole.USER)
        val route = recordingRoute()

        val failure = runRoute(route) {
            route.scenario("ping", "selftest", expected = "ping is ok", specRef = "Endpoints/ping.md")
            assertTrue(route.client(account).systemClient.ping().execute().isSuccessful)
            route.recorder.assertNoProblems()
        }

        assertEquals(null, failure)
        val file = fixtureFile("ping", "selftest")
        assertTrue("no fixture at the place the loader reads", file.isFile)
        val text = file.readText()
        assertTrue("the fixture does not hold the hand-written expectation", text.contains("ping is ok"))
        assertFalse("the fixture holds the secret", text.contains(account.secret))
        assertFalse("the fixture holds the hex of the secret", text.contains(account.secret.toByteArray().joinToString("") { "%02x".format(it) }))
        assertFalse("the fixture holds a token or a salt", Regex("\"[ts]\"\\s*:\\s*\\[\\s*\"[0-9a-f]{6,}\"").containsMatchIn(text))
        assertFalse("the fixture holds the address", text.contains("127.0.0.1"))
    }

    @Test
    fun aRequestWhoseScenarioWasNeverNamedIsForwardedAndCountedButNotWritten() {
        // INTEG-LR: an unnamed request used to be written as `ok`, which the contract tests take as the baseline.
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build() }
        try {
            val route = recordingRoute(addressOf(fake))
            val failure = runRoute(route) {
                route.scenario("ping", "selftest-named", expected = "ok")
                assertEquals(200, route.get("ping", listOf("f" to "json")).status)
                assertEquals(200, route.get("getArtist", listOf("f" to "json", "id" to "no-such-id")).status)
                route.recorder.assertNoProblems()
                assertEquals(listOf("getArtist"), route.recorder.unnamed)
            }
            assertEquals(null, failure)
            assertEquals("both requests reached the live server", 2, fake.requestCount)
        } finally {
            fake.shutdown()
        }

        assertTrue("the named request is not written", fixtureFile("ping", "selftest-named").isFile)
        assertEquals("only the named request is written", 1, temp.root.walkTopDown().count { it.isFile })
        assertFalse("an unnamed request left an ok fixture", fixtureFile("getArtist", "ok").exists())
    }

    @Test
    fun theImageDigestAndTheFixtureFolderComeFromTheRepository() {
        val digest = LiveRoute.imageDigest(sut.name)

        assertNotNull("no pinned digest for ${sut.name}", digest)
        assertTrue(Regex("sha256:[0-9a-f]{64}").matches(digest!!))
        val nextcloud = ServerUnderTest.parse("nextcloud", "http://127.0.0.1:4605", null)
        assertEquals("nextcloud-music", LiveRoute.fixtureFolderName(nextcloud))
    }

    // ---- what the fake live server shows -----------------------------------------------------------------------

    @Test
    fun aBinaryAnswerPassesUnchangedAndIsRecordedAsADigestNotAsBytes() {
        val bytes = ByteArray(300_000) { (it * 31 + it / 251).toByte() }
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "image/jpeg").body(Buffer().write(bytes)).build() }
        try {
            val route = recordingRoute(addressOf(fake))
            val failure = runRoute(route) {
                route.scenario("getCoverArt", "selftest-binary", expected = "a JPEG")
                val answer = route.get("getCoverArt", listOf("id" to "al-1", "size" to "300"))
                assertEquals(200, answer.status)
                assertEquals("image/jpeg", answer.contentType)
                assertTrue("the bytes changed on the way", bytes.contentEquals(answer.bytes))
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }

        val file = fixtureFile("getCoverArt", "selftest-binary")
        assertTrue("no fixture for the binary answer", file.isFile)
        val text = file.readText()
        assertTrue("the digest is not in the fixture", text.contains(sha256(bytes)))
        assertTrue("the length is not in the fixture", text.contains("300000"))
        assertTrue("the fixture holds the bytes (${file.length()} bytes)", file.length() < 5_000)
    }

    @Test
    fun aRequestThatTakesLongerThanTenSecondsIsNotCutByTheRoute() {
        val fake = fakeLive {
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                .headersDelay(12, TimeUnit.SECONDS)
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
        }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                val answer = route.get("startScan", listOf("f" to "json"))
                assertEquals(200, answer.status)
                assertTrue(answer.body.contains("\"ok\""))
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun aServerThatClosesEveryConnectionDoesNotBreakTheRoute() {
        // FU-51: a pooled connection that the server closed must never be reused for the next forward.
        val fake = fakeLive {
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                .socketPolicy(SocketPolicy.DisconnectAtEnd)
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
        }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                repeat(40) { assertEquals("request $it", 200, route.get("ping", listOf("f" to "json")).status) }
                route.recorder.assertNoProblems()
            }
            assertEquals(null, failure)
            assertEquals(40, fake.requestCount)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun theForwardingClientKeepsNoIdleConnectionRetriesOnceAndHasLiveTimeouts() {
        val client = LiveRoute.forwardingClient()

        assertTrue(client.retryOnConnectionFailure)
        assertFalse(client.followRedirects)
        assertEquals(10_000, client.connectTimeoutMillis)
        assertEquals(120_000, client.readTimeoutMillis)
        assertEquals("no call timeout", 0, client.callTimeoutMillis)
        assertEquals(listOf(okhttp3.Protocol.HTTP_1_1), client.protocols)
        assertEquals("no idle connection is kept", 0, client.connectionPool.connectionCount())
    }

    @Test
    fun aProblemOfTheRecorderFailsTheCaseThatOtherwisePassed() {
        // Nothing listens at port 1: the live server cannot be reached, the client sees 502 and the recorder keeps the problem.
        val route = LiveRoute(sut, liveBaseUrl = "http://127.0.0.1:1", recording = false, withLedger = false)

        val failure = runRoute(route) {
            assertEquals(502, route.get("ping", listOf("f" to "json")).status)
        }

        assertNotNull("the case passed although the recorder had a problem", failure)
        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("problem"))
    }

    @Test
    fun aFailureOfTheCaseIsNotHiddenByTheRecorderCheck() {
        val route = LiveRoute(sut, liveBaseUrl = "http://127.0.0.1:1", recording = false, withLedger = false)

        val failure = runRoute(route) {
            route.get("ping", listOf("f" to "json"))
            fail("the case's own failure")
        }

        assertTrue(failure is AssertionError)
        assertEquals("the case's own failure", failure!!.message)
    }

    // ---- fault injection (INTEG-027: off by default, named when on) ---------------------------------------------

    private val okEnvelope = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

    @Test
    fun refusedConnectionsReachNothingAndTheRouteListensAgainOnTheSamePort() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                assertEquals(200, route.get("ping", listOf("f" to "json")).status)
                route.refuseConnections()
                val refused = try {
                    route.get("ping", listOf("f" to "json"))
                    null
                } catch (e: java.io.IOException) {
                    e
                }
                assertNotNull("a request was answered while connections were refused", refused)
                assertEquals("nothing reached the live server", 1, fake.requestCount)
                route.acceptConnections()
                assertEquals(200, route.get("ping", listOf("f" to "json")).status)
                assertEquals("both answered requests are counted, the refused one is not", 2, route.requestCount)
                assertEquals(2, route.takeRequests().size)
            }
            assertEquals(null, failure)
            assertEquals(2, fake.requestCount)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun aReplacedAnswerIsForwardedToTheLiveServerAndTheClientGetsAGatewayErrorWithoutAnEnvelope() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                route.replaceAnswers(setOf("createInternetRadioStation"), times = 1)
                val other = route.get("ping", listOf("f" to "json"))
                assertEquals("another operation is not touched", 200, other.status)
                val lost = route.get("createInternetRadioStation", listOf("f" to "json"))
                assertEquals(504, lost.status)
                assertFalse("the replacement holds no Subsonic envelope", lost.body.contains("subsonic-response"))
                assertEquals("the live server applied it", 2, fake.requestCount)
                assertEquals(1, route.replacedAnswers)
                val again = route.get("createInternetRadioStation", listOf("f" to "json"))
                assertEquals("only the first one was replaced", 200, again.status)
                assertEquals(1, route.replacedAnswers)
                route.clearFaults()
                route.recorder.assertNoProblems()
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun withoutAFaultTheRouteReplacesNothing() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                repeat(3) { assertEquals(200, route.get("createInternetRadioStation", listOf("f" to "json")).status) }
                assertEquals(0, route.replacedAnswers)
                assertEquals(3, route.requestCount)
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun aHeldAnswerIsForwardedAtOnceAndReachesTheClientOnlyAfterTheRelease() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                route.holdAnswers(setOf("createInternetRadioStation"))
                val status = java.util.concurrent.atomic.AtomicInteger(-1)
                val caller = Thread { status.set(route.get("createInternetRadioStation", listOf("f" to "json")).status) }
                caller.start()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (route.heldAnswers < 1 && System.nanoTime() < deadline) Thread.sleep(10)
                assertEquals("the answer is being held", 1, route.heldAnswers)
                assertEquals("the live server already got the request", 1, fake.requestCount)
                assertEquals("another operation is not held", 200, route.get("ping", listOf("f" to "json")).status)
                assertEquals("the client has no answer yet", -1, status.get())
                route.releaseAnswers()
                caller.join(10_000)
                assertEquals("the client got the live answer after the release", 200, status.get())
                assertEquals("a request after the release is not held", 200, route.get("createInternetRadioStation", listOf("f" to "json")).status)
                assertEquals("the count of held answers is kept", 1, route.heldAnswers)
                route.clearFaults()
                route.recorder.assertNoProblems()
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun clearingTheFaultsAlsoReleasesAHeldAnswer() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                route.holdAnswers(setOf("createInternetRadioStation"))
                val status = java.util.concurrent.atomic.AtomicInteger(-1)
                val caller = Thread { status.set(route.get("createInternetRadioStation", listOf("f" to "json")).status) }
                caller.start()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (route.heldAnswers < 1 && System.nanoTime() < deadline) Thread.sleep(10)
                route.clearFaults()
                caller.join(10_000)
                assertEquals(200, status.get())
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun anInjectedAnswerIsGivenInsteadOfTheLiveOneAndTheLiveServerNeverSeesTheRequest() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                route.answerWith(setOf("getInternetRadioStations"), 404, "text/plain", "404 page not found")
                val other = route.get("ping", listOf("f" to "json"))
                assertEquals("another operation is forwarded", 200, other.status)
                assertEquals(1, fake.requestCount)
                repeat(2) {
                    val injected = route.get("getInternetRadioStations", listOf("f" to "json"))
                    assertEquals(404, injected.status)
                    assertEquals("text/plain", injected.contentType?.substringBefore(';'))
                    assertEquals("404 page not found", injected.body)
                }
                assertEquals("the live server saw only the ping", 1, fake.requestCount)
                assertEquals("the route counts what reached it", 3, route.requestCount)
                assertEquals(2, route.injectedAnswers)
                assertEquals("the other fault counters are untouched", 0, route.replacedAnswers)
                route.recorder.assertNoProblems()
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun anInjectedAnswerWithoutABodyOrAContentTypeHasNeitherAndOnlyTheGivenNumberOfThemIsGiven() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                route.answerWith(setOf("getInternetRadioStations"), 501, null, "", times = 1)
                val injected = route.get("getInternetRadioStations", listOf("f" to "json"))
                assertEquals(501, injected.status)
                assertEquals("no body", 0, injected.bytes.size)
                assertEquals("no content type", null, injected.contentType)
                assertEquals("nothing reached the live server", 0, fake.requestCount)
                val next = route.get("getInternetRadioStations", listOf("f" to "json"))
                assertEquals("after the given number the live answer is used", 200, next.status)
                assertEquals(1, fake.requestCount)
                assertEquals(1, route.injectedAnswers)
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun anInjectedJsonErrorIsReadByTheClientAndClearingTheFaultsRestoresForwarding() {
        val fake = fakeLive { MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okEnvelope).build() }
        try {
            val route = LiveRoute(sut, liveBaseUrl = addressOf(fake), recording = false, withLedger = false)
            val failure = runRoute(route) {
                val body = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Error creating response."}}}"""
                route.answerWith(setOf("getInternetRadioStations"), 200, "application/json", body)
                val injected = route.get("getInternetRadioStations", listOf("f" to "json"))
                assertEquals(200, injected.status)
                assertEquals(body, injected.body)
                route.clearFaults()
                assertEquals("forwarded again", okEnvelope, route.get("getInternetRadioStations", listOf("f" to "json")).body)
                assertEquals("the count of injected answers is kept", 1, route.injectedAnswers)
                assertEquals(1, fake.requestCount)
            }
            assertEquals(null, failure)
        } finally {
            fake.shutdown()
        }
    }
}
