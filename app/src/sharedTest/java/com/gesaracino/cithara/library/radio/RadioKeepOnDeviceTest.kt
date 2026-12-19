package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.PreparedWriteAnswer
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Keep on this device: a new station that no attempt can have created on the server becomes a station of the device. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class RadioKeepOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ServerProfileStore(context.getSharedPreferences("radio-keep-test-profiles", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
    private val dbs = mutableListOf<AppDatabase>()
    @After fun close() { dbs.forEach { it.close() } }

    private inner class Rig(var read: RadioRead = RadioRead.Fresh(emptyList()), var answer: (String) -> PreparedWriteAnswer = { PreparedWriteAnswer(WriteResult.Confirmed(it)) }) {
        val db: AppDatabase = TestDatabases.inMemory(context).also { dbs += it; runBlocking { it.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null)) } }
        val changes = ServerChangeCounter()
        var writes = 0
        val stations = mutableListOf<RadioStationValue>()
        fun outbox() = RadioOutbox(db, changes, { read }, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false },
            { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ -> writes++; answer(revision) })
        val outbox = outbox()
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        fun row(key: String) = runBlocking { db.outboxDao().get("a", "radio:$key") }
        fun local() = db.internetRadioStationDao().getLocal()
        fun create(name: String = "New", stream: String = "https://s.test", home: String? = null) = runBlocking { outbox.create("a", 0, name, stream, home)!! }
        fun run() = runBlocking { processor.run("a") }
        fun keep(key: String, revision: String = row(key)!!.revision, on: RadioOutbox = outbox) = runBlocking { on.keepOnDevice("a", 0, key, revision) }
        fun setState(key: String, state: String) { val r = row(key)!!; runBlocking { db.outboxDao().updateDelivery("a", r.operationId, r.revision, state, r.attempts, 0) } }
    }

    private fun refusedBy(rig: Rig, read: RadioRead, reason: String): String {
        rig.read = read
        val key = rig.create()
        rig.run()
        assertEquals(reason, rig.outbox.overlay("a", emptyList()).single().pendingReason)
        return key
    }

    @Test fun everyEligibleStateKeepsTheStationOnTheDeviceInOneStep() {
        val cases = listOf<Pair<String, (Rig) -> String>>(
            "not supported" to { r -> refusedBy(r, RadioRead.Unsupported, RadioDeliveryReason.NOT_SUPPORTED) },
            "no permission before sending" to { r -> refusedBy(r, RadioRead.NotAuthorized, RadioDeliveryReason.PERMISSION_BEFORE_SEND) },
            "no permission after sending" to { r ->
                r.answer = { PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_50"), evidence = AnswerEvidence.Authorization(true)) }
                refusedBy(r, RadioRead.Fresh(emptyList()), RadioDeliveryReason.PERMISSION_AFTER_SEND)
            },
            "refused after sending" to { r ->
                r.answer = { PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_70"), evidence = AnswerEvidence.NotFound(true)) }
                refusedBy(r, RadioRead.Fresh(emptyList()), RadioDeliveryReason.REFUSED_AFTER_SEND)
            },
            "waiting for sign-in" to { r -> r.read = RadioRead.Authentication; r.create().also { r.run() } },
            "the server does not answer normally" to { r -> refusedBy(r, RadioRead.ServerProblem, RadioDeliveryReason.SERVER_PROBLEM) },
        )
        for ((label, build) in cases) {
            val rig = Rig()
            rig.db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "server-1", name = "Theirs", streamUrl = "https://t.test"))
            val key = build(rig)
            assertTrue(label, rig.keep(key))
            assertNull(label, rig.row(key))
            val local = rig.local().single()
            assertEquals(label, "New", local.name)
            assertEquals(label, "https://s.test", local.streamUrl)
            assertEquals(label, InternetRadioStationCache.SOURCE_LOCAL, local.source)
            assertEquals(label, "", local.serverId)
            assertTrue(label, local.id.startsWith("local_"))
            assertNull(label, local.coverArtUrl)
            assertEquals("the server's station is unchanged", "Theirs", rig.db.internetRadioStationDao().getById("a", "server-1").name)
            assertTrue(label, rig.outbox.overlay("a", emptyList()).isEmpty())
        }
    }

    @Test fun aNewStationThatIsOnlyWaitingBeingSentOrUnconfirmedIsNotKept() {
        for (state in listOf(OutboxProcessor.PENDING, OutboxProcessor.SENDING, OutboxProcessor.UNCERTAIN, OutboxProcessor.RETRY)) {
            val rig = Rig()
            val key = rig.create()
            rig.setState(key, state)
            val before = rig.row(key)!!
            assertFalse(state, rig.keep(key))
            assertEquals(state, before, rig.row(key))
            assertTrue(state, rig.local().isEmpty())
        }
    }

    @Test fun aRetryWithAnotherReasonOrNoneIsNotKept() {
        val rig = Rig()
        val unreachable = refusedBy(rig, RadioRead.Unavailable, RadioDeliveryReason.UNREACHABLE)
        assertEquals(OutboxProcessor.RETRY, rig.row(unreachable)!!.state)
        assertFalse(rig.keep(unreachable))
        assertNotNull(rig.row(unreachable))
        assertTrue(rig.local().isEmpty())
    }

    /** Rewrites the stored reason of the row (null removes it), as an older version of the app or a later attempt would have left it. */
    private fun setReason(rig: Rig, key: String, reason: String?) {
        val r = rig.row(key)!!
        val json = com.google.gson.JsonParser.parseString(r.payload).asJsonObject
        if (reason == null) json.remove("reason") else json.addProperty("reason", reason)
        runBlocking { rig.db.outboxDao().updatePayload("a", r.operationId, r.revision, json.toString()) }
    }

    private fun dispatchedAndRefused(rig: Rig): String {
        rig.answer = { PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_70"), evidence = AnswerEvidence.NotFound(true)) }
        return refusedBy(rig, RadioRead.Fresh(emptyList()), RadioDeliveryReason.REFUSED_AFTER_SEND)
    }

    @Test fun aRefusedNewStationThatWasDispatchedIsKeptOnlyWithAReasonThatGuaranteesTheServerDidNotCreateIt() {
        for ((reason, eligible) in listOf(RadioDeliveryReason.REFUSED_AFTER_SEND to true, RadioDeliveryReason.PERMISSION_AFTER_SEND to true,
            null to false, RadioDeliveryReason.NOT_SUPPORTED to false, RadioDeliveryReason.PERMISSION_BEFORE_SEND to false,
            RadioDeliveryReason.NOT_SENT_INVALID to false)) {
            val rig = Rig()
            val key = dispatchedAndRefused(rig)
            setReason(rig, key, reason)
            val shown = rig.outbox.overlay("a", emptyList()).single()
            assertTrue("$reason: the row says it was dispatched", shown.pendingSent)
            val card = com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(shown.pendingState, shown.pendingReason, shown.pendingAction, shown.pendingSent).card!!
            assertEquals("$reason: the button follows the rule", eligible, card.keepOnDevice)
            assertEquals("$reason: the action follows the rule", eligible, rig.keep(key))
            assertEquals("$reason: a station of the device only when kept", eligible, rig.local().isNotEmpty())
            assertEquals("$reason", eligible, rig.row(key) == null)
        }
    }

    @Test fun aRefusedNewStationThatWasNeverDispatchedIsKeptWithOrWithoutAReason() {
        for (reason in listOf(null, RadioDeliveryReason.NOT_SUPPORTED, RadioDeliveryReason.NOT_SENT_INVALID)) {
            val rig = Rig()
            val key = refusedBy(rig, RadioRead.Unsupported, RadioDeliveryReason.NOT_SUPPORTED)
            setReason(rig, key, reason)
            val shown = rig.outbox.overlay("a", emptyList()).single()
            assertFalse("$reason", shown.pendingSent)
            assertTrue("$reason", com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(shown.pendingState, shown.pendingReason, shown.pendingAction, shown.pendingSent).card!!.keepOnDevice)
            assertTrue("$reason", rig.keep(key))
        }
    }

    // AC-029.4: a row written by a development build with the removed reason "server-unavailable" is a server-problem row:
    // shown as one, retried by the outbox, offered Keep and Discard, and nothing is lost.
    @Test fun aLegacyServerUnavailableReasonIsReadAsAServerProblem() {
        assertEquals(RadioDeliveryReason.SERVER_PROBLEM, RadioDeliveryReason.normalize("server-unavailable"))
        assertEquals(RadioDeliveryReason.UNREACHABLE, RadioDeliveryReason.normalize(RadioDeliveryReason.UNREACHABLE))
        assertNull(RadioDeliveryReason.normalize(null))
        assertTrue(RadioKeepOnDevice.allowed("create", OutboxProcessor.RETRY, "server-unavailable", false))
        assertFalse(RadioKeepOnDevice.allowed("update", OutboxProcessor.RETRY, "server-unavailable", false))
        assertFalse(RadioDeliveryReason.requestWasSent("server-unavailable"))
    }

    @Test fun aLegacyServerUnavailableRowKeepsItsOptionsIsRetriedAndLosesNothing() {
        val rig = Rig(read = RadioRead.ServerProblem)
        val key = rig.create(name = "Legacy FM")
        rig.run()
        setReason(rig, key, "server-unavailable")
        assertEquals(OutboxProcessor.RETRY, rig.row(key)!!.state)

        // Shown as a server problem, with the two options of one.
        val shown = rig.outbox.overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.SERVER_PROBLEM, shown.pendingReason)
        val presented = com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(shown.pendingState, shown.pendingReason, shown.pendingAction, shown.pendingSent)
        assertEquals(com.gesaracino.cithara.R.string.radio_pending_server_problem, presented.status)
        assertTrue(presented.card!!.keepOnDevice)

        // Retried by the outbox: the list answers and the station is sent once; the row no longer waits on a server problem.
        rig.read = RadioRead.Fresh(emptyList())
        rig.setState(key, OutboxProcessor.PENDING)
        rig.run()
        assertEquals(1, rig.writes)
        assertNotEquals(OutboxProcessor.RETRY, rig.row(key)?.state)
    }

    @Test fun aLegacyServerUnavailableRowCanBeKeptOnTheDevice() {
        val rig = Rig(read = RadioRead.ServerProblem)
        val key = rig.create(name = "Legacy FM")
        rig.run()
        setReason(rig, key, "server-unavailable")

        assertTrue(rig.keep(key))

        assertEquals(listOf("Legacy FM"), rig.local().map { it.name })
        assertNull(rig.row(key))
        assertEquals(0, rig.writes)
    }

    @Test fun aReasonlessDispatchedNewStationIsNotKeptInAnyState() {
        for (state in listOf(OutboxProcessor.REFUSED, OutboxProcessor.AUTH, OutboxProcessor.RETRY, OutboxProcessor.PENDING, OutboxProcessor.UNCERTAIN)) {
            assertFalse(state, RadioKeepOnDevice.allowed("create", state, null, true))
        }
        // The same states for a station that was never dispatched: waiting for sign-in and a refusal qualify, a retry needs its reason.
        assertTrue(RadioKeepOnDevice.allowed("create", OutboxProcessor.AUTH, null, false))
        assertTrue(RadioKeepOnDevice.allowed("create", OutboxProcessor.REFUSED, null, false))
        assertFalse(RadioKeepOnDevice.allowed("create", OutboxProcessor.RETRY, null, false))
        assertTrue(RadioKeepOnDevice.allowed("create", OutboxProcessor.RETRY, RadioDeliveryReason.SERVER_PROBLEM, false))
        assertTrue(RadioKeepOnDevice.allowed("create", OutboxProcessor.AUTH, RadioDeliveryReason.UNREACHABLE, false))
        // A dispatched creation waiting for sign-in is kept only when its answer said "sign in".
        assertTrue(RadioKeepOnDevice.allowed("create", OutboxProcessor.AUTH, RadioDeliveryReason.AUTHENTICATION_AFTER_SEND, true))
        assertFalse(RadioKeepOnDevice.allowed("create", OutboxProcessor.AUTH, RadioDeliveryReason.REFUSED_AFTER_SEND, true))
        assertTrue(RadioDeliveryReason.requestWasSent(RadioDeliveryReason.AUTHENTICATION_AFTER_SEND))
    }

    @Test fun aWaitingForSignInOrServerProblemRowFromTheListReadWasNeverDispatchedAndIsKept() {
        for ((read, state) in listOf(RadioRead.Authentication to OutboxProcessor.AUTH, RadioRead.ServerProblem to OutboxProcessor.RETRY)) {
            val rig = Rig(read = read)
            val key = rig.create()
            rig.run()
            assertEquals(state, rig.row(key)!!.state)
            val shown = rig.outbox.overlay("a", emptyList()).single()
            assertFalse(state, shown.pendingSent)
            assertTrue(state, com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(shown.pendingState, shown.pendingReason, shown.pendingAction, shown.pendingSent).card!!.keepOnDevice)
            assertTrue(state, rig.keep(key))
        }
    }

    @Test fun aDispatchedNewStationWithNoReasonIsNotKeptWhateverItsStateAlsoAfterACreateThenEditMerge() {
        for (state in listOf(OutboxProcessor.AUTH, OutboxProcessor.RETRY, OutboxProcessor.REFUSED)) {
            val rig = Rig()
            val key = dispatchedAndRefused(rig)
            setReason(rig, key, null)
            rig.setState(key, state)
            assertFalse("$state: button", com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(state, null, "create", true).card?.keepOnDevice ?: false)
            assertFalse("$state: action", rig.keep(key))
            assertNotNull(rig.row(key)); assertTrue(rig.local().isEmpty())
        }
        // A merge with a later edit keeps the dispatch record and clears the reason.
        val rig = Rig()
        val key = dispatchedAndRefused(rig)
        assertTrue(runBlocking { rig.outbox.edit("a", 0, key, "Edited", "https://s.test", null) })
        assertTrue(rig.outbox.overlay("a", emptyList()).single().pendingSent)
        assertNull(rig.outbox.overlay("a", emptyList()).single().pendingReason)
        for (state in listOf(OutboxProcessor.AUTH, OutboxProcessor.RETRY)) {
            rig.setState(key, state)
            assertFalse(state, rig.keep(key))
            assertNotNull(state, rig.row(key)); assertTrue(rig.local().isEmpty())
        }
    }

    @Test fun aDispatchedCreateAnsweredAsSignInIsKeptButTheSameRowWithoutTheReasonIsNot() {
        val rig = Rig()
        rig.answer = { PreparedWriteAnswer(WriteResult.AuthenticationRequired(it, "SUBSONIC_40"), evidence = AnswerEvidence.Authentication(true)) }
        val key = rig.create()
        rig.run()
        assertEquals(OutboxProcessor.AUTH, rig.row(key)!!.state)
        val shown = rig.outbox.overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.AUTHENTICATION_AFTER_SEND, shown.pendingReason)
        assertTrue(shown.pendingSent)
        val presentation = com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(shown.pendingState, shown.pendingReason, shown.pendingAction, shown.pendingSent)
        assertEquals(com.gesaracino.cithara.R.string.sign_in_needed_waiting, presentation.status)
        assertTrue(presentation.card!!.keepOnDevice)
        // The older row: the same state with no reason.
        val older = Rig()
        older.answer = rig.answer
        val oldKey = older.create()
        older.run()
        setReason(older, oldKey, null)
        val oldShown = older.outbox.overlay("a", emptyList()).single()
        val oldPresentation = com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(oldShown.pendingState, oldShown.pendingReason, oldShown.pendingAction, oldShown.pendingSent)
        assertEquals(presentation.status, oldPresentation.status)
        assertFalse(oldPresentation.card!!.keepOnDevice)
        assertFalse(older.keep(oldKey))
        assertTrue(rig.keep(key))
        assertNull(rig.row(key))
    }

    @Test fun theReasonOfTheLastAttemptDoesNotSurviveIntoTheNextSend() {
        // An edit refused for a reason and sent again: while it is sent the row has no reason; the new answer sets its own.
        val rig = Rig(read = RadioRead.Unsupported)
        rig.db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "u", name = "original", streamUrl = "https://u.test"))
        assertTrue(runBlocking { rig.outbox.edit("a", 0, "u", "edited", "https://u.test", null) })
        rig.run()
        assertEquals(RadioDeliveryReason.NOT_SUPPORTED, rig.outbox.overlay("a", emptyList()).single().pendingReason)
        rig.read = RadioRead.Fresh(listOf(RadioStationValue("u", "original", "https://u.test", null)))
        val seen = mutableListOf<Pair<String?, String?>>()
        rig.answer = {
            val shown = rig.outbox.overlay("a", emptyList()).single()
            seen += shown.pendingState to shown.pendingReason
            PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_70"), evidence = AnswerEvidence.NotFound(true))
        }
        rig.setState("u", OutboxProcessor.RETRY)
        rig.run()
        assertEquals(listOf<Pair<String?, String?>>(OutboxProcessor.SENDING to null), seen)
        assertEquals(RadioDeliveryReason.REFUSED_AFTER_SEND, rig.outbox.overlay("a", emptyList()).single().pendingReason)
        // A re-send that ends waiting for sign-in leaves no stale reason behind.
        rig.read = RadioRead.Authentication
        rig.setState("u", OutboxProcessor.RETRY)
        rig.run()
        val shown = rig.outbox.overlay("a", emptyList()).single()
        assertEquals(OutboxProcessor.AUTH, shown.pendingState)
        assertNull(shown.pendingReason)
    }

    @Test fun aCreateSentAgainHasNoReasonWhileItIsSent() {
        val rig = Rig()
        val key = dispatchedAndRefused(rig)
        val seen = mutableListOf<Pair<String?, String?>>()
        rig.answer = {
            val shown = rig.outbox.overlay("a", emptyList()).single()
            seen += shown.pendingState to shown.pendingReason
            PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_50"), evidence = AnswerEvidence.Authorization(true))
        }
        rig.setState(key, OutboxProcessor.RETRY)
        rig.run()
        assertEquals(listOf<Pair<String?, String?>>(OutboxProcessor.SENDING to null), seen)
        assertEquals(RadioDeliveryReason.PERMISSION_AFTER_SEND, rig.outbox.overlay("a", emptyList()).single().pendingReason)
    }

    @Test fun aChangeThatIsNotANewStationIsNotKept() {
        val rig = Rig(read = RadioRead.Unsupported)
        rig.db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "u", name = "kept", streamUrl = "https://u.test"))
        rig.db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "d", name = "gone", streamUrl = "https://d.test"))
        assertTrue(runBlocking { rig.outbox.edit("a", 0, "u", "edited", "https://u.test", null) })
        assertTrue(runBlocking { rig.outbox.delete("a", 0, "d") })
        rig.run()
        for (key in listOf("u", "d")) {
            assertEquals(OutboxProcessor.REFUSED, rig.row(key)!!.state)
            assertFalse(key, rig.keep(key))
            assertNotNull(key, rig.row(key))
        }
        assertTrue(rig.local().isEmpty())
    }

    @Test fun aConflictingEditIsNotKept() {
        val rig = Rig(read = RadioRead.Fresh(listOf(RadioStationValue("r", "server edit", "https://s.test", null))))
        rig.db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://s.test"))
        assertTrue(runBlocking { rig.outbox.edit("a", 0, "r", "mine", "https://s.test", null) })
        rig.run()
        assertEquals("conflict", rig.row("r")!!.state)
        assertFalse(rig.keep("r"))
        assertTrue(rig.local().isEmpty())
    }

    @Test fun aCreateThatIsAlreadyToBeDeletedIsNotKept() {
        val rig = Rig()
        val key = rig.create()
        // A creation being sent whose request was dispatched (a creation never dispatched is simply dropped by a deletion).
        rig.row(key)!!.let { r ->
            val json = com.google.gson.JsonParser.parseString(r.payload).asJsonObject.also { it.addProperty("dispatched", true) }
            runBlocking { rig.db.outboxDao().updatePayload("a", r.operationId, r.revision, json.toString()) }
        }
        rig.setState(key, OutboxProcessor.SENDING)
        assertTrue(runBlocking { rig.outbox.delete("a", 0, key) })
        rig.setState(key, OutboxProcessor.REFUSED)
        assertTrue(rig.row(key)!!.payload.contains("\"deleteAfterCreate\":true"))
        assertFalse(rig.keep(key))
        assertNotNull(rig.row(key))
        assertTrue(rig.local().isEmpty())
    }

    @Test fun aSecondCallAndACallWithAStaleRevisionChangeNothing() {
        val rig = Rig(read = RadioRead.Unsupported)
        val key = rig.create()
        rig.run()
        val revision = rig.row(key)!!.revision
        assertFalse("another revision", rig.keep(key, "stale-revision"))
        assertNotNull(rig.row(key))
        assertTrue(rig.local().isEmpty())
        assertTrue(rig.keep(key, revision))
        assertFalse("again", rig.keep(key, revision))
        assertEquals(1, rig.local().size)
    }

    @Test fun aNewOutboxOverTheSameDatabaseStillKeepsIt() {
        val rig = Rig(read = RadioRead.Unsupported)
        val key = rig.create()
        rig.run()
        assertTrue(rig.keep(key, on = rig.outbox()))
        assertEquals(1, rig.local().size)
    }

    @Test fun anIdenticalLocalStationIsReusedAndAnotherOneIsNot() {
        val rig = Rig(read = RadioRead.Unsupported)
        val dao = rig.db.internetRadioStationDao()
        dao.insert(InternetRadioStationCache(id = "local_existing", name = "New", streamUrl = "https://s.test", homePageUrl = " ", source = InternetRadioStationCache.SOURCE_LOCAL))
        dao.insert(InternetRadioStationCache(id = "local_other", name = "New", streamUrl = "https://other.test", source = InternetRadioStationCache.SOURCE_LOCAL))
        val same = rig.create()
        rig.run()
        assertTrue(rig.keep(same))
        assertNull(rig.row(same))
        assertEquals(setOf("local_existing", "local_other"), rig.local().map { it.id }.toSet())
        val different = rig.create(home = " https://home.test ")
        rig.run()
        assertTrue(rig.keep(different))
        assertEquals(3, rig.local().size)
        assertEquals("https://home.test", rig.local().first { it.id !in setOf("local_existing", "local_other") }.homePageUrl)
        // The same station kept again is the same station.
        val again = rig.create(home = "https://home.test")
        rig.run()
        assertTrue(rig.keep(again))
        assertEquals(3, rig.local().size)
        assertEquals("the existing local stations are unchanged", " ", dao.getById("", "local_existing").homePageUrl)
    }

    @Test fun keepingDropsTheMappingRowAndNothingIsSentAfterwards() {
        val rig = Rig(read = RadioRead.Unsupported)
        val key = rig.create()
        rig.run()
        runBlocking {
            val op = "radio-map:$key"
            rig.db.outboxDao().put(com.gesaracino.cithara.database.outbox.OutboxEntry("a", op, "map-revision", "radio-mapping", op, "{\"serverId\":\"x\"}", 0, 0, 0, "radio-mapping"))
        }
        assertTrue(rig.keep(key))
        assertNull(runBlocking { rig.db.outboxDao().get("a", "radio-map:$key") })
        rig.read = RadioRead.Fresh(emptyList())
        rig.run(); rig.run()
        assertEquals(0, rig.writes)
        assertEquals(1, rig.local().size)
    }

    @Test fun discardAlsoDropsAChangeWaitingForSignInOrForTheServerButNotAWaitingOne() {
        for ((read, state) in listOf(RadioRead.Authentication to OutboxProcessor.AUTH, RadioRead.ServerProblem to OutboxProcessor.RETRY)) {
            val rig = Rig(read = read)
            val key = rig.create()
            val waiting = rig.row(key)!!
            assertFalse("waiting to be sent", runBlocking { rig.outbox.discard("a", 0, key, waiting.revision) })
            rig.run()
            assertEquals(state, rig.row(key)!!.state)
            assertTrue(state, runBlocking { rig.outbox.discard("a", 0, key, rig.row(key)!!.revision) })
            assertNull(rig.row(key))
            assertTrue(rig.local().isEmpty())
        }
    }

    @Test fun aChangeThatCannotBeSentAsItIsIsRefusedWithTheLocalErrorReasonAndNothingIsSent() {
        val rig = Rig()
        val key = rig.create()
        val row = rig.row(key)!!
        runBlocking { rig.db.outboxDao().updatePayload("a", row.operationId, row.revision, row.payload.replace("\"action\":\"create\"", "\"action\":\"bogus\"")) }
        rig.run()
        assertEquals(OutboxProcessor.REFUSED, rig.row(key)!!.state)
        val shown = rig.outbox.overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.NOT_SENT_INVALID, shown.pendingReason)
        assertFalse(RadioDeliveryReason.requestWasSent(shown.pendingReason))
        assertEquals(0, rig.writes)
    }

    @Test fun aDeliveryAndKeepingTheSameStationNeverBothHappen() = runBlocking {
        var delivered = 0
        var kept = 0
        for (i in 1..50) {
            val rig = Rig(read = RadioRead.ServerProblem)
            val name = "Station $i"
            val key = rig.create(name = name)
            rig.run()
            assertEquals(OutboxProcessor.RETRY, rig.row(key)!!.state)
            val revision = rig.row(key)!!.revision
            // Due now, and the server answers: the delivery and the person's choice start together.
            rig.setState(key, OutboxProcessor.RETRY)
            // The stand-in server: a write creates the station, and the list shows it.
            val server = rig.stations
            val racing = RadioOutbox(rig.db, rig.changes, { RadioRead.Fresh(server.toList()) }, { _, rev, _, _ ->
                rig.writes++; server += RadioStationValue("remote-$i", name, "https://s.test", null); WriteResult.Confirmed(rev)
            }, { false }, { RadioCapabilities.forServer(it, store) })
            val processor = OutboxProcessor(rig.db.outboxDao(), OutboxStore(rig.db, rig.changes), rig.changes, listOf(racing))
            val results = listOf(
                async(Dispatchers.Default) { processor.run("a"); null },
                async(Dispatchers.Default) { racing.keepOnDevice("a", 0, key, revision) },
            ).awaitAll()
            val keepWon = results[1] == true
            assertNull("iteration $i: no row is left", rig.row(key))
            if (keepWon) {
                kept++
                assertEquals("iteration $i: kept, so nothing was sent", 0, rig.writes)
                assertTrue(server.isEmpty())
                assertEquals(1, rig.local().size)
            } else {
                delivered++
                assertEquals("iteration $i: delivered once", 1, rig.writes)
                assertEquals(1, server.size)
                assertTrue("iteration $i: no local copy", rig.local().isEmpty())
                assertEquals(name, rig.db.internetRadioStationDao().getById("a", "remote-$i").name)
            }
        }
        assertEquals(50, delivered + kept)
    }
}
