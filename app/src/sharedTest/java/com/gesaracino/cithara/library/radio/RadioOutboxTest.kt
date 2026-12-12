package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
        }, { _, _ -> true }, { _, _ -> }, { false })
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
    @Test fun unsupportedDeliveryIsRecordedForCapturedServerAndNeverChangesItsEpoch() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter()
        val recorded = mutableListOf<Pair<String, String>>()
        val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(emptyList()) }, { _, revision, _, _ ->
            WriteResult.Refused(revision, "NOT_SUPPORTED")
        }, { _, _ -> true }, { server, operation -> recorded += server to operation }, { false })
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
        assertEquals(listOf("a" to WriteOperation.CREATE_INTERNET_RADIO_STATION.path), recorded)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:$temp")!!.state)
        assertTrue(db.outboxDao().forServer("b").isEmpty())
        assertEquals(0, changes.current("a"))
        db.close()
    }

}
