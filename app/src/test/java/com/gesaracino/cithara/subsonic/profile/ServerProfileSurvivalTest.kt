@file:kotlin.OptIn(ExperimentalOkHttpApi::class, ExperimentalCoroutinesApi::class) // mockwebserver3 is experimental
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.ReconnectCounter
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.radio.RadioSnapshotReader
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

/**
 * What a stored server profile survives, whose it is, and when the server is asked again. The production refresher and
 * fetcher (the real HTTP client) run against a local mock server, with the real profile store; the edits and the
 * deletion are the production ones of `ServerRepository`. The refresher runs on virtual time: the test waits for a
 * request by running the tasks that are due until the fetch has returned, and holds an answer with a latch.
 */
@RunWith(AndroidJUnit4::class)
class ServerProfileSurvivalTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Volatile private var ping: () -> MockResponse = { pinged("1") }
    @Volatile private var extensions: () -> MockResponse = { listed("songLyrics") }
    /** Holds the next ping, once: [Hold.arrived] when it is in, answered after [Hold.release]. */
    @Volatile private var hold: Hold? = null
    private val pings = CopyOnWriteArrayList<String>()

    private class Hold(val answer: () -> MockResponse) {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
    }

    private lateinit var store: ServerProfileStore
    private lateinit var database: AppDatabase
    private var previousDatabase: AppDatabase? = null
    private val active = MutableStateFlow<String?>(null)
    private val connection = ReconnectCounter()
    /** Attempts begun (counted as the refresher asks, so it is known at once that one did not start) and ended. */
    private val begun = AtomicInteger()
    private val fetched = AtomicInteger()
    private var now = 1_700_000_000_000L

    /** Rows of the tests that need no database. */
    private val rows = HashMap<String, Server>()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.requestUrl!!.pathSegments.last()) {
                    "ping" -> {
                        pings += request.requestUrl!!.encodedPath
                        val held = hold
                        if (held == null) {
                            ping()
                        } else {
                            hold = null
                            held.arrived.countDown()
                            check(held.release.await(10, TimeUnit.SECONDS))
                            held.answer()
                        }
                    }
                    "getOpenSubsonicExtensions" -> extensions()
                    "getInternetRadioStations" -> {
                        val held = hold
                        if (held != null) {
                            hold = null
                            held.arrived.countDown()
                            check(held.release.await(10, TimeUnit.SECONDS))
                        }
                        json("""{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{}}}""")
                    }
                    else -> page(500)
                }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        // The production deletion also cancels the server's folder downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        store = ServerProfileStore()
        IDS.forEach(store::remove)
        previousDatabase = appDatabase()
        database = LibraryGraph.database
        appDatabase(database)
        removeRows()
    }

    /** Room refuses the test's (main) thread. */
    private fun <T> io(block: () -> T): T = runBlocking(Dispatchers.IO) { block() }

    private fun removeRows() = io {
        IDS.forEach { id -> database.serverDao().getById(id)?.let(database.serverDao()::delete) }
    }

    @After
    fun tearDown() {
        hold?.release?.countDown()
        scope.cancel()
        scheduler.runCurrent()
        removeRows()
        IDS.forEach(store::remove)
        appDatabase(previousDatabase)
        mock.shutdown()
    }

    private fun appDatabase(): AppDatabase? =
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    // ---- the server

    private fun json(body: String, cacheControl: String? = null): MockResponse {
        val answer = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body)
        if (cacheControl != null) answer.addHeader("Cache-Control", cacheControl)
        return answer.build()
    }

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private fun pinged(version: String, cacheControl: String? = null) = json(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"$version","openSubsonic":true}}""",
        cacheControl,
    )

    private fun extensionsAnswer(member: String) =
        json("""{"subsonic-response":{"status":"ok","version":"1.16.1"$member}}""")

    private fun listed(vararg names: String) = extensionsAnswer(
        ""","openSubsonicExtensions":[${names.joinToString(",") { """{"name":"$it","versions":[1]}""" }}]""")

    private fun errorZero() =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Not implemented"}}}""")

    private fun noAnswer() = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    private val address get() = mock.url("/").toString().trimEnd('/')

    private fun row(id: String, path: String = "", user: String = "tester", lowSecurity: Boolean = false) =
        Server(id, id, user, "synthetic", address + path, 0, lowSecurity, null)

    // ---- the refresher

    private fun start(
        servers: suspend (String) -> Server? = { rows[it] },
        changes: ServerChangeCounter = ServerChangeCounter(scope),
    ) {
        val real = NetworkProfileFetcher()
        ServerProfileRefresher(
            activeServerId = active,
            servers = servers,
            fetcher = { server ->
                begun.incrementAndGet()
                real.fetch(server).also { fetched.incrementAndGet() }
            },
            store = store,
            legacy = object : LegacyOpenSubsonicFlags {
                override fun write(openSubsonic: Boolean, extensions: List<com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension>) {
                    legacyNames = extensions.map { it.name }
                }

                override fun clear() {
                    legacyNames = emptyList()
                }
            },
            scope = scope,
            dispatchers = dispatchers,
            clock = { now },
            changes = changes,
            reconnects = connection.count,
        ).start()
    }

    /** The refresher over the database and the epochs that the production edits use. */
    private fun startOnDatabase() =
        start({ id -> io { database.serverDao().getById(id) } }, LibraryGraph.serverChangeCounter)

    private var legacyNames: List<String?> = emptyList()

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            scheduler.runCurrent()
            if (condition()) return
            check(System.nanoTime() < deadline) { "timed out: $what" }
            Thread.sleep(1)
        }
    }

    /** Waits until [count] fetches have returned and what they led to has run. */
    private fun awaitFetches(count: Int) = await("fetch $count, ${fetched.get()} done") { fetched.get() >= count }

    /** Lets the wait of a change of server pass. */
    private fun passDebounce() {
        scheduler.runCurrent()
        scheduler.advanceTimeBy(ServerProfileRefresher.DEBOUNCE_MILLIS + 1)
        scheduler.runCurrent()
    }

    private fun switchTo(id: String?) {
        active.value = id
        passDebounce()
    }

    /** Signs out and in again, which refreshes whatever succeeded before, and waits for it. */
    private fun refreshAgain(id: String) {
        val done = fetched.get()
        switchTo(null)
        switchTo(id)
        awaitFetches(done + 1)
    }

    private fun reconnect() {
        connection.connectedChanged(false)
        connection.connectedChanged(true)
        scheduler.runCurrent()
    }

    private fun signedInAndRefreshed(id: String = A): ServerProfile {
        rows[id] = row(id)
        start()
        switchTo(id)
        awaitFetches(1)
        val profile = store.get(id)
        assertEquals("premise", setOf("songLyrics"), profile.extensions.keys)
        assertEquals("premise", now, profile.refreshedAt)
        return profile
    }

    private fun radioState(id: String) = ServerOperations.forServer(id, store).state(RADIO)

    private fun learnRadio(id: String) = store.update(id) {
        it.copy(supportedOperations = it.supportedOperations + (RADIO to SupportedOperation(now, it.serverVersion)))
    }

    // ---- a failed or unclear refresh

    @Test
    fun aFailedPingChangesNothing() {
        signedInAndRefreshed()
        learnRadio(A)
        val before = store.get(A)
        val failures = listOf<Pair<String, () -> MockResponse>>(
            "no answer" to { noAnswer() },
            "500" to { page(500) },
            "a text 404" to { page(404) },
            "malformed" to { json("<html></html>") },
            "error 0" to { errorZero() },
        )
        now += 1_000

        for ((label, failure) in failures) {
            ping = failure
            refreshAgain(A)
            assertEquals(label, before, store.get(A))
            assertEquals("$label: legacy flags", listOf("songLyrics"), legacyNames)
        }
        assertTrue(ServerPolicies.createsSeparatePlaylistForSameName(store.get(A)))
    }

    @Test
    fun anAnswerFromTheCacheChangesNothing() {
        // Plain password sign-in, so that the same request line comes back and the cache can answer it.
        rows[A] = row(A, lowSecurity = true)
        ping = { pinged("1", "max-age=3600") }
        start()
        switchTo(A)
        awaitFetches(1)
        val before = store.get(A)
        assertEquals(setOf("songLyrics"), before.extensions.keys)
        now += 1_000
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance())
        val asked = pings.size

        refreshAgain(A)

        assertEquals("nothing reached the server", asked, pings.size)
        assertEquals(before, store.get(A))
    }

    @Test
    fun anUnclearExtensionsAnswerStoresThePingAndKeepsTheKnownExtensions() {
        signedInAndRefreshed()
        learnRadio(A)
        val before = store.get(A)
        val failures = listOf<Pair<String, () -> MockResponse>>(
            "no answer" to { noAnswer() },
            "500" to { page(500) },
            "a text 404" to { page(404) },
            "410" to { page(410) },
            "501" to { page(501) },
            "malformed" to { json("<html></html>") },
            "error 0" to { errorZero() },
            "error 70" to { json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"x"}}}""") },
            "no member" to { extensionsAnswer("") },
            "a null member" to { extensionsAnswer(""","openSubsonicExtensions":null""") },
        )
        now += 1_000

        for ((label, failure) in failures) {
            extensions = failure
            refreshAgain(A)
            assertEquals(label, before, store.get(A))
        }
        assertEquals(CapabilityState.SUPPORTED, radioState(A))
    }

    @Test
    fun aNewServerVersionWithoutAClearExtensionsAnswerClearsTheExtensionsAndTheRadioRecord() {
        val first = signedInAndRefreshed()
        learnRadio(A)
        now += 1_000
        ping = { pinged("2") }
        extensions = { page(500) }

        refreshAgain(A)

        val profile = store.get(A)
        assertEquals("2", profile.serverVersion)
        assertTrue(profile.extensions.isEmpty())
        assertEquals("not a success", first.refreshedAt, profile.refreshedAt)
        assertEquals(CapabilityState.UNKNOWN, radioState(A))
        assertEquals(emptyList<String>(), legacyNames)
    }

    @Test
    fun anEmptyListIsNone() {
        signedInAndRefreshed()
        now += 1_000
        extensions = { listed() }

        refreshAgain(A)

        assertTrue(store.get(A).extensions.isEmpty())
        assertEquals(now, store.get(A).refreshedAt)
    }

    @Test
    fun aSwitchShowsTheStoredFactsOfThatServerToTheReaderOfTheOldFlags() {
        signedInAndRefreshed()
        store.put(B, ServerProfile(openSubsonic = true, extensions = mapOf("formPost" to listOf(1)), refreshedAt = 1L))
        rows[B] = row(B, "/b")
        ping = { page(500) }

        switchTo(B)
        awaitFetches(2)
        assertEquals(listOf("formPost"), legacyNames)

        switchTo(A)
        awaitFetches(3)
        assertEquals(listOf("songLyrics"), legacyNames)
    }

    // ---- when the server is asked again

    @Test
    fun startedOfflineOneReconnectMakesOneAttemptAndAFailureWaitsForTheNext() {
        rows[A] = row(A)
        ping = { noAnswer() }
        connection.connectedChanged(false)
        start()
        switchTo(A)
        awaitFetches(1)

        connection.connectedChanged(true)
        awaitFetches(2)
        assertEquals(2, pings.size)

        scheduler.advanceTimeBy(DAY)
        scheduler.runCurrent()
        assertEquals("no timer", 2, begun.get())
        assertEquals(2, pings.size)

        ping = { pinged("1") }
        reconnect()
        awaitFetches(3)
        assertEquals(setOf("songLyrics"), store.get(A).extensions.keys)

        reconnect()
        scheduler.advanceTimeBy(DAY)
        reconnect()
        assertEquals("nothing after a success", 3, begun.get())
        assertEquals(3, pings.size)
    }

    @Test
    fun reconnectsDuringAnAttemptStartNothingMore() {
        rows[A] = row(A)
        ping = { page(500) }
        start()
        switchTo(A)
        awaitFetches(1)
        val held = Hold { page(500) }
        hold = held

        reconnect()
        await("the attempt is out") { held.arrived.count == 0L }
        reconnect()
        reconnect()
        held.release.countDown()
        awaitFetches(2)
        scheduler.advanceTimeBy(DAY)
        scheduler.runCurrent()

        assertEquals(2, begun.get())
        assertEquals(2, pings.size)
        reconnect()
        awaitFetches(3)
    }

    @Test
    fun anUnclearExtensionsAnswerIsNotASuccess() {
        rows[A] = row(A)
        extensions = { page(501) }
        start()
        switchTo(A)
        awaitFetches(1)
        assertEquals("navidrome", store.get(A).type)

        extensions = { listed("songLyrics") }
        reconnect()
        awaitFetches(2)

        assertEquals(setOf("songLyrics"), store.get(A).extensions.keys)
    }

    @Test
    fun anAddressThatChangedSinceTheSuccessIsAskedAtTheNextReconnect() {
        signedInAndRefreshed()
        rows[A] = row(A, "/moved")

        reconnect()
        awaitFetches(2)

        assertEquals("/moved/rest/ping", pings.last())
    }

    @Test
    fun aProfileRemovedSinceTheSuccessIsAskedAtTheNextReconnect() {
        signedInAndRefreshed()
        store.remove(A)

        reconnect()
        awaitFetches(2)

        assertEquals(setOf("songLyrics"), store.get(A).extensions.keys)
    }

    // ---- the profile belongs to the entry as it is

    private fun insert(server: Server) = io { database.serverDao().insertNew(server) }

    private fun edit(server: Server, confirmedSameLibrary: Boolean = false) = io {
        ServerRepository.UpdateThreadSafe(database.serverDao(), server, null, confirmedSameLibrary, true).run()
    }

    private fun delete(server: Server) = io { ServerRepository.DeleteThreadSafe(database.serverDao(), server).run() }

    private val stored = ServerProfile(openSubsonic = true, type = "gonic", serverVersion = "0", refreshedAt = 1L,
        extensions = mapOf("formPost" to listOf(1)),
        supportedOperations = mapOf(RADIO to SupportedOperation(1L, "0")))

    @Test
    fun anEditOfTheAddressOrTheUserRemovesTheProfileOfAnEntryNeverRefreshedSinceTheStart() {
        insert(row(A))
        insert(row(B, "/b"))
        store.put(A, stored)
        store.put(B, stored)

        edit(row(A, "/elsewhere"))
        edit(row(B, "/b", user = "someone"))

        assertEquals(ServerProfile.EMPTY, store.get(A))
        assertEquals(ServerProfile.EMPTY, store.get(B))
    }

    @Test
    fun anEditThatKeepsTheLibraryKeepsTheProfile() {
        insert(row(A))
        store.put(A, stored)

        edit(row(A, "/elsewhere"), confirmedSameLibrary = true)
        edit(row(A, "/elsewhere").copy(serverName = "Renamed", password = "another"))

        assertEquals(stored, store.get(A))
    }

    /** Holds the refresh of [A], runs [meanwhile], releases it and lets it end. */
    private fun answerHeldAcross(meanwhile: () -> Unit) {
        insert(row(A))
        store.put(A, stored)
        val held = Hold { pinged("1") }
        hold = held
        startOnDatabase()
        switchTo(A)
        await("the request is out") { held.arrived.count == 0L }

        meanwhile()
        held.release.countDown()
        awaitFetches(1)
    }

    @Test
    fun anUndisturbedHeldAnswerIsStored() {
        answerHeldAcross {}

        assertEquals("1", store.get(A).serverVersion)
        assertEquals(setOf("songLyrics"), store.get(A).extensions.keys)
    }

    @Test
    fun anAnswerHeldAcrossADeletionLeavesNothing() {
        answerHeldAcross { delete(row(A)) }

        assertEquals(ServerProfile.EMPTY, store.get(A))
    }

    @Test
    fun anAnswerHeldAcrossAnEditToAnotherAddressIsDropped() {
        answerHeldAcross { edit(row(A, "/elsewhere")) }

        assertEquals(ServerProfile.EMPTY, store.get(A))
    }

    @Test
    fun anAnswerHeldAcrossAnEditThereAndBackIsDropped() {
        // The row is as it was asked, but the library was purged twice in between.
        answerHeldAcross {
            edit(row(A, "/elsewhere"))
            edit(row(A))
        }

        assertEquals(ServerProfile.EMPTY, store.get(A))
    }

    @Test
    fun anAnswerHeldAcrossAnEditThatKeepsTheLibraryIsDropped() {
        answerHeldAcross { edit(row(A, "/elsewhere"), confirmedSameLibrary = true) }

        assertEquals(stored, store.get(A))
    }

    @Test
    fun anAnswerHeldAcrossASwitchThereAndBackIsNeverStored() {
        insert(row(A))
        insert(row(B, "/b"))
        val held = Hold { pinged("held") }
        hold = held
        startOnDatabase()
        switchTo(A)
        await("the request is out") { held.arrived.count == 0L }

        switchTo(B)
        await("b is stored") { store.get(B).serverVersion == "1" }
        switchTo(A)
        await("a is stored") { store.get(A).serverVersion == "1" }
        held.release.countDown()
        scheduler.runCurrent()

        assertEquals("1", store.get(A).serverVersion)
        assertEquals("1", store.get(B).serverVersion)
    }

    // ---- the radio record of a held station list

    /** Holds a station list read of [A], as a delivery makes it, runs [meanwhile] and releases it. */
    private fun stationListHeldAcross(meanwhile: () -> Unit): RadioRead = runBlocking {
        insert(row(A))
        val held = Hold { page(500) }
        hold = held
        val changes = LibraryGraph.serverChangeCounter
        val reader = RadioSnapshotReader(LibraryRemoteDataSourceFactory(database.serverDao()))
        val delivery = OutboxDelivery(A, changes.current(A), null, changes)
        val read = async(Dispatchers.IO + delivery) { reader.read(A) }
        assertTrue(held.arrived.await(10, TimeUnit.SECONDS))

        meanwhile()
        held.release.countDown()
        read.await()
    }

    @Test
    fun aHeldStationListRecordsForTheServerAskedAfterASwitch() {
        stationListHeldAcross { Preferences.setServerId(DEFAULT_OTHER) }

        assertEquals(CapabilityState.SUPPORTED, radioState(A))
        assertTrue(store.get(DEFAULT_OTHER).supportedOperations.isEmpty())
    }

    @Test
    fun aHeldStationListRecordsNothingAfterAnEditToAnotherAddressOrADeletion() {
        stationListHeldAcross { edit(row(A, "/elsewhere")) }
        assertEquals(ServerProfile.EMPTY, store.get(A))

        removeRows()
        stationListHeldAcross { delete(row(A)) }
        assertEquals(ServerProfile.EMPTY, store.get(A))
    }

    private companion object {
        const val A = "survival-a"
        const val B = "survival-b"
        const val DEFAULT_OTHER = "survival-other"
        val IDS = listOf(A, B, DEFAULT_OTHER)
        const val RADIO = "getInternetRadioStations"
        const val DAY = 24 * 60 * 60 * 1_000L
    }
}
