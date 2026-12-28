package com.gesaracino.cithara.repository

import android.os.Handler
import android.os.Looper
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.SyncOutcome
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
    /** Network reads of the bookmarks, one at a time per server. */
    internal val requests by lazy { BookmarkRequestQueue(AppCoroutines.applicationScope) }

    /**
     * The local order per server: save, completion and recovery of pending points. Nothing in it waits for the
     * network, so a saved position never waits behind a bookmark read; the upload itself is the outbox's.
     */
    internal val local by lazy { BookmarkRequestQueue(AppCoroutines.applicationScope) }

    /** Save the preference mirror off the playback thread, ordered with completion events; local only, never behind a read. */
    @Synchronized
    fun savePosition(id: String, position: Long, title: String?, album: String?, artist: String?,
        albumId: String?, coverArtId: String?, type: String?, durationMs: Long, bookmarkId: String?) {
        val server = ActiveServer.current() ?: return
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        local.enqueue(server) {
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
        local.enqueue(server) {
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
            local.enqueue(server) {
                clearLocalIfCurrent(server, epoch, LibraryGraph.serverChangeCounter) {
                    Preferences.clearResumePointFor(server, mediaId, null)
                }
            }
            return
        }
        local.enqueue(server) {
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
    fun syncReporting(onDone: java.util.function.Consumer<Boolean>?) = syncReporting(false, onDone)

    /**
     * [syncReporting] that, when [force] is true, ignores the freshness window and the failure
     * cool-down. It is the app's own read: it never goes out while the app is offline.
     */
    @Synchronized
    fun syncReporting(force: Boolean, onDone: java.util.function.Consumer<Boolean>?) {
        syncOutcome(force, RefreshOrigin.AUTOMATIC,
            if (onDone == null) null else java.util.function.Consumer { onDone.accept(it == SyncOutcome.Success) })
    }

    /**
     * Like [syncReporting], and [onDone] gets the [SyncOutcome] of the bookmark read, on the main
     * thread, exactly once. With no active server it is `Skipped("no-server")`; a pass that could
     * not finish is a `Failed` outcome. [origin] says who asked: a read the user asked for goes out
     * whenever the device has a network.
     */
    @Synchronized
    fun syncOutcome(force: Boolean, origin: RefreshOrigin, onDone: java.util.function.Consumer<SyncOutcome>?) {
        val server = ActiveServer.current()
        if (server == null) {
            if (onDone != null) Handler(Looper.getMainLooper()).post { onDone.accept(SyncOutcome.Skipped("no-server")) }
            return
        }
        requests.enqueue(server) {
            var outcome: SyncOutcome = SyncOutcome.Failed(com.gesaracino.cithara.library.remote.RemoteError.Network)
            try {
                // The request is sent outside the commit lock; only the commit takes it.
                val pass = LibraryGraph.bookmarkSynchronizer.syncForUpload(server, force, origin)
                outcome = pass.outcome
                if (pass.pending.any { Preferences.isPendingResumePoint(server, it) }) {
                    // Local recovery, in the local order with saves and completions (it never waits for the network).
                    local.enqueue(server) { LibraryGraph.bookmarkPosition.migrate(server, pass.epoch) }.join()
                }
            } finally {
                if (onDone != null) {
                    val result = outcome
                    Handler(Looper.getMainLooper()).post { onDone.accept(result) }
                }
            }
        }
    }
}
