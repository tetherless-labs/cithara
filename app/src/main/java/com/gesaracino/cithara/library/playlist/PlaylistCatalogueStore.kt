package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.database.dao.PlaylistCatalogueDao
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.runBlocking

/** Reconciles only complete, authoritative playlist answers. */
@OptIn(markerClass = [UnstableApi::class])
class PlaylistCatalogueStore(private val dao: PlaylistCatalogueDao, private val transactions: TransactionRunner,
    private val pending: suspend (String) -> List<com.gesaracino.cithara.database.outbox.OutboxEntry> = { emptyList() },
    private val deleteSnapshot: (String, String) -> Unit = { _, _ -> }) {
    constructor(db: AppDatabase) : this(db.playlistCatalogueDao(), RoomTransactionRunner(db), { db.outboxDao().forServer(it) },
        { server, id ->
            db.librarySavedSongListDao().deleteSync(server, PlaylistDetailStore.snapshotKey(id))
            db.librarySavedSongListDao().deleteSync(server, PlaylistDetailStore.projectionKey(id))
        })
    /** Caller must supply a Room transaction, allowing sync success to be committed with the rows. */
    suspend fun reconcile(serverId: String, incoming: List<Playlist>) {
        val cached = dao.getAll(serverId).associateBy { it.id }
        val gson = com.google.gson.Gson()
        val pendingRows = pending(serverId)
        val creates = pendingRows.filter { it.kind == PlaylistMetadataOutbox.CREATE }
            .mapTo(HashSet()) { it.orderingKey.removePrefix(PlaylistMetadataOutbox.KEY_PREFIX) }
        val deletes = pendingRows.filter { it.kind == PlaylistMetadataOutbox.DELETE && it.state != "review" }
            .mapTo(HashSet()) { it.orderingKey.removePrefix(PlaylistMetadataOutbox.KEY_PREFIX) }
        val trackIds = pendingRows.filter { it.kind == PlaylistMetadataOutbox.TRACKS || it.kind == PlaylistMetadataOutbox.TRACKS_BLOCKED }
            .mapTo(HashSet()) { it.orderingKey.removePrefix(PlaylistMetadataOutbox.KEY_PREFIX) }
        val overlays = pendingRows.filter { it.kind == PlaylistMetadataOutbox.KIND && it.state != "review" }.mapNotNull { row ->
            try { gson.fromJson(row.payload, PlaylistMetadataIntent::class.java) } catch (_: RuntimeException) { null }
        }.groupBy { it.playlistId }
        // A refused or conflicting name or visibility change is not the server's value and not the effective one: it
        // stays in the pending list (Retry, Discard) and never overlays the server's name or visibility here.
        // A rename that waits for the user's choice keeps its name; the visibility it waits with is not shown.
        val shownOverlays = pendingRows.filter { it.kind == PlaylistMetadataOutbox.KIND && PlaylistMetadataOutbox.showsName(it.state) }.mapNotNull { row ->
            try { row.state to gson.fromJson(row.payload, PlaylistMetadataIntent::class.java) } catch (_: RuntimeException) { null }
        }.groupBy { it.second.playlistId }
        val remoteIds = incoming.mapTo(HashSet()) { it.id }
        cached.values.filter { it.id !in remoteIds && it.id !in overlays && it.id !in trackIds && it.id !in creates }.forEach {
            deleteSnapshot(serverId, it.id)
            dao.deleteSongs(serverId, it.id)
            dao.deletePin(serverId, it.id)
            dao.deleteSynced(serverId, it.id)
            dao.deletePlaylist(serverId, it.id)
        }
        val rows = incoming.filter { it.id !in deletes }.map { remote ->
            val edits = shownOverlays[remote.id].orEmpty()
            val pendingName = edits.lastOrNull { it.second.name != null }?.second?.name
            val pendingVisibility = edits.lastOrNull { PlaylistMetadataOutbox.isEffective(it.first) && it.second.visibility != null }
                ?.second?.visibility
            Playlist(remote.id, pendingName ?: remote.name, remote.duration, remote.coverArtId).apply {
                comment = remote.comment
                owner = remote.owner
                isUniversal = pendingVisibility ?: remote.isUniversal
                readonly = remote.readonly
                songCount = remote.songCount
                created = remote.created
                changed = remote.changed
                allowedUsers = remote.allowedUsers
                lastPlayed = cached[remote.id]?.lastPlayed ?: remote.lastPlayed
            }
        }
        // Upsert updates retained parents in place; REPLACE would delete rows referenced by songs.
        dao.upsertAllFor(serverId, rows)
    }

    suspend fun replaceAll(serverId: String, incoming: List<Playlist>) {
        transactions.run { reconcile(serverId, incoming) }
    }

    /** Bridge for the legacy Java write executor. */
    fun replaceAllBlocking(serverId: String, incoming: List<Playlist>) = runBlocking {
        replaceAll(serverId, incoming)
    }
}
