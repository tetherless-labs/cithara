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
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * The Radio tab's list requests, with nothing remembered about failures (AC-029.1, AC-029.5): every automatic load and
 * every pull asks the server once, however many requests failed before; offline nothing is sent, the load fails
 * and the saved stations show with the stations of the device.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class RadioListRequestsTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private lateinit var store: ServerProfileStore
    private lateinit var radio: RadioRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private val queue = LinkedBlockingQueue<MockResponse>()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                queue.poll(5, TimeUnit.SECONDS) ?: MockResponse.Builder().code(500).body("nothing queued").build()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = appDatabase()
        appDatabase(database)
        val dao = database.internetRadioStationDao()
        radio = RadioRepositoryHarnessFactory.create(
            OperationCapabilities(store, { SERVER }, managed = RadioCapabilities.OPERATIONS), store, { SERVER }, ServerChangeCounter(),
            RadioRepositoryHarnessFactory.CacheReplacer { id, list -> database.runInTransaction { dao.deleteSubsonic(id); dao.deleteSubsonic(""); dao.insertAllFor(id, list) } },
            RadioRepositoryHarnessFactory.Submitter { _, _, _, _, _, _, _, done -> done.accept(false) },
        )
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

    private fun stationsJson(vararg ids: String) =
        """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[${ids.joinToString(",") { """{"id":"$it","name":"N$it","streamUrl":"http://stream/$it"}""" }}]}}}"""

    private fun enqueueJson(body: String, code: Int = 200, vararg headers: Pair<String, String>) {
        val builder = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json")
        headers.forEach { (name, value) -> builder.addHeader(name, value) }
        queue.add(builder.body(body).build())
    }

    private fun enqueueFresh(body: String, etag: String) =
        enqueueJson(body, 200, "Cache-Control" to "max-age=86400", "ETag" to etag)

    private fun enqueueFailed(code: Int) =
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""")

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private class Calls {
        val answers = CopyOnWriteArrayList<List<String>>()
        val outcomes = CopyOnWriteArrayList<Boolean>()
    }

    private fun load(manual: Boolean = false): Calls {
        val calls = Calls()
        val onAnswered = Consumer<List<com.gesaracino.cithara.subsonic.models.InternetRadioStation>> { calls.answers += it.map { s -> s.name.orEmpty() } }
        val onOutcome = Consumer<Boolean> { calls.outcomes += it }
        if (manual) radio.refreshInternetRadioStations(onAnswered, onOutcome) else radio.getInternetRadioStations(onAnswered, onOutcome)
        waitFor("the outcome") { calls.outcomes.isNotEmpty() }
        return calls
    }

    private fun connectivity(online: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertEquals(online, CacheUtil.isConnected())
    }

    @Test
    fun noEarlierFailureStopsTheNextAutomaticLoadFromAsking() {
        connectivity(true)
        repeat(6) { n ->
            enqueueFailed(0)
            assertEquals("load ${n + 1} failed", listOf(true), load().outcomes)
            assertEquals("load ${n + 1} sent exactly one request", n + 1, mock.requestCount)
        }
        enqueueJson(stationsJson("r1"))

        val calls = load()

        assertEquals(7, mock.requestCount)
        assertEquals(listOf(false), calls.outcomes)
        assertEquals(listOf(listOf("Nr1")), calls.answers)
    }

    @Test
    fun aPullAfterFailuresAsksOnceAndShowsTheServersList() {
        connectivity(true)
        repeat(4) { enqueueJson("", 503); load() }
        enqueueJson(stationsJson("r2"))

        val calls = load(manual = true)

        assertEquals("one request for the pull", 5, mock.requestCount)
        assertEquals(listOf(false), calls.outcomes)
        assertEquals(listOf(listOf("Nr2")), calls.answers)
    }

    /**
     * Without a network nothing is sent, although the server here would answer. The saved stations and the
     * stations of the device are shown from the saved rows; the list the HTTP cache still holds is not taken,
     * and the load is a failed one.
     */
    @Test
    fun offlineTheSavedStationsAndTheLocalOnesAreStillShownAndNothingIsSent() {
        connectivity(true)
        enqueueFresh(stationsJson("r1"), "\"v1\"")
        assertEquals(listOf(false), load().outcomes)
        val dao = database.internetRadioStationDao()
        dao.insert(InternetRadioStationCache(id = "l1", name = "Mine", streamUrl = "http://stream/l1", source = InternetRadioStationCache.SOURCE_LOCAL))
        dao.insertFor(SERVER, InternetRadioStationCache(id = "r1", name = "Newer", streamUrl = "http://stream/r1"))
        connectivity(false)
        repeat(3) { enqueueJson(stationsJson("leaked")) } // what a request that got through would be answered with

        val automatic = load()
        val pulled = load(manual = true)
        val saved = CopyOnWriteArrayList<List<String>>()
        radio.readSavedStations(Consumer { list -> saved += list.map { it.name.orEmpty() } })
        waitFor("the saved stations") { saved.isNotEmpty() }
        val shown = radio.getInternetRadioStations()
        waitFor("the stations") { shown.value?.isNotEmpty() == true }

        assertEquals("offline: nothing sent", 1, mock.requestCount)
        assertEquals(listOf(true), automatic.outcomes)
        assertEquals(listOf(true), pulled.outcomes)
        assertEquals("no stored answer is delivered", emptyList<List<String>>(), automatic.answers + pulled.answers)
        for (names in listOf(saved.single(), shown.value!!.map { it.name.orEmpty() })) {
            assertEquals("the saved list and the local station", listOf("Mine", "Newer"), names)
        }
    }

    private companion object {
        const val SERVER = "srv-radio-list-requests"
    }
}
