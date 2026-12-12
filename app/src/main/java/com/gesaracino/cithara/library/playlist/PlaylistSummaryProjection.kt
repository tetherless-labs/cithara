package com.gesaracino.cithara.library.playlist

import androidx.lifecycle.LiveData
import androidx.lifecycle.asFlow
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.Flow
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.album.LibraryJson
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.google.gson.reflect.TypeToken

/** Overlays the same durable ordered tracks shown by the playlist page on catalogue rows. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object PlaylistSummaryProjection {
    @JvmStatic
    fun observe(db: AppDatabase, serverId: String, playlists: java.util.function.Supplier<LiveData<List<Playlist>>>,
                sortOrder: String?, limit: Int?): LiveData<List<Playlist>> {
        return FencedPlaylistLiveData(serverId, LibraryGraph.serverChangeCounter, ActiveServer::current,
            AppCoroutines.applicationScope, DefaultDispatcherProvider.main) {
            observeFlow(db, serverId, playlists.get().asFlow(), sortOrder, limit)
        }
    }

    fun observeFlow(db: AppDatabase, serverId: String, playlists: Flow<List<Playlist>>,
                    sortOrder: String?, limit: Int?): Flow<List<Playlist>> =
        combine(playlists, db.librarySavedSongListDao().playlistProjections(serverId),
            db.outboxDao().observePendingPlaylistDeleteKeys(serverId).distinctUntilChanged()) { rows, saved, deleted ->
            apply(rows, saved, sortOrder, limit, deletedIds(deleted))
        }.flowOn(DefaultDispatcherProvider.default)

    /** [rows] without the playlists whose deletion is queued ([orderingKeys] of the outbox): the offline search does not list them. */
    @JvmStatic
    fun withoutPendingDeletes(rows: List<Playlist>, orderingKeys: List<String>): List<Playlist> {
        if (orderingKeys.isEmpty()) return rows
        val deleted = deletedIds(orderingKeys)
        return rows.filter { it.id !in deleted }
    }

    /** The playlist ids of the queued deletions, from their outbox ordering keys. */
    internal fun deletedIds(orderingKeys: List<String>): Set<String> =
        orderingKeys.mapTo(HashSet()) { it.removePrefix(PlaylistMetadataOutbox.KEY_PREFIX) }

    /**
     * [pendingDeletes] are the ids of the playlists with a queued deletion: they are not listed, as a
     * pending rename shows the new name. Once the deletion is acknowledged the playlist row is gone.
     */
    internal fun apply(rows: List<Playlist>, saved: List<LibrarySavedSongListEntity>,
                       sortOrder: String?, limit: Int?, pendingDeletes: Set<String> = emptySet()): List<Playlist> {
        val projections = saved.associateBy { it.listKey }
        val mapped = rows.filter { it.id !in pendingDeletes }.map { row ->
            val json = projections[PlaylistDetailStore.projectionKey(row.id)]?.songsJson
            val tracks = try {
                val type = object : TypeToken<List<Child?>>() {}.type
                json?.let { LibraryJson.gson.fromJson<List<Child?>>(it, type) }
                    ?.takeIf { list -> list.none { it == null || it.id.isNullOrBlank() } }
                    ?.filterNotNull()
            } catch (_: RuntimeException) { null }
            if (tracks == null) row else Playlist(row.id, row.name, row.duration, row.coverArtId).apply {
                serverId = row.serverId
                comment = row.comment; owner = row.owner; isUniversal = row.isUniversal
                readonly = row.readonly; created = row.created; changed = row.changed
                allowedUsers = row.allowedUsers; lastPlayed = row.lastPlayed
                songCount = tracks.size
                // Unknown track durations cannot produce an accurate total.
                if (tracks.all { it.duration != null }) duration = tracks.sumOf { it.duration!!.toLong() }
            }
        }
        val sorted = if (sortOrder == "ORDER_BY_SONGS") mapped.sortedByDescending { it.songCount } else mapped
        return if (limit == null) sorted else sorted.take(limit.coerceAtLeast(0))
    }
}

/** Clears stale replay and commits each result while its captured server epoch is still valid. */
internal class FencedPlaylistLiveData(
    private val serverId: String,
    private val changes: com.gesaracino.cithara.library.sync.ServerChangeCounter,
    private val activeServer: () -> String?,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val main: kotlinx.coroutines.CoroutineDispatcher,
    private val source: () -> Flow<List<Playlist>>,
) : LiveData<List<Playlist>>() {
    private var job: Job? = null
    override fun onActive() {
        super.onActive()
        value = emptyList()
        job = scope.launch(main) {
            combine(changes.counts, changes.purgeStarts, changes.purgeCompletions) { _, _, _ -> changes.current(serverId) }
                .distinctUntilChanged().collectLatest { epoch ->
                    if (activeServer() != serverId) return@collectLatest
                    value = emptyList()
                    source().collect { rows ->
                        changes.deliverIfCurrent(serverId, epoch) {
                            if (activeServer() == serverId) value = rows
                        }
                    }
                }
        }
    }
    override fun onInactive() {
        job?.cancel()
        job = null
        super.onInactive()
    }
}
