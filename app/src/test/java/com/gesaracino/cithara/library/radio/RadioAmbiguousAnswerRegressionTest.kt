package com.gesaracino.cithara.library.radio

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * An answer to the radio list that does not prove the server lacks internet radio (Ampache's error 0 "Error
 * creating response.", a gateway's 404, 410 or 501 without a Subsonic body) is a failure of that request only. It
 * must not be read as "not supported" and nothing may be recorded about the operation, so the next request is sent
 * and, when the server then answers normally, the list is read at once (not after a record has expired).
 *
 * Two readers are covered, each against a stand-in server whose first answer is the odd one and whose next answer
 * is a normal list:
 * - the read that comes before every queued radio write ([RadioSnapshotReader]);
 * - the Radio tab's list through the production [RadioRepository] and the app's client.
 *
 * It uses only entry points that keep their signature across the change of how a capability is decided, so the same
 * class runs on the code before it (where these answers were recorded as "not supported" for seven days) and after.
 * Every assertion of a case is checked, so a failing run lists everything that is wrong, not the first thing.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class RadioAmbiguousAnswerRegressionTest {
    private val serverId = "radio-ambiguous-test"
    private val mock = MockWebServer()

    @get:Rule
    val collector = ErrorCollector()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private var databaseBefore: AppDatabase? = null
    private var database: AppDatabase? = null
    private var restoreActiveServer: (() -> Unit)? = null

    @Before
    fun start() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        ServerProfileStore().remove(serverId)
    }

    @After
    fun stop() {
        restoreActiveServer?.invoke()
        ServerProfileStore().remove(serverId)
        mock.shutdown()
        database?.let {
            appDatabase(databaseBefore)
            it.close()
        }
    }

    // ---- the answers ----

    private val ampacheError0 = """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"ampache","serverVersion":"8.4.0","openSubsonic":true,"error":{"code":0,"message":"Error creating response.","helpUrl":"https://host.invalid/api/subsonic"}}}"""
    private val normalList = """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[{"id":"1","name":"Normal station","streamUrl":"http://stream.test/1"}]}}}"""

    private fun json(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
    private fun ampache() = json(ampacheError0)
    private fun notFound() = MockResponse.Builder().code(404).addHeader("Content-Type", "text/plain").body("404 page not found").build()
    private fun bare(code: Int) = MockResponse.Builder().code(code).build()
    private fun normal() = json(normalList)

    // ---- the pieces ----

    private fun reader(): RadioSnapshotReader {
        val row = Server(serverId, "reader", "user", "secret", "http://127.0.0.1:${mock.port}", 0, false, null)
        val dao = Proxy.newProxyInstance(ServerDao::class.java.classLoader, arrayOf(ServerDao::class.java)) { _, method, _ ->
            if (method.name == "getById") row else throw UnsupportedOperationException(method.name)
        } as ServerDao
        return RadioSnapshotReader(LibraryRemoteDataSourceFactory(dao))
    }

    private fun check(message: String, assertion: () -> Unit) {
        collector.checkSucceeds {
            try {
                assertion()
            } catch (e: AssertionError) {
                throw AssertionError("$message: ${e.message}", e)
            }
            null
        }
    }

    private fun oldRecordExists(): Boolean =
        RadioCapabilities.forServer(serverId).state("getInternetRadioStations") == CapabilityState.NOT_SUPPORTED ||
            ServerProfileStore().get(serverId).unsupportedOperations.isNotEmpty()

    /** The first answer is [odd], then a normal list: the read is not "unsupported", records nothing, and the next read is sent and fresh. */
    private fun readerCase(odd: MockResponse) = runBlocking {
        mock.enqueue(odd)
        mock.enqueue(normal())
        val reader = reader()

        val first = reader.read(serverId)
        check("the read of the odd answer must not be Unsupported (it was $first)") { assertFalse(first is RadioRead.Unsupported) }
        check("the odd answer must leave no capability record") { assertFalse(oldRecordExists()) }

        val second = reader.read(serverId)
        check("the read after the odd answer must send a request") { assertEquals(2, mock.requestCount) }
        check("the read after the odd answer must be Fresh (it was $second)") {
            assertTrue(second is RadioRead.Fresh)
            assertEquals(listOf("Normal station"), (second as RadioRead.Fresh).stations.map { it.name })
        }
    }

    @Test fun aReadAnsweredWithAmpachesErrorZeroIsNotUnsupportedAndRecoversAtOnce() = readerCase(ampache())

    @Test fun aReadAnsweredWith404PlainTextIsNotUnsupportedAndRecoversAtOnce() = readerCase(notFound())

    @Test fun aReadAnsweredWith410WithoutABodyIsNotUnsupportedAndRecoversAtOnce() = readerCase(bare(410))

    @Test fun aReadAnsweredWith501WithoutABodyIsNotUnsupportedAndRecoversAtOnce() = readerCase(bare(501))

    // ---- the Radio tab's list: the production repository and the app's client ----

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    /**
     * `ActiveServer` keeps its observer for the process and binds it to the preferences of the first Robolectric
     * application that touched it; a later test has new preferences, so the id written by the sign-in would not be
     * the one `ActiveServer.current()` reads. The id is written to the preferences the observer reads, which is where
     * the production code reads it. Returns what to put back.
     */
    private fun writeActiveServerToObserverPreferences(): () -> Unit {
        val holder = ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }.get(ActiveServer) as Lazy<*>
        val observer = holder.value!!
        val prefs = observer.javaClass.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as android.content.SharedPreferences
        val before = prefs.getString(com.gesaracino.cithara.util.Preferences.SERVER_ID, null)
        prefs.edit().putString(com.gesaracino.cithara.util.Preferences.SERVER_ID, serverId).commit()
        return { prefs.edit().apply { if (before == null) remove(com.gesaracino.cithara.util.Preferences.SERVER_ID) else putString(com.gesaracino.cithara.util.Preferences.SERVER_ID, before) }.commit() }
    }

    private fun tabCase(odd: MockResponse) {
        // Bind LibraryGraph.database (a lazy that keeps its first value for the whole JVM) to the app's own database before it is swapped for a test one that is closed later.
        com.gesaracino.cithara.library.LibraryGraph.database
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?
        appDatabase(database)
        subsonic.signIn()
        restoreActiveServer = writeActiveServerToObserverPreferences()
        check("the test's server must be the active one") { assertEquals(serverId, ActiveServer.current()) }
        mock.enqueue(odd)
        mock.enqueue(normal())
        val radio = RadioRepository()

        val firstShown = load(radio)
        check("the first load must report a failure (the server did not answer with a list)") { assertTrue(firstShown.outcomes.single()) }
        check("the odd answer must leave no capability record") { assertFalse(oldRecordExists()) }

        val secondShown = load(radio)
        check("two loads must send two requests") { assertEquals(2, mock.requestCount) }
        check("the second load must show the server's station (it showed ${secondShown.answers})") {
            assertEquals(listOf(listOf("Normal station")), secondShown.answers)
            assertFalse(secondShown.outcomes.single())
        }
        check("no capability record after the recovery") { assertFalse(oldRecordExists()) }
    }

    private class Shown {
        val answers = CopyOnWriteArrayList<List<String>>()
        val outcomes = CopyOnWriteArrayList<Boolean>()
    }

    /** Asks as the Radio tab does and waits (bounded, the main looper running) for the one outcome. */
    private fun load(radio: RadioRepository): Shown {
        val shown = Shown()
        radio.getInternetRadioStations(
            Consumer<List<InternetRadioStation>> { list -> shown.answers += list.map { it.name.orEmpty() } },
            Consumer<Boolean> { failed -> shown.outcomes += failed },
        )
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (shown.outcomes.isEmpty()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "timed out waiting for the outcome of the radio list" }
            Thread.sleep(10)
        }
        return shown
    }

    @Test fun theRadioTabListAnsweredWithAmpachesErrorZeroIsAskedAgainAndRecordsNothing() = tabCase(ampache())

    @Test fun theRadioTabListAnsweredWith404IsAskedAgainAndRecordsNothing() = tabCase(notFound())
}
