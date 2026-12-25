package com.gesaracino.cithara.repository

import com.gesaracino.cithara.library.LibraryGraph
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.radio.RadioOutbox
import kotlinx.coroutines.runBlocking
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.function.Consumer

/**
 * AOS-8. The reporting variant of the radio list and the saved read that the Radio tab opens with, through the
 * real Subsonic client against a local mock server and a real in-memory database.
 *
 * - An ok answer replaces the server's cache (SYNC-002) and delivers the list with the stations of the device;
 *   an ok answer without stations delivers the device's stations only; both report false.
 * - A failed call changes nothing, delivers nothing and reports true. "Not supported" (an answer or a record) is
 *   an answer with nothing: the saved and device stations are delivered and false is reported.
 * - An answer for a server that is no longer active is not delivered and reports true; its cache is still written.
 * - The saved read shows the active server's rows and the device's, never another server's.
 *
 * The old signature keeps its behaviour: `RadioServerCacheTest` and `RadioRepositoryEditTest` cover it.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class RadioReportingLoadTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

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

    private val queue = LinkedBlockingQueue<MockResponse>()

    @Volatile
    private var offline = false

    /** While set, the server holds its answer until the latch is released (a request in flight). */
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

    private fun station(id: String, name: String) =
        "{\"id\":\"$id\",\"name\":\"$name\",\"streamUrl\":\"http://stream/$id\"}"

    // ---- the cache ----

    private fun cache(server: String, id: String, name: String, source: String = InternetRadioStationCache.SOURCE_SUBSONIC) {
        dao.insertFor(server, InternetRadioStationCache(id = id, name = name, streamUrl = "http://stream/$id", source = source))
    }

    private fun onDevice(id: String, name: String) = cache("", id, name, InternetRadioStationCache.SOURCE_LOCAL)

    private fun rows(server: String): List<String> = dao.getAll(server).map { "${it.source}:${it.id}" }.sorted()

    private fun seedTwoServers() {
        cache(SERVER_A, "a1", "A one")
        cache(SERVER_A, "a2", "A two")
        cache(SERVER_B, "b1", "B one")
        onDevice("local_1", "My own")
    }

    // ---- what the repository reports ----

    /** Everything the repository handed back, in order. */
    private class Calls {
        val answers = CopyOnWriteArrayList<List<String>>()
        val outcomes = CopyOnWriteArrayList<Boolean>()

        /** What happened, in order: "answer" before the outcome it belongs to. */
        val order = CopyOnWriteArrayList<String>()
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

    /** Asks as the tab does and waits until the outcome came. [beforeAnswer] runs while the request is held. */
    private fun load(beforeAnswer: () -> Unit = {}): Calls {
        val calls = Calls()
        val release = CountDownLatch(1)
        gate = release
        try {
            radio.getInternetRadioStations(
                Consumer { list ->
                    calls.answers += list.map { it.name.orEmpty() }
                    calls.order += "answer"
                },
                Consumer { failed ->
                    calls.outcomes += failed
                    calls.order += "outcome:$failed"
                },
            )
            beforeAnswer()
        } finally {
            release.countDown()
            gate = null
        }
        waitFor("the outcome") { calls.outcomes.isNotEmpty() }
        offline = false
        return calls
    }

    private fun readSaved(): List<List<String>> {
        val reads = CopyOnWriteArrayList<List<String>>()
        radio.readSavedStations(Consumer { list -> reads += list.map { it.name.orEmpty() } })
        waitFor("the saved read") { reads.isNotEmpty() }
        return reads
    }

    @Test
    fun savedReadQueuedOnMainIsDiscardedAfterChange() {
        val counter = ServerChangeCounter()
        val main = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        radio = object : RadioRepository(OperationCapabilities(store, { active }, { 1_700_000_000_000L }, RadioCapabilities.OPERATIONS), store, { active }, counter) {
            override fun postToMain(work: Runnable) { main.add(work) }
        }
        cache(SERVER_A, "old", "Old")
        val answers = mutableListOf<List<String>>()
        radio.readSavedStations { list -> answers += list.map { it.name.orEmpty() } }
        val old = checkNotNull(main.poll(5, TimeUnit.SECONDS))
        counter.changed(SERVER_A)
        old.run()
        assertTrue(answers.isEmpty())
        radio.readSavedStations { list -> answers += list.map { it.name.orEmpty() } }
        checkNotNull(main.poll(5, TimeUnit.SECONDS)).run()
        assertEquals(listOf(listOf("Old")), answers)
    }

    @Test
    fun queuedRadioWriteCannotRecreateRowsAfterPurge() {
        val counter = ServerChangeCounter()
        val writes = java.util.concurrent.LinkedBlockingQueue<Runnable>()
        radio = object : RadioRepository(OperationCapabilities(store, { active }, { 1_700_000_000_000L }, RadioCapabilities.OPERATIONS), store, { active }, counter) {
            override fun executeCacheWrite(work: Runnable) { writes.add(work) }
        }
        enqueueStations(station("old", "Old"))
        radio.getInternetRadioStations(Consumer { }, Consumer { })
        val oldWrite = checkNotNull(writes.poll(5, TimeUnit.SECONDS))
        counter.forget(SERVER_A)
        Thread(oldWrite).apply { start(); join(5000) }
        assertTrue(rows(SERVER_A).isEmpty())
        enqueueStations(station("fresh", "Fresh"))
        radio.getInternetRadioStations(Consumer { }, Consumer { })
        val freshWrite = checkNotNull(writes.poll(5, TimeUnit.SECONDS))
        Thread(freshWrite).apply { start(); join(5000) }
        assertEquals(listOf("subsonic:fresh"), rows(SERVER_A))
    }

    @Test
    fun cacheCommitAndServerChangesAreOrderedAndStaleAnswersAreDropped() {
        val counter = ServerChangeCounter()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val changed = CountDownLatch(1)
        val changeStarted = CountDownLatch(1)
        val writes = CopyOnWriteArrayList<String>()
        radio = RadioRepository(OperationCapabilities(store, { active }, { 1_700_000_000_000L }, RadioCapabilities.OPERATIONS), store, { active }, counter) { server, stations ->
            writes += stations.single().id
            if (stations.single().id == "old") {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            database.runInTransaction {
                dao.deleteSubsonic(server)
                dao.deleteSubsonic("")
                dao.insertAllFor(server, stations)
            }
        }
        val old = Calls()
        enqueueStations(station("old", "Old"))
        radio.getInternetRadioStations(Consumer { old.answers += it.map { station -> station.name.orEmpty() } }, Consumer { old.outcomes += it })
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val changeThread = Thread {
            changeStarted.countDown()
            counter.changed(SERVER_A)
            changed.countDown()
        }
        try {
            changeThread.start()
            assertTrue(changeStarted.await(5, TimeUnit.SECONDS))
            counter.changed(SERVER_B)
            assertTrue(counter.current(SERVER_B) > 0)
            assertFalse(changed.await(100, TimeUnit.MILLISECONDS))
            assertFalse(counter.counts.value.containsKey(SERVER_A))
        } finally {
            release.countDown()
        }
        assertTrue(changed.await(5, TimeUnit.SECONDS))
        changeThread.join(5000)
        waitFor("old outcome") { old.outcomes.isNotEmpty() }
        assertTrue(old.answers.isEmpty())
        assertEquals(listOf(true), old.outcomes)

        // Hold the response until its captured epoch is stale, before it reaches the writer.
        val responseGate = CountDownLatch(1)
        gate = responseGate
        enqueueStations(station("stale", "Stale"))
        val stale = Calls()
        radio.getInternetRadioStations(Consumer { stale.answers += it.map { station -> station.name.orEmpty() } }, Consumer { stale.outcomes += it })
        // The first request has already entered the writer; consume it before waiting for this request.
        assertTrue(mock.takeRequest(5, TimeUnit.SECONDS) != null)
        assertTrue(mock.takeRequest(5, TimeUnit.SECONDS) != null)
        counter.forget(SERVER_A)
        responseGate.countDown()
        gate = null
        waitFor("stale outcome") { stale.outcomes.isNotEmpty() }
        assertTrue(stale.answers.isEmpty())
        assertEquals(listOf(true), stale.outcomes)
        assertEquals(listOf("old"), writes)

        // Another server's change must not invalidate an in-flight response for A.
        enqueueStations(station("fresh", "Fresh"))
        val fresh = load { counter.changed(SERVER_B) }
        assertEquals(listOf(listOf("Fresh")), fresh.answers)
        assertEquals(listOf(false), fresh.outcomes)
        assertEquals(listOf("old", "fresh"), writes)
        assertEquals(listOf("subsonic:fresh"), rows(SERVER_A))
    }

    // ==== an answer ======================================================================================

    @Test
    fun anOkAnswerReplacesTheServersCacheAndIsDeliveredWithTheStationsOfTheDeviceThenReportsFalse() {
        seedTwoServers()
        enqueueStations(station("a2", "A two renamed"), station("a3", "Another"))

        val calls = load()

        assertEquals(listOf(listOf("A two renamed", "Another", "My own")), calls.answers)
        assertEquals(listOf(false), calls.outcomes)
        assertEquals("the list comes before the outcome", listOf("answer", "outcome:false"), calls.order)
        assertEquals(listOf("subsonic:a2", "subsonic:a3"), rows(SERVER_A))
        assertEquals(listOf("subsonic:b1"), rows(SERVER_B))
        assertEquals(listOf("local:local_1"), rows(""))
    }

    @Test
    fun anOkAnswerWithoutStationsEmptiesTheServersCacheAndDeliversTheDeviceStationsOnly() {
        for (answer in listOf<() -> Unit>(
            { enqueueOk(""","internetRadioStations":{}""") },
            { enqueueOk(""","internetRadioStations":{"internetRadioStation":[]}""") },
        )) {
            dao.deleteAll()
            queue.clear()
            seedTwoServers()
            answer()

            val calls = load()

            assertEquals(listOf(listOf("My own")), calls.answers)
            assertEquals(listOf(false), calls.outcomes)
            assertEquals(emptyList<String>(), rows(SERVER_A))
            assertEquals(listOf("subsonic:b1"), rows(SERVER_B))
        }
    }

    @Test
    fun anOkAnswerWithoutStationsAndWithoutDeviceStationsDeliversAnEmptyList() {
        cache(SERVER_A, "a1", "A one")
        enqueueOk(""","internetRadioStations":{}""")

        val calls = load()

        assertEquals(listOf(emptyList<String>()), calls.answers)
        assertEquals(listOf(false), calls.outcomes)
        assertEquals(emptyList<String>(), rows(SERVER_A))
    }

    // ==== a failure ======================================================================================

    @Test
    fun aFailedRequestDeliversNothingKeepsTheCacheAndReportsTrue() {
        val failures: Map<String, () -> Unit> = mapOf(
            "an HTTP error" to { enqueueJson("", code = 500) },
            "a failed status" to { enqueueFailed(40, "Wrong username or password") },
            "a status that is neither ok nor failed" to { enqueueJson("""{"subsonic-response":{"status":"unknown","version":"1.16.1"}}""") },
            "an answer without an envelope" to { enqueueJson("{}") },
            "an ok answer without the list node" to { enqueueOk() },
            "no connection" to { offline = true },
        )
        for ((what, enqueue) in failures) {
            dao.deleteAll()
            queue.clear()
            seedTwoServers()
            enqueue()

            val calls = load()

            assertEquals(what, emptyList<List<String>>(), calls.answers)
            assertEquals(what, listOf(true), calls.outcomes)
            assertEquals("$what: the cache is untouched", listOf("subsonic:a1", "subsonic:a2"), rows(SERVER_A))
            assertEquals("$what: the device's station is untouched", listOf("local:local_1"), rows(""))
        }
    }

    // ==== an answer that looks like "not supported" =======================================================

    @Test
    fun anOperationTheServerDoesNotHaveIsAFailureAndNothingIsEmptied() {
        seedTwoServers()
        enqueueFailed(0, "Not implemented")

        val calls = load()

        assertEquals(emptyList<List<String>>(), calls.answers)
        assertEquals(listOf(true), calls.outcomes)
        assertEquals("nothing is emptied", listOf("subsonic:a1", "subsonic:a2"), rows(SERVER_A))
    }

    @Test
    fun anHttp501IsAFailure() {
        seedTwoServers()
        enqueueJson("", code = 501)

        val calls = load()

        assertEquals(listOf(true), calls.outcomes)
        assertEquals(emptyList<List<String>>(), calls.answers)
    }

    @Test
    fun twoAutomaticLoadsAgainstAmpachesErrorZeroSendTwoRequestsReportFailureAndStoreNothing() {
        seedTwoServers()
        repeat(2) {
            enqueueFailed(0, "Error creating response.")
            val calls = load()
            assertEquals(listOf(true), calls.outcomes)
            assertEquals(emptyList<List<String>>(), calls.answers)
        }

        assertEquals(2, mock.requestCount)
        assertTrue(store.get(SERVER_A).unsupportedOperations.isEmpty())
        assertTrue(store.get(SERVER_A).supportedOperations.isEmpty())
    }

    @Test
    fun aServerWhoseApiPredatesTheListIsNotAskedAndAnswersWithTheSavedStations() {
        seedTwoServers()
        store.put(SERVER_A, ServerProfile(apiVersion = "1.8.0"))

        val calls = load()

        assertEquals("no request is sent", 0, mock.requestCount)
        assertEquals(listOf(listOf("A one", "A two", "My own")), calls.answers)
        assertEquals(listOf(false), calls.outcomes)
    }

    @Test
    fun aServerWhoseApiPredatesTheListWithNothingSavedAnswersWithAnEmptyList() {
        store.put(SERVER_A, ServerProfile(apiVersion = "1.8.0"))

        val calls = load()

        assertEquals(listOf(emptyList<String>()), calls.answers)
        assertEquals(listOf(false), calls.outcomes)
    }

    // ==== the manual refresh =============================================================================

    private val outboxWorkRequests = java.util.concurrent.atomic.AtomicInteger()

    /** A repository whose background work runs at once and whose outbox work request is counted. */
    private fun manualRadio() = object : RadioRepository(
        OperationCapabilities(store, { active }, { 1_700_000_000_000L }, RadioCapabilities.OPERATIONS), store, { active }) {
        override fun executeInBackground(work: Runnable) = work.run()
        override fun requestOutboxWork() { outboxWorkRequests.incrementAndGet() }
    }.also { radio = it }

    private fun refresh(): Calls {
        val calls = Calls()
        radio.refreshInternetRadioStations(
            Consumer { list -> calls.answers += list.map { it.name.orEmpty() } },
            Consumer { failed -> calls.outcomes += failed },
        )
        waitFor("the outcome of the refresh") { calls.outcomes.isNotEmpty() }
        return calls
    }

    private fun queue(kind: String, key: String, state: String, nextAttemptAt: Long) = runBlocking {
        database.outboxDao().put(OutboxEntry(SERVER_A, key, "rev-$key", kind, key, "{}", 1L, nextAttemptAt, 3, state))
    }

    private fun nextAttempt(key: String) = runBlocking { database.outboxDao().get(SERVER_A, key)!!.nextAttemptAt }

    @Test
    fun theManualRefreshAsksEvenWhereTheApiVersionSaysTheListIsMissing() {
        seedTwoServers()
        store.put(SERVER_A, ServerProfile(apiVersion = "1.8.0"))
        manualRadio()
        enqueueStations(station("a9", "Nine"))

        val calls = refresh()

        assertEquals(1, mock.requestCount)
        assertEquals(listOf(false), calls.outcomes)
        assertEquals(listOf(listOf("My own", "Nine")), calls.answers)
        assertTrue("a success is remembered", store.get(SERVER_A).supportedOperations.containsKey(RadioCapabilities.LIST))
    }

    @Test
    fun anOkManualRefreshMakesTheRadioChangesDueAndLeavesOtherKindsAlone() {
        manualRadio()
        queue(RadioOutbox.KIND, "radio:r1", "retry", 9_000_000_000_000L)
        queue("rating", "rating:x", "retry", 9_000_000_000_000L)
        queue(RadioOutbox.KIND, "radio:r2", "refused", 9_000_000_000_000L)
        enqueueStations(station("a1", "A one"))

        refresh()
        waitFor("the radio change due") { nextAttempt("radio:r1") < 9_000_000_000_000L }

        assertEquals(9_000_000_000_000L, nextAttempt("rating:x"))
        assertEquals("only a backed-off change is made due", 9_000_000_000_000L, nextAttempt("radio:r2"))
        waitFor("the outbox asked to work") { outboxWorkRequests.get() == 1 }
    }

    @Test
    fun aFailedManualRefreshChangesNoCapabilityAndReleasesNothing() {
        manualRadio()
        queue(RadioOutbox.KIND, "radio:r1", "retry", 9_000_000_000_000L)
        enqueueFailed(0, "Error creating response.")

        val calls = refresh()

        assertEquals(listOf(true), calls.outcomes)
        assertTrue(store.get(SERVER_A).supportedOperations.isEmpty())
        assertTrue(store.get(SERVER_A).unsupportedOperations.isEmpty())
        assertEquals(9_000_000_000_000L, nextAttempt("radio:r1"))
        assertEquals(0, outboxWorkRequests.get())
    }

    // ==== the server that was asked ======================================================================

    @Test
    fun anAnswerForAServerThatIsNoLongerActiveIsNotDeliveredButItsCacheIsWritten() {
        active = SERVER_A
        enqueueStations(station("a1", "A one"))

        // The request is made for server A; the user switches while it is in flight.
        val calls = load { active = SERVER_B }

        assertEquals(emptyList<List<String>>(), calls.answers)
        assertEquals(listOf(true), calls.outcomes)
        assertEquals(listOf("subsonic:a1"), rows(SERVER_A))
        assertEquals(emptyList<String>(), rows(SERVER_B))
    }

    @Test
    fun theRecordOfAHeldAnswerGoesToTheServerThatWasAsked() {
        active = SERVER_A
        enqueueStations(station("a1", "A one"))

        load { active = SERVER_B }

        assertEquals(setOf("getInternetRadioStations"), store.get(SERVER_A).supportedOperations.keys)
        assertTrue("nothing is learnt about the server switched to", store.get(SERVER_B).supportedOperations.isEmpty())
    }

    @Test
    fun aHeldAnswerReleasedAfterTheServerEntryWasEditedRecordsNothing() {
        active = SERVER_A
        enqueueStations(station("a1", "A one"))

        // An edit of the address or the user keeps the entry's id and purges its library.
        load {
            runBlocking {
                LibraryGraph.serverChangeCounter.beginPurge(SERVER_A)
                LibraryGraph.serverChangeCounter.endPurge(SERVER_A)
            }
        }

        assertTrue(store.get(SERVER_A).supportedOperations.isEmpty())
        assertEquals("the old library's stations are not written either", emptyList<String>(), rows(SERVER_A))
    }

    // ==== the saved read =================================================================================

    @Test
    fun theSavedReadGivesTheServersCachedStationsAndTheDevicesByNameWithoutAnyRequest() {
        seedTwoServers()

        assertEquals(listOf(listOf("A one", "A two", "My own")), readSaved())

        assertEquals("nothing is asked", 0, mock.requestCount)
        assertEquals("nothing is written", listOf("subsonic:a1", "subsonic:a2"), rows(SERVER_A))
    }

    @Test
    fun theSavedReadNeverShowsAnotherServersStations() {
        cache(SERVER_A, "a1", "A one")
        active = SERVER_B

        assertEquals(listOf(emptyList<String>()), readSaved())
    }

    @Test
    fun theSavedReadShowsTheDevicesStationsUnderEveryServer() {
        onDevice("local_1", "My own")
        cache(SERVER_A, "a1", "A one")
        for (server in listOf(SERVER_A, SERVER_B)) {
            active = server
            assertTrue(server, readSaved().single().contains("My own"))
        }
    }

    @Test
    fun theSavedReadGivesTheRowsCachedBeforeSchema30OnlyWhileTheServerHasNoCacheOfItsOwn() {
        cache("", "old1", "Old one")
        onDevice("local_1", "My own")
        assertEquals(listOf(listOf("My own", "Old one")), readSaved())

        cache(SERVER_A, "a1", "A one")
        assertEquals(listOf(listOf("A one", "My own")), readSaved())
    }

    @Test
    fun aSavedReadForAServerThatIsNoLongerActiveIsDropped() {
        cache(SERVER_A, "a1", "A one")
        val reads = CopyOnWriteArrayList<List<String>>()

        radio.readSavedStations(Consumer { list -> reads += list.map { it.name.orEmpty() } })
        active = SERVER_B
        // The copy is delivered on the main thread: give it every chance to arrive.
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertEquals(emptyList<List<String>>(), reads)
    }

    private companion object {
        const val SERVER_A = "srv-a"
        const val SERVER_B = "srv-b"
    }
}
