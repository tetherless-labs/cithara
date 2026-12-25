@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.shares

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.offline.stateLabel
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.net.InetAddress
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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

/**
 * A share edit whose outcome is unknown is sent again only behind a read of the share list made in the same delivery.
 * The production handler, processor, write client and share read run against a local mock server that counts the
 * requests, with Room in a database file; [restart] reopens it with a new store and handler, as a new process does.
 */
@RunWith(AndroidJUnit4::class)
class ShareEditUnknownOutcomeTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    // ==== the server ========================================================================================

    private class Held(val description: String?, val expires: Long?)

    @Volatile private var held: Held? = Held("original", E0)

    /** What the next writes do, in turn; with none left the write is applied and answered ok. */
    private val writes = ConcurrentLinkedQueue<(RecordedRequest) -> MockResponse>()
    /** Replaces the answer of the list read while set. */
    @Volatile private var listAnswer: (() -> MockResponse)? = null
    private val requests = CopyOnWriteArrayList<String>()

    private fun apply(request: RecordedRequest) {
        val url = request.requestUrl!!
        val now = held ?: return
        held = Held(url.queryParameter("description"),
            url.queryParameter("expires")?.toLong()?.takeIf { it != 0L } ?: now.expires.takeIf { url.queryParameter("expires") == null })
    }

    private fun json(body: String, status: Int = 200) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun ok(extra: String = "") = json("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""")

    private fun failed(code: Int, status: Int = 200) =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"No"}}}""", status)

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private fun cut() = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    private val applies: (RecordedRequest) -> MockResponse = { apply(it); ok() }
    private val neverArrives: (RecordedRequest) -> MockResponse = { cut() }
    private val appliesAndReplyIsLost: (RecordedRequest) -> MockResponse = { apply(it); cut() }

    private fun list(vararg shares: String) = ok(""","shares":{"share":[${shares.joinToString(",")}]}""")

    private fun listedShare(): MockResponse {
        val now = held ?: return ok(""","shares":{}""")
        val fields = mutableListOf("\"id\":\"s\"", "\"url\":\"https://share.test/s\"")
        now.description?.let { fields += "\"description\":${Gson().toJson(it)}" }
        now.expires?.let { fields += "\"expires\":\"${Instant.ofEpochMilli(it)}\"" }
        return list("{${fields.joinToString(",")}}")
    }

    // ==== the app ===========================================================================================

    @Volatile private var skew = 0L

    private inner class Process {
        val database: AppDatabase = TestDatabases.buildProduction(context, DATABASE)
        val changes = ServerChangeCounter()
        val store = OutboxStore(database, changes)
        private val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val edits = ShareMetadataOutbox(database.outboxDao(), store, factory, changes, OutboxWriteClient(factory))
        val processor = OutboxProcessor(database.outboxDao(), store, changes, listOf(edits),
            clock = { System.currentTimeMillis() + skew })
    }

    private lateinit var app: Process

    @Before
    fun setUp() {
        context.deleteDatabase(DATABASE)
        ServerProfileStore().remove(SERVER)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.requestUrl!!.pathSegments.last()) {
                    "updateShare" -> {
                        requests += UPDATE
                        (writes.poll() ?: applies)(request)
                    }
                    "getShares" -> {
                        requests += LIST
                        listAnswer?.invoke() ?: listedShare()
                    }
                    else -> page(500)
                }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        app = Process()
        app.database.serverDao().insertNew(
            Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
    }

    @After
    fun tearDown() {
        mock.shutdown()
        app.database.close()
        context.deleteDatabase(DATABASE)
        ServerProfileStore().remove(SERVER)
    }

    /** The next case of a table: the first server value again, and no value left by the last accepted edit. */
    private fun startOver() {
        held = Held("original", E0)
        requests.clear()
        runBlocking {
            val dao = app.database.outboxDao()
            dao.get(SERVER, ShareMetadataOutbox.confirmedId("s"))?.let { dao.acknowledge(SERVER, it.operationId, it.revision) }
        }
    }

    private fun restart() {
        app.database.close()
        app = Process()
    }

    /** What the dialog saves: [listed] is the value the server's list shows, as the card's bundle carries it. */
    private fun save(description: String, expires: Long? = E1,
        listed: ShareValue? = held?.let { ShareValue(it.description.orEmpty(), it.expires) }) = runBlocking {
        assertTrue(app.edits.enqueue(SERVER, app.changes.current(SERVER), "s", description, expires, listed))
    }

    private fun pass() = runBlocking { app.processor.run(SERVER); Unit }

    private fun row(): OutboxEntry? = runBlocking { app.database.outboxDao().get(SERVER, ShareMetadataOutbox.operationId("s")) }

    private fun payload() = row()?.let { app.edits.payload(it) }

    private fun state() = row()?.state

    private fun confirmed() =
        runBlocking { app.database.outboxDao().get(SERVER, ShareMetadataOutbox.confirmedId("s")) } != null

    private fun retry(): Boolean = runBlocking { app.edits.retry(row()!!, app.changes.current(SERVER)) }

    private fun discard(): Boolean = runBlocking { app.edits.discard(row()!!, app.changes.current(SERVER)) }

    private fun insert(payload: String, state: String = "pending") = runBlocking {
        app.database.outboxDao().put(OutboxEntry(SERVER, ShareMetadataOutbox.operationId("s"), "old-revision",
            ShareRevocation.EDIT_KIND, ShareRevocation.key("s"), payload, 1, 1, 0, state))
    }

    private fun assertRequests(vararg expected: String) = assertEquals(expected.toList(), requests.toList())

    private fun assertServer(description: String?, expires: Long? = E1) {
        assertEquals("description on the server", description, held!!.description)
        assertEquals("expiry on the server", expires, held!!.expires)
    }

    private fun assertDone() {
        assertNull("the edit still waits", row())
        assertTrue("no confirmed value", confirmed())
    }

    /** A first write that did not arrive, then a new process. */
    private fun lostEdit(description: String = "edited", write: (RecordedRequest) -> MockResponse = neverArrives) {
        writes += write
        save(description)
        pass()
        assertEquals("uncertain", state())
        restart()
    }

    // ==== unknown outcomes ==================================================================================

    @Test fun anEditThatNeverArrivedIsReadAndThenSentOnce() {
        lostEdit()
        assertRequests(UPDATE)
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("edited")
        assertDone()
    }

    @Test fun anAppliedEditWithALostReplyIsDoneWithoutASecondWrite() {
        lostEdit(write = appliesAndReplyIsLost)
        pass()
        assertRequests(UPDATE, LIST)
        assertServer("edited")
        assertDone()
    }

    @Test fun aThirdValueIsAConflictAndIsNotOverwritten() {
        lostEdit()
        held = Held("another device", E0)
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("refused", state())
        assertEquals(ShareEditReason.CONFLICT, payload()!!.reason)
        assertEquals(R.string.pending_change_state_share_conflict, label())
        assertEquals(R.string.share_update_conflict, card())
        restart()
        pass()
        assertRequests(UPDATE, LIST)
        assertServer("another device", E0)
    }

    @Test fun aChangedExpiryAloneIsAThirdValue() {
        lostEdit()
        held = Held("original", E0 + DAY * 40)
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("refused", state())
    }

    @Test fun ofTwoLocalEditsTheAppliedFirstOneDoesNotStopTheSecond() {
        lostEdit("first", appliesAndReplyIsLost)
        // The dialog is opened again: its list still shows the value of before the first edit.
        save("second", listed = ShareValue("original", E0))
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("second")
        assertDone()
    }

    @Test fun ofTwoLocalEditsWithNeitherAppliedTheSecondIsSent() {
        lostEdit("first")
        save("second")
        restart()
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("second")
    }

    @Test fun ofThreeLocalEditsTheAppliedFirstOneDoesNotStopTheLast() {
        lostEdit("first", appliesAndReplyIsLost)
        save("second", listed = ShareValue("original", E0))
        save("third", listed = ShareValue("original", E0))
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("third")
        assertDone()
    }

    @Test fun anEditBackToTheOriginalValueAfterALostFirstOneNeedsNoWrite() {
        lostEdit("first")
        save("original", E0)
        pass()
        assertRequests(UPDATE, LIST)
        assertDone()
    }

    @Test fun anOldRowWithoutTheValueBeforeStaysUnresolvedUntilTheServerShowsTheEdit() {
        insert("""{"id":"s","description":"edited","expires":$E1}""")
        pass()
        assertRequests(LIST)
        assertEquals("uncertain", state())
        assertEquals(ShareEditReason.UNRESOLVED, payload()!!.reason)
        assertEquals(R.string.pending_change_state_share_unresolved, label())
        assertEquals(R.string.share_update_unresolved, card())
        restart()
        pass()
        assertRequests(LIST, LIST)
        held = Held("edited", E1)
        pass()
        assertRequests(LIST, LIST, LIST)
        assertDone()
    }

    @Test fun anOldRowThatTheServerAlreadyHoldsIsDoneWithoutAWrite() {
        held = Held("edited", E1)
        insert("""{"id":"s","description":"edited","expires":$E1}""", state = "retry")
        pass()
        assertRequests(LIST)
        assertDone()
    }

    @Test fun aRowThatAnOlderVersionRewroteIsReadBeforeItIsSent() {
        writes += neverArrives
        save("edited")
        pass()
        // An older version reads the three fields it knows and writes only those.
        data class OldIntent(val id: String, val description: String, val expires: Long?)
        val old = Gson().toJson(Gson().fromJson(row()!!.payload, OldIntent::class.java))
        assertEquals(setOf("id", "description", "expires"), JsonParser.parseString(old).asJsonObject.keySet())
        insert(old)
        restart()
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("uncertain", state())
    }

    @Test fun anIncompleteListProvesNothingAndNothingIsSent() {
        lostEdit()
        val unusable = listOf<() -> MockResponse>(
            { ok() }, { ok(""","shares":{"share":null}""") }, { list("""{"description":"original"}""") },
            { list("""{"id":"s","description":"original"}""", """{"id":"","description":"x"}""") },
            { failed(0) }, { failed(70) }, { page(500) }, { page(404) }, { cut() },
        )
        for ((index, answer) in unusable.withIndex()) {
            listAnswer = answer
            pass()
            assertEquals("answer $index", "uncertain", state())
            assertEquals("writes after answer $index", 1, requests.count { it == UPDATE })
        }
        listAnswer = null
        pass()
        assertDone()
        assertEquals(2, requests.count { it == UPDATE })
    }

    @Test fun aShareGoneFromACompleteEmptyListIsMissing() = shareGone { ok(""","shares":{}""") }

    @Test fun aShareGoneFromACompleteListOfOthersIsMissing() =
        shareGone { list("""{"id":"other","description":"original"}""") }

    private fun shareGone(answer: () -> MockResponse) {
        lostEdit()
        listAnswer = answer
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("refused", state())
        assertNull(payload()!!.reason)
        assertEquals(R.string.pending_change_state_refused, label())
        assertEquals(R.string.share_update_failure, card())
    }

    @Test fun everyAmbiguousAnswerStartsTheSamePath() {
        val answers = listOf<Pair<String, () -> MockResponse>>(
            "404" to { page(404) }, "410" to { page(410) }, "501" to { page(501) }, "error 0" to { failed(0) },
            "408" to { page(408) }, "500" to { page(500) }, "502" to { page(502) }, "503" to { page(503) },
            "504" to { page(504) }, "303" to { page(303) }, "cut" to { cut() },
        )
        for ((label, answer) in answers) {
            startOver()
            writes += { _: RecordedRequest -> answer() }
            save("edited $label")
            pass()
            assertEquals("$label: state", "uncertain", state())
            assertEquals("$label: requests of the first pass", listOf(UPDATE), requests.toList())
            restart()
            pass()
            assertEquals("$label: requests", listOf(UPDATE, LIST, UPDATE), requests.toList())
            assertNull("$label: the edit still waits", row())
        }
    }

    // ==== the mark of a sent request ========================================================================

    @Test fun theMarkIsStoredWhenTheServerReceivesTheWrite() {
        var stored: Boolean? = null
        writes += { request: RecordedRequest -> stored = payload()?.sent; applies(request) }
        save("edited")
        assertEquals(false, payload()!!.sent)
        pass()
        assertEquals(true, stored)
    }

    @Test fun aProcessThatDiesBetweenTheWriteAndItsAnswerReadsFirst() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        writes += { request: RecordedRequest ->
            apply(request); arrived.countDown(); release.await(WAIT, TimeUnit.SECONDS); ok()
        }
        save("edited")
        runBlocking {
            val delivery = launch(Dispatchers.IO) { app.processor.run(SERVER) }
            assertTrue(arrived.await(WAIT, TimeUnit.SECONDS))
            delivery.cancelAndJoin()
        }
        release.countDown()
        assertEquals("sending", state())
        restart()
        pass()
        assertRequests(UPDATE, LIST)
        assertDone()
    }

    @Test fun anEditSavedDuringTheReadStopsTheWriteOfTheReplacedOne() {
        lostEdit("first")
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        listAnswer = { arrived.countDown(); release.await(WAIT, TimeUnit.SECONDS); listedShare() }
        during(arrived, release) { save("second") }
        // Nothing of the replaced edit was sent: the mark could not be stored for its revision.
        assertRequests(UPDATE, LIST)
        assertEquals("pending", state())
        listAnswer = null
        pass()
        assertRequests(UPDATE, LIST, LIST, UPDATE)
        assertServer("second")
    }

    @Test fun anEditSavedDuringTheSendIsComparedWithTheOneThatWasSent() {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        writes += { request: RecordedRequest ->
            arrived.countDown(); release.await(WAIT, TimeUnit.SECONDS); applies(request)
        }
        save("first")
        during(arrived, release) { save("second") }
        assertRequests(UPDATE)
        assertEquals(true, payload()!!.sent)
        restart()
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("second")
        assertDone()
    }

    /** Runs one pass and calls [action] while the server holds the request that counts down [arrived]. */
    private fun during(arrived: CountDownLatch, release: CountDownLatch, action: () -> Unit) = runBlocking {
        val delivery = async(Dispatchers.IO) { app.processor.run(SERVER) }
        try {
            assertTrue(arrived.await(WAIT, TimeUnit.SECONDS))
            action()
        } finally {
            release.countDown()
        }
        withTimeout(WAIT * 1000) { delivery.await() }
    }

    @Test fun aLibrarySwitchedDuringTheReadSendsNothing() {
        lostEdit()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        listAnswer = { arrived.countDown(); release.await(WAIT, TimeUnit.SECONDS); listedShare() }
        during(arrived, release) { runBlocking { app.changes.changedSuspending(SERVER) } }
        assertRequests(UPDATE, LIST)
        assertServer("original", E0)
    }

    @Test fun noMarkAndNoRequestForAnEpochTheLibraryHasLeft() {
        save("edited")
        runBlocking {
            val claim = app.store.claim(row()!!, app.changes.current(SERVER))!!
            app.changes.changedSuspending(SERVER)
            withContext(claim.delivery) { app.edits.send(claim.entry) }
        }
        assertRequests()
        assertEquals(false, payload()!!.sent)
    }

    // ==== answers that prove that nothing was handled =======================================================

    @Test fun anUnhandledWriteIsSentAgainAsAFirstOne() {
        val answers = listOf<Pair<String, () -> MockResponse>>(
            "429" to { page(429) }, "421" to { page(421) }, "425" to { page(425) }, "302" to { page(302) },
            "401" to { page(401) }, "error 40" to { failed(40) },
        )
        for ((label, answer) in answers) {
            startOver()
            writes += { _: RecordedRequest -> answer() }
            save("edited $label")
            pass()
            assertEquals("$label: mark", false, payload()!!.sent)
            restart()
            makeDue()
            pass()
            assertEquals("$label: requests", listOf(UPDATE, UPDATE), requests.toList())
            assertNull("$label: the edit still waits", row())
        }
    }

    @Test fun anUnhandledSecondWriteDoesNotTakeBackTheMarkOfTheFirst() {
        lostEdit()
        writes += { _: RecordedRequest -> page(429) }
        pass()
        assertEquals("retry", state())
        assertEquals(true, payload()!!.sent)
        restart()
        makeDue()
        pass()
        assertRequests(UPDATE, LIST, UPDATE, LIST, UPDATE)
        assertDone()
    }

    /** Past every backoff; a change paused for sign-in resumes. */
    private fun makeDue() {
        skew += 3_600_000
        runBlocking { app.store.resumeAuthentication(SERVER, System.currentTimeMillis()) }
    }

    // ==== Retry and Discard =================================================================================

    private fun conflict() {
        lostEdit()
        held = Held("another device", E0)
        pass()
        assertEquals("refused", state())
    }

    @Test fun retryAfterAConflictReadsAndWritesOverTheValueThatWasShown() {
        conflict()
        requests.clear()
        assertTrue(retry())
        pass()
        assertRequests(LIST, UPDATE)
        assertServer("edited")
        assertDone()
    }

    @Test fun aLostReplyOfTheRetryDoesNotAskAgain() {
        conflict()
        writes += neverArrives
        assertTrue(retry())
        pass()
        assertEquals("uncertain", state())
        restart()
        requests.clear()
        pass()
        assertRequests(LIST, UPDATE)
        assertServer("edited")
        assertDone()
    }

    @Test fun anAppliedRetryWithALostReplyIsDone() {
        conflict()
        writes += appliesAndReplyIsLost
        assertTrue(retry())
        pass()
        restart()
        requests.clear()
        pass()
        assertRequests(LIST)
        assertDone()
    }

    @Test fun retryDoesNotWriteOverAValueThePersonHasNotSeen() {
        conflict()
        held = Held("a fourth value", E0)
        requests.clear()
        assertTrue(retry())
        pass()
        assertRequests(LIST)
        assertEquals("refused", state())
        assertServer("a fourth value", E0)
    }

    @Test fun retryOfAnUnconfirmedEditDoesNotWriteOverAThirdValueUntilASecondRetry() {
        lostEdit()
        held = Held("another device", E0)
        requests.clear()
        assertTrue(retry())
        pass()
        assertRequests(LIST)
        assertEquals("refused", state())
        assertEquals(ShareEditReason.CONFLICT, payload()!!.reason)
        assertServer("another device", E0)
        assertTrue(retry())
        pass()
        assertRequests(LIST, LIST, UPDATE)
        assertServer("edited")
        assertDone()
    }

    @Test fun retryOfAnUnconfirmedEditWithAnUnknownValueBeforeItBecomesUnresolved() {
        writes += neverArrives
        save("edited", listed = null)
        pass()
        held = Held("another device", E0)
        requests.clear()
        assertTrue(retry())
        pass()
        assertRequests(LIST)
        assertEquals("uncertain", state())
        assertEquals(ShareEditReason.UNRESOLVED, payload()!!.reason)
        assertServer("another device", E0)
        assertTrue(retry())
        pass()
        assertRequests(LIST, LIST, UPDATE)
        assertDone()
    }

    @Test fun retryOfAnUnconfirmedEditWithoutAUsableListWritesNothing() {
        lostEdit()
        requests.clear()
        listAnswer = { ok() }
        assertTrue(retry())
        pass()
        assertRequests(LIST)
        assertEquals("uncertain", state())
        assertEquals(true, payload()!!.sent)
    }

    @Test fun retryOfARefusedWriteReadsFindsTheOldValueAndWritesOnce() {
        for ((label, answer) in listOf<Pair<String, () -> MockResponse>>("403" to { page(403) }, "error 50" to { failed(50) })) {
            startOver()
            writes += { _: RecordedRequest -> answer() }
            save("edited $label")
            pass()
            assertEquals("$label: state", "refused", state())
            assertTrue(retry())
            pass()
            assertEquals("$label: requests", listOf(UPDATE, LIST, UPDATE), requests.toList())
            assertNull("$label: the edit still waits", row())
        }
    }

    @Test fun retryOfAReplacedRevisionDoesNothing() {
        conflict()
        val stale = row()!!
        save("newer")
        assertEquals(false, runBlocking { app.edits.retry(stale, app.changes.current(SERVER)) })
        assertEquals("newer", payload()!!.description)
    }

    @Test fun discardKeepsTheServerValueAndSendsNothingMore() {
        conflict()
        requests.clear()
        assertTrue(discard())
        pass()
        assertRequests()
        assertNull(row())
        assertServer("another device", E0)
    }

    // ==== the value before the edit =========================================================================

    @Test fun theValueLeftByAnAcceptedEditIsTheOneBeforeTheNext() {
        save("first")
        pass()
        assertDone()
        requests.clear()
        writes += neverArrives
        // The list was read before the first edit: the confirmed value is the newer knowledge.
        save("second", listed = ShareValue("original", E0))
        pass()
        restart()
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("second")
    }

    /** The accepted edit sent no expiry, so the share keeps the one the list shows. */
    @Test fun anAcceptedEditWithoutAnExpiryLeavesTheListedOneForTheNext() {
        save("first", expires = null)
        pass()
        assertDone()
        requests.clear()
        writes += neverArrives
        // The list was read before the first edit.
        save("second", listed = ShareValue("original", E0))
        pass()
        assertEquals("uncertain", state())
        restart()
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertServer("second")
        assertDone()
    }

    @Test fun anUnknownValueBeforeTheEditStaysUnknown() {
        writes += neverArrives
        save("edited", listed = null)
        pass()
        assertNotNull(payload())
        assertNull(payload()!!.before)
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("uncertain", state())
    }

    // ==== what equals what ==================================================================================

    @Test fun noDescriptionAndAnEmptyOneAreTheSame() {
        held = Held(null, E0)
        writes += appliesAndReplyIsLost
        save("", E0)
        pass()
        held = Held(null, E0)
        pass()
        assertRequests(UPDATE, LIST)
        assertDone()
    }

    @Test fun anEditWithoutAnExpiryDoesNotCompareOne() {
        writes += appliesAndReplyIsLost
        save("edited", null)
        pass()
        held = Held("edited", E0 + DAY * 40)
        pass()
        assertRequests(UPDATE, LIST)
        assertDone()
    }

    @Test fun theExpiryThatRemovesItEqualsAShareWithoutOne() {
        writes += appliesAndReplyIsLost
        save("edited", 0)
        pass()
        pass()
        assertRequests(UPDATE, LIST)
        assertNull(held!!.expires)
        assertDone()
    }

    @Test fun aShareWithoutAnExpiryIsNotOneWithTheWantedExpiry() {
        held = Held("original", null)
        lostEdit("original")
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
    }

    @Test fun anExpiryLessThanADayOffIsAnotherValueElsewhere() {
        lostEdit()
        held = Held("edited", E1 + 7 * HOUR)
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("refused", state())
    }

    @Test fun onAmpacheAnExpiryLessThanADayOffIsTheWantedOne() {
        ServerProfileStore().put(SERVER, ServerProfile.EMPTY.copy(type = "ampache"))
        lostEdit()
        held = Held("edited", E1 + 7 * HOUR)
        pass()
        assertRequests(UPDATE, LIST)
        assertDone()
    }

    @Test fun onAmpacheAnExpiryADayOffIsAnotherValue() {
        ServerProfileStore().put(SERVER, ServerProfile.EMPTY.copy(type = "ampache"))
        lostEdit()
        held = Held("edited", E1 + DAY)
        pass()
        assertRequests(UPDATE, LIST)
        assertEquals("refused", state())
    }

    /** One day later is less than a day away from the listed time of day: the unchanged server value is not taken for it. */
    @Test fun onAmpacheTheUnchangedValueIsSentOverEvenWhenItIsCloseToTheWantedOne() {
        ServerProfileStore().put(SERVER, ServerProfile.EMPTY.copy(type = "ampache"))
        held = Held("original", E0 + 8 * HOUR)
        writes += neverArrives
        save("original", E0 + DAY)
        pass()
        restart()
        pass()
        assertRequests(UPDATE, LIST, UPDATE)
        assertDone()
    }

    @Test fun theRecordedAmpacheAnswersListAnotherExpiryOfTheSameDayThanTheOneSent() {
        val sent = FixtureLoader.load("ampache", "8.4.0", "updateShare", "description-and-expiry").request.query
            .getValue("expires").single().toLong()
        val body = FixtureLoader.load("ampache", "8.4.0", "getShares", "after-update").response.body.utf8()
        val share = JsonParser.parseString(body).asJsonObject.getAsJsonObject("subsonic-response")
            .getAsJsonObject("shares").getAsJsonArray("share").single().asJsonObject
        val listed = java.time.OffsetDateTime.parse(share["expires"].asString).toInstant().toEpochMilli()
        val created = java.time.OffsetDateTime.parse(share["created"].asString).toInstant().toEpochMilli()
        assertEquals("a whole number of days after the creation", 0L, (listed - created) % DAY)
        assertTrue("not the value sent", listed != sent && kotlin.math.abs(listed - sent) < DAY)
    }

    // ==== helpers of the texts ==============================================================================

    private fun label(): Int = runBlocking {
        UnsentChangesList(db = { app.database }).list(SERVER).single().stateLabel()
    }

    private fun card(): Int = ShareRevocationBridge.statusText(
        PendingShareEdit("s", "edited", null, state()!!, reason = payload()!!.reason))

    private companion object {
        const val SERVER = "a"
        const val DATABASE = "share-edit-unknown-outcome-test"
        const val UPDATE = "updateShare"
        const val LIST = "getShares"
        const val WAIT = 20L
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
        /** 2030-01-01T00:00:00Z and a month later. */
        const val E0 = 1_893_456_000_000L
        const val E1 = E0 + 31 * DAY
    }
}
