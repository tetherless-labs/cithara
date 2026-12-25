package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.repository.RadioRepository.WriteResult
import com.gesaracino.cithara.repository.RadioRepository.WriteResult.Kind
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * SYNC-002 (F-24, F-19, SUB-RADIO-001, SUB-RADIO-002). What [RadioRepository] does with the radio cache and with a
 * station's home page, through the real Subsonic client against a local mock server and a real in-memory database.
 *
 * - An ok answer without stations (the list absent, the array absent or empty: the recorded Navidrome, Gonic and
 *   Nextcloud Music answers, and built ones) empties the cache of the server that answered; the stations stored on
 *   the device (`source = 'local'`) stay. A failed request (an HTTP error, a failed status, "not supported", no
 *   connection) never empties it: the tab shows the cached stations, offline included.
 * - Two servers' caches are kept apart: an answer replaces only the active server's partition, and the list of a
 *   server shows its own stations (and the device's) and nobody else's. The rows cached before schema 30
 *   (`server_id = ''`) stand in only until a server answers.
 * - Where the Ampache rule is active a create or an update without a home page sends a single space (what the
 *   recorded `quirk-blank-homepage` fixture shows the server accepts); with a home page, or on another server, the
 *   request is as it was. A home page that is blank is shown empty.
 *
 * The active server id and the profile store are given to the repository, as the production constructor reads them
 * from the preferences.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class RadioServerCacheTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    // On the JVM Retrofit calls back on the client's thread, not the main one as on Android.
    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private var active: String? = SERVER_A
    private lateinit var store: ServerProfileStore
    private lateinit var radio: RadioRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null

    private val dao get() = database.internetRadioStationDao()

    @Before
    fun setUp() {
        startServer()
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        radio = RadioRepository(OperationCapabilities(store, { active }, { 1_700_000_000_000L }, RadioCapabilities.OPERATIONS), store) { active }

        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = appDatabase()
        appDatabase(database)
    }

    @After
    fun tearDown() {
        mock.shutdown()
        appDatabase(databaseBefore)
        database.close()
    }

    private fun appDatabase(): AppDatabase? =
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    // ---- the mock server ----

    // The answers are queued here, and the server drops the connection while [offline]: OkHttp retries a connection
    // that failed, so a queued "disconnect" would leak into the next request.
    private val queue = LinkedBlockingQueue<MockResponse>()

    @Volatile
    private var offline = false

    /**
     * While set, the server holds its answer until the latch is released. [watchList] uses it so that the test's observer
     * is registered before the repository can post: a list posted before an observer exists is seen as the observer's
     * first value, and a test that counts emissions then waits for a second one that never comes.
     */
    @Volatile
    private var gate: CountDownLatch? = null

    private fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                gate?.await(5, TimeUnit.SECONDS)
                return if (offline) MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()
                else queue.poll(5, TimeUnit.SECONDS) ?: MockResponse.Builder().code(500).body("nothing queued").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private fun enqueueJson(body: String, code: Int = 200) {
        queue.add(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())
    }

    private fun enqueueOk(extra: String = "") =
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""")

    private fun enqueueStations(vararg stations: String) =
        enqueueOk(""","internetRadioStations":{"internetRadioStation":[${stations.joinToString(",")}]}""")

    private fun enqueueFailed(code: Int, message: String) =
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}""")

    private fun enqueueFixture(server: String, version: String, operation: String, scenario: String) {
        val fixture = FixtureLoader.load(server, version, operation, scenario)
        enqueueJson(fixture.response.body.utf8())
    }

    private fun station(id: String, name: String, home: String? = "http://home/$id"): String {
        val homePart = if (home == null) "" else ",\"homePageUrl\":\"$home\""
        return "{\"id\":\"$id\",\"name\":\"$name\",\"streamUrl\":\"http://stream/$id\"$homePart}"
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private fun takeRequest(): RecordedRequest = mock.takeRequest(5, TimeUnit.SECONDS)!!

    private fun disconnect() {
        offline = true
    }

    // ---- the cache ----

    private fun cache(server: String, id: String, name: String, source: String = InternetRadioStationCache.SOURCE_SUBSONIC, home: String? = null) {
        dao.insertFor(
            server,
            InternetRadioStationCache(id = id, name = name, streamUrl = "http://stream/$id", homePageUrl = home, source = source),
        )
    }

    private fun onDevice(id: String, name: String) = cache("", id, name, InternetRadioStationCache.SOURCE_LOCAL)

    /** The ids cached for [server], as `source:id`, sorted. */
    private fun rows(server: String): List<String> = dao.getAll(server).map { "${it.source}:${it.id}" }.sorted()

    /**
     * Asks for the list as the radio tab does and waits for it. The list starts empty, so an answer is seen as a
     * second emission; when nothing is expected to be posted (the cache is empty), [posts] is false and the call
     * only gives the repository a moment.
     */
    private fun load(posts: Boolean = true): List<String> {
        val watch = watchList()
        try {
            if (posts) {
                watch.awaitPosted("the radio list")
            } else {
                repeat(10) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(20)
                }
                assertEquals("nothing is posted when there is nothing to show", 1, watch.emissions.get())
            }
        } finally {
            offline = false
        }
        return watch.data.value.orEmpty().map { it.name.orEmpty() }
    }

    /** A list asked for and observed: the first emission is the empty list it starts with, the second is what the repository posts. */
    private inner class Watch(val data: LiveData<List<InternetRadioStation>>) {
        val emissions = AtomicInteger()

        fun awaitPosted(what: String) = waitFor(what) { emissions.get() >= 2 }
    }

    /**
     * Asks for the list and observes it, with the server's answer held until the observer is registered, so that the
     * repository cannot post before anybody listens.
     */
    private fun watchList(whileInFlight: () -> Unit = {}): Watch {
        val release = CountDownLatch(1)
        gate = release
        try {
            val watch = Watch(radio.internetRadioStations)
            watch.data.observeForever { watch.emissions.incrementAndGet() }
            whileInFlight()
            return watch
        } finally {
            release.countDown()
            gate = null
        }
    }

    /** Starts a case of a loop afresh: no cache, no record of an unsupported operation, nothing queued, the network up. */
    private fun newRound() {
        dao.deleteAll()
        store.remove(SERVER_A)
        queue.clear()
        offline = false
    }

    private fun seedTwoServers() {
        cache(SERVER_A, "a1", "A one")
        cache(SERVER_A, "a2", "A two")
        cache(SERVER_B, "b1", "B one")
        onDevice("local_1", "My own")
    }

    // ==== an empty ok answer is empty ====================================================================

    /** Every way a server says "no station": the list node without an array, an empty array. */
    private val emptyAnswers: Map<String, () -> Unit> = mapOf(
        "the node without an array" to { enqueueOk(""","internetRadioStations":{}""") },
        "an empty array" to { enqueueOk(""","internetRadioStations":{"internetRadioStation":[]}""") },
        "the recorded Navidrome answer" to { enqueueFixture("navidrome", "0.64.2", "getInternetRadioStations", "after-delete") },
        "the recorded Gonic answer" to { enqueueFixture("gonic", "0.23.0", "getInternetRadioStations", "after-delete") },
        "the recorded Ampache answer" to { enqueueFixture("ampache", "8.4.0", "getInternetRadioStations", "after-delete") },
        "the recorded Nextcloud Music answer" to { enqueueFixture("nextcloud-music", "3.3.1", "getInternetRadioStations", "after-delete") },
    )

    @Test
    fun anOkAnswerWithoutStationsEmptiesTheServersCacheAndKeepsTheStationsOfTheDevice() {
        for ((what, enqueue) in emptyAnswers) {
            newRound()
            seedTwoServers()
            enqueue()

            assertEquals(what, listOf("My own"), load())

            assertEquals("$what: the server's cached stations are gone", emptyList<String>(), rows(SERVER_A))
            assertEquals("$what: another server's cache is kept", listOf("subsonic:b1"), rows(SERVER_B))
            assertEquals("$what: the station of the device is kept", listOf("local:local_1"), rows(""))
        }
    }

    @Test
    fun anOkAnswerWithoutStationsAndWithoutLocalOnesShowsAnEmptyList() {
        cache(SERVER_A, "a1", "A one")
        enqueueFixture("navidrome", "0.64.2", "getInternetRadioStations", "after-delete")

        assertEquals(emptyList<String>(), load())

        assertEquals(emptyList<String>(), rows(SERVER_A))
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun anOkAnswerWithStationsReplacesTheServersCacheAndMergesTheDeviceStations() {
        seedTwoServers()
        enqueueStations(station("a2", "A two renamed"), station("a3", "Another"))

        assertEquals(listOf("A two renamed", "Another", "My own"), load())

        assertEquals(listOf("subsonic:a2", "subsonic:a3"), rows(SERVER_A))
        assertEquals("A two renamed", dao.getById(SERVER_A, "a2").name)
        assertEquals(listOf("subsonic:b1"), rows(SERVER_B))
        assertEquals(listOf("local:local_1"), rows(""))
    }

    // ==== a failed request never empties the cache =======================================================

    private val failures: Map<String, () -> Unit> = mapOf(
        "an HTTP error" to { enqueueJson("", code = 500) },
        "a failed status" to { enqueueFailed(40, "Wrong username or password") },
        "an operation the server does not have" to { enqueueFailed(0, "Not implemented") },
        "a status that is neither ok nor failed" to { enqueueJson("""{"subsonic-response":{"status":"unknown","version":"1.16.1"}}""") },
        "an answer without an envelope" to { enqueueJson("{}") },
        "an ok answer without the list node" to { enqueueOk() },
        "no connection" to { disconnect() },
    )

    @Test
    fun aFailedRequestKeepsTheCacheAndShowsIt() {
        for ((what, enqueue) in failures) {
            newRound()
            seedTwoServers()
            enqueue()

            assertEquals(what, listOf("A one", "A two", "My own"), load())

            assertEquals("$what: the cache is untouched", listOf("subsonic:a1", "subsonic:a2"), rows(SERVER_A))
            assertEquals("$what: another server's cache is untouched", listOf("subsonic:b1"), rows(SERVER_B))
            assertEquals("$what: the station of the device is untouched", listOf("local:local_1"), rows(""))
        }
    }

    @Test
    fun aServerWhoseApiPredatesTheListShowsItsCacheWithoutAnyRequest() {
        seedTwoServers()
        store.put(SERVER_A, ServerProfile(apiVersion = "1.8.0"))

        assertEquals(listOf("A one", "A two", "My own"), load())
        assertEquals(listOf("A one", "A two", "My own"), load())

        assertEquals("nothing is ever sent", 0, mock.requestCount)
        assertEquals(listOf("subsonic:a1", "subsonic:a2"), rows(SERVER_A))
    }

    @Test
    fun anAnswerWithErrorZeroIsAskedAgainEveryTimeAndRemembersNothing() {
        seedTwoServers()
        enqueueFailed(0, "Not implemented")
        assertEquals(listOf("A one", "A two", "My own"), load())
        val sent = mock.requestCount
        enqueueFailed(0, "Error creating response.")
        assertEquals(listOf("A one", "A two", "My own"), load())

        assertEquals("the second load sends its own request", sent + 1, mock.requestCount)
        assertEquals(listOf("subsonic:a1", "subsonic:a2"), rows(SERVER_A))
        val profile = store.get(SERVER_A)
        assertTrue(profile.unsupportedOperations.isEmpty())
        assertTrue(profile.supportedOperations.isEmpty())
    }

    // ==== two servers ====================================================================================

    @Test
    fun eachServerShowsItsOwnStationsAfterASwitch() {
        // Server A answers with its stations, then server B answers with its own: neither replaces the other's.
        active = SERVER_A
        enqueueStations(station("s1", "Alpha"), station("s2", "Beta"))
        assertEquals(listOf("Alpha", "Beta"), load())

        active = SERVER_B
        enqueueStations(station("s1", "Gamma"))
        assertEquals("the same station id on the other server is another station", listOf("Gamma"), load())

        assertEquals(listOf("subsonic:s1", "subsonic:s2"), rows(SERVER_A))
        assertEquals(listOf("subsonic:s1"), rows(SERVER_B))

        // Offline, each server shows its own.
        active = SERVER_A
        disconnect()
        assertEquals(listOf("Alpha", "Beta"), load())

        active = SERVER_B
        disconnect()
        assertEquals(listOf("Gamma"), load())
    }

    @Test
    fun aServerWithNothingCachedShowsNoStationOfAnotherServerOffline() {
        cache(SERVER_A, "a1", "A one")
        active = SERVER_B
        disconnect()

        assertEquals(emptyList<String>(), load(posts = false))
    }

    @Test
    fun theStationsOfTheDeviceShowUnderEveryServer() {
        onDevice("local_1", "My own")
        cache(SERVER_A, "a1", "A one")
        for (server in listOf(SERVER_A, SERVER_B)) {
            active = server
            disconnect()
            assertTrue(server, load().contains("My own"))
        }
    }

    @Test
    fun theAnswerBelongsToTheServerThatWasAskedEvenIfTheActiveOneChangesBeforeItArrives() {
        active = SERVER_A
        enqueueStations(station("a1", "A one"))
        // The request is made for server A; the user switches while it is in flight (the server's answer is still held).
        val watch = watchList { active = SERVER_B }
        watch.awaitPosted("the radio list")

        assertEquals(listOf("subsonic:a1"), rows(SERVER_A))
        assertEquals(emptyList<String>(), rows(SERVER_B))
    }

    // ---- rows cached before schema 30 ----

    @Test
    fun rowsCachedBeforeSchema30StandInOnlyWhileTheServerHasNoCacheOfItsOwn() {
        cache("", "old1", "Old one")
        onDevice("local_1", "My own")
        disconnect()
        assertEquals("offline right after the update: the old cache still shows", listOf("My own", "Old one"), load())

        // Once the server has a cache of its own the old rows no longer show.
        cache(SERVER_A, "a1", "A one")
        disconnect()
        assertEquals(listOf("A one", "My own"), load())
    }

    @Test
    fun theFirstAnswerOfAnyServerDeletesTheRowsCachedBeforeSchema30() {
        cache("", "old1", "Old one")
        onDevice("local_1", "My own")
        enqueueStations(station("a1", "A one"))

        assertEquals(listOf("A one", "My own"), load())

        assertEquals(listOf("subsonic:a1"), rows(SERVER_A))
        assertEquals("the old rows are gone, the station of the device is kept", listOf("local:local_1"), rows(""))
    }

    @Test
    fun anEmptyAnswerAlsoDeletesTheRowsCachedBeforeSchema30() {
        cache("", "old1", "Old one")
        enqueueOk(""","internetRadioStations":{}""")

        assertEquals(emptyList<String>(), load())

        assertEquals(emptyList<String>(), rows(""))
    }

    // ==== the home page ==================================================================================

    @Test
    fun aBlankHomePageIsShownEmptyInTheListAndInTheCache() {
        cache(SERVER_A, "old", "From the cache", home = " ")
        // Ampache reads back an empty home page where it was sent a space; some servers send a space.
        enqueueStations(station("a1", "Empty", home = ""), station("a2", "Space", home = " "), station("a3", "Real", home = "http://real/"))
        val watch = watchList()
        watch.awaitPosted("the radio list")

        // The list is sorted by name: Empty, Real, Space.
        assertEquals(listOf(null, "http://real/", null), watch.data.value!!.map { it.homePageUrl })
        assertEquals(listOf(null, null, "http://real/"), listOf("a1", "a2", "a3").map { dao.getById(SERVER_A, it).homePageUrl })

        // A row cached with a space (before this change) is shown empty too.
        cache(SERVER_A, "old", "From the cache", home = " ")
        disconnect()
        val offline = watchList()
        offline.awaitPosted("the cached list")
        assertNull(offline.data.value!!.single { it.id == "old" }.homePageUrl)
    }

    private fun profileOf(type: String?) = store.put(SERVER_A, ServerProfile(type = type))

    private data class FixtureResult(val kind: Kind, val message: String?)

    /** Exercises the durable handler and the real write transport with recorded server replies. */
    private fun write(operation: String, home: String?): Pair<RecordedRequest, FixtureResult> = kotlinx.coroutines.runBlocking {
        val changes = com.gesaracino.cithara.library.sync.ServerChangeCounter()
        database.serverDao().insert(com.gesaracino.cithara.model.Server(SERVER_A, SERVER_A, "user", "secret", "https://example.test", 0, false, null))
        val baseline = com.gesaracino.cithara.library.radio.RadioStationValue("r1", "Old", "http://old", null)
        dao.insertFor(SERVER_A, InternetRadioStationCache(id = baseline.id, name = baseline.name, streamUrl = baseline.stream))
        val client = subsonic.client()
        val retrofit = retrofit2.Retrofit.Builder().baseUrl(client.url).client(okhttp3.OkHttpClient())
            .addConverterFactory(retrofit2.converter.gson.GsonConverterFactory.create()).build()
        val dispatchers = object : com.gesaracino.cithara.core.coroutines.DispatcherProvider {
            override val main = kotlinx.coroutines.Dispatchers.IO
            override val default = kotlinx.coroutines.Dispatchers.IO
            override val io = kotlinx.coroutines.Dispatchers.IO
        }
        val network = com.gesaracino.cithara.library.outbox.OutboxWriteClient({ client }, { false }, { retrofit }, dispatchers)
        val handler = com.gesaracino.cithara.library.radio.RadioOutbox(database, changes,
            { com.gesaracino.cithara.library.radio.RadioRead.Fresh(listOf(baseline)) }, network::send,
            { ServerPolicies.isActive(ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL, store.get(SERVER_A), false) })
        val key = if (operation == "create") handler.create(SERVER_A, 0, "Name", "http://stream/x", home)!! else {
            handler.edit(SERVER_A, 0, "r1", "Name", "http://stream/x", home); "r1"
        }
        val row = database.outboxDao().get(SERVER_A, "radio:$key")!!
        val answer = handler.send(row)
        database.outboxDao().acknowledge(SERVER_A, row.operationId, row.revision)
        val kind = when (answer) {
            is com.gesaracino.cithara.library.outbox.WriteResult.Confirmed -> Kind.OK
            is com.gesaracino.cithara.library.outbox.WriteResult.Uncertain -> if (answer.code == "RADIO_CREATE_UNRESOLVED") Kind.OK else Kind.SERVER_MESSAGE
            else -> Kind.SERVER_MESSAGE
        }
        takeRequest() to FixtureResult(kind, if (kind == Kind.SERVER_MESSAGE) "server refused" else null)
    }

    private fun homePageSent(request: RecordedRequest): String? = request.requestUrl!!.queryParameter("homepageUrl")

    @Test
    fun whereAmpacheFailsAWriteWithoutAHomePageASingleSpaceIsSent() {
        assertTrue(ServerPolicies.isActive(ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL, ServerProfile(type = "ampache")))
        profileOf("ampache")
        for (operation in listOf("create", "update")) {
            for (given in listOf(null, "", "  ")) {
                enqueueOk()
                val (request, result) = write(operation, given)
                assertEquals("$operation with ${given?.let { "'$it'" }}", " ", homePageSent(request))
                assertEquals("$operation with ${given?.let { "'$it'" }}", Kind.OK, result.kind)
            }
        }
    }

    @Test
    fun theSpaceIsWhatTheRecordedAmpacheFixtureShowsTheServerAccepts() {
        val recorded = FixtureLoader.load("ampache", "8.4.0", "createInternetRadioStation", "quirk-blank-homepage")
        enqueueFixture("ampache", "8.4.0", "createInternetRadioStation", "quirk-blank-homepage")
        profileOf("ampache")

        val (request, result) = write("create", null)

        assertEquals(recorded.request.query["homepageUrl"], listOf(homePageSent(request)))
        assertEquals(Kind.OK, result.kind)
    }

    @Test
    fun theSpaceOfAnUpdateIsWhatTheRecordedAmpacheFixtureShowsTheServerAccepts() {
        // Recorded by INTEG-026 (SYNC-002): Ampache 8.4.0 answers ok to an update whose home page is a space.
        val recorded = FixtureLoader.load("ampache", "8.4.0", "updateInternetRadioStation", "space-homepage")
        enqueueFixture("ampache", "8.4.0", "updateInternetRadioStation", "space-homepage")
        profileOf("ampache")

        val (request, result) = write("update", null)

        assertEquals(recorded.request.query["homepageUrl"], listOf(homePageSent(request)))
        assertEquals(Kind.OK, result.kind)
    }

    @Test
    fun aHomePageThatIsGivenIsSentAsGivenOnEveryServer() {
        for (type in listOf("ampache", "navidrome", null)) {
            profileOf(type)
            for (operation in listOf("create", "update")) {
                enqueueOk()
                assertEquals("$type $operation", "http://home/x", homePageSent(write(operation, "http://home/x").first))
            }
        }
    }

    @Test
    fun anotherServerGetsTheHomePageAsItAlwaysDid() {
        for (type in listOf("navidrome", "gonic", "lms", "nextcloud music", null)) {
            profileOf(type)
            for (operation in listOf("create", "update")) {
                enqueueOk()
                assertNull("$type $operation without a home page: not sent", homePageSent(write(operation, null).first))
                enqueueOk()
                assertEquals("$type $operation with an empty one: sent empty", "", homePageSent(write(operation, "").first))
            }
        }
    }

    @Test
    fun withNoActiveServerNothingIsChanged() {
        profileOf("ampache")
        active = null
        val results = CopyOnWriteArrayList<WriteResult>()
        radio.createInternetRadioStation("Name", "http://stream/x", null) { results += it }
        waitFor("no active server") { results.isNotEmpty() }
        assertEquals(Kind.SERVER_ERROR_UNKNOWN, results.single().kind)
        assertNull(mock.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun withoutTheRuleAnAmpacheAnswerToAWriteWithoutAHomePageIsStillShownAsTheServerSaidIt() {
        // What the recorded fixture says happens when no home page goes: this is why the rule exists.
        profileOf(null)
        enqueueFixture("ampache", "8.4.0", "createInternetRadioStation", "quirk-no-homepage")

        val (request, result) = write("create", null)

        assertNull(homePageSent(request))
        assertEquals(Kind.SERVER_MESSAGE, result.kind)
        assertNotNull(result.message)
    }

    private companion object {
        const val SERVER_A = "srv-a"
        const val SERVER_B = "srv-b"
    }
}
