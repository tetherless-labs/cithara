package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.library.outbox.PreparedWriteAnswer
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import android.content.Context
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.model.InternetRadioStationCache
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class RadioOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "radio-outbox-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private val store = ServerProfileStore(context.getSharedPreferences("radio-outbox-test-profiles", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun queuedCreateAndEditUpdateServerAndCachedStation() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val stations = mutableListOf<RadioStationValue>()
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(stations.toList()) }, { _, revision, operation, params ->
            fun value(name: String) = params.first { it.first == name }.second
            when (operation) {
                WriteOperation.CREATE_INTERNET_RADIO_STATION -> stations.add(RadioStationValue("remote", value("name"), value("streamUrl"), null))
                WriteOperation.UPDATE_INTERNET_RADIO_STATION -> {
                    assertEquals("remote", value("id"))
                    stations[0] = RadioStationValue("remote", value("name"), value("streamUrl"), null)
                }
                else -> error("unexpected operation")
            }
            WriteResult.Confirmed(revision)
        }, { false })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        val temporary = outbox.create("a", 0, "first", "https://stream.test", null)!!
        assertEquals("first", outbox.overlay("a", emptyList()).single().name)
        assertTrue(stations.isEmpty())
        processor.run("a")
        assertEquals("first", stations.single().name)
        assertEquals("first", db.internetRadioStationDao().getById("a", "remote").name)
        assertNull(db.outboxDao().get("a", "radio:$temporary"))
        assertTrue(outbox.edit("a", 0, "remote", "edited", "https://new-stream.test", null))
        assertEquals("edited", outbox.overlay("a", emptyList()).single().name)
        processor.run("a")
        assertEquals(RadioStationValue("remote", "edited", "https://new-stream.test", null), stations.single())
        assertEquals("edited", db.internetRadioStationDao().getById("a", "remote").name)
        assertEquals("https://new-stream.test", db.internetRadioStationDao().getById("a", "remote").streamUrl)
        assertNull(db.outboxDao().get("a", "radio:remote"))
        db.close()
    }

    @Test fun offlineEditConflictsWithServerChangeAndDeleteReachesServer() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        var station: RadioStationValue? = RadioStationValue("r", "original", "https://stream.test", null)
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://stream.test"))
        var writes = 0
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(listOfNotNull(station)) }, { _, revision, operation, _ ->
            writes++
            assertEquals(WriteOperation.DELETE_INTERNET_RADIO_STATION, operation)
            station = null
            WriteResult.Confirmed(revision)
        }, { false })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        assertTrue(outbox.edit("a", 0, "r", "local edit", "https://stream.test", null))
        assertEquals("local edit", outbox.overlay("a", emptyList()).single().name)
        station = station!!.copy(name = "server edit")
        processor.run("a")
        assertEquals(0, writes)
        assertEquals("server edit", station!!.name)
        assertEquals("conflict", outbox.overlay("a", emptyList()).single().pendingState)
        assertTrue(outbox.delete("a", 0, "r"))
        assertTrue(outbox.overlay("a", emptyList()).single().pendingState!!.startsWith("delete:"))
        processor.run("a")
        assertEquals(1, writes)
        assertNull(station)
        assertNull(db.outboxDao().get("a", "radio:r"))
        assertNull(db.internetRadioStationDao().getById("a", "r"))
        db.close()
    }

    @Test fun discardDropsAConflictingEditAndTheStationShowsTheServerVersion() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        var station = RadioStationValue("r", "original", "https://stream.test", null)
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://stream.test"))
        var writes = 0
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(listOf(station)) }, { _, revision, _, _ ->
            writes++; WriteResult.Confirmed(revision)
        }, { false })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        assertTrue(outbox.edit("a", 0, "r", "local edit", "https://stream.test", null))
        // Not a conflict yet: waiting rows are not discarded by this action.
        val waiting = db.outboxDao().get("a", "radio:r")!!
        assertFalse(outbox.discard("a", 0, "r", waiting.revision))
        station = station.copy(name = "server edit")
        processor.run("a")
        val conflict = outbox.overlay("a", emptyList()).single()
        assertEquals("conflict", conflict.pendingState)
        assertEquals("local edit", conflict.name)
        assertFalse("another revision is left alone", outbox.discard("a", 0, "r", "other-revision"))
        assertNotNull(db.outboxDao().get("a", "radio:r"))
        assertTrue(outbox.discard("a", 0, "r", conflict.pendingRevision!!))
        assertNull(db.outboxDao().get("a", "radio:r"))
        val shown = outbox.overlay("a", listOf(com.gesaracino.cithara.subsonic.models.InternetRadioStation(id = "r", name = "server edit",
            streamUrl = "https://stream.test"))).single()
        assertEquals("server edit", shown.name)
        assertNull(shown.pendingState)
        assertEquals(0, writes)
        db.close()
    }

    @Test fun discardDropsARefusedEditAndTheStationShowsTheServerVersion() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val station = RadioStationValue("r", "original", "https://stream.test", null)
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://stream.test"))
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(listOf(station)) }, { _, revision, _, _ ->
            WriteResult.Refused(revision, "SUBSONIC_50")
        }, { false })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        assertTrue(outbox.edit("a", 0, "r", "local edit", "https://stream.test", null))
        processor.run("a")
        val refused = outbox.overlay("a", emptyList()).single()
        assertEquals("refused", refused.pendingState)
        assertEquals("local edit", refused.name)
        assertTrue(outbox.discard("a", 0, "r", refused.pendingRevision!!))
        assertNull(db.outboxDao().get("a", "radio:r"))
        val shown = outbox.overlay("a", listOf(com.gesaracino.cithara.subsonic.models.InternetRadioStation(id = "r", name = "original",
            streamUrl = "https://stream.test"))).single()
        assertEquals("original", shown.name)
        assertNull(shown.pendingState)
        db.close()
    }

    @Test fun discardDropsARefusedAddAndNothingIsLeftBehind() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(emptyList()) }, { _, revision, _, _ ->
            WriteResult.Refused(revision, "SUBSONIC_50")
        }, { false })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        val id = outbox.create("a", 0, "new station", "https://stream.test", null)!!
        processor.run("a")
        val refused = outbox.overlay("a", emptyList()).single()
        assertEquals(id, refused.id)
        assertEquals("refused", refused.pendingState)
        assertTrue(outbox.discard("a", 0, id, refused.pendingRevision!!))
        assertNull(db.outboxDao().get("a", "radio:$id"))
        assertTrue(outbox.overlay("a", emptyList()).isEmpty())
        assertNull(db.internetRadioStationDao().getById("a", id))
        db.close()
    }

    @Test fun lostCreateSurvivesRestartAndRequiresChoiceBeforeSendingEditedStation() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter()
        var stations = emptyList<RadioStationValue>()
        var creates = 0; var updates = 0
        fun handler() = RadioOutbox(db, changes, { RadioRead.Fresh(stations) }, { _, revision, operation, params ->
            when (operation) {
                WriteOperation.CREATE_INTERNET_RADIO_STATION -> {
                    creates++
                    stations = listOf(RadioStationValue("remote", params.first { it.first == "name" }.second,
                        params.first { it.first == "streamUrl" }.second, null))
                    WriteResult.Uncertain(revision, "LOST_REPLY")
                }
                WriteOperation.UPDATE_INTERNET_RADIO_STATION -> {
                    updates++
                    assertEquals("remote", params.first { it.first == "id" }.second)
                    assertEquals("edited", params.first { it.first == "name" }.second)
                    WriteResult.Confirmed(revision)
                }
                else -> error("unexpected operation")
            }
        }, { false })
        var outbox = handler()
        val temp = outbox.create("a", 0, "original", "https://stream.test", null)!!
        assertNotNull(outbox.create("b", 0, "other", "https://other.test", null))
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(1, creates)
        db.close()
        db = TestDatabases.buildProduction(context, name); changes = ServerChangeCounter(); outbox = handler()
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        processor.run("a")
        assertEquals(1, creates)
        val candidate = outbox.overlay("a", emptyList()).single()
        assertEquals("remote", candidate.pendingCandidate)
        assertTrue(outbox.edit("a", 0, temp, "edited", "https://stream.test", null))
        val edited = db.outboxDao().get("a", "radio:$temp")!!
        assertFalse(outbox.resolveCandidate("a", 0, temp, "old-revision"))
        assertTrue(outbox.resolveCandidate("a", 0, temp, edited.revision))
        val followUp = outbox.overlay("a", emptyList()).single()
        assertEquals("remote", followUp.id); assertEquals(temp, followUp.pendingKey)
        processor.run("a")
        assertEquals(1, creates); assertEquals(1, updates)
        assertNull(db.outboxDao().get("a", "radio:$temp"))
        assertEquals(1, db.outboxDao().forKindSync("b", RadioOutbox.KIND).size)
        assertEquals(0, changes.current("a"))
        db.close()
    }

    @Test fun pendingDeletionCannotBeReplacedByStaleEdit() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(emptyList()) }, { _, revision, _, _ ->
            WriteResult.Uncertain(revision, "LOST_REPLY")
        }, { false })
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        processor.run("a")
        assertTrue(outbox.delete("a", 0, temp))
        val deletion = db.outboxDao().get("a", "radio:$temp")!!
        assertFalse(outbox.edit("a", 0, temp, "stale", "https://stream.test", null))
        assertEquals(deletion.revision, db.outboxDao().get("a", "radio:$temp")!!.revision)
        assertTrue(outbox.overlay("a", emptyList()).single().pendingState!!.startsWith("delete:"))
        assertEquals(0, changes.current("a"))
        db.close()
    }
    @Test fun aCreateAnsweredWithErrorZeroIsUncertainNothingIsRecordedAndItIsNotSentAgain() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter()
        var writes = 0
        // Ampache's "Error creating response.", as the write client reads it.
        val answered = ApiOutcome.ServerError(0, "Error creating response.")
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(emptyList()) }, { _, revision, _, _ ->
            OutboxWriteClient.classify(revision, answered)
        }, { false }, { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ ->
            writes++
            PreparedWriteAnswer(OutboxWriteClient.classify(revision, answered), evidence = AnswerEvidence.ServerError(0, true))
        })
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        processor.run("a"); processor.run("a")
        assertEquals(1, writes)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:$temp")!!.state)
        assertTrue(store.get("a").unsupportedOperations.isEmpty())
        assertTrue(store.get("a").supportedOperations.isEmpty())
        assertTrue(db.outboxDao().forServer("b").isEmpty())
        assertEquals(0, changes.current("a"))
        db.close()
    }

    @Test fun anUpdateAnsweredWithAMissingRouteAndNoBodyIsUncertain() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val original = RadioStationValue("r", "original", "https://stream.test", null)
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://stream.test"))
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(listOf(original)) }, { _, revision, _, _ -> WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ ->
            PreparedWriteAnswer(OutboxWriteClient.classify(revision, ApiOutcome.Http(404)), evidence = AnswerEvidence.NoRoute(404))
        })
        assertTrue(outbox.edit("a", 0, "r", "edited", "https://stream.test", null))
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:r")!!.state)
        assertTrue(store.get("a").unsupportedOperations.isEmpty())
        db.close()
    }

    @Test fun aWriteAnsweredNotFoundIsRefusedAfterSending() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val original = RadioStationValue("r", "original", "https://stream.test", null)
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://stream.test"))
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(listOf(original)) }, { _, revision, _, _ -> WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ ->
            PreparedWriteAnswer(OutboxWriteClient.classify(revision, ApiOutcome.NotFound), evidence = AnswerEvidence.NotFound(true))
        })
        assertTrue(outbox.edit("a", 0, "r", "edited", "https://stream.test", null))
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:r")!!.state)
        assertEquals(RadioDeliveryReason.REFUSED_AFTER_SEND, outbox.overlay("a", emptyList()).single().pendingReason)
        db.close()
    }

    @Test fun aWriteAnswered50IsRefusedWithThePermissionReasonAfterSendingAndItSurvivesARestart() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val original = RadioStationValue("r", "original", "https://stream.test", null)
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r", name = "original", streamUrl = "https://stream.test"))
        var writes = 0
        fun handler() = RadioOutbox(db, changes, { RadioRead.Fresh(listOf(original)) }, { _, revision, _, _ -> WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ ->
            writes++
            PreparedWriteAnswer(WriteResult.Refused(revision, "SUBSONIC_50"), evidence = AnswerEvidence.Authorization(true))
        })
        val outbox = handler()
        assertTrue(outbox.edit("a", 0, "r", "edited", "https://stream.test", null))
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(1, writes)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:r")!!.state)
        // Another outbox over the same rows, as after a restart: the reason is in the row.
        val shown = handler().overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.PERMISSION_AFTER_SEND, shown.pendingReason)
        assertTrue(RadioDeliveryReason.requestWasSent(shown.pendingReason))
        // A new revision of the change has no reason.
        assertTrue(outbox.edit("a", 0, "r", "edited again", "https://stream.test", null))
        assertNull(outbox.overlay("a", emptyList()).single().pendingReason)
        db.close()
    }

    @Test fun anOkWriteIsRememberedAsSupportedForThatOperationOnly() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val stations = mutableListOf<RadioStationValue>()
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(stations.toList()) }, { _, revision, _, _ -> WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ ->
            stations += RadioStationValue("made", "station", "https://stream.test", null)
            PreparedWriteAnswer(WriteResult.Confirmed(revision), evidence = AnswerEvidence.Ok)
        })
        outbox.create("a", 0, "station", "https://stream.test", null)!!
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(setOf(RadioCapabilities.CREATE), store.get("a").supportedOperations.keys)
        db.close()
    }

    @Test fun aListThatTheServerAnsweredBadlyIsRetriedWithTheServerProblemReasonAndNothingIsSent() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        var writes = 0
        fun handler() = RadioOutbox(db, changes, { RadioRead.ServerProblem }, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) })
        val outbox = handler()
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(0, writes)
        assertEquals(OutboxProcessor.RETRY, db.outboxDao().get("a", "radio:$temp")!!.state)
        // Read again from the database by a new outbox (a restart): the reason is still there and no request was sent.
        val shown = handler().overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.SERVER_PROBLEM, shown.pendingReason)
        assertFalse(RadioDeliveryReason.requestWasSent(shown.pendingReason))
        assertTrue(store.get("a").unsupportedOperations.isEmpty())
        db.close()
    }

    @Test fun aListThatCouldNotBeReachedIsRetriedWithTheUnreachableReason() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val outbox = RadioOutbox(db, changes, { RadioRead.Unavailable }, { _, revision, _, _ -> WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) })
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(OutboxProcessor.RETRY, db.outboxDao().get("a", "radio:$temp")!!.state)
        assertEquals(RadioDeliveryReason.UNREACHABLE, outbox.overlay("a", emptyList()).single().pendingReason)
        db.close()
    }

    @Test fun aListThatRefusedThePermissionRefusesTheChangeWithoutSendingIt() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        var writes = 0
        val outbox = RadioOutbox(db, changes, { RadioRead.NotAuthorized }, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) })
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(0, writes)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:$temp")!!.state)
        val shown = outbox.overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.PERMISSION_BEFORE_SEND, shown.pendingReason)
        assertFalse(RadioDeliveryReason.requestWasSent(shown.pendingReason))
        db.close()
    }

    @Test fun aWriteWhoseOwnOperationIsKnownMissingIsRefusedWithoutAnyRequest() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        // The API version predates the radio writes (1.16.0) but not the list (1.9.0).
        store.put("a", com.gesaracino.cithara.subsonic.profile.ServerProfile(apiVersion = "1.15.0"))
        var reads = 0
        var writes = 0
        val outbox = RadioOutbox(db, changes, { reads++; RadioRead.Fresh(emptyList()) }, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) },
            { false }, { RadioCapabilities.forServer(it, store) })
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(0, writes)
        assertEquals(0, reads)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:$temp")!!.state)
        assertEquals(RadioDeliveryReason.NOT_SUPPORTED, outbox.overlay("a", emptyList()).single().pendingReason)
        assertTrue(store.get("a").unsupportedOperations.isEmpty())
        db.close()
    }

    @Test fun aServerWithoutRadioRefusesCreateUpdateAndDeleteWithoutAnyWriteAndStaysRefused() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "u", name = "kept", streamUrl = "https://u.test"))
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "d", name = "gone", streamUrl = "https://d.test"))
        var writes = 0
        val outbox = RadioOutbox(db, changes, { RadioRead.Unsupported }, { _, revision, _, _ ->
            writes++; WriteResult.Confirmed(revision)
        }, { false }, { RadioCapabilities.forServer(it, store) })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        val temp = outbox.create("a", 0, "new", "https://new.test", null)!!
        assertTrue(outbox.edit("a", 0, "u", "edited", "https://u.test", null))
        assertTrue(outbox.delete("a", 0, "d"))
        processor.run("a")
        for (key in listOf(temp, "u", "d")) assertEquals(key, OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:$key")!!.state)
        assertEquals(0, writes)
        assertTrue("nothing is recorded: the server was not asked for the write", store.get("a").let { it.unsupportedOperations.isEmpty() && it.supportedOperations.isEmpty() })
        assertTrue(outbox.overlay("a", emptyList()).all { it.pendingReason == RadioDeliveryReason.NOT_SUPPORTED })
        processor.run("a"); processor.run("a")
        for (key in listOf(temp, "u", "d")) assertEquals(key, OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:$key")!!.state)
        assertEquals(0, writes)
        db.close()
    }

}
