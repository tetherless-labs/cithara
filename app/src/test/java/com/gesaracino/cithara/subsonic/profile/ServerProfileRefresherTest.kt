@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * ARCH-004 (OS-EXT-001, OS-EXT-002, SUB-REQ-003, F-08, F-22). The server profile is refreshed from
 * network answers on every change of the active server.
 *
 * The first group drives [ServerProfileRefresher] with fakes: the active-server flow is a
 * `MutableStateFlow` that the test owns (FU-19: Robolectric keeps `ActiveServer` bound to the
 * first test's preferences, so no test here reads the real one), the server rows come from a map,
 * the answers from a fake fetcher, and time is the test scheduler's. The second group drives the
 * real [NetworkProfileFetcher] (the production client stack) against a MockWebServer through
 * [SubsonicClientRule], with spec-shaped fixtures.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ServerProfileRefresherTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() = mock.start(InetAddress.getByName("127.0.0.1"), 0)

    @After
    fun stopServer() = mock.shutdown()

    // ---- fakes

    private val store = ServerProfileStore(FakeSharedPreferences())
    private val rows = mutableMapOf<String, Server>()
    private var now = 1_700_000_000_000L

    private class FakeFetcher : ProfileFetcher {
        val asked = mutableListOf<Server>()
        val answers = mutableMapOf<String, ProfileFetch>()
        var otherwise: ProfileFetch = ProfileFetch.Failed
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun fetch(server: Server): ProfileFetch {
            asked += server
            gate?.await()
            return answers[server.serverId] ?: otherwise
        }

        val askedIds: List<String> get() = asked.map { it.serverId }
    }

    private class FakeLegacy : LegacyOpenSubsonicFlags {
        val events = mutableListOf<String>()
        var openSubsonic = false
        var names: List<String> = emptyList()

        override fun write(openSubsonic: Boolean, extensions: List<OpenSubsonicExtension>) {
            this.openSubsonic = openSubsonic
            names = extensions.mapNotNull { it.name }
            events += "write"
        }

        override fun clear() {
            openSubsonic = false
            names = emptyList()
            events += "clear"
        }
    }

    private class TestDispatchers(dispatcher: CoroutineDispatcher) : DispatcherProvider {
        override val main = dispatcher
        override val default = dispatcher
        override val io = dispatcher
    }

    private fun row(
        id: String,
        address: String = "https://$id.example.test",
        user: String = "tester",
        password: String = "pw-$id",
    ) = Server(
        serverId = id,
        serverName = "Server $id",
        username = user,
        password = password,
        address = address,        timestamp = 0L,
        isLowSecurity = false,
        clientCert = null,
    )

    private fun extension(name: String, vararg versions: Int) =
        OpenSubsonicExtension().apply {
            this.name = name
            this.versions = versions.toList()
        }

    private fun answer(
        type: String? = "Navidrome",
        serverVersion: String? = "0.64.2",
        apiVersion: String? = "1.16.1",
        openSubsonic: Boolean = true,
        extensions: List<OpenSubsonicExtension> = emptyList(),
    ) = ProfileFetch.Answer(type, serverVersion, apiVersion, openSubsonic, extensions)

    private val debounce = ServerProfileRefresher.DEBOUNCE_MILLIS

    private class Harness(
        val active: MutableStateFlow<String?>,
        val fetcher: FakeFetcher,
        val legacy: FakeLegacy,
    )

    /** Starts a refresher over the fakes, in the test's background scope; [initial] is the active id at start. */
    private fun TestScope.harness(
        initial: String?,
        fetcher: FakeFetcher = FakeFetcher(),
        servers: suspend (String) -> Server? = { rows[it] },
    ): Harness {
        val active = MutableStateFlow(initial)
        val legacy = FakeLegacy()
        ServerProfileRefresher(
            activeServerId = active,
            servers = servers,
            fetcher = fetcher,
            store = store,
            legacy = legacy,
            scope = backgroundScope,
            dispatchers = TestDispatchers(StandardTestDispatcher(testScheduler)),
            clock = { now },
            debounceMillis = debounce,
        ).start()
        return Harness(active, fetcher, legacy)
    }

    private fun TestScope.waitDebounce() {
        advanceTimeBy(debounce + 1)
        advanceUntilIdle()
    }

    // ---- refresh on change

    @SpecRequirement("OS-EXT-002")
    @Test
    fun theFirstActiveServerIsRefreshedOnceAfterTheDebounce() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1, 2))) }
        harness("a", fetcher)

        runCurrent()
        advanceTimeBy(debounce - 1)
        runCurrent()
        assertTrue("nothing is asked before the debounce is over", fetcher.asked.isEmpty())

        // advanceUntilIdle does not run the tasks of backgroundScope, so step past the end of the wait.
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("a"), fetcher.askedIds)

        advanceTimeBy(10 * debounce)
        runCurrent()
        assertEquals("one refresh, not a timer", listOf("a"), fetcher.askedIds)
    }

    @Test
    fun theProfileHoldsWhatTheServerSaid() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply {
            answers["a"] = answer(
                type = "NaviDrome-Mixed", // stored literally: ServerPolicies matches ignoring case
                serverVersion = "0.64.2 (0000000)",
                apiVersion = "1.16.1",
                openSubsonic = true,
                extensions = listOf(extension("songLyrics", 1, 2), extension("formPost", 1)),
            )
        }
        harness("a", fetcher)
        waitDebounce()

        val profile = store.get("a")
        assertEquals("NaviDrome-Mixed", profile.type)
        assertEquals("0.64.2 (0000000)", profile.serverVersion)
        assertEquals("1.16.1", profile.apiVersion)
        assertTrue(profile.openSubsonic)
        assertEquals(mapOf("songLyrics" to listOf(1, 2), "formPost" to listOf(1)), profile.extensions)
        assertEquals(now, profile.refreshedAt)
        assertTrue(profile.isRefreshed)
    }

    @Test
    fun aFirstSignInFillsTheProfileWithoutARestart() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness(null, fetcher)
        waitDebounce()
        assertTrue(fetcher.asked.isEmpty())
        assertFalse(store.get("a").isRefreshed)

        h.active.value = "a" // the sign-in writes the server id
        waitDebounce()

        assertEquals(listOf("a"), fetcher.askedIds)
        assertEquals(mapOf("songLyrics" to listOf(1)), store.get("a").extensions)
    }

    @SpecRequirement("OS-EXT-002")
    @Test
    fun aSecondServerDoesNotInheritTheFirstServersExtensions() = runTest {
        rows["a"] = row("a")
        rows["b"] = row("b")
        val fetcher = FakeFetcher().apply {
            answers["a"] = answer(extensions = listOf(extension("songLyrics", 1, 2), extension("transcodeOffset", 1)))
            answers["b"] = answer(type = "gonic", serverVersion = "0.23.0", openSubsonic = true, extensions = listOf(extension("formPost", 1)))
        }
        val h = harness("a", fetcher)
        waitDebounce()
        assertEquals(setOf("songLyrics", "transcodeOffset"), store.get("a").extensions.keys)

        h.active.value = "b"
        waitDebounce()

        assertEquals(listOf("a", "b"), fetcher.askedIds)
        assertEquals(mapOf("formPost" to listOf(1)), store.get("b").extensions)
        assertEquals("gonic", store.get("b").type)
        // And the first keeps its own.
        assertEquals(setOf("songLyrics", "transcodeOffset"), store.get("a").extensions.keys)
    }

    @Test
    fun aSecondServerThatSaysNothingGetsAnUnknownProfileNotTheFirstServersOne() = runTest {
        rows["a"] = row("a")
        rows["b"] = row("b")
        val fetcher = FakeFetcher().apply {
            answers["a"] = answer(extensions = listOf(extension("songLyrics", 1)))
            answers["b"] = ProfileFetch.Failed
        }
        val h = harness("a", fetcher)
        waitDebounce()

        h.active.value = "b"
        waitDebounce()

        assertEquals(ServerProfile.EMPTY, store.get("b"))
    }

    // ---- failure

    @Test
    fun aFailedRefreshStoresAnUnknownProfile() = runTest {
        rows["a"] = row("a")
        harness("a", FakeFetcher().apply { otherwise = ProfileFetch.Failed })
        waitDebounce()

        val profile = store.get("a")
        assertFalse(profile.openSubsonic)
        assertTrue(profile.extensions.isEmpty())
        assertNull(profile.type)
        assertNull(profile.serverVersion)
        assertFalse(profile.isRefreshed)
    }

    @Test
    fun aFailedRefreshIsRetriedOnTheNextChangeOfTheActiveServer() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { otherwise = ProfileFetch.Failed }
        val h = harness("a", fetcher)
        waitDebounce()
        assertFalse(store.get("a").isRefreshed)

        fetcher.answers["a"] = answer(extensions = listOf(extension("songLyrics", 1)))
        advanceTimeBy(10 * debounce)
        advanceUntilIdle()
        assertEquals("no timer retries it", listOf("a"), fetcher.askedIds)

        h.active.value = null // sign out
        waitDebounce()
        h.active.value = "a" // the next sign-in
        waitDebounce()

        assertEquals(listOf("a", "a"), fetcher.askedIds)
        assertEquals(mapOf("songLyrics" to listOf(1)), store.get("a").extensions)
    }

    @Test
    fun aFailureAfterASuccessClearsTheExtensionsAndKeepsTheUnsupportedOperationsAndTheVersion() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness("a", fetcher)
        waitDebounce()
        store.update("a") { it.copy(unsupportedOperations = mapOf("getPodcasts" to UnsupportedOperation(now, "0.64.2"))) }

        fetcher.answers["a"] = ProfileFetch.Failed
        h.active.value = null
        waitDebounce()
        h.active.value = "a"
        waitDebounce()

        val profile = store.get("a")
        assertFalse(profile.isRefreshed)
        assertFalse(profile.openSubsonic)
        assertTrue(profile.extensions.isEmpty())
        assertEquals(setOf("getPodcasts"), profile.unsupportedOperations.keys)
        // The record is only worth something under the version it was learnt under (Capabilities).
        assertEquals("0.64.2", profile.serverVersion)
        assertTrue(Capabilities(store, { "a" }, { now }).shouldCall("getPodcasts").not())
    }

    // ---- FU-17 and FU-10

    @Test
    fun unsupportedOperationsSurviveARefreshOfTheSameLibrary() = runTest {
        rows["a"] = row("a")
        store.put("a", ServerProfile(unsupportedOperations = mapOf("getPodcasts" to UnsupportedOperation(now, "0.64.2"))))
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness("a", fetcher)
        waitDebounce()
        assertEquals(setOf("getPodcasts"), store.get("a").unsupportedOperations.keys)
        assertEquals(setOf("songLyrics"), store.get("a").extensions.keys)

        // An edit of the name, the password or the address' case or trailing slash keeps the library.
        rows["a"] = row("a", address = "HTTPS://A.example.test/", password = "another").copy(serverName = "Renamed")
        h.active.value = null
        waitDebounce()
        h.active.value = "a"
        waitDebounce()

        assertEquals(listOf("a", "a"), fetcher.askedIds)
        assertEquals(setOf("getPodcasts"), store.get("a").unsupportedOperations.keys)
        assertEquals(setOf("songLyrics"), store.get("a").extensions.keys)
    }

    @Test
    fun anEditOfTheAddressResetsTheProfileIncludingTheUnsupportedOperationsBeforeItIsFilled() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness("a", fetcher)
        waitDebounce()
        store.update("a") { it.copy(unsupportedOperations = mapOf("getPodcasts" to UnsupportedOperation(now, "0.64.2"))) }

        rows["a"] = row("a", address = "https://elsewhere.example.test")
        fetcher.answers["a"] = answer(type = "gonic", serverVersion = "0.23.0", extensions = listOf(extension("formPost", 1)))
        h.active.value = null
        waitDebounce()
        h.active.value = "a"
        waitDebounce()

        val profile = store.get("a")
        assertTrue("the old library's unsupported operations are gone", profile.unsupportedOperations.isEmpty())
        assertEquals(mapOf("formPost" to listOf(1)), profile.extensions)
        assertEquals("gonic", profile.type)
        assertEquals("0.23.0", profile.serverVersion)
    }

    @Test
    fun anEditOfTheUserResetsTheProfileAndAFailureThenLeavesItEmpty() = runTest {
        rows["a"] = row("a", user = "alice")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness("a", fetcher)
        waitDebounce()
        store.update("a") { it.copy(unsupportedOperations = mapOf("getPodcasts" to UnsupportedOperation(now, "0.64.2"))) }

        rows["a"] = row("a", user = "bob")
        fetcher.answers["a"] = ProfileFetch.Failed
        h.active.value = null
        waitDebounce()
        h.active.value = "a"
        waitDebounce()

        assertEquals(ServerProfile.EMPTY, store.get("a"))
    }

    // ---- debounce

    @Test
    fun severalChangesInsideTheDebounceMakeOneRefreshOfTheLastServer() = runTest {
        rows["a"] = row("a")
        rows["b"] = row("b")
        rows["c"] = row("c")
        val fetcher = FakeFetcher().apply { otherwise = answer() }
        val h = harness("a", fetcher)
        runCurrent()
        advanceTimeBy(debounce / 3)
        h.active.value = "b"
        runCurrent()
        advanceTimeBy(debounce / 3)
        h.active.value = "c"
        runCurrent()
        assertTrue(fetcher.asked.isEmpty())

        waitDebounce()

        assertEquals(listOf("c"), fetcher.askedIds)
        assertFalse(store.get("a").isRefreshed)
        assertFalse(store.get("b").isRefreshed)
    }

    @Test
    fun aSignInThatIsUndoneInsideTheDebounceStartsNoRefresh() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { otherwise = answer() }
        val h = harness(null, fetcher)
        waitDebounce()

        h.active.value = "a" // the sign-in writes the id before the server has answered
        runCurrent()
        advanceTimeBy(debounce / 2)
        h.active.value = null // and the sign-in screen clears it when the server refuses
        waitDebounce()

        assertTrue(fetcher.asked.isEmpty())
        assertEquals(ServerProfile.EMPTY, store.get("a"))
    }

    @Test
    fun aRefreshInFlightIsCancelledByAChangeAndNeverStored() = runTest {
        rows["a"] = row("a")
        rows["b"] = row("b")
        val fetcher = FakeFetcher().apply {
            gate = CompletableDeferred()
            otherwise = answer(extensions = listOf(extension("songLyrics", 1)))
        }
        val h = harness("a", fetcher)
        advanceTimeBy(debounce + 1)
        runCurrent()
        assertEquals("a's request is waiting for its answer", listOf("a"), fetcher.askedIds)

        h.active.value = "b"
        runCurrent()
        fetcher.gate!!.complete(Unit)
        waitDebounce()

        assertFalse("the answer for the server that is no longer active is dropped", store.get("a").isRefreshed)
        assertTrue(store.get("b").isRefreshed)
        assertEquals(listOf("songLyrics"), h.legacy.names)
    }

    @Test
    fun aServerWithoutARowIsNotAskedAndNothingIsStored() = runTest {
        val fetcher = FakeFetcher().apply { otherwise = answer() }
        harness("gone", fetcher)
        waitDebounce()

        assertTrue(fetcher.asked.isEmpty())
        assertEquals(ServerProfile.EMPTY, store.get("gone"))
    }

    @Test
    fun aFailingLookupDoesNotStopTheRefresher() = runTest {
        rows["b"] = row("b")
        val fetcher = FakeFetcher().apply { otherwise = answer() }
        val h = harness("a", fetcher, servers = { id -> if (id == "a") throw IllegalStateException("database closed") else rows[id] })
        waitDebounce()
        assertTrue(fetcher.asked.isEmpty())

        h.active.value = "b"
        waitDebounce()

        assertEquals(listOf("b"), fetcher.askedIds)
    }

    // ---- the legacy global flags

    @Test
    fun theFirstServerKeepsTheLegacyFlagsOfTheLastRunUntilItsRefreshWritesThem() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness("a", fetcher)
        runCurrent()
        assertEquals("a start with a saved server clears nothing", emptyList<String>(), h.legacy.events)

        waitDebounce()
        assertEquals(listOf("write"), h.legacy.events)
        assertTrue(h.legacy.openSubsonic)
        assertEquals(listOf("songLyrics"), h.legacy.names)
    }

    @SpecRequirement("OS-EXT-002")
    @Test
    fun aChangeOfServerClearsTheLegacyFlagsAtOnceAndTheNewServersRefreshWritesItsOwn() = runTest {
        rows["a"] = row("a")
        rows["b"] = row("b")
        val fetcher = FakeFetcher().apply {
            answers["a"] = answer(extensions = listOf(extension("songLyrics", 1)))
            answers["b"] = answer(openSubsonic = false)
        }
        val h = harness("a", fetcher)
        waitDebounce()
        assertEquals(listOf("songLyrics"), h.legacy.names)

        h.active.value = "b"
        runCurrent()
        assertEquals("cleared before b has answered", listOf("write", "clear"), h.legacy.events)
        assertTrue(h.legacy.names.isEmpty())

        waitDebounce()
        assertEquals(listOf("write", "clear", "write"), h.legacy.events)
        assertFalse(h.legacy.openSubsonic)
        assertTrue(h.legacy.names.isEmpty())
    }

    @Test
    fun signingOutClearsTheLegacyFlags() = runTest {
        rows["a"] = row("a")
        val fetcher = FakeFetcher().apply { answers["a"] = answer(extensions = listOf(extension("songLyrics", 1))) }
        val h = harness("a", fetcher)
        waitDebounce()

        h.active.value = null
        waitDebounce()

        assertFalse(h.legacy.openSubsonic)
        assertTrue(h.legacy.names.isEmpty())
        assertEquals("clear", h.legacy.events.last())
    }

    @Test
    fun aFailedRefreshWritesNoLegacyFlags() = runTest {
        rows["a"] = row("a")
        val h = harness("a", FakeFetcher().apply { otherwise = ProfileFetch.Failed })
        waitDebounce()

        assertEquals(emptyList<String>(), h.legacy.events)
    }

    // ---- the real client against a MockWebServer (TEST-002 harness)

    private fun fetcher() = NetworkProfileFetcher(addressFor = { it.address })

    private fun takeRequest(): RecordedRequest = mock.takeRequest(5, TimeUnit.SECONDS)!!

    private fun enqueueJson(body: String, cacheControl: String? = null) {
        val response = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body)
        if (cacheControl != null) response.addHeader("Cache-Control", cacheControl)
        mock.enqueue(response.build())
    }

    private fun goOffline() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // No internet capability and no transport: CacheUtil.offlineInterceptor then asks for the cache only.
        // SubsonicClientRule gives the connectivity shadow back at tear-down.
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance())
    }

    private val legacyPing = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    private val openPing = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true}}"""

    @Test
    fun theRealClientSendsPingThenTheExtensionsWithNoCacheAndReadsTheFixtures() = runBlocking {
        val ping = FixtureLoader.load("navidrome", "0.64.2", "ping", "ok")
        val extensions = FixtureLoader.load("navidrome", "0.64.2", "getOpenSubsonicExtensions", "ok")
        mock.dispatcher = FixtureDispatcher().add(ping).add(extensions)

        val fetched = fetcher().fetch(subsonic.server())

        val first = takeRequest()
        RequestAssertions.of(first).matchesFixture(ping)
        assertEquals("no-cache", first.headers["Cache-Control"])
        val second = takeRequest()
        RequestAssertions.of(second).matchesFixture(extensions)
        assertEquals("no-cache", second.headers["Cache-Control"])
        assertEquals(2, mock.requestCount)

        fetched as ProfileFetch.Answer
        assertEquals("navidrome", fetched.type)
        assertEquals("0.64.2 (0000000)", fetched.serverVersion)
        assertEquals("1.16.1", fetched.apiVersion)
        assertTrue(fetched.openSubsonic)
        assertEquals(
            mapOf(
                "transcodeOffset" to listOf(1), "formPost" to listOf(1), "songLyrics" to listOf(1, 2),
                "indexBasedQueue" to listOf(1), "transcoding" to listOf(1), "playbackReport" to listOf(1),
                "topSongsByArtistId" to listOf(1),
            ),
            fetched.extensions.associate { it.name to it.versions },
        )
    }

    @Test
    fun aServerThatIsNotOpenSubsonicIsNotAskedForExtensions() = runBlocking {
        enqueueJson(legacyPing)

        val fetched = fetcher().fetch(subsonic.server()) as ProfileFetch.Answer

        assertFalse(fetched.openSubsonic)
        assertTrue(fetched.extensions.isEmpty())
        assertNull(fetched.type)
        assertEquals("1.16.1", fetched.apiVersion)
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun aServerWithoutTheExtensionsOperationIsOpenSubsonicWithNoExtensions() = runBlocking {
        enqueueJson(openPing)
        mock.enqueue(MockResponse.Builder().code(501).body("Not Implemented").build())

        val fetched = fetcher().fetch(subsonic.server()) as ProfileFetch.Answer

        assertTrue(fetched.openSubsonic)
        assertTrue(fetched.extensions.isEmpty())
        assertEquals("navidrome", fetched.type)
    }

    @Test
    fun anExtensionRequestThatFailsFailsTheRefresh() = runBlocking {
        enqueueJson(openPing)
        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())

        assertEquals(ProfileFetch.Failed, fetcher().fetch(subsonic.server()))
    }

    @Test
    fun aPingTheServerRefusesIsAFailure() = runBlocking {
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}""")
        assertEquals(ProfileFetch.Failed, fetcher().fetch(subsonic.server()))

        mock.enqueue(MockResponse.Builder().code(500).body("boom").build())
        assertEquals(ProfileFetch.Failed, fetcher().fetch(subsonic.server()))

        mock.enqueue(MockResponse.Builder().body("<html>not subsonic</html>").build())
        assertEquals(ProfileFetch.Failed, fetcher().fetch(subsonic.server()))
        assertEquals("no extension request after a failed ping", 3, mock.requestCount)
    }

    @Test
    fun aServerThatDoesNotAnswerIsAFailure() = runBlocking {
        val unreachable = subsonic.server().copy(address = "http://127.0.0.1:1")
        assertEquals(ProfileFetch.Failed, fetcher().fetch(unreachable))
    }

    @Test
    fun anAnswerServedFromTheCacheIsIgnored() = runBlocking {
        // Legacy (plain password) sign-in, so the same request line comes back and the cache can match it.
        val server = subsonic.server(lowSecurity = true)
        enqueueJson(openPing, cacheControl = "max-age=3600")
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[{"name":"songLyrics","versions":[1]}]}}""", cacheControl = "max-age=3600")
        val online = fetcher().fetch(server) as ProfileFetch.Answer
        assertEquals(listOf("songLyrics"), online.extensions.map { it.name })
        assertEquals(2, mock.requestCount)

        goOffline()
        // The premise: the ordinary client is now answered from the cache, with no network response.
        val cached = subsonic.client(server).systemClient.ping().execute()
        assertTrue(cached.isSuccessful)
        assertNull("the HTTP cache answered", cached.raw().networkResponse)

        assertEquals(ProfileFetch.Failed, fetcher().fetch(server))
        assertEquals("the server was not asked again", 2, mock.requestCount)
    }

    @Test
    fun whenTheServerAnswersTheNetworkAnswerWinsOverACachedOne() = runBlocking {
        val server = subsonic.server(lowSecurity = true)
        enqueueJson(legacyPing, cacheControl = "max-age=3600")
        val old = fetcher().fetch(server) as ProfileFetch.Answer
        assertFalse(old.openSubsonic)

        // The server now says it is OpenSubsonic: a normal request would reuse the hour-old answer, a no-cache one asks.
        enqueueJson(openPing, cacheControl = "max-age=3600")
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonicExtensions":[{"name":"formPost","versions":[1]}]}}""")
        val fresh = fetcher().fetch(server) as ProfileFetch.Answer

        assertTrue(fresh.openSubsonic)
        assertEquals(listOf("formPost"), fresh.extensions.map { it.name })
        assertEquals(3, mock.requestCount)
    }

    @Test
    fun theRefresherFillsTheProfileFromTheRealClientAfterASignIn() = runBlocking {
        val ping = FixtureLoader.load("navidrome", "0.64.2", "ping", "ok")
        val extensions = FixtureLoader.load("navidrome", "0.64.2", "getOpenSubsonicExtensions", "ok")
        mock.dispatcher = FixtureDispatcher().add(ping).add(extensions)
        val server = subsonic.server()
        val active = MutableStateFlow<String?>(null)
        val legacy = FakeLegacy()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            ServerProfileRefresher(
                activeServerId = active,
                servers = { id -> server.takeIf { it.serverId == id } },
                fetcher = fetcher(),
                store = store,
                legacy = legacy,
                scope = scope,
                debounceMillis = 0L,
            ).start()

            active.value = server.serverId // the sign-in
            withTimeout(10_000) {
                while (!store.get(server.serverId).isRefreshed) delay(20)
            }

            val profile = store.get(server.serverId)
            assertEquals(setOf("transcodeOffset", "formPost", "songLyrics", "indexBasedQueue", "transcoding", "playbackReport", "topSongsByArtistId"), profile.extensions.keys)
            assertEquals(listOf(1, 2), profile.extensions["songLyrics"])
            assertEquals("0.64.2 (0000000)", profile.serverVersion)
            assertTrue(legacy.openSubsonic)
            assertTrue("songLyrics" in legacy.names)
        } finally {
            scope.cancel()
        }
    }
}
