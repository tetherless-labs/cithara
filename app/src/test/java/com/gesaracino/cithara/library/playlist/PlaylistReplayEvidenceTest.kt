package com.gesaracino.cithara.library.playlist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Synthetic counterexamples for a future outbox; this does not exercise production replay. */
class PlaylistReplayEvidenceTest {
    private data class Playlist(val id: String, val name: String, val tracks: List<String>)
    private enum class Delivery { ACK, LOST_AFTER_APPLY, LOST_BEFORE_APPLY }
    private sealed interface Reply {
        data object Acknowledged : Reply
        data object Timeout : Reply
    }

    /** In-memory server: each command either changes its own state or times out before reaching it. */
    private class Server(initial: List<Playlist>) {
        private val rows = initial.associateByTo(linkedMapOf()) { it.id }
        private var nextId = 1

        fun read(id: String): Playlist? = rows[id]?.copy(tracks = rows.getValue(id).tracks.toList())
        fun readAll(): List<Playlist> = rows.values.map { it.copy(tracks = it.tracks.toList()) }

        private fun command(delivery: Delivery, apply: () -> Unit): Reply {
            if (delivery != Delivery.LOST_BEFORE_APPLY) apply()
            return if (delivery == Delivery.ACK) Reply.Acknowledged else Reply.Timeout
        }

        fun append(id: String, track: String, delivery: Delivery) = command(delivery) {
            val row = rows.getValue(id)
            rows[id] = row.copy(tracks = row.tracks + track)
        }

        fun create(name: String, delivery: Delivery) = command(delivery) {
            val id = "new-${nextId++}"
            rows[id] = Playlist(id, name, emptyList())
        }

        fun reorder(id: String, tracks: List<String>) = command(Delivery.ACK) {
            rows[id] = rows.getValue(id).copy(tracks = tracks.toList())
        }

        fun remove(id: String, index: Int) = command(Delivery.ACK) {
            val row = rows.getValue(id)
            rows[id] = row.copy(tracks = row.tracks.toMutableList().apply { removeAt(index) })
        }

        fun rename(id: String, name: String) = command(Delivery.ACK) {
            rows[id] = rows.getValue(id).copy(name = name)
        }

        fun replace(id: String, tracks: List<String>, delivery: Delivery) = command(delivery) {
            rows[id] = rows.getValue(id).copy(tracks = tracks.toList())
        }

        fun delete(id: String) = command(Delivery.ACK) { rows.remove(id) }
    }

    @Test
    fun duplicateOccurrencesMakeTrackIdInsufficientToIdentifyRemoval() {
        val first = Server(listOf(Playlist("p", "Mix", listOf("a", "b", "a", "c"))))
        val second = Server(first.readAll())
        first.remove("p", 0)
        second.remove("p", 2)
        assertEquals(listOf("b", "a", "c"), first.read("p")!!.tracks)
        assertEquals(listOf("a", "b", "c"), second.read("p")!!.tracks)
    }

    @Test
    fun aReorderMakesAnOldPositionRemoveADifferentTrack() {
        val server = Server(listOf(Playlist("p", "Mix", listOf("a", "b", "c"))))
        val oldIndex = server.read("p")!!.tracks.indexOf("b")
        server.reorder("p", listOf("b", "a", "c"))
        val fresh = server.read("p")!!.tracks
        assertEquals(listOf("b", "a", "c"), fresh)
        server.remove("p", oldIndex)
        assertEquals(listOf("b", "c"), server.read("p")!!.tracks)
        assertNotEquals(listOf("a", "c"), server.read("p")!!.tracks)
    }

    @Test
    fun appendTimeoutCanMeanOurWriteOrAnotherClientsWrite() {
        val initial = listOf(Playlist("p", "Mix", listOf("a", "b")))
        val applied = Server(initial)
        val otherClient = Server(initial)
        assertEquals(Reply.Timeout, applied.append("p", "c", Delivery.LOST_AFTER_APPLY))
        assertEquals(Reply.Timeout, otherClient.append("p", "c", Delivery.LOST_BEFORE_APPLY))
        assertEquals(Reply.Acknowledged, otherClient.append("p", "c", Delivery.ACK))
        assertEquals(listOf("a", "b", "c"), applied.read("p")!!.tracks)
        assertEquals(applied.read("p"), otherClient.read("p"))
        // A blind retry duplicates the server-applied append.
        applied.append("p", "c", Delivery.ACK)
        assertEquals(listOf("a", "b", "c", "c"), applied.read("p")!!.tracks)
    }

    @Test
    fun createTimeoutCanMeanOurWriteOrAnotherClientsWrite() {
        val initial = listOf(Playlist("old", "Mix", emptyList()))
        val applied = Server(initial)
        val otherClient = Server(initial)
        assertEquals(Reply.Timeout, applied.create("Mix", Delivery.LOST_AFTER_APPLY))
        assertEquals(Reply.Timeout, otherClient.create("Mix", Delivery.LOST_BEFORE_APPLY))
        assertEquals(Reply.Acknowledged, otherClient.create("Mix", Delivery.ACK))
        assertEquals(applied.readAll(), otherClient.readAll())
        assertEquals(listOf("old", "new-1"), applied.readAll().map { it.id })
        applied.create("Mix", Delivery.ACK)
        assertEquals(3, applied.readAll().count { it.name == "Mix" })
    }

    @Test
    fun partialSaveLeavesAcceptedRenameAndOldTracks() {
        val server = Server(listOf(Playlist("p", "Old", listOf("a", "b"))))
        assertEquals(Reply.Acknowledged, server.rename("p", "New"))
        assertEquals(Reply.Timeout, server.replace("p", listOf("b", "c"), Delivery.LOST_BEFORE_APPLY))
        assertEquals(Playlist("p", "New", listOf("a", "b")), server.read("p"))
    }

    @Test
    fun deletionAndUnconfirmedCreateRequireDependentOperationsToWait() {
        val server = Server(listOf(Playlist("p", "Mix", listOf("a"))))
        assertEquals(Reply.Acknowledged, server.delete("p"))
        assertNull(server.read("p"))
        // A stale append cannot safely proceed after deletion; a temporary ID is not a server ID.
        assertThrows(NoSuchElementException::class.java) { server.append("p", "b", Delivery.ACK) }
        assertNull(server.read("p"))
        assertNull(server.read("local-1"))
        assertEquals(Reply.Timeout, server.create("New", Delivery.LOST_AFTER_APPLY))
        assertNull(server.read("local-1"))
        assertEquals(listOf("new-1"), server.readAll().map { it.id })
    }
}
