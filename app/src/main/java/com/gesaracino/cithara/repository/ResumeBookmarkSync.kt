package com.gesaracino.cithara.repository

import android.os.Handler
import android.os.Looper
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Enqueue synchronously, so coroutine scheduling cannot reorder requests for a server. */
internal class BookmarkRequestQueue(private val scope: CoroutineScope) {
    private val tails = mutableMapOf<String, Job>()

    @Synchronized
    fun enqueue(server: String, action: suspend () -> Unit): Job {
        val previous = tails[server]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            action()
        }
        tails[server] = job
        job.invokeOnCompletion {
            synchronized(this) { if (tails[server] === job) tails.remove(server) }
        }
        job.start()
        return job
    }
}

/** Bookmark requests use a client captured for the owner, never the mutable session client. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object ResumeBookmarkSync {
    private val requests by lazy { BookmarkRequestQueue(AppCoroutines.applicationScope) }

    /** Save the preference mirror off the playback thread, ordered with completion events. */
    @Synchronized
    fun savePosition(id: String, position: Long, title: String?, album: String?, artist: String?,
        albumId: String?, coverArtId: String?, type: String?, durationMs: Long, bookmarkId: String?) {
        val server = ActiveServer.current() ?: return
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        requests.enqueue(server) {
            var saved = false
            changes.commitIfCurrentSuspending(server, epoch) {
                saved = kotlinx.coroutines.withContext(com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider.io) {
                    val destination = LibraryGraph.database.serverDao().getById(server) ?: return@withContext false
                    Preferences.recoverResumeServerChange(server,
                        com.gesaracino.cithara.library.server.ServerIdentity.fingerprint(destination))
                    Preferences.saveResumePointFor(server, id, position, title, album, artist,
                        albumId, coverArtId, type, durationMs, bookmarkId) != null
                }
            }
            if (saved) LibraryGraph.bookmarkPosition.migrate(server, epoch)
        }
    }

    @Synchronized
    fun upload(point: Preferences.ResumePoint) {
        val server = point.serverId ?: return
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        requests.enqueue(server) {
            uploadGuarded(server, epoch)
        }
    }

    private suspend fun uploadGuarded(server: String, epoch: Long) {
        // Recovery reads the latest token; an older queued point cannot replace a newer save.
        LibraryGraph.bookmarkPosition.migrate(server, epoch)
    }

    internal suspend fun upload(remote: LibraryRemoteDataSource, server: String, point: Preferences.ResumePoint) {
        // A newer save or completion may have replaced this request while it was queued.
        if (!Preferences.isPendingResumePoint(server, point)) return
        if (remote.createBookmark(point.bookmarkId ?: point.id, point.position) is RemoteResult.Success) {
            Preferences.acknowledgeResumePoint(server, point)
        }
    }

    /** The clear and enqueue share the same lock as upload/sync submission. */
    @Synchronized
    fun complete(mediaId: String, bookmarkId: String?, alwaysDelete: Boolean) {
        val server = ActiveServer.current() ?: return
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        if (bookmarkId == null) {
            requests.enqueue(server) {
                clearLocalIfCurrent(server, epoch, LibraryGraph.serverChangeCounter) {
                    Preferences.clearResumePointFor(server, mediaId, null)
                }
            }
            return
        }
        requests.enqueue(server) {
            val point = Preferences.resumePointForBookmark(server, mediaId, bookmarkId)
            if (alwaysDelete || point != null) {
                LibraryGraph.bookmarkDeletion.complete(server, epoch, mediaId, bookmarkId, point?.uploadToken)
            }
        }
    }

    internal suspend fun clearLocalIfCurrent(server: String, epoch: Long,
        changes: com.gesaracino.cithara.library.sync.ServerChangeCounter, clear: () -> Unit) {
        changes.commitIfCurrentSuspending(server, epoch) { clear() }
    }

    /** The Room tombstones are consulted before publishing saved points after a restart. */
    fun loadVisible(onLoaded: java.util.function.Consumer<List<Preferences.ResumePoint>>) {
        val server = ActiveServer.current() ?: run { onLoaded.accept(emptyList()); return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val visible = LibraryGraph.bookmarkDeletion.visiblePoints(server, Preferences.getContinueListeningFor(server))
            Handler(Looper.getMainLooper()).post {
                LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch) {
                    if (ActiveServer.current() == server) onLoaded.accept(visible)
                }
            }
        }
    }

    @Synchronized
    fun sync(onSynced: Runnable?) {
        syncReporting(if (onSynced == null) null else java.util.function.Consumer<Boolean> { onSynced.run() })
    }

    /**
     * Like [sync], and [onDone] is told, on the main thread, whether the server answered the
     * bookmark read (true) or not: offline, failed, a different server by then (false). It is
     * called exactly once.
     */
    @Synchronized
    fun syncReporting(onDone: java.util.function.Consumer<Boolean>?) {
        val server = ActiveServer.current()
        if (server == null) {
            if (onDone != null) Handler(Looper.getMainLooper()).post { onDone.accept(false) }
            return
        }
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        val invalidation = Preferences.serverResumeInvalidation(server)
        requests.enqueue(server) {
            var answered = false
            try {
                val pending = mutableListOf<Preferences.ResumePoint>()
                answered = syncIfCurrent(server, epoch, changes, invalidation,
                    remoteFor = { LibraryGraph.remoteFactory.forServer(server) },
                    hidden = { LibraryGraph.bookmarkDeletion.hiddenBookmarkIds(server) },
                    beforeUpload = { pending.add(it); false })
                if (pending.isNotEmpty()) LibraryGraph.bookmarkPosition.migrate(server, epoch)
            } finally {
                if (onDone != null) {
                    val ok = answered
                    Handler(Looper.getMainLooper()).post { onDone.accept(ok) }
                }
            }
        }
    }

    /** True when the server answered the bookmark read of this pass. */
    internal suspend fun syncIfCurrent(
        server: String, epoch: Long, changes: com.gesaracino.cithara.library.sync.ServerChangeCounter,
        invalidation: Long, remoteFor: suspend () -> LibraryRemoteDataSource?,
        hidden: suspend () -> Set<String>, beforeUpload: suspend (Preferences.ResumePoint) -> Boolean,
    ): Boolean {
        var answered = false
        changes.commitIfCurrentSuspending(server, epoch) {
            kotlinx.coroutines.withTimeout(110_000L) {
                if (Preferences.serverResumeInvalidation(server) == invalidation) {
                    val remote = remoteFor() ?: return@withTimeout
                    answered = syncServer(server, remote, invalidation, hidden) {
                        if (Preferences.isPendingResumePoint(server, it)) {
                            if (beforeUpload(it)) upload(remote, server, it)
                        }
                    }
                }
            }
        }
        return answered
    }

    /** True when the server answered the bookmark read. */
    internal suspend fun syncServer(
        server: String, remote: LibraryRemoteDataSource,
        invalidation: Long = Preferences.serverResumeInvalidation(server),
        hidden: suspend () -> Set<String> = { emptySet() },
        uploadPending: suspend (Preferences.ResumePoint) -> Unit = { upload(remote, server, it) },
    ): Boolean {
        val generation = Preferences.serverResumeGeneration(server)
        val result = remote.getBookmarks()
        if (result !is RemoteResult.Success) return false
        val points = result.value.associate { bm ->
            val entry = requireNotNull(bm.entry)
            val id = entry.id
            id to Preferences.ResumePoint(id, bm.position, entry.title, entry.album, entry.artist,
                entry.albumId, entry.coverArtId, entry.type,
                bm.changed?.time ?: System.currentTimeMillis(), (entry.duration ?: 0) * 1000L)
        }
        val suppressed = hidden()
        Preferences.mergeServerResumePointsIfValid(server, generation, invalidation, points - suppressed)?.forEach { uploadPending(it) }
        return true
    }
}
