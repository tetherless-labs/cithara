package com.gesaracino.cithara.library.radio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.PreparedWriteAnswer
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A radio creation that was dispatched (marker true), or that is a row of an older version (marker
 * absent), is never offered "Keep on this device" on the strength of a later server-problem reason; only a creation
 * provably never dispatched (marker false), or refused with a reason that guarantees the server did not create it, is.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class RadioKeepDispatchedCreateTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ServerProfileStore(context.getSharedPreferences("radio-keep-dispatched-profiles", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
    private val dbs = mutableListOf<AppDatabase>()
    @After fun close() { dbs.forEach { it.close() } }

    private inner class Rig(var read: RadioRead = RadioRead.Fresh(emptyList()),
        var answer: (String) -> PreparedWriteAnswer = { PreparedWriteAnswer(WriteResult.Confirmed(it)) }) {
        val db: AppDatabase = TestDatabases.inMemory(context).also { dbs += it; runBlocking { it.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null)) } }
        val changes = ServerChangeCounter()
        val outbox = RadioOutbox(db, changes, { read }, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false },
            { RadioCapabilities.forServer(it, store) }, { _, revision, _, _ -> answer(revision) })
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
        fun row(key: String) = runBlocking { db.outboxDao().get("a", "radio:$key") }
        fun create() = runBlocking { outbox.create("a", 0, "New", "https://s.test", null)!! }
        fun edit(key: String) = runBlocking { outbox.edit("a", 0, key, "Edited", "https://s.test", null) }
        fun run() = runBlocking { processor.run("a") }
        fun keep(key: String) = runBlocking { outbox.keepOnDevice("a", 0, key, row(key)!!.revision) }
        fun local() = db.internetRadioStationDao().getLocal()
        fun shown() = outbox.overlay("a", emptyList()).single()
        fun eligible(): Boolean = shown().let { RadioKeepOnDevice.allowed(it.pendingAction, it.pendingState, it.pendingReason, it.pendingSent) }
        /** Rewrites the payload as an older version of the app left it: no dispatch marker (and the given reason). */
        fun asLegacy(key: String, reason: String?) {
            val r = row(key)!!
            val json = com.google.gson.JsonParser.parseString(r.payload).asJsonObject
            json.remove("dispatched")
            if (reason == null) json.remove("reason") else json.addProperty("reason", reason)
            runBlocking { db.outboxDao().updatePayload("a", r.operationId, r.revision, json.toString()) }
        }
    }

    private fun assertNotKept(rig: Rig, key: String, label: String) {
        assertFalse("$label: the button", rig.eligible())
        assertFalse("$label: the action", rig.keep(key))
        assertNotNull("$label: the change is still queued", rig.row(key))
        assertTrue("$label: no local copy", rig.local().isEmpty())
    }

    @Test fun aCreationRefusedAfterSendingThenEditedThenAFailedListReadIsNotEligible() {
        val rig = Rig(answer = { PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_70"), evidence = AnswerEvidence.NotFound(true)) })
        val key = rig.create()
        rig.run() // dispatched, refused after sending
        assertEquals(OutboxProcessor.REFUSED, rig.row(key)!!.state)
        rig.asLegacy(key, null) // under an older version: no marker, no reason
        assertTrue(rig.edit(key)) // the edit clears the reason and the row goes back to waiting
        rig.read = RadioRead.ServerProblem
        rig.run() // the list read fails: the row stores a server-problem reason
        assertEquals(OutboxProcessor.RETRY, rig.row(key)!!.state)
        assertEquals(RadioDeliveryReason.SERVER_PROBLEM, rig.shown().pendingReason)
        assertNotKept(rig, key, "legacy, edited, failed read")
    }

    @Test fun aDispatchedCreationWaitingOnAServerProblemIsNotEligible() {
        val rig = Rig(answer = { PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_70"), evidence = AnswerEvidence.NotFound(true)) })
        val key = rig.create()
        rig.run() // marker true
        assertTrue(rig.edit(key))
        rig.read = RadioRead.ServerProblem
        rig.run()
        assertEquals(RadioDeliveryReason.SERVER_PROBLEM, rig.shown().pendingReason)
        assertNotKept(rig, key, "dispatched, edited, failed read")
    }

    @Test fun aLegacyCreationIsNotEligibleOnAServerProblemOrWithNoReason() {
        for (state in listOf(OutboxProcessor.RETRY, OutboxProcessor.REFUSED, OutboxProcessor.AUTH)) {
            val rig = Rig(read = RadioRead.ServerProblem)
            val key = rig.create()
            rig.run()
            rig.asLegacy(key, RadioDeliveryReason.SERVER_PROBLEM)
            if (state != OutboxProcessor.RETRY) {
                val r = rig.row(key)!!
                runBlocking { rig.db.outboxDao().updateDelivery("a", r.operationId, r.revision, state, r.attempts, 0) }
            }
            assertNotKept(rig, key, "legacy $state")
        }
    }

    @Test fun aCreationNeverDispatchedStaysEligibleOnAServerProblem() {
        val rig = Rig(read = RadioRead.ServerProblem)
        val key = rig.create()
        rig.run()
        assertTrue(rig.eligible())
        assertTrue(rig.keep(key))
        assertEquals(1, rig.local().size)
    }

    @Test fun aDispatchedCreationRefusedWithAGuaranteeStaysEligible() {
        val rig = Rig(answer = { PreparedWriteAnswer(WriteResult.Refused(it, "SUBSONIC_50"), evidence = AnswerEvidence.Authorization(true)) })
        val key = rig.create()
        rig.run()
        assertEquals(RadioDeliveryReason.PERMISSION_AFTER_SEND, rig.shown().pendingReason)
        assertTrue(rig.eligible())
        assertTrue(rig.keep(key))
    }
}
