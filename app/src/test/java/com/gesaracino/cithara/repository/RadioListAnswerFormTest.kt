@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * The radio tab's list against every form of an ok answer that says nothing about the stations, and
 * against a list the HTTP cache still holds (V-07). Such an answer is a failed request: the saved
 * stations stay, support is not recorded and no waiting change is made due. The real
 * [RadioRepository], client and database against a mock server; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class RadioListAnswerFormTest(private val form: Form, private val path: Path) {

    enum class Form(val payload: String) {
        CONTAINER_MISSING(""),
        CONTAINER_NULL(""","internetRadioStations":null"""),
        CONTAINER_ARRAY(""","internetRadioStations":[]"""),
        CONTAINER_TEXT(""","internetRadioStations":"none""""),
        LIST_NULL(""","internetRadioStations":{"internetRadioStation":null}"""),
        STATION_WITHOUT_ID(
            ""","internetRadioStations":{"internetRadioStation":[{"id":"n1","name":"New","streamUrl":"http://s/n1"},{"name":"A","streamUrl":"http://s/a"}]}""",
        ),
        STATION_WITH_BLANK_ID(
            ""","internetRadioStations":{"internetRadioStation":[{"id":"n1","name":"New","streamUrl":"http://s/n1"},{"id":" ","name":"A","streamUrl":"http://s/a"}]}""",
        ),
    }

    enum class Path { TAB_LOAD, MANUAL_REFRESH, LIVE_DATA }

    private val fixture = RadioTabFixture()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(fixture.mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @Before
    fun setUp() = fixture.start(subsonic)

    @After
    fun tearDown() = fixture.stop()

    @Test
    fun anAnswerThatSaysNothingAboutTheStationsChangesNothing() {
        fixture.seed()
        fixture.answer = { fixture.ok(form.payload) }
        val rows = fixture.rows()

        val result = fixture.load(path)

        assertEquals("$form $path: rows", rows, fixture.rows())
        assertEquals("$form $path: outcome", if (path == Path.LIVE_DATA) emptyList<Boolean>() else listOf(true), result.outcomes)
        if (path == Path.LIVE_DATA) {
            assertEquals("$form: the saved stations are shown", listOf("Edited here", "My own", "Saved two"), result.shown)
        } else {
            assertEquals("$form $path: nothing is delivered", emptyList<List<String>>(), result.answers)
        }
        assertEquals("$form $path: the waiting edit is still shown", listOf("Edited here", "My own", "Saved two"), fixture.saved())
        fixture.assertNothingRecordedNorReleased("$form $path")
        fixture.assertOneRequestThatAsksTheServer("$form $path")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases() = Form.values().flatMap { form -> Path.values().map { arrayOf<Any>(form, it) } }
    }
}

/** A list the HTTP cache still holds, lists that are really empty, and what a cached answer proves (V-07). */
@RunWith(org.robolectric.RobolectricTestRunner::class)
class RadioStoredAndEmptyListTest {
    private val fixture = RadioTabFixture()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(fixture.mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @Before
    fun setUp() = fixture.start(subsonic)

    @After
    fun tearDown() = fixture.stop()

    /** The plain call, which the car makes. */
    private fun plainCall() = App.getSubsonicClientInstance(false).internetRadioClient.getInternetRadioStations().execute()

    private fun namesOf(answer: retrofit2.Response<ApiResponse>) =
        answer.body()!!.subsonicResponse.internetRadioStations!!.internetRadioStations!!.map { it.name }

    /** The plain call fills the HTTP cache with the list "Older", declared fresh for [seconds]; the saved rows then move on. */
    private fun primeTheCacheThenSave(seconds: Int) {
        fixture.connectivity(true)
        fixture.answer = {
            fixture.ok(
                ""","internetRadioStations":{"internetRadioStation":[{"id":"old","name":"Older","streamUrl":"http://s/old"}]}""",
                "max-age=$seconds",
            )
        }
        assertEquals(listOf("Older"), namesOf(plainCall()))
        fixture.seed()
        fixture.requests.clear()
    }

    /** The stored list is in the HTTP cache and answers without a request: what the tab must not take. */
    private fun assertTheCacheHoldsTheStoredList() {
        val stored = plainCall()
        assertEquals(listOf("Older"), namesOf(stored))
        assertNull("served by the cache", stored.raw().networkResponse)
        assertNotNull("served by the cache", stored.raw().cacheResponse)
        assertEquals("no request", 0, fixture.requests.size)
    }

    /** No network, and a server that would answer: nothing may be sent, and the cache's answer is not the server's. */
    private fun aStoredListDoesNotReplaceTheNewerRows(path: RadioListAnswerFormTest.Path) {
        primeTheCacheThenSave(86400)
        fixture.connectivity(false)
        assertTheCacheHoldsTheStoredList()
        val rows = fixture.rows()

        val result = fixture.load(path)

        assertEquals("$path: offline, nothing sent", 0, fixture.requests.size)
        assertEquals("$path: rows", rows, fixture.rows())
        if (path != RadioListAnswerFormTest.Path.LIVE_DATA) {
            assertEquals("$path", listOf(true), result.outcomes)
            assertEquals("$path", emptyList<List<String>>(), result.answers)
        }
        assertEquals(listOf("Edited here", "My own", "Saved two"), fixture.saved())
        fixture.assertNothingRecordedNorReleased("$path")
    }

    @Test
    fun aListStoredByTheHttpCacheIsNotTakenByTheTabLoad() =
        aStoredListDoesNotReplaceTheNewerRows(RadioListAnswerFormTest.Path.TAB_LOAD)

    @Test
    fun aListStoredByTheHttpCacheIsNotTakenByTheManualRefresh() =
        aStoredListDoesNotReplaceTheNewerRows(RadioListAnswerFormTest.Path.MANUAL_REFRESH)

    @Test
    fun aListStoredByTheHttpCacheIsNotTakenByTheLiveDataLoad() =
        aStoredListDoesNotReplaceTheNewerRows(RadioListAnswerFormTest.Path.LIVE_DATA)

    private fun aFreshStoredListDoesNotKeepTheServerFromBeingAsked(path: RadioListAnswerFormTest.Path) {
        primeTheCacheThenSave(3600)
        assertTheCacheHoldsTheStoredList()
        fixture.answer = { fixture.ok(""","internetRadioStations":{"internetRadioStation":[{"id":"n1","name":"New","streamUrl":"http://s/n1"}]}""") }

        val result = fixture.load(path)

        fixture.assertOneRequestThatAsksTheServer("$path")
        assertEquals("$path: rows", listOf("n1:New"), fixture.rows().getValue(RadioTabFixture.SERVER))
        val shown = if (path == RadioListAnswerFormTest.Path.LIVE_DATA) result.shown else result.answers.single()
        assertTrue("$path: the new list is shown: $shown", "New" in shown && "Older" !in shown)
        if (path != RadioListAnswerFormTest.Path.LIVE_DATA) assertEquals("$path", listOf(false), result.outcomes)
    }

    @Test
    fun aStoredListStillFreshDoesNotHoldBackTheTabLoad() =
        aFreshStoredListDoesNotKeepTheServerFromBeingAsked(RadioListAnswerFormTest.Path.TAB_LOAD)

    @Test
    fun aStoredListStillFreshDoesNotHoldBackTheManualRefresh() =
        aFreshStoredListDoesNotKeepTheServerFromBeingAsked(RadioListAnswerFormTest.Path.MANUAL_REFRESH)

    @Test
    fun aStoredListStillFreshDoesNotHoldBackTheLiveDataLoad() =
        aFreshStoredListDoesNotKeepTheServerFromBeingAsked(RadioListAnswerFormTest.Path.LIVE_DATA)

    @Test
    fun anEmptyContainerOrAnEmptyListClearsThisServersStationsOnly() {
        for (payload in listOf(""","internetRadioStations":{}""", ""","internetRadioStations":{"internetRadioStation":[]}""")) {
            for (path in RadioListAnswerFormTest.Path.values()) {
                fixture.reset()
                fixture.seed()
                fixture.answer = { fixture.ok(payload) }
                val others = fixture.rows().filterKeys { it != RadioTabFixture.SERVER }

                val result = fixture.load(path)

                val rows = fixture.rows()
                assertEquals("$payload $path: this server", emptyList<String>(), rows.getValue(RadioTabFixture.SERVER))
                assertEquals("$payload $path: the rest", others, rows.filterKeys { it != RadioTabFixture.SERVER })
                if (path != RadioListAnswerFormTest.Path.LIVE_DATA) assertEquals("$payload $path", listOf(false), result.outcomes)
                assertTrue("$payload $path: supported", fixture.supported())
                if (path == RadioListAnswerFormTest.Path.MANUAL_REFRESH) {
                    assertTrue("a real list makes the waiting change due", fixture.nextAttempt() < RadioTabFixture.LATER)
                    assertEquals(1, fixture.outboxWork.get())
                }
            }
        }
    }

    /** What the car reads: an answer the HTTP cache alone served proves nothing, whatever its status. */
    @Test
    fun anAnswerOfTheHttpCacheAloneIsNoEvidenceAndRecordsNothing() {
        fixture.connectivity(true)
        val list = ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"One","streamUrl":"http://s/1"}]}"""
        val answers = mapOf(
            "an ok list" to { fixture.ok(list, "max-age=86400") },
            "a missing route" to {
                MockResponse.Builder().code(404).addHeader("Cache-Control", "max-age=86400").body("404 page not found").build()
            },
        )
        for ((what, answer) in answers) {
            fixture.connectivity(true)
            App.getContext().cacheDir.deleteRecursively()
            subsonic.signIn() // a client of its own, with the emptied cache
            fixture.answer = answer
            val call = { App.getSubsonicClientInstance(false).internetRadioClient.getInternetRadioStations().execute() }
            call()
            fixture.connectivity(false)

            val stored = call()

            assertNull("$what: served by the cache", stored.raw().networkResponse)
            assertNotNull("$what: served by the cache", stored.raw().cacheResponse)
            val evidence = AnswerEvidenceClassifier.classify(stored)
            assertEquals(what, AnswerEvidence.CacheOnly, evidence)
            fixture.capabilities.record(RadioCapabilities.LIST, evidence)
            assertEquals(what, false, fixture.supported())
        }
    }
}

/** One radio tab over a real database and client: the stations of two servers and the device, and one waiting edit. */
internal class RadioTabFixture {
    val mock = MockWebServer()
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    val outboxWork = AtomicInteger()

    @Volatile
    var answer: () -> MockResponse = { MockResponse.Builder().code(599).build() }

    private lateinit var store: ServerProfileStore
    lateinit var capabilities: OperationCapabilities
    private lateinit var radio: RadioRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private val changes = ServerChangeCounter()

    fun start(subsonic: SubsonicClientRule) {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answer()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        capabilities = OperationCapabilities(store, { SERVER }, managed = RadioCapabilities.OPERATIONS)
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = appDatabase()
        appDatabase(database)
        radio = object : RadioRepository(capabilities, store, { SERVER }, changes) {
            override fun executeInBackground(work: Runnable) = work.run()
            override fun requestOutboxWork() {
                outboxWork.incrementAndGet()
            }
        }
    }

    fun stop() {
        mock.shutdown()
        appDatabase(databaseBefore)
        database.close()
    }

    private fun appDatabase(): AppDatabase? =
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    fun reset() {
        database.internetRadioStationDao().deleteAll()
        store.remove(SERVER)
        outboxWork.set(0)
        requests.clear()
    }

    fun seed() {
        val dao = database.internetRadioStationDao()
        fun cache(server: String, id: String, name: String, source: String = InternetRadioStationCache.SOURCE_SUBSONIC) =
            dao.insertFor(server, InternetRadioStationCache(id = id, name = name, streamUrl = "http://s/$id", source = source))
        cache(SERVER, "a1", "Saved one")
        cache(SERVER, "a2", "Saved two")
        cache(OTHER, "b1", "Theirs")
        cache("", "local_1", "My own", InternetRadioStationCache.SOURCE_LOCAL)
        val edit = """{"key":"a1","serverId":"a1","action":"update","name":"Edited here","stream":"http://s/a1"}"""
        runBlocking {
            database.outboxDao().put(OutboxEntry(SERVER, "radio:a1", "rev-1", RadioOutbox.KIND, "radio:a1", edit, 1L, LATER, 3, "retry"))
        }
    }

    fun ok(payload: String, cacheControl: String? = null): MockResponse =
        MockResponse.Builder()
            .addHeader("Content-Type", "application/json")
            .apply { if (cacheControl != null) addHeader("Cache-Control", cacheControl) }
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$payload}}""")
            .build()

    /** The saved rows of each partition, as `id:name`. */
    fun rows(): Map<String, List<String>> = listOf(SERVER, OTHER, "").associateWith { server ->
        database.internetRadioStationDao().getAll(server).map { "${it.id}:${it.name}" }.sorted()
    }

    /** What the tab shows from the saved rows: with the waiting changes applied. */
    fun saved(): List<String> {
        val names = CopyOnWriteArrayList<List<String>>()
        radio.readSavedStations(Consumer { list -> names += list.map { it.name.orEmpty() } })
        waitFor("the saved read") { names.isNotEmpty() }
        return names.single()
    }

    class Result(val answers: List<List<String>>, val outcomes: List<Boolean>, val shown: List<String>)

    fun load(path: RadioListAnswerFormTest.Path): Result {
        val answers = CopyOnWriteArrayList<List<String>>()
        val outcomes = CopyOnWriteArrayList<Boolean>()
        val onAnswered = Consumer<List<InternetRadioStation>> { list -> answers += list.map { it.name.orEmpty() } }
        val onOutcome = Consumer<Boolean> { outcomes += it }
        var shown = emptyList<String>()
        when (path) {
            RadioListAnswerFormTest.Path.TAB_LOAD -> radio.getInternetRadioStations(onAnswered, onOutcome)
            RadioListAnswerFormTest.Path.MANUAL_REFRESH -> radio.refreshInternetRadioStations(onAnswered, onOutcome)
            RadioListAnswerFormTest.Path.LIVE_DATA -> {
                val live = radio.getInternetRadioStations()
                var emissions = 0
                live.observeForever { list ->
                    emissions++
                    shown = list.map { it.name.orEmpty() }
                }
                // The list starts empty; what the load posts is the second value, or the first one when it was there already.
                waitFor("the list") { emissions >= 2 || shown.isNotEmpty() }
                return Result(answers, outcomes, shown)
            }
        }
        waitFor("the outcome") { outcomes.isNotEmpty() }
        return Result(answers, outcomes, shown)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    fun supported(): Boolean = store.get(SERVER).supportedOperations.containsKey(RadioCapabilities.LIST)

    fun nextAttempt(): Long = runBlocking { database.outboxDao().get(SERVER, "radio:a1")!!.nextAttemptAt }

    fun assertNothingRecordedNorReleased(what: String) {
        assertTrue("$what: nothing recorded", store.get(SERVER).supportedOperations.isEmpty())
        assertTrue("$what: nothing recorded", store.get(SERVER).unsupportedOperations.isEmpty())
        assertEquals("$what: the waiting change is not made due", LATER, nextAttempt())
        assertEquals("$what: the outbox is not asked", 0, outboxWork.get())
    }

    fun assertOneRequestThatAsksTheServer(what: String) {
        assertEquals("$what: requests", 1, requests.size)
        assertEquals("$what: revalidated by the server, and may be kept for offline readers", "no-cache", requests.single().headers["Cache-Control"])
    }

    fun connectivity(online: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertEquals(online, CacheUtil.isConnected())
    }

    companion object {
        const val SERVER = "srv-radio-form"
        const val OTHER = "srv-radio-other"
        const val LATER = 9_000_000_000_000L
    }
}
