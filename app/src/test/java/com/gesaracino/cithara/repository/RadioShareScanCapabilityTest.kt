package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.interfaces.ScanCallback
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.repository.RadioRepository.WriteResult.Kind
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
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
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * APP-CAP-001. [SharingRepository], [ScanRepository] and [RadioRepository] stop asking a server only where its API
 * version or documentation says it has no such operation: they then give what they give without it. An answer that
 * looks like "not supported" is a failure like any other: nothing is remembered and the next call is sent. Runs the
 * real Subsonic client against a local mock server, so the assertions are on the request count of the server, over the
 * real capabilities with an in-memory profile store. Every call is awaited by the end it reports.
 *
 * The answers are inline JSON shaped like the evidence notes (docs/api/evidence, not in the
 * repository): LMS has no internet radio and no shares (server-lms.md lines 116 and 211-215: HTTP 200,
 * error 0 "Not implemented"); Gonic has no shares (server-gonic.md lines 61 and 150: HTTP 200, error 70
 * "view not found"); Nextcloud Music has no shares and no startScan (server-nextcloud-music.md lines
 * 82, 169 and 171: HTTP 200, error 0 "Requested action X is not supported"); Navidrome answers HTTP
 * 501 to an operation it does not implement (server-navidrome.md line 79).
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class RadioShareScanCapabilityTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    // On the JVM Retrofit calls back on the client's thread, not the main one as on Android: the
    // lists are set from that thread.
    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val now = 1_700_000_000_000L
    private var active: String? = "srv-a"
    private lateinit var store: ServerProfileStore
    private lateinit var radio: RadioRepository
    private lateinit var sharing: SharingRepository
    private lateinit var scan: ScanRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        radio = RadioRepository(OperationCapabilities(store, { active }, { now }, RadioCapabilities.OPERATIONS))
        val operations = OperationCapabilities(store, { active }, { now }, ServerOperations.MANAGED)
        sharing = SharingRepository(operations)
        scan = ScanRepository(operations)

        // The radio list reads the stations of the device: a real database, in memory.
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

    // --- the mock server and the main looper ---

    private fun enqueueJson(body: String) {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
    }

    private fun enqueueOk(extra: String = "") =
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""")

    private fun enqueueFailed(code: Int, message: String) =
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}""")

    /** Lets the client's thread and the main looper (where Retrofit delivers its answers) run until [condition] holds. */
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    private fun nothingRecorded(server: String? = active) {
        val profile = store.get(server!!)
        assertTrue(profile.unsupportedOperations.isEmpty())
        assertTrue(profile.supportedOperations.isEmpty())
    }

    @Test
    fun shareWritesReportConfirmedOutcomes() {
        var result: Boolean? = null
        enqueueOk()
        sharing.updateShare("s1", "Description", null) { result = it }
        waitFor("update outcome") { result != null }
        assertEquals(true, result)

        result = null
        enqueueFailed(40, "rejected")
        sharing.deleteShare("s1") { result = it }
        waitFor("revoke failure") { result != null }
        assertEquals(false, result)

        result = null
        mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
        sharing.deleteShare("s1") { result = it }
        waitFor("transport failure") { result != null }
        assertEquals(false, result)
    }

    // --- the operations as the repositories send them ---

    /** An operation as a screen asks for it; [run] hands over once whether it succeeded. */
    private class Op(val name: String, val run: ((Boolean) -> Unit) -> Unit)

    private fun scanCallback(end: (Boolean) -> Unit) = object : ScanCallback {
        override fun onSuccess(isScanning: Boolean, count: Long?) = end(true)
        override fun onFailed(result: ActionResult) = end(false)
        override fun onRequested() = end(true)
    }

    private fun shareOps() = listOf(
        Op("getShares") { end -> sharing.getShares { failed -> end(!failed) } },
        Op("createShare") { end -> sharing.createShare("al-1", "Album", null) { result -> end(result == ActionResult.DONE) } },
        Op("updateShare") { end -> sharing.updateShare("s1", "Album", null) { end(it) } },
        Op("deleteShare") { end -> sharing.deleteShare("s1") { end(it) } },
    )

    private fun scanOps() = listOf(
        Op("startScan") { end -> scan.startScan(scanCallback(end)) },
        Op("getScanStatus") { end -> scan.getScanStatus(scanCallback(end)) },
    )

    private fun allOps() = shareOps() + scanOps()

    private fun succeeded(op: Op): Boolean {
        var seen: Boolean? = null
        op.run { seen = it }
        waitFor(op.name) { seen != null }
        return seen!!
    }

    /** Asks for the saved and the server's stations and waits for the end of the load. */
    private fun loadRadio(): Boolean {
        var failed: Boolean? = null
        radio.getInternetRadioStations({}, { failed = it })
        waitFor("the radio load") { failed != null }
        return failed!!
    }

    /** One way a server says it lacks an operation: enqueues the answer to [Op.name]. */
    private class Shape(val server: String, val enqueue: (RadioShareScanCapabilityTest, String) -> Unit)

    private val shapes = listOf(
        // LMS: HTTP 200, error 0 "Not implemented" (server-lms.md lines 116, 211-215).
        Shape("LMS") { t, _ -> t.enqueueFailed(0, "Not implemented") },
        // Gonic: HTTP 200, error 70 "view not found" (server-gonic.md lines 61, 150).
        Shape("Gonic") { t, _ -> t.enqueueFailed(70, "view not found") },
        // Nextcloud Music: HTTP 200, error 0 "Requested action X is not supported" (server-nextcloud-music.md lines 82, 169, 171).
        Shape("Nextcloud Music") { t, op -> t.enqueueFailed(0, "Requested action $op is not supported") },
        // Navidrome: HTTP 501, plain text (server-navidrome.md line 79).
        Shape("Navidrome") { t, _ ->
            t.mock.enqueue(MockResponse.Builder().code(501).addHeader("Content-Type", "text/plain").body("Not Implemented").build())
        },
    )

    // --- an answer is never "not supported" ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun anOperationAnsweredAsMissingFailsAndIsSentAgainWhateverTheServerSaid() {
        var n = 0
        for (shape in shapes) {
            for (op in allOps()) {
                active = "srv-${n++}"
                val before = mock.requestCount
                repeat(2) {
                    shape.enqueue(this, op.name)
                    assertFalse("${op.name} (${shape.server})", succeeded(op))
                }
                assertEquals("${op.name} (${shape.server})", before + 2, mock.requestCount)
                nothingRecorded()
            }
        }
    }

    // --- radio ---

    @Test
    fun theLocalStationsAreListedWhenTheServersApiPredatesRadio() {
        database.internetRadioStationDao().insert(InternetRadioStationCache(
            id = "local_1", name = "Jazz FM", streamUrl = "http://stream.example/jazz", source = InternetRadioStationCache.SOURCE_LOCAL))
        database.internetRadioStationDao().insert(InternetRadioStationCache(
            id = "local_2", name = "Blues FM", streamUrl = "http://stream.example/blues", source = InternetRadioStationCache.SOURCE_LOCAL))
        store.put("srv-a", ServerProfile(apiVersion = "1.8.0"))

        // The documented API version says there is no radio: nothing is sent, and the device's stations are listed by name.
        val first = radio.getInternetRadioStations()
        waitFor("the local stations of the first call") { first.value?.size == 2 }
        val second = radio.getInternetRadioStations()
        waitFor("the local stations of the second call") { second.value?.size == 2 }

        assertEquals(listOf("Blues FM", "Jazz FM"), first.value!!.map { it.name })
        assertEquals(listOf("Blues FM", "Jazz FM"), second.value!!.map { it.name })
        assertEquals(listOf("local", "local"), second.value!!.map { it.source })
        assertEquals(0, mock.requestCount)
    }

    @Test
    fun withNoLocalStationTheListStaysEmptyAsAFailureGivesIt() {
        store.put("srv-a", ServerProfile(apiVersion = "1.8.0"))
        val first = radio.getInternetRadioStations()
        val second = radio.getInternetRadioStations()
        assertFalse(loadRadio())
        assertEquals(0, mock.requestCount)

        assertEquals(emptyList<Any>(), first.value)
        assertEquals(emptyList<Any>(), second.value)
    }

    @Test
    fun anAnswerThatLooksLikeNoRadioIsAskedAgainEveryTimeAndRemembersNothing() {
        for (shape in shapes) {
            active = "srv-${shape.server}"
            val before = mock.requestCount
            repeat(2) {
                shape.enqueue(this, "getInternetRadioStations")
                assertTrue(shape.server, loadRadio())
            }
            assertEquals(shape.server, before + 2, mock.requestCount)
            nothingRecorded()
        }
    }

    @Test
    fun aServerWithRadioListsItsStationsAndTheLocalOnesEveryTime() {
        database.internetRadioStationDao().insert(InternetRadioStationCache(
            id = "local_1", name = "Zeta", streamUrl = "http://stream.example/z", source = InternetRadioStationCache.SOURCE_LOCAL))

        repeat(3) { i ->
            enqueueOk(""","internetRadioStations":{"internetRadioStation":[{"id":"r$i","name":"Alpha","streamUrl":"http://stream.example/a"}]}""")
            val list = radio.getInternetRadioStations()
            waitFor("the merged list $i") { list.value?.size == 2 }
            assertEquals(listOf("Alpha", "Zeta"), list.value!!.map { it.name })
        }
        assertEquals(3, mock.requestCount)
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun radioWritesOfAnApiThatPredatesThemAreRejectedWithoutDispatch() {
        // The list exists since 1.9.0, the writes since 1.16.0.
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0"))
        val writes = listOf<Pair<String, (RadioRepository.WriteListener) -> Unit>>(
            "createInternetRadioStation" to { l -> radio.createInternetRadioStation("Jazz", "http://s", "http://h", l) },
            "updateInternetRadioStation" to { l -> radio.updateInternetRadioStation("r1", "Jazz", "http://s", "http://h", l) },
            "deleteInternetRadioStation" to { l -> radio.deleteInternetRadioStation("r1", l) },
        )
        for ((name, write) in writes) {
            val result = mutableListOf<RadioRepository.WriteResult>()
            write { result += it }
            waitFor("$name refused") { result.isNotEmpty() }
            assertEquals(name, Kind.NOT_SUPPORTED, result.single().kind)
        }
        assertEquals(0, mock.requestCount)
    }

    @Test
    fun aSkippedRadioWriteStillAnswersAfterTheCallerReturns() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0"))
        val result = mutableListOf<RadioRepository.WriteResult>()
        radio.deleteInternetRadioStation("r1") { result += it }
        assertTrue(result.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Kind.NOT_SUPPORTED, result.single().kind)
        assertEquals(0, mock.requestCount)
    }

    // --- shares ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun aServerWhoseApiVersionPredatesSharesAndTheScanIsNotAsked() {
        store.put("srv-a", ServerProfile(apiVersion = "1.5.0"))

        val outcomes = mutableListOf<Boolean>()
        val list = sharing.getShares { outcomes += it }
        assertTrue("reported after the caller returned, on the main thread", outcomes.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(false), outcomes)
        assertEquals(emptyList<Any>(), list.value)
        val created = mutableListOf<Any?>()
        sharing.createShare("al-1", "Album", null) { created += it }.observeForever {}
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<Any?>(ActionResult.NOT_SUPPORTED), created)
        for (op in shareOps().drop(2) + scanOps()) assertFalse(op.name, succeeded(op))

        assertEquals(0, mock.requestCount)
    }

    @Test
    fun aFailedShareListReportsAFailureWithNoValue() {
        val outcomes = mutableListOf<Boolean>()
        mock.enqueue(MockResponse.Builder().code(500).build())
        val list = sharing.getShares { outcomes += it }
        waitFor("the outcome") { outcomes.size == 1 }
        assertEquals(listOf(true), outcomes)
        assertNull(list.value)
    }

    @Test
    fun aServerWithSharesIsAskedEveryTime() {
        repeat(3) { i ->
            enqueueOk(""","shares":{"share":[{"id":"s$i","url":"http://share.example/$i"}]}""")
            val list = sharing.getShares()
            waitFor("answer $i") { list.value?.isNotEmpty() == true }
            assertEquals(listOf("s$i"), list.value!!.map { it.id })
        }
        repeat(2) { i ->
            enqueueOk(""","shares":{"share":[{"id":"n$i","url":"http://share.example/n$i"}]}""")
            val created = mutableListOf<String?>()
            sharing.createShare("al-1", "Album", null).observeForever { created += it?.id }
            waitFor("created $i") { created.isNotEmpty() }
            assertEquals(listOf<String?>("n$i"), created)
        }
        for (op in shareOps().drop(2)) {
            enqueueOk()
            assertTrue(op.name, succeeded(op))
        }

        assertEquals(7, mock.requestCount)
        nothingRecorded()
    }

    // --- scan ---

    private class Recorder : ScanCallback {
        val successes = mutableListOf<Pair<Boolean, Long?>>()
        val errors = mutableListOf<String?>()
        override fun onSuccess(isScanning: Boolean, count: Long?) {
            successes += isScanning to count
        }

        override fun onError(exception: Exception) {
            errors += exception.message
        }
    }

    @SpecRequirement("APP-CAP-001")
    @Test
    fun aScanAnsweredAsMissingGivesTheServersTextEveryTime() {
        val operations = listOf<Pair<String, (ScanCallback) -> Unit>>(
            "startScan" to { c -> scan.startScan(c) },
            "getScanStatus" to { c -> scan.getScanStatus(c) },
        )
        for ((name, run) in operations) {
            val before = mock.requestCount
            repeat(2) {
                enqueueFailed(0, "Requested action $name is not supported") // Nextcloud Music
                val recorder = Recorder()
                run(recorder)
                waitFor("$name answered") { recorder.errors.isNotEmpty() }
                assertEquals(name, listOf<String?>("Requested action $name is not supported"), recorder.errors)
                assertTrue(name, recorder.successes.isEmpty())
            }
            assertEquals(name, before + 2, mock.requestCount)
        }
        nothingRecorded()
    }

    @Test
    fun aServerThatScansIsAskedEveryTime() {
        repeat(3) { i ->
            enqueueOk(""","scanStatus":{"scanning":true,"count":$i}""")
            val recorder = Recorder()
            scan.startScan(recorder)
            waitFor("start answer $i") { recorder.successes.isNotEmpty() }
            assertEquals(listOf(true to i.toLong()), recorder.successes)
        }
        repeat(2) {
            enqueueOk(""","scanStatus":{"scanning":false,"count":9}""")
            val recorder = Recorder()
            scan.getScanStatus(recorder)
            waitFor("status answer") { recorder.successes.isNotEmpty() }
            assertEquals(listOf(false to 9L), recorder.successes)
        }
        assertEquals(5, mock.requestCount)
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    // --- what records nothing ---

    @Test
    fun aPlainSubsonicError0RecordsNothingAndTheNextCallIsSent() {
        for (op in allOps()) {
            val before = mock.requestCount
            enqueueFailed(0, "A generic error")
            assertFalse(op.name, succeeded(op))
            enqueueOk(""","scanStatus":{"scanning":false,"count":1}""")
            succeeded(op)
            assertEquals(op.name, before + 2, mock.requestCount)
        }
        nothingRecorded()
    }

    @Test
    fun otherHttpErrorsRecordNothing() {
        for (op in allOps()) {
            for (status in listOf(400, 403, 404, 500, 503)) {
                val before = mock.requestCount
                mock.enqueue(MockResponse.Builder().code(status).body("nope").build())
                assertFalse("${op.name} $status", succeeded(op))
                assertEquals("${op.name} $status", before + 1, mock.requestCount)
            }
        }
        nothingRecorded()
    }

    @Test
    fun aNetworkFailureRecordsNothing() {
        val offline = OfflineModeState()
        // Nor may the ping of an earlier cut connection count here.
        offline.awaitConfirmingProbe()
        offline.forgetServer()
        for (op in allOps()) {
            val before = mock.requestCount
            // The request is read, then the connection is cut. OkHttp may retry, so more than one is queued.
            repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()) }
            assertFalse(op.name, succeeded(op))
            assertTrue("${op.name} reached the server", mock.requestCount > before)
            // The cut connection marks the server unreachable for the process, and then nothing would be sent.
            offline.awaitConfirmingProbe()
            offline.forgetServer()
        }
        nothingRecorded()
    }
}
