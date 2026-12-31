package com.gesaracino.cithara.library.playlist

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import java.util.function.Consumer

/** Orders the user's enqueue requests before their first suspension. */
data class PlaylistResolvedSnapshot(val tracks: List<com.gesaracino.cithara.subsonic.models.Child>, val name: String?,
    /** The server no longer has the playlist: it was removed here with its queued changes. */
    val gone: Boolean = false)
data class PlaylistConflictRef(val operationId: String, val revision: String, val state: String, val kind: String, val server: String, val epoch: Long, val group: List<String> = emptyList(),
    /** Set while the edits wait for the user's choice about the visibility; [PlaylistMetadataBridge.chooseVisibility] answers it. */
    val question: PlaylistVisibilityQuestion? = null)
data class PlaylistPendingState(val resolvedId: String, val metadata: Boolean, val tracks: Boolean, val create: Boolean, val delete: Boolean, val needsAttention: Boolean, val name: String?,
    val projectedTracks: List<com.gesaracino.cithara.subsonic.models.Child>?, val conflict: PlaylistConflictRef?,
    val metadataRevision: String?, val tracksRevision: String?,
    /** The server answered that this playlist no longer exists (the page's card offers "Discard changes"). */
    val missingOnServer: Boolean = false)

object PlaylistMetadataBridge {
    @OptIn(ExperimentalCoroutinesApi::class)
    @JvmStatic fun observe(id: String): LiveData<PlaylistPendingState?> {
        val changes = LibraryGraph.serverChangeCounter
        return combine(ActiveServer.serverId, changes.counts, changes.purgeCompletions) { server, _, _ -> server }
            .flatMapLatest { server ->
                if (server == null) flowOf(null) else {
                    val epoch = changes.current(server)
                    LibraryGraph.playlistMetadataOutbox.observeAlias(server, id).flatMapLatest { alias ->
                        val actual = LibraryGraph.playlistMetadataOutbox.aliasFromJson(alias?.songsJson) ?: id
                        combine(LibraryGraph.playlistMetadataOutbox.observe(server, actual),
                            LibraryGraph.playlistMetadataOutbox.observeMissing(server, actual)) { rows, missing ->
                            Triple(actual, rows, missing != null)
                        }
                    }.map { (actual, rows, missing) ->
                        var result: PlaylistPendingState? = null
                        if (ActiveServer.current() == server) changes.deliverIfCurrent(server, epoch, Runnable {
                            val visible = rows.filter { it.state != "review" }
                            result = PlaylistPendingState(actual, visible.any { it.kind == PlaylistMetadataOutbox.KIND },
                                visible.any { it.kind == PlaylistMetadataOutbox.TRACKS_BLOCKED || it.kind == PlaylistMetadataOutbox.TRACKS },
                                rows.any { it.kind == PlaylistMetadataOutbox.CREATE },
                                visible.any { it.kind == PlaylistMetadataOutbox.DELETE },
                                rows.any { (it.kind == PlaylistMetadataOutbox.KIND || it.kind == PlaylistMetadataOutbox.TRACKS || it.kind == PlaylistMetadataOutbox.TRACKS_BLOCKED || it.kind == PlaylistMetadataOutbox.CREATE || it.kind == PlaylistMetadataOutbox.DELETE) && (it.state in setOf("uncertain", "auth", "refused", "conflict", "conflict_visibility", "conflict_empty", "blocked") || (it.state == "review" && it == rows.firstOrNull())) },
                                // The name the page shows: a refused or conflicting rename is not it (the confirmed name is).
                                PlaylistMetadataOutbox.effectiveName(visible, null),
                                visible.lastOrNull { it.kind == PlaylistMetadataOutbox.TRACKS || it.kind == PlaylistMetadataOutbox.TRACKS_BLOCKED }?.let { row ->
                                    if (row.kind == PlaylistMetadataOutbox.TRACKS) LibraryGraph.playlistMetadataOutbox.parseTracks(row)?.desired
                                    else LibraryGraph.playlistMetadataOutbox.parse(row)?.tracks?.map { com.gesaracino.cithara.subsonic.models.Child(it) }
                                },
                                rows.firstOrNull()?.takeIf { it.state in setOf("conflict", "conflict_visibility", "conflict_empty", "uncertain", "auth", "refused", "blocked", "review") }
                                    ?.let { PlaylistConflictRef(it.operationId, it.revision, it.state, it.kind, server, epoch,
                                        rows.takeWhile { row -> row.kind in setOf(PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.TRACKS, PlaylistMetadataOutbox.TRACKS_BLOCKED) }
                                            .map { row -> "${row.operationId}:${row.revision}" },
                                        PlaylistMetadataOutbox.visibilityQuestion(rows)) },
                                visible.filter { it.kind == PlaylistMetadataOutbox.KIND }.takeIf { it.isNotEmpty() }
                                    ?.joinToString("|") { "${it.operationId}:${it.revision}" },
                                visible.filter { it.kind == PlaylistMetadataOutbox.TRACKS || it.kind == PlaylistMetadataOutbox.TRACKS_BLOCKED }
                                    .takeIf { it.isNotEmpty() }?.joinToString("|") { "${it.operationId}:${it.revision}" },
                                missing)
                        })
                        result
                    }
                }
            }.asLiveData()
    }
    private data class Request(val server: String, val epoch: Long, val id: String, val name: String?,
        val visibility: Boolean?, val tracks: List<String>?, val callback: Consumer<Boolean>,
        val action: String? = null, val observed: List<com.gesaracino.cithara.subsonic.models.Child>? = null,
        val desired: List<com.gesaracino.cithara.subsonic.models.Child>? = null,
        val additions: List<com.gesaracino.cithara.subsonic.models.Child> = emptyList(), val index: Int? = null,
        val indices: List<Int> = emptyList(), val makePublic: Boolean = false, val allowDuplicates: Boolean = true,
        // Set by the append path only: also told how many songs were queued. Then [callback] is not used.
        val countCallback: java.util.function.BiConsumer<Boolean, Int>? = null) {
        fun deliver(saved: Boolean, queued: Int) { if (countCallback != null) countCallback.accept(saved, queued) else callback.accept(saved) }
    }
    private val requests = Channel<Request>(Channel.UNLIMITED)
    init {
        AppCoroutines.applicationScope.launch {
            for (request in requests) {
                var queued = request.additions.size
                val saved = try {
                    if (request.action == "create") LibraryGraph.playlistMetadataOutbox.enqueueCreate(request.server, request.epoch,
                        checkNotNull(request.name), request.tracks.orEmpty()) != null
                    else if (request.action == "delete") LibraryGraph.playlistMetadataOutbox.enqueueDelete(request.server, request.epoch, request.id)
                    else if (request.action == null) LibraryGraph.playlistMetadataOutbox.enqueue(request.server, request.epoch,
                        request.id, request.name, request.visibility, request.tracks)
                    else LibraryGraph.playlistMetadataOutbox.enqueueTracks(request.server, request.epoch, request.id,
                        request.action, request.observed, request.desired, request.additions, request.index, request.indices, request.makePublic, request.allowDuplicates) { queued = it }
                }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
                withContext(DefaultDispatcherProvider.main) {
                    if (ActiveServer.current() != request.server ||
                        !LibraryGraph.serverChangeCounter.deliverIfCurrent(request.server, request.epoch, Runnable { request.deliver(saved, queued) })) {
                        request.deliver(false, 0)
                    }
                }
            }
        }.invokeOnCompletion { requests.close(it) }
    }

    @JvmStatic @Synchronized fun create(name: String?, tracks: List<String>, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null || name.isNullOrBlank() || !requests.trySend(Request(server,
                LibraryGraph.serverChangeCounter.current(server), "", name, null, tracks.toList(), callback, action = "create")).isSuccess) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false) }
        }
    }

    @JvmStatic @Synchronized fun delete(id: String?, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null || id.isNullOrBlank() || !requests.trySend(Request(server,
                LibraryGraph.serverChangeCounter.current(server), id, null, null, null, callback, action = "delete")).isSuccess) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false) }
        }
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    @JvmStatic fun resolve(id: String, conflict: PlaylistConflictRef, applyMine: Boolean, callback: java.util.function.BiConsumer<Boolean, PlaylistResolvedSnapshot?>) {
        val server = conflict.server
        val epoch = conflict.epoch
        if (ActiveServer.current() != server) { callback.accept(false, null); return }
        AppCoroutines.applicationScope.launch {
            var gone = false
            val result = try { LibraryGraph.playlistMetadataOutbox.resolve(server, epoch, id, conflict.operationId, conflict.revision, applyMine, conflict.group) { gone = true } }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            val snapshot = if (gone) PlaylistResolvedSnapshot(emptyList(), null, gone = true)
            else if (result && !applyMine) withContext(DefaultDispatcherProvider.io) {
                val db = com.gesaracino.cithara.database.AppDatabase.getInstance()
                val tracks = PlaylistDetailStore.readProjection(db, server, id) ?: PlaylistDetailStore.readSnapshot(db, server, id)
                tracks?.let { PlaylistResolvedSnapshot(it, db.playlistDao().getPlaylistName(server, id)) }
            } else null
            withContext(DefaultDispatcherProvider.main) {
                if (ActiveServer.current() != server || !LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(result, snapshot) })) callback.accept(false, null)
            }
        }
    }

    /**
     * Stores the user's choice, "Apply and make public" ([public]) or "Apply and make private", for exactly the edits of
     * [PlaylistConflictRef.question] as the card showed them. No request is needed. The callback gets false when nothing
     * was stored, because what waits is no longer what was shown: the page's state then shows it.
     */
    @JvmStatic fun chooseVisibility(id: String, conflict: PlaylistConflictRef, public: Boolean, callback: Consumer<Boolean>) {
        val server = conflict.server; val epoch = conflict.epoch
        val token = conflict.question?.token
        if (token == null || ActiveServer.current() != server) { callback.accept(false); return }
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.chooseVisibility(server, epoch, id, token, public) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) {
                if (ActiveServer.current() != server || !LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(result) })) callback.accept(false)
            }
        }
    }

    /**
     * Tells the main thread what [id] is called now, by what the phone holds: the name a queued rename gives it, else
     * the saved one. No request. Null when neither is known or the read fails.
     */
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    @JvmStatic fun currentName(id: String, conflict: PlaylistConflictRef, callback: Consumer<String?>) {
        val server = conflict.server
        AppCoroutines.applicationScope.launch {
            val result = try {
                withContext(DefaultDispatcherProvider.io) {
                    val db = LibraryGraph.database
                    PlaylistMetadataOutbox.effectiveName(db.outboxDao().forKey(server, PlaylistMetadataOutbox.key(id)),
                        db.playlistDao().getPlaylistName(server, id))
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            withContext(DefaultDispatcherProvider.main) { callback.accept(result) }
        }
    }

    /**
     * Tells the main thread whether a change of [id] made now will probably wait for the user's choice (see
     * [PlaylistMetadataOutbox.willProbablyWait]). A failure answers false.
     */
    @JvmStatic fun willProbablyWait(id: String, action: String, indices: List<Int>, switch: Boolean, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null) { android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false) }; return }
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.willProbablyWait(server, id, action, indices, switch) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) { callback.accept(result) }
        }
    }

    /**
     * Takes back the deletion just queued for [id] while it has not been dispatched. The callback gets false
     * when it was already sent (or is being sent), and nothing changed.
     */
    /**
     * The Undo bar of a deleted playlist is queued ([barMillis] null), or shows for [barMillis] (Material's real
     * duration; [INDEFINITE_BAR] under touch exploration, held until [releaseUndoHold]). Keeps the playlist
     * restorable for as long as the bar is there.
     */
    @JvmStatic fun holdUndo(id: String, barMillis: Long?) {
        // The server is remembered with the id, so the release finds the hold even after a server switch.
        val server = undoHoldServers[id] ?: ActiveServer.current() ?: return
        undoHoldServers[id] = server
        LibraryGraph.playlistMetadataOutbox.holdUndo(server, id, barMillis?.takeIf { it != INDEFINITE_BAR })
    }

    /** The Undo bar of [id] is gone. */
    @JvmStatic fun releaseUndoHold(id: String) {
        val server = undoHoldServers.remove(id) ?: return
        LibraryGraph.playlistMetadataOutbox.releaseUndoHold(server, id)
    }

    private val undoHoldServers = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Material's `Snackbar.LENGTH_INDEFINITE`, what `Snackbar.getDuration()` returns for a bar that does not time out. */
    const val INDEFINITE_BAR = -2L

    @JvmStatic fun undoDelete(id: String, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null) { android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false) }; return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.undoDelete(server, epoch, id) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) { callback.accept(result) }
        }
    }

    /** "Discard changes" on the deleted-on-server card: drops the queued changes and the playlist, locally. */
    @JvmStatic fun discardMissing(id: String, conflict: PlaylistConflictRef, callback: Consumer<Boolean>) {
        val server = conflict.server; val epoch = conflict.epoch
        if (ActiveServer.current() != server) { callback.accept(false); return }
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.discardMissing(server, epoch, id) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) { callback.accept(result) }
        }
    }

    /** A null list means the exact intent or a fresh server answer is unavailable. */
    @JvmStatic fun createCandidates(id: String, conflict: PlaylistConflictRef,
        callback: Consumer<List<com.gesaracino.cithara.subsonic.models.Playlist>?>) {
        val server = conflict.server; val epoch = conflict.epoch
        if (conflict.kind != PlaylistMetadataOutbox.CREATE || ActiveServer.current() != server) { callback.accept(null); return }
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.createCandidates(server, epoch, id, conflict.operationId, conflict.revision) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            withContext(DefaultDispatcherProvider.main) {
                if (ActiveServer.current() != server || !LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(result) })) callback.accept(null)
            }
        }
    }

    @JvmStatic fun adoptCreateCandidate(id: String, conflict: PlaylistConflictRef, candidateId: String, expectedDelete: Boolean, callback: Consumer<Boolean>) {
        val server = conflict.server; val epoch = conflict.epoch
        if (conflict.kind != PlaylistMetadataOutbox.CREATE || ActiveServer.current() != server) { callback.accept(false); return }
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.adoptCreateCandidate(server, epoch, id, conflict.operationId, conflict.revision, candidateId, expectedDelete) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) {
                if (ActiveServer.current() != server || !LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(result) })) callback.accept(false)
            }
        }
    }

    @JvmStatic @Synchronized fun enqueueTracks(id: String?, action: String,
        observed: List<com.gesaracino.cithara.subsonic.models.Child>?, desired: List<com.gesaracino.cithara.subsonic.models.Child>?,
        additions: List<com.gesaracino.cithara.subsonic.models.Child>, index: Int?, indices: List<Int>, makePublic: Boolean, allowDuplicates: Boolean, callback: Consumer<Boolean>) =
        enqueueTracks(id, action, observed, desired, additions, index, indices, makePublic, allowDuplicates,
            java.util.function.BiConsumer<Boolean, Int> { saved, _ -> callback.accept(saved) })

    /** As above, and the callback is also told how many of [additions] were queued (fewer when duplicates were dropped). */
    @JvmStatic @Synchronized fun enqueueTracks(id: String?, action: String,
        observed: List<com.gesaracino.cithara.subsonic.models.Child>?, desired: List<com.gesaracino.cithara.subsonic.models.Child>?,
        additions: List<com.gesaracino.cithara.subsonic.models.Child>, index: Int?, indices: List<Int>, makePublic: Boolean, allowDuplicates: Boolean,
        callback: java.util.function.BiConsumer<Boolean, Int>) {
        val server = ActiveServer.current()
        if (server == null || id.isNullOrBlank()) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false, 0) }; return
        }
        // Freeze both order and models before returning to a screen that can continue editing.
        val gson = com.gesaracino.cithara.library.album.LibraryJson.gson
        val type = object : com.google.gson.reflect.TypeToken<List<com.gesaracino.cithara.subsonic.models.Child>>() {}.type
        fun copy(value: List<com.gesaracino.cithara.subsonic.models.Child>?): List<com.gesaracino.cithara.subsonic.models.Child>? =
            value?.let { gson.fromJson(gson.toJson(it, type), type) }
        val request = Request(server, LibraryGraph.serverChangeCounter.current(server), id, null, null, null, Consumer { },
            action, copy(observed), copy(desired), copy(additions).orEmpty(), index, indices.toList(), makePublic, allowDuplicates, callback)
        if (!requests.trySend(request).isSuccess) android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false, 0) }
    }

    /**
     * Tells the main thread whether the phone holds a list for [id] that an add can drop duplicates against (see
     * [PlaylistMetadataOutbox.hasBase]). A failure answers true: the caller then does nothing extra.
     */
    @JvmStatic fun hasBase(id: String, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null) { android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(true) }; return }
        AppCoroutines.applicationScope.launch {
            val result = try { LibraryGraph.playlistMetadataOutbox.hasBase(server, id) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { true }
            withContext(DefaultDispatcherProvider.main) { callback.accept(result) }
        }
    }

    @JvmStatic @Synchronized fun enqueue(id: String?, name: String?, visibility: Boolean?, tracks: List<String>?, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null || id.isNullOrBlank() || !requests.trySend(Request(server,
                LibraryGraph.serverChangeCounter.current(server), id, name, visibility, tracks?.toList(), callback)).isSuccess) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { callback.accept(false) }
        }
    }
}
