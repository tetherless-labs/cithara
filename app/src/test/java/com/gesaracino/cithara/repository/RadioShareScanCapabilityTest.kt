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
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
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
 * EXT-004 (APP-CAP-001, F-09). After a server answered a share or scan operation with "not
 * supported", [SharingRepository] and [ScanRepository] send no more requests for it until the record
 * expires (7 days) and give what a failed call gives. Radio is different: [RadioRepository] stops
 * asking only when the API version says the operation is missing, and an answer that looks like "no
 * radio" is asked again every time. Runs the real Subsonic client against a local mock server, so the
 * assertions are on the request count of the server, over a real [Capabilities] (shares, scan) and a
 * real [OperationCapabilities] (radio) with an in-memory profile store.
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

    private var now = 1_700_000_000_000L
    private var active: String? = "srv-a"
    private lateinit var store: ServerProfileStore
    private lateinit var capabilities: Capabilities
    private lateinit var radio: RadioRepository
    private lateinit var sharing: SharingRepository
    private lateinit var scan: ScanRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null

    private val day = TimeUnit.DAYS.toMillis(1)

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        capabilities = Capabilities(store, { active }, { now })
        radio = RadioRepository(OperationCapabilities(store, { active }, { now }, RadioCapabilities.OPERATIONS))
        sharing = SharingRepository(capabilities)
        scan = ScanRepository(capabilities)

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
            Thread.sleep(10)
        }
    }

    /** Lets everything that is pending finish, then checks that the server saw [expected] requests in all. */
    private fun assertRequests(expected: Int) {
        // A request that should not have been sent would arrive within this time.
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(expected, mock.requestCount)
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

    // --- the ten operations as the repositories send them ---

    private class Op(val repository: String, val name: String, val run: () -> Unit)

    private class NoCallback : ScanCallback {
        override fun onSuccess(isScanning: Boolean, count: Long?) {}
        override fun onError(exception: Exception) {}
    }

    private fun shareOps() = listOf(
        Op("sharing", "getShares") { sharing.getShares() },
        Op("sharing", "createShare") { sharing.createShare("al-1", "Album", null) },
        Op("sharing", "updateShare") { sharing.updateShare("s1", "Album", null) {} },
        Op("sharing", "deleteShare") { sharing.deleteShare("s1") {} },
    )

    private fun scanOps() = listOf(
        Op("scan", "startScan") { scan.startScan(NoCallback()) },
        Op("scan", "getScanStatus") { scan.getScanStatus(NoCallback()) },
    )

    private fun allOps() = shareOps() + scanOps()

    /** One way a server says "not supported": enqueues the answer to [Op.name]. */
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

    private fun recorded(op: Op) = !capabilities.shouldCall(op.name)

    // --- not supported is recorded and the next call sends nothing ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun anOperationThatGotNotSupportedIsNotSentAgainWhateverTheServerSaidIt() {
        var n = 0
        for (shape in shapes) {
            for (op in allOps()) {
                active = "srv-${n++}"
                val before = mock.requestCount
                shape.enqueue(this, op.name)
                op.run()
                waitFor("${op.name} recorded (${shape.server})") { recorded(op) }
                assertEquals("${op.name} (${shape.server})", before + 1, mock.requestCount)

                op.run()
                op.run()

                assertRequests(before + 1)
            }
        }
    }

    @Test
    fun theOperationsAreRecordedOneByOne() {
        // LMS has no shares but it does answer the scan: one answer says nothing about the others.
        enqueueFailed(0, "Not implemented")
        sharing.getShares()
        waitFor("getShares recorded") { !capabilities.shouldCall("getShares") }

        for (name in listOf("createShare", "updateShare", "deleteShare", "startScan", "getScanStatus")) {
            assertTrue(name, capabilities.shouldCall(name))
        }
        enqueueOk(""","scanStatus":{"scanning":false,"count":3}""")
        scan.getScanStatus(NoCallback())
        waitFor("the scan status asked") { mock.requestCount == 2 }
        assertRequests(2)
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
        assertRequests(0)
    }

    @Test
    fun withNoLocalStationTheListStaysEmptyAsAFailureGivesIt() {
        store.put("srv-a", ServerProfile(apiVersion = "1.8.0"))
        val first = radio.getInternetRadioStations()
        val second = radio.getInternetRadioStations()
        assertRequests(0)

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
                radio.getInternetRadioStations()
            }
            waitFor("both requests of ${shape.server}") { mock.requestCount == before + 2 }
            assertRequests(before + 2)
            val profile = store.get(active!!)
            assertTrue(shape.server, profile.unsupportedOperations.isEmpty() && profile.supportedOperations.isEmpty())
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
        assertRequests(0)
    }

    @Test
    fun aSkippedRadioWriteStillAnswersAfterTheCallerReturns() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0"))
        val result = mutableListOf<RadioRepository.WriteResult>()
        radio.deleteInternetRadioStation("r1") { result += it }
        assertTrue(result.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Kind.NOT_SUPPORTED, result.single().kind)
        assertRequests(0)
    }

    // --- shares ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun aShareListThatGotNotSupportedIsNotRequestedAgainAndIsEmptyAsAFailureGivesIt() {
        enqueueFailed(70, "view not found") // Gonic
        val first = sharing.getShares()
        waitFor("recorded") { !capabilities.shouldCall("getShares") }

        val second = sharing.getShares()
        val third = sharing.getShares()

        assertRequests(1)
        assertEquals(emptyList<Any>(), first.value)
        assertEquals(emptyList<Any>(), second.value)
        assertEquals(emptyList<Any>(), third.value)
    }

    @Test
    fun theReportingShareListTreatsNotSupportedAsAnEmptyAnswerNotAFailure() {
        val outcomes = mutableListOf<Boolean>()
        enqueueFailed(0, "Not implemented") // LMS
        val first = sharing.getShares { outcomes += it }
        waitFor("the first outcome") { outcomes.size == 1 }
        assertEquals(listOf(false), outcomes)
        assertEquals(emptyList<Any>(), first.value)
        waitFor("recorded") { !capabilities.shouldCall("getShares") }

        val second = sharing.getShares { outcomes += it }

        assertEquals("reported after the caller returned, on the main thread", 1, outcomes.size)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(false, false), outcomes)
        assertEquals("an empty list, as the server's own answer", emptyList<Any>(), second.value)
        assertRequests(1)
    }

    @Test
    fun theReportingShareListStillReportsARealFailureWithNoValue() {
        val outcomes = mutableListOf<Boolean>()
        mock.enqueue(MockResponse.Builder().code(500).build())
        val list = sharing.getShares { outcomes += it }
        waitFor("the outcome") { outcomes.size == 1 }
        assertEquals(listOf(true), outcomes)
        assertNull(list.value)
        assertTrue(capabilities.shouldCall("getShares"))
    }

    @Test
    fun aShareCreatedOnAServerWithoutSharesGivesNullAsAFailureGivesItAndSendsNothing() {
        enqueueFailed(0, "Requested action createShare is not supported") // Nextcloud Music
        val first = mutableListOf<Any?>()
        sharing.createShare("al-1", "Album", null).observeForever { first += it }
        waitFor("recorded") { !capabilities.shouldCall("createShare") }
        assertEquals(listOf<Any?>(null), first)

        val second = mutableListOf<Any?>()
        sharing.createShare("al-1", "Album", null).observeForever { second += it }

        assertTrue("delivered later, on the main thread", second.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf<Any?>(null), second)
        assertRequests(1)
    }

    @SpecRequirement("APP-CAP-001")
    @Test
    fun theShareWritesOfAServerWithoutSharesAreNotSent() {
        enqueueFailed(70, "view not found") // Gonic
        sharing.updateShare("s1", "Album", null) {}
        enqueueFailed(70, "view not found")
        sharing.deleteShare("s1") {}
        waitFor("both recorded") { !capabilities.shouldCall("updateShare") && !capabilities.shouldCall("deleteShare") }

        sharing.updateShare("s1", "Album", null) {}
        sharing.deleteShare("s1") {}

        assertRequests(2)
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
        enqueueOk()
        sharing.updateShare("s1", "Album", null) {}
        enqueueOk()
        sharing.deleteShare("s1") {}

        waitFor("all sent") { mock.requestCount == 7 }
        assertRequests(7)
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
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
    fun aScanThatGotNotSupportedIsNotSentAgainAndTheCallbackGetsAnError() {
        val operations = listOf<Pair<String, (ScanCallback) -> Unit>>(
            "startScan" to { c -> scan.startScan(c) },
            "getScanStatus" to { c -> scan.getScanStatus(c) },
        )
        for ((name, run) in operations) {
            val before = mock.requestCount
            enqueueFailed(0, "Requested action $name is not supported") // Nextcloud Music
            val first = Recorder()
            run(first)
            waitFor("$name answered") { first.errors.isNotEmpty() && !capabilities.shouldCall(name) }
            // The first answer carries the server's own text, as before.
            assertEquals(name, listOf<String?>("Requested action $name is not supported"), first.errors)

            val second = Recorder()
            run(second)
            assertTrue("$name: delivered later, on the main thread", second.errors.isEmpty())
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(name, listOf<String?>(null), second.errors)
            assertTrue(name, second.successes.isEmpty())
            assertRequests(before + 1)
        }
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

    // --- another server is unaffected ---

    @Test
    fun aRecordOfOneServerDoesNotStopTheOtherServer() {
        for (op in allOps()) {
            active = "srv-a-${op.name}"
            enqueueFailed(0, "Not implemented")
            op.run()
            waitFor("${op.name} recorded") { recorded(op) }

            val before = mock.requestCount
            active = "srv-b-${op.name}"
            enqueueOk()
            op.run()
            waitFor("${op.name} sent to the other server") { mock.requestCount == before + 1 }

            // The first server still waits for its record to expire.
            active = "srv-a-${op.name}"
            assertTrue("${op.name} stays recorded for its own server", recorded(op))
            assertRequests(before + 1)
        }
    }

    // --- what records nothing ---

    @Test
    fun aPlainSubsonicError0RecordsNothingAndTheNextCallIsSent() {
        for (op in allOps()) {
            val before = mock.requestCount
            enqueueFailed(0, "A generic error")
            enqueueOk()
            op.run()
            waitFor("${op.name} answered") { mock.requestCount == before + 1 }
            assertRequests(before + 1)

            assertTrue("${op.name} stays enabled", capabilities.shouldCall(op.name))
            op.run()
            waitFor("${op.name} sent again") { mock.requestCount == before + 2 }
        }
        assertRequests(allOps().size * 2)
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun anErrorAboutAMissingItemIsNotAMissingOperation() {
        // Gonic's "view not found" is the operation, "Share not found" is an item: only the first records.
        enqueueFailed(70, "Share not found")
        sharing.updateShare("gone", "x", null) {}
        enqueueFailed(70, "Playlist not found")
        sharing.deleteShare("gone") {}
        waitFor("both answered") { mock.requestCount == 2 }
        assertRequests(2)

        assertTrue(capabilities.shouldCall("updateShare"))
        assertTrue(capabilities.shouldCall("deleteShare"))
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun otherHttpErrorsRecordNothing() {
        // Not 404: the classifier reads a 404 without a Subsonic body as "no such operation" (its own rule).
        var expected = 0
        for (op in allOps()) {
            for (status in listOf(400, 403, 500, 503)) {
                mock.enqueue(MockResponse.Builder().code(status).body("nope").build())
                op.run()
                expected++
                waitFor("${op.name} answer $status") { mock.requestCount == expected }
                assertRequests(expected)
                assertTrue("${op.name} $status", capabilities.shouldCall(op.name))
            }
        }
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun aNetworkFailureRecordsNothing() {
        for (op in allOps()) {
            val before = mock.requestCount
            // OkHttp retries a connection that failed once, so more than one disconnect is queued.
            repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()) }
            op.run()
            waitFor("${op.name} failed") { mock.requestCount > before }
            repeat(5) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue("${op.name} stays enabled", capabilities.shouldCall(op.name))
        }
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    // --- the record ends ---

    @Test
    fun theOperationIsSentAgainAfterSevenDays() {
        for (op in allOps()) {
            val before = mock.requestCount
            enqueueFailed(0, "Not implemented")
            op.run()
            waitFor("${op.name} recorded") { recorded(op) }

            now += 7 * day - 1
            op.run()
            assertRequests(before + 1)

            now += 1
            enqueueOk()
            op.run()
            waitFor("${op.name} sent again") { mock.requestCount == before + 2 }
            now += 8 * day // a clean start for the next operation
            assertRequests(before + 2)
        }
    }

    @Test
    fun anOperationThatTheServerNowHasIsRecordedNoMoreAfterItsRecordExpired() {
        enqueueFailed(70, "view not found")
        sharing.getShares()
        waitFor("recorded") { !capabilities.shouldCall("getShares") }

        now += 7 * day
        enqueueOk(""","shares":{"share":[{"id":"s1","url":"http://share.example/1"}]}""")
        val list = sharing.getShares()
        waitFor("the list") { list.value?.isNotEmpty() == true }

        assertTrue(capabilities.shouldCall("getShares"))
        assertFalse(store.get("srv-a").unsupportedOperations.containsKey("getShares"))
    }
}
