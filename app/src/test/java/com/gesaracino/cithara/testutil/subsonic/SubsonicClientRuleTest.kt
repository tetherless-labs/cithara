package com.gesaracino.cithara.testutil.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger

/**
 * TEST-002: [SubsonicClientRule].
 *
 * Nothing here prints or asserts a credential, and no message holds a request line (it carries the
 * query): a request is only checked for the shape of its query parameters.
 *
 * The tests of the tear-down evaluate a second rule by hand, inside the test, so the state can be
 * looked at after it ran; the rule of the class is active around them and restores the state they
 * leave.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class SubsonicClientRuleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private val preferences get() = App.getInstance().preferences

    private fun enqueueJson(body: String = OK_PING, cacheable: Boolean = false) {
        val response = MockResponse.Builder()
            .addHeader("Content-Type", "application/json")
        if (cacheable) response.addHeader("Cache-Control", "max-age=3600")
        mock.enqueue(response.body(body).build())
    }

    private fun takeRequest(): RecordedRequest {
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    private fun ping(client: Subsonic) = client.systemClient.ping().execute()

    /** A read the HTTP cache may keep and answer; a ping is a live check and is never stored. */
    private fun storedRead(client: Subsonic) = client.browsingClient.getMusicFolders().execute()

    private fun assertIsLegacyQuery(request: RecordedRequest) {
        val query = request.requestUrl!!
        assertEquals(setOf("u", "v", "c", "f", "p"), query.queryParameterNames)
        assertFalse("p is empty", query.queryParameter("p").isNullOrEmpty())
    }

    private fun assertIsTokenQuery(request: RecordedRequest) {
        val query = request.requestUrl!!
        assertEquals(setOf("u", "v", "c", "f", "t", "s"), query.queryParameterNames)
        assertTrue("t is not a 32-digit hex token", Regex("[0-9a-f]{32}").matches(query.queryParameter("t").orEmpty()))
        assertFalse("s is empty", query.queryParameter("s").isNullOrEmpty())
    }

    private fun staticClient(): Subsonic? =
        App::class.java.getDeclaredField("subsonic").apply { isAccessible = true }.get(null) as Subsonic?

    private fun ruleKeysInPreferences(): Set<String> =
        preferences.all.keys.intersect(SubsonicClientRule.PREFERENCE_KEYS.toSet())

    private fun SubsonicClientRule.runIn(body: () -> Unit) {
        apply(object : Statement() {
            override fun evaluate() = body()
        }, Description.EMPTY).evaluate()
    }

    // ---- Client built for a Server, active server untouched ----

    @Test
    fun clientModePingReachesTheMockServerWithTokenAuthentication() {
        enqueueJson()

        val response = ping(subsonic.client())

        assertIsTokenQuery(takeRequest())
        assertEquals(ResponseStatus.OK, response.body()!!.subsonicResponse.status)
    }

    @Test
    fun clientModeLegacyPingSendsPAndNeitherTNorS() {
        enqueueJson()

        ping(subsonic.client(lowSecurity = true))

        assertIsLegacyQuery(takeRequest())
    }

    @Test
    fun theLowSecurityOptionOfTheRuleSetsTheDefaultOfClient() {
        val legacy = SubsonicClientRule.forMockServer(mock, lowSecurity = true)
        legacy.runIn {
            enqueueJson()
            ping(legacy.client())
            assertIsLegacyQuery(takeRequest())
        }
    }

    @Test
    fun clientModeLeavesTheActiveServerAlone() {
        val staticBefore = staticClient()
        enqueueJson()

        ping(subsonic.client())
        takeRequest()

        assertTrue("client mode wrote preferences", ruleKeysInPreferences().isEmpty())
        assertSame("client mode changed the static client", staticBefore, staticClient())
    }

    @Test
    fun theOptionsOfTheRuleReachTheServerOfTheClient() {
        val rule = SubsonicClientRule.forMockServer(
            mock, user = "other-user", serverId = "other-id",
        )
        rule.runIn {
            enqueueJson()
            ping(rule.client())
            assertEquals("other-user", takeRequest().requestUrl!!.queryParameter("u"))

            val server = rule.server()
            assertEquals("other-id", server.serverId)
            assertEquals("http://127.0.0.1:${mock.port}", server.address)
        }
    }

    @Test
    fun forUrlTakesAFixedAddress() {
        val rule = SubsonicClientRule.forUrl("http://127.0.0.1:${mock.port}")
        rule.runIn {
            enqueueJson()
            ping(rule.client())
            takeRequest()
        }
    }

    // ---- Signed-in mode ----

    @Test
    fun signedInPingReachesTheMockServerWithTokenAuthentication() {
        enqueueJson()

        val client = subsonic.signIn()
        val response = ping(client)

        assertIsTokenQuery(takeRequest())
        assertEquals(ResponseStatus.OK, response.body()!!.subsonicResponse.status)
        assertSame("the static client is not the signed-in one", client, App.getSubsonicClientInstance(false))
    }

    @Test
    fun signedInLegacyPingSendsPAndNeitherTNorS() {
        enqueueJson()

        ping(subsonic.signIn(lowSecurity = true))

        assertIsLegacyQuery(takeRequest())
    }

    @Test
    fun signInWritesThePreferencesOfASignedInServer() {
        val rule = SubsonicClientRule.forMockServer(mock)
        rule.runIn {
            rule.signIn()

            val address = "http://127.0.0.1:${mock.port}"
            assertEquals(rule.serverId, Preferences.getServerId())
            assertEquals(address, Preferences.getServer())
            assertEquals(rule.user, Preferences.getUser())
            assertFalse(Preferences.isLowScurity())
            assertFalse("no password", Preferences.getPassword().isNullOrEmpty())
            // App.refreshSubsonicClient() stores the token and salt of the token authentication.
            assertFalse("no token", Preferences.getToken().isNullOrEmpty())
            assertFalse("no salt", Preferences.getSalt().isNullOrEmpty())
            assertNull(Preferences.getClientCert())
            assertNull(Preferences.getCustomHeaders())
        }
    }

    @Test
    fun signInWritesNoKeyThatTheRuleDoesNotRestore() {
        val before = preferences.all.keys.toSet()
        val rule = SubsonicClientRule.forMockServer(mock)
        rule.runIn {
            rule.signIn(lowSecurity = true)
            rule.signIn(lowSecurity = false)

            val written = preferences.all.keys - before
            assertTrue("written but not restored: $written", SubsonicClientRule.PREFERENCE_KEYS.containsAll(written))
            assertFalse("sign-in wrote nothing", written.isEmpty())
        }
    }

    @Test
    fun aMediaUrlBuiltInSignedInModeUsesTheBaseUrlAndTheUser() {
        subsonic.signIn()

        val uri = MusicUtil.getStreamUri("song-1")

        assertEquals("127.0.0.1", uri.host)
        assertEquals(mock.port, uri.port)
        assertEquals(listOf("rest", "stream"), uri.pathSegments)
        assertEquals(subsonic.user, uri.getQueryParameter("u"))
        assertEquals("song-1", uri.getQueryParameter("id"))
        assertTrue("no t", !uri.getQueryParameter("t").isNullOrEmpty())
        assertTrue("no s", !uri.getQueryParameter("s").isNullOrEmpty())
        assertNull("p in token mode", uri.getQueryParameter("p"))
    }

    @Test
    fun aLegacyMediaUrlCarriesThePassword() {
        subsonic.signIn(lowSecurity = true)

        val uri = MusicUtil.getStreamUri("song-1")

        assertEquals(mock.port, uri.port)
        assertEquals(subsonic.user, uri.getQueryParameter("u"))
        assertTrue("no p", !uri.getQueryParameter("p").isNullOrEmpty())
        assertNull("t in Legacy mode", uri.getQueryParameter("t"))
    }

    @Test
    fun aSignedInRequestFeedsTheReachabilityOfTheActiveServer() {
        enqueueJson()

        ping(subsonic.signIn())
        takeRequest()

        assertEquals(Reachability.REACHABLE, NetworkGraph.serverReachability.state.value)
    }

    // ---- Independence of two tests ----

    @Test
    fun firstOfTwoIndependentTests() = assertThisTestStartsClean()

    @Test
    fun secondOfTwoIndependentTests() = assertThisTestStartsClean()

    private fun assertThisTestStartsClean() {
        // Whichever runs second finds the client of the other one in the set.
        val client = subsonic.client()
        synchronized(clientsOfEarlierTests) {
            assertTrue("a client of an earlier test was handed out again", clientsOfEarlierTests.none { it === client })
            clientsOfEarlierTests += client
        }
        assertNotSame(subsonic.client(), client)
        assertTrue("the cache is not empty", context.cacheDir.listFiles().isNullOrEmpty())
        assertTrue("preferences of an earlier test", ruleKeysInPreferences().isEmpty())
        assertNull("a static client of an earlier test", staticClient()?.takeIf { it.url.contains("127.0.0.1") })

        enqueueJson(cacheable = true)
        storedRead(subsonic.client(lowSecurity = true))
        takeRequest()
        assertFalse("the read left nothing in the cache", context.cacheDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun theCacheIsEmptiedBetweenTwoRuns() {
        // Same URL both times: Legacy authentication has no random salt.
        val first = SubsonicClientRule.forMockServer(mock, lowSecurity = true)
        first.runIn {
            enqueueJson(cacheable = true)
            val client = first.client()
            storedRead(client)
            storedRead(client)
            assertEquals("the second read was not served from the cache (the check proves nothing)", 1, mock.requestCount)
        }
        assertTrue("the cache holds files after tear-down", context.cacheDir.listFiles().isNullOrEmpty())

        val second = SubsonicClientRule.forMockServer(mock, lowSecurity = true)
        second.runIn {
            enqueueJson(cacheable = true)
            storedRead(second.client())
            assertEquals("the second run was served from the cache of the first", 2, mock.requestCount)
        }
    }

    // ---- Tear-down ----

    @Test
    fun afterTearDownThePreferencesAreBackAndTheStaticClientNoLongerPointsAtTheMock() {
        assertTrue(ruleKeysInPreferences().isEmpty())
        val staticBefore = staticClient()
        val rule = SubsonicClientRule.forMockServer(mock)

        rule.runIn {
            enqueueJson()
            ping(rule.signIn())
            takeRequest()
            assertTrue(ruleKeysInPreferences().isNotEmpty())
            assertTrue(App.getSubsonicClientInstance(false).url.contains("127.0.0.1:${mock.port}"))
        }

        assertTrue("keys left: ${ruleKeysInPreferences()}", ruleKeysInPreferences().isEmpty())
        assertNull(Preferences.getServerId())
        assertNull(Preferences.getServer())
        assertNull(Preferences.getUser())
        assertFalse(Preferences.isLowScurity())
        assertSame(staticBefore, staticClient())
        assertFalse(
            "the static client still points at the mock",
            App.getSubsonicClientInstance(false).url.contains("127.0.0.1:${mock.port}"),
        )
    }

    @Test
    fun tearDownPutsBackTheValuesThatWereThereBefore() {
        Preferences.setServerId("earlier-id")
        Preferences.setServer("http://earlier.invalid")
        Preferences.setUser("earlier-user")
        Preferences.setLowSecurity(true)
        val rule = SubsonicClientRule.forMockServer(mock)

        rule.runIn {
            rule.signIn()
            assertEquals(rule.serverId, Preferences.getServerId())
        }

        assertEquals("earlier-id", Preferences.getServerId())
        assertEquals("http://earlier.invalid", Preferences.getServer())
        assertEquals("earlier-user", Preferences.getUser())
        assertTrue(Preferences.isLowScurity())
        assertNull(Preferences.getPassword())
        assertNull(Preferences.getToken())
        assertNull(Preferences.getSalt())
    }

    @Test
    fun tearDownResetsTheReachabilityAndTheTimeOfTheLastAnswer() {
        val rule = SubsonicClientRule.forMockServer(mock)

        rule.runIn {
            enqueueJson()
            ping(rule.signIn())
            takeRequest()
            assertEquals(Reachability.REACHABLE, NetworkGraph.serverReachability.state.value)
            assertNotNull(NetworkGraph.serverReachability.lastReachedAtMillis)
        }

        assertEquals(Reachability.UNKNOWN, NetworkGraph.serverReachability.state.value)
        assertNull(NetworkGraph.serverReachability.lastReachedAtMillis)
    }

    @Test
    fun tearDownSwitchesTheServerLogBackOff() {
        assertFalse(Preferences.isServerLogEnabled())
        val rule = SubsonicClientRule.forMockServer(mock)

        rule.runIn {
            rule.signIn()
            preferences.edit().putBoolean(Preferences.SERVER_LOG_ENABLED, true).commit()
            assertTrue(Preferences.isServerLogEnabled())
        }

        assertFalse(Preferences.isServerLogEnabled())
    }

    @Test
    fun tearDownRestoresTheLoggerAndTheConnectivity() {
        // Held by a field: java.util.logging keeps loggers weakly.
        val okHttpLog = Logger.getLogger(OkHttpClient::class.java.name)
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val offline = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, offline)
        okHttpLog.level = Level.WARNING
        val rule = SubsonicClientRule.forMockServer(mock)

        rule.runIn {
            assertEquals(Level.OFF, okHttpLog.level)
            val inside = manager.getNetworkCapabilities(manager.activeNetwork)!!
            assertTrue(inside.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            assertTrue(inside.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        }

        assertEquals(Level.WARNING, okHttpLog.level)
        val after = manager.getNetworkCapabilities(manager.activeNetwork)!!
        assertFalse(after.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertTrue(after.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
    }

    @Test
    fun aFailingTestStillGetsItsStateRestored() {
        val rule = SubsonicClientRule.forMockServer(mock)

        try {
            rule.runIn {
                rule.signIn()
                throw IllegalStateException("the test failed")
            }
            fail("the failure was swallowed")
        } catch (e: IllegalStateException) {
            assertEquals("the test failed", e.message)
        }

        assertTrue(ruleKeysInPreferences().isEmpty())
        assertTrue(context.cacheDir.listFiles().isNullOrEmpty())
    }

    private companion object {
        // Test classes run in one JVM: the clients stay in this set for the whole class.
        val clientsOfEarlierTests = mutableListOf<Subsonic>()

        const val OK_PING =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"rule-test","openSubsonic":true}}"""
    }
}
