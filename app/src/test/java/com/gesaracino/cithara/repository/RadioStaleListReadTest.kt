package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.radio.RadioRevision
import com.gesaracino.cithara.library.radio.RadioStationValue
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * OBR-004 (REM-006): a station-list read that started before the acknowledgement of a change and is committed after it
 * must not undo it in the cache. The REAL [RadioRepository] (its test constructor; the cache writer is the body of
 * `replaceCache`) and the REAL [RadioOutbox], [OutboxProcessor] and [OutboxStore] share one [RadioRevision]; the server
 * is a MockWebServer whose FIRST list answer (a snapshot of the stations as they were when the read started) is held by a
 * barrier. Later answers show the server as it is. A read that crossed a write is not written and is requested once more.
 * Isolated: local counter, database and server; the [AppDatabase] singleton is swapped for the test and restored.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class RadioStaleListReadTest {
    private val mock = MockWebServer()
    @get:Rule val subsonic = SubsonicClientRule.forMockServer(mock)
    @get:Rule val instantTaskExecutor = InstantTaskExecutorRule()
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private lateinit var radio: RadioRepository
    private val changes = ServerChangeCounter()
    private val revision = RadioRevision()
    private val profiles = ServerProfileStore(FakeSharedPreferences())
    private val release = CountDownLatch(1)
    private val listRequests = AtomicInteger()
    private val reached = CountDownLatch(1)
    @Volatile private var failList = false

    /** The server's stations; the outbox's read and write stand-ins and the list answers use it. */
    private val serverStations = CopyOnWriteArrayList<RadioStationValue>()

    private fun answer(list: List<RadioStationValue>) = """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[""" +
        list.joinToString(",") { """{"id":"${it.id}","name":"${it.name}","streamUrl":"${it.stream}"}""" } + "]}}}"

    @Before fun setUp() {
        serverStations += listOf(RadioStationValue("s1", "Ns1", "http://stream/s1", null), RadioStationValue("s2", "Ns2", "http://stream/s2", null))
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val snapshot = answer(serverStations.toList())   // the server as it is when the request arrives
                if (listRequests.incrementAndGet() == 1) { reached.countDown(); release.await(30, TimeUnit.SECONDS) }
                else if (failList) return MockResponse.Builder().code(500).build()
                return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(snapshot).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        // The app keeps the first database it is given for the whole process: it takes its own before this one is put in.
        com.gesaracino.cithara.library.LibraryGraph.database
        databaseBefore = appDatabase(); appDatabase(database)
        val dao = database.internetRadioStationDao()
        radio = RadioRepositoryHarnessFactory.create(
            OperationCapabilities(profiles, { SERVER }, managed = RadioCapabilities.OPERATIONS), profiles, { SERVER }, changes,
            RadioRepositoryHarnessFactory.CacheReplacer { id, list -> database.runInTransaction { dao.deleteSubsonic(id); dao.deleteSubsonic(""); dao.insertAllFor(id, list) } },
            RadioRepositoryHarnessFactory.Submitter { _, _, _, _, _, _, _, done -> done.accept(false) },
            revision,
        )
        database.serverDao().insertNew(Server(SERVER, SERVER, "user", "secret", "https://example.test", 0, false, null))
        dao.insertAllFor(SERVER, serverStations.map { InternetRadioStationCache(id = it.id, name = it.name, streamUrl = it.stream) })
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, caps)
        assertTrue(CacheUtil.isConnected())
    }

    @After fun tearDown() { release.countDown(); mock.shutdown(); appDatabase(databaseBefore); database.close() }
    private fun appDatabase(): AppDatabase? = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?
    private fun appDatabase(value: AppDatabase?) { AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value) }
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) { shadowOf(Looper.getMainLooper()).idle(); if (condition()) return; check(System.nanoTime() < deadline) { "Timed out waiting for $what" }; Thread.sleep(10) }
    }

    private val outbox by lazy { RadioOutbox(database, changes, { RadioRead.Fresh(serverStations.toList()) }, { _, rev, operation, params ->
        fun p(name: String) = params.first { it.first == name }.second
        when (operation) {
            WriteOperation.DELETE_INTERNET_RADIO_STATION -> serverStations.removeIf { it.id == p("id") }
            WriteOperation.UPDATE_INTERNET_RADIO_STATION -> {
                val index = serverStations.indexOfFirst { it.id == p("id") }
                serverStations[index] = RadioStationValue(p("id"), p("name"), p("streamUrl"), null)
            }
            WriteOperation.CREATE_INTERNET_RADIO_STATION -> serverStations += RadioStationValue("s3", p("name"), p("streamUrl"), null)
            else -> error("unexpected $operation")
        }
        WriteResult.Confirmed(rev)
    }, { false }, { OperationCapabilities(profiles, { it }, managed = RadioCapabilities.OPERATIONS) }, radioRevision = revision) }

    private fun cache(): Map<String, String?> = database.internetRadioStationDao().getAll().associate { it.id to it.name }

    /** Starts a list read, holds it at the server, runs [change] and the processor (the acknowledgement), then releases it. */
    private fun staleReadAcrossAcknowledgement(change: suspend () -> Unit): Map<String, String?> {
        val outcomes = CopyOnWriteArrayList<Boolean>()
        radio.refreshInternetRadioStations(Consumer { }, Consumer { outcomes += it })
        assertTrue("the first list request reached the server", reached.await(20, TimeUnit.SECONDS))
        runBlocking {
            change()
            OutboxProcessor(database.outboxDao(), OutboxStore(database, changes), changes, listOf(outbox)).run(SERVER)
            assertTrue("the change was acknowledged", database.outboxDao().forKindSync(SERVER, RadioOutbox.KIND).isEmpty())
        }
        release.countDown()
        waitFor("the list outcome") { outcomes.isNotEmpty() }
        assertEquals("the list was requested once more after the crossed read", 2, listRequests.get())
        return cache()
    }

    @Test fun aDeleteAcknowledgedDuringAListReadIsNotUndone() {
        val cache = staleReadAcrossAcknowledgement { assertTrue(outbox.delete(SERVER, changes.current(SERVER), "s1")) }
        assertEquals("the deleted station must not come back", mapOf("s2" to "Ns2"), cache)
    }

    @Test fun anEditAcknowledgedDuringAListReadIsNotUndone() {
        val cache = staleReadAcrossAcknowledgement { assertTrue(outbox.edit(SERVER, changes.current(SERVER), "s1", "Edited", "http://stream/s1", null)) }
        assertEquals("the edit must not revert", mapOf("s1" to "Edited", "s2" to "Ns2"), cache)
    }

    @Test fun aCreateAcknowledgedDuringAListReadIsNotUndone() {
        val cache = staleReadAcrossAcknowledgement { assertNotNull(outbox.create(SERVER, changes.current(SERVER), "New", "http://stream/s3", null)) }
        assertEquals("the created station must not vanish", mapOf("s1" to "Ns1", "s2" to "Ns2", "s3" to "New"), cache)
    }

    @Test fun anUnrelatedReadStillWritesTheCacheAndIsNotRepeated() {
        serverStations += RadioStationValue("s9", "Ns9", "http://stream/s9", null)   // another client added one: the answer is the server's
        val outcomes = CopyOnWriteArrayList<Boolean>()
        radio.refreshInternetRadioStations(Consumer { }, Consumer { outcomes += it })
        assertTrue(reached.await(20, TimeUnit.SECONDS))
        release.countDown()
        waitFor("the list outcome") { outcomes.isNotEmpty() }
        assertEquals(listOf(false), outcomes.toList())
        assertEquals("no repeat", 1, listRequests.get())
        assertEquals(mapOf("s1" to "Ns1", "s2" to "Ns2", "s9" to "Ns9"), cache())
    }

    /** Sends a list read that the server holds, and a second one that it answers at once. */
    private fun twoReadsTheOlderHeld(older: CopyOnWriteArrayList<Boolean>, newer: CopyOnWriteArrayList<Boolean>) {
        radio.refreshInternetRadioStations(Consumer { }, Consumer { older += it })
        assertTrue("the first list request reached the server", reached.await(20, TimeUnit.SECONDS))
        serverStations += RadioStationValue("s9", "Ns9", "http://stream/s9", null)
        radio.refreshInternetRadioStations(Consumer { }, Consumer { newer += it })
        waitFor("the newer list outcome") { newer.isNotEmpty() }
    }

    @Test fun anOlderListAnswerThatComesLastIsNotSavedOverTheNewerOne() {
        val older = CopyOnWriteArrayList<Boolean>()
        val newer = CopyOnWriteArrayList<Boolean>()
        twoReadsTheOlderHeld(older, newer)
        assertEquals(mapOf("s1" to "Ns1", "s2" to "Ns2", "s9" to "Ns9"), cache())
        release.countDown()
        waitFor("the older list outcome") { older.isNotEmpty() }
        assertEquals("the older list must not be saved", mapOf("s1" to "Ns1", "s2" to "Ns2", "s9" to "Ns9"), cache())
        assertEquals("the newer list is there: not a failure", listOf(false), older.toList())
    }

    @Test fun anOvertakenListReadHandsOverTheSavedListAndNotItsOwn() {
        val shown = CopyOnWriteArrayList<List<String?>>()
        val outcomes = CopyOnWriteArrayList<Boolean>()
        radio.refreshInternetRadioStations(Consumer { list -> shown += list.map { it.id } }, Consumer { outcomes += it })
        assertTrue(reached.await(20, TimeUnit.SECONDS))
        serverStations += RadioStationValue("s9", "Ns9", "http://stream/s9", null)
        val newer = CopyOnWriteArrayList<Boolean>()
        radio.refreshInternetRadioStations(Consumer { }, Consumer { newer += it })
        waitFor("the newer list outcome") { newer.isNotEmpty() }
        release.countDown()
        waitFor("the older list outcome") { outcomes.isNotEmpty() }
        assertEquals(listOf(listOf<String?>("s1", "s2", "s9")), shown.toList())
    }

    @Test fun anOvertakenListReadOfTheOtherFormNeitherSavesNorShowsItsOwnList() {
        val older = radio.getInternetRadioStations()
        assertTrue(reached.await(20, TimeUnit.SECONDS))
        serverStations += RadioStationValue("s9", "Ns9", "http://stream/s9", null)
        val newer = CopyOnWriteArrayList<Boolean>()
        radio.refreshInternetRadioStations(Consumer { }, Consumer { newer += it })
        waitFor("the newer list outcome") { newer.isNotEmpty() }
        release.countDown()
        waitFor("the older list") { !older.value.isNullOrEmpty() }
        assertEquals(listOf("s1", "s2", "s9"), older.value!!.map { it.id })
        assertEquals(mapOf("s1" to "Ns1", "s2" to "Ns2", "s9" to "Ns9"), cache())
    }

    @Test fun anOlderListAnswerIsSavedWhenTheNewerReadFailed() {
        cacheEmptied()
        val older = CopyOnWriteArrayList<Boolean>()
        val newer = CopyOnWriteArrayList<Boolean>()
        radio.refreshInternetRadioStations(Consumer { }, Consumer { older += it })
        assertTrue(reached.await(20, TimeUnit.SECONDS))
        failList = true
        radio.refreshInternetRadioStations(Consumer { }, Consumer { newer += it })
        waitFor("the newer list outcome") { newer.isNotEmpty() }
        assertEquals(listOf(true), newer.toList())
        release.countDown()
        waitFor("the older list outcome") { older.isNotEmpty() }
        assertEquals(mapOf("s1" to "Ns1", "s2" to "Ns2"), cache())
    }

    private fun cacheEmptied() = database.internetRadioStationDao().deleteSubsonic(SERVER)

    private companion object { const val SERVER = "srv-p4-radio" }
}
