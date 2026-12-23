package com.gesaracino.cithara.subsonic.auth

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SystemServerConnectionChecker
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AUTH-003 with the real client and a mock server that replays the fixtures of Nextcloud Music (token
 * sign-in answers error 41) and Navidrome (token sign-in works): what is sent, how many requests, what is
 * saved, and what the callbacks of the screens receive.
 *
 * A mock server has no TLS, so where the address has to count as HTTPS the repository is built with that
 * answer (`SystemRepository(secureAddress, ...)`); `SignInNegotiator.isSecure` itself is tested in
 * `SignInNegotiatorTest`. The password is a test value; no message holds it, its hex or a request line.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@SpecRequirement("OS-AUTH-001", "OS-AUTH-002", "OS-AUTH-004", "SUB-AUTH-001", "SUB-AUTH-004")
class SignInNegotiationContractTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = PASSWORD, serverId = SERVER_ID)

    // The offline-mode state is process-wide: each test states it (online, server not known to be down) and puts it back.
    private val offlineMode = OfflineModeState()

    private val nextcloudTokenRefused = FixtureLoader.load("nextcloud-music", "3.3.1", "ping", "token-refused")
    private val nextcloudPasswordOk = FixtureLoader.load("nextcloud-music", "3.3.1", "ping", "password-ok")
    private val navidromeOk = FixtureLoader.load("navidrome", "0.64.2", "ping", "ok")
    private val navidromeWrongPassword = FixtureLoader.load("navidrome", "0.64.2", "ping", "wrong-password")

    /** The saved servers that a sign-in asked to be marked as using the password method. */
    private val remembered = CopyOnWriteArrayList<String>()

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

    /** Answers from [fixtures]; a request with a token gets [withToken], one without gets [withoutToken]. */
    private fun serve(withToken: Fixture, withoutToken: Fixture? = null): FixtureDispatcher {
        val dispatcher = FixtureDispatcher(listOfNotNull(withToken, withoutToken))
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val hasToken = request.requestUrl?.queryParameter("t") != null
                val chosen = if (hasToken) withToken else withoutToken ?: withToken
                dispatcher.select("ping", chosen.metadata.scenario)
                return dispatcher.dispatch(request)
            }
        }
        return dispatcher
    }

    private fun nextcloud() = serve(nextcloudTokenRefused, nextcloudPasswordOk)

    /** Records every call of the callbacks a screen gets, and lets the test wait for the first one. */
    private open class Recorder : SystemCallback {
        val events = CopyOnWriteArrayList<String>()
        var type: String? = null
        var version: String? = null
        var failure: Exception? = null
        private val done = CountDownLatch(1)

        override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
            type = serverType
            version = serverVersion
            events += "success"
            done.countDown()
        }

        override fun onNetworkFailure(exception: Exception) {
            failure = exception
            events += "network"
            done.countDown()
        }

        override fun onError(exception: Exception) {
            failure = exception
            events += "error"
            done.countDown()
        }

        fun await(): List<String> {
            assertTrue("no answer reached the callback", done.await(10, TimeUnit.SECONDS))
            return events.toList()
        }
    }

    private class ConsentRecorder : Recorder(), PasswordConsentListener {
        override fun onPasswordConsentNeeded(refusal: Exception) {
            failure = refusal
            events += "consent"
            consent.countDown()
        }

        private val consent = CountDownLatch(1)

        fun awaitConsent(): List<String> {
            assertTrue("the consent was not asked", consent.await(10, TimeUnit.SECONDS))
            return events.toList()
        }
    }

    private fun repository(secure: Boolean) = SystemRepository({ secure }, { remembered += it })

    private fun requests(): List<RecordedRequest> = List(mock.requestCount) {
        mock.takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("a request was counted but not recorded")
    }

    /** `p` decodes, from `enc:` and hex pairs, to the test password. */
    private fun assertEncodedPassword(request: RecordedRequest) {
        val p = request.requestUrl!!.queryParameter("p")
        assertNotNull("p is not sent", p)
        assertTrue("p is not enc: followed by lower-case hex pairs", Regex("enc:([0-9a-f]{2})*").matches(p!!))
        val hex = p.removePrefix("enc:")
        val bytes = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        assertTrue("p does not decode to the password", PASSWORD == String(bytes, Charsets.UTF_8))
    }

    // ---- Nextcloud Music over HTTPS: the default sign-in ends signed in with the password ----

    @Test
    fun nextcloudMusicOverHttpsEndsSignedInWithTheEncodedPasswordAndSavesTheMethod() {
        val dispatcher = nextcloud()
        subsonic.signIn(lowSecurity = false)
        val callback = Recorder()

        repository(secure = true).checkUserCredential(callback)

        assertEquals(listOf("success"), callback.await())
        val sent = requests()
        assertEquals("a token ping, then one with the password", 2, sent.size)
        RequestAssertions.of(sent[0]).matchesFixture(nextcloudTokenRefused).tokenCredentials(subsonic.user, PASSWORD)
        RequestAssertions.of(sent[1]).matchesFixture(nextcloudPasswordOk).passwordCredentials(subsonic.user)
        assertEncodedPassword(sent[1])
        assertEquals(listOf(nextcloudTokenRefused.id, nextcloudPasswordOk.id), dispatcher.served)

        // low_security true: the preferences, and the server row through the existing write path.
        assertTrue(Preferences.isLowScurity())
        assertEquals(listOf(SERVER_ID), remembered.toList())
        // The stored password is what the user typed, never the wire form, and no stale token is left to win over it.
        assertEquals(PASSWORD, Preferences.getPassword())
        assertNull(Preferences.getToken())
        assertNull(Preferences.getSalt())
        val client = App.getSubsonicClientInstance(false)
        assertNotNull("the client does not use the password", client.params["p"])
        assertNull("the client still holds a token", client.params["t"])
        assertEquals("nextcloud music", callback.type)
        assertEquals("3.3.1", callback.version)
    }

    @Test
    fun theNextSignInOfASavedLegacyServerIsOneRequestWithThePassword() {
        nextcloud()
        subsonic.signIn(lowSecurity = true)
        val callback = Recorder()

        repository(secure = true).checkUserCredential(callback)

        assertEquals(listOf("success"), callback.await())
        val sent = requests()
        assertEquals(1, sent.size)
        RequestAssertions.of(sent.single()).matchesFixture(nextcloudPasswordOk).passwordCredentials(subsonic.user)
        assertTrue("nothing changed, nothing is saved again", remembered.isEmpty())
    }

    // ---- Nextcloud Music over plain HTTP: ask first ----

    @Test
    fun nextcloudMusicOverPlainHttpAsksFirstAndTheOnlyRequestHasNoPassword() {
        nextcloud()
        subsonic.signIn(lowSecurity = false)
        val callback = ConsentRecorder()

        repository(secure = false).checkUserCredential(callback)

        assertEquals(listOf("consent"), callback.awaitConsent())
        val sent = requests()
        assertEquals("the password must not be sent before the user agrees", 1, sent.size)
        RequestAssertions.of(sent.single()).matchesFixture(nextcloudTokenRefused).tokenCredentials(subsonic.user, PASSWORD)
        assertTrue((callback.failure as SubsonicApiException).isMethodRefused)
        assertFalse("nothing is saved before the user agrees", Preferences.isLowScurity())
        assertTrue(remembered.isEmpty())
    }

    @Test
    fun aScreenThatCannotAskGetsTheRefusalAsTheErrorItAlwaysGot() {
        nextcloud()
        subsonic.signIn(lowSecurity = false)
        val callback = Recorder()

        repository(secure = false).checkUserCredential(callback)

        assertEquals(listOf("error"), callback.await())
        assertEquals(1, requests().size)
        assertEquals(ServerStatus.MethodRefused, ServerStatus.fromError(callback.failure!!))
    }

    @Test
    fun afterTheUserAgreesTheOnlyRequestCarriesThePasswordAndTheMethodIsSaved() {
        nextcloud()
        subsonic.signIn(lowSecurity = false)
        val callback = Recorder()

        repository(secure = false).checkUserCredentialWithPassword(callback)

        assertEquals(listOf("success"), callback.await())
        val sent = requests()
        assertEquals("the token is not tried again", 1, sent.size)
        RequestAssertions.of(sent.single()).matchesFixture(nextcloudPasswordOk).passwordCredentials(subsonic.user)
        assertEncodedPassword(sent.single())
        assertTrue(Preferences.isLowScurity())
        assertEquals(PASSWORD, Preferences.getPassword())
        assertEquals(listOf(SERVER_ID), remembered.toList())
    }

    // ---- Navidrome: the token path is what it was ----

    @Test
    fun navidromeSignsInWithTheTokenInOneRequestAndSavesNothing() {
        val dispatcher = serve(navidromeOk)
        subsonic.signIn(lowSecurity = false)
        val callback = Recorder()

        repository(secure = true).checkUserCredential(callback)

        assertEquals(listOf("success"), callback.await())
        val sent = requests()
        assertEquals("one request only", 1, sent.size)
        RequestAssertions.of(sent.single()).matchesFixture(navidromeOk).tokenCredentials(subsonic.user, PASSWORD)
        assertEquals(listOf(navidromeOk.id), dispatcher.served)
        assertFalse(Preferences.isLowScurity())
        assertTrue(remembered.isEmpty())
        assertEquals("navidrome", callback.type)
        assertEquals("0.64.2 (0000000)", callback.version)
    }

    @Test
    fun error40IsNotRetriedOverHttpsAndReachesTheCallbackAsWrongCredentials() {
        serve(navidromeWrongPassword)
        subsonic.signIn(lowSecurity = false)
        val callback = Recorder()

        repository(secure = true).checkUserCredential(callback)

        assertEquals(listOf("error"), callback.await())
        assertEquals("a wrong password is not retried", 1, requests().size)
        assertEquals(ServerStatus.WrongCredentials(), ServerStatus.fromError(callback.failure!!))
        assertFalse(Preferences.isLowScurity())
        assertTrue(remembered.isEmpty())
    }

    @Test
    fun noAnswerIsNotRetriedAndReachesTheCallbackAsANetworkFailure() {
        subsonic.signIn(lowSecurity = false)
        mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
        val callback = Recorder()

        repository(secure = true).checkUserCredential(callback)

        assertEquals(listOf("network"), callback.await())
        assertEquals(1, mock.requestCount)
        assertFalse(Preferences.isLowScurity())
    }

    @Test
    fun anHttpErrorIsNotRetriedAndKeepsItsStatusAsTheMessage() {
        subsonic.signIn(lowSecurity = false)
        mock.enqueue(MockResponse.Builder().code(500).body("down").build())
        val callback = Recorder()

        repository(secure = true).checkUserCredential(callback)

        assertEquals(listOf("error"), callback.await())
        assertEquals(1, mock.requestCount)
        assertEquals("500", callback.failure!!.message)
    }

    // ---- the status check of a server that is not signed in ----

    private fun server(lowSecurity: Boolean = false) = subsonic.server(lowSecurity)

    private fun check(server: Server): ServerStatus {
        val answered = CountDownLatch(1)
        var status: ServerStatus? = null
        SystemServerConnectionChecker().check(server) {
            status = it
            answered.countDown()
        }
        assertTrue("the check did not answer", answered.await(10, TimeUnit.SECONDS))
        return status!!
    }

    @Test
    fun theCheckOfNavidromeIsOneTokenRequestAndOnline() {
        serve(navidromeOk)

        val status = check(server())

        assertEquals(ServerStatus.Online("Navidrome 0.64.2"), status)
        assertEquals(1, requests().size)
    }

    @Test
    fun theCheckOfNextcloudMusicOverPlainHttpSendsNoPasswordAndSaysTheMethodIsRefused() {
        nextcloud()

        val status = check(server())

        assertEquals(ServerStatus.MethodRefused, status)
        val sent = requests()
        assertEquals(1, sent.size)
        assertNull("the password must not be sent in a check over HTTP", sent.single().requestUrl!!.queryParameter("p"))
    }

    @Test
    fun theCheckOfNextcloudMusicOverHttpsFindsItOnlineWithThePasswordAndChangesNothing() {
        nextcloud()
        val answered = CountDownLatch(1)
        var found: String? = null
        val callback = object : SystemCallback {
            override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
                found = "$serverType $serverVersion"
                answered.countDown()
            }

            override fun onError(exception: Exception) {
                answered.countDown()
            }
        }
        val server = server()

        repository(secure = true).checkUserCredential(
            { method -> App.getSubsonicClientInstance(server.copy(isLowSecurity = method == SignInMethod.PASSWORD)) },
            server.address,
            SignInMethod.TOKEN,
            callback,
        )

        assertTrue(answered.await(10, TimeUnit.SECONDS))
        assertEquals("nextcloud music 3.3.1", found)
        val sent = requests()
        assertEquals(2, sent.size)
        assertEncodedPassword(sent[1])
        assertTrue("a check saves nothing", remembered.isEmpty())
        assertFalse(Preferences.isLowScurity())
    }

    // ---- the saved method reaches the server row ----

    @Test
    fun theServerRowKeepsEverythingButTheFlag() {
        val db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        try {
            val dao = db.serverDao()
            val row = Server(
                serverId = SERVER_ID, serverName = "Music", username = "user", password = PASSWORD,
                address = "https://music.example.org", timestamp = 7L,
                isLowSecurity = false, clientCert = "cert", customHeaders = "X-A: b",
            )
            dao.insert(row)

            ServerRepository.RememberPasswordMethodThreadSafe(dao, SERVER_ID).run()

            assertEquals(row.copy(isLowSecurity = true), dao.getById(SERVER_ID))
            // A second time, and another server that does not exist, change nothing.
            ServerRepository.RememberPasswordMethodThreadSafe(dao, SERVER_ID).run()
            ServerRepository.RememberPasswordMethodThreadSafe(dao, "no-such-server").run()
            assertEquals(row.copy(isLowSecurity = true), dao.getById(SERVER_ID))
            assertNull(dao.getById("no-such-server"))
        } finally {
            db.close()
        }
    }

    private companion object {
        // Test values, not credentials. It holds a space, '&', '#' and a letter outside ASCII.
        const val PASSWORD = "pä ss&#1"
        const val SERVER_ID = "rule-server"
    }
}
