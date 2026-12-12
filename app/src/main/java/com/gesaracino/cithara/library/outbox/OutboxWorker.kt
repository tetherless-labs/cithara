package com.gesaracino.cithara.library.outbox

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.favorites.FavoriteOutboxWorker
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.SyncOutcome
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sends the queued writes when the network is back. Shares the favorite-outbox unique work name; no
 * additional unique job is introduced.
 *
 * The work is enqueued with `KEEP` (OUX-3.06): one worker at a time. A request made while a worker
 * runs is not enqueued, so [noteRequest] counts requests and the run goes round again when one
 * arrived during a pass (at most [MAX_PASSES] passes). A retry while `runAttemptCount` is at
 * [MAX_ATTEMPTS] maps to success: rows that are still waiting are taken up by the next trigger (a
 * reconnect, a new change or the next start).
 *
 * While the app is offline ([isOffline]: no network, or the active server marked unreachable) the run sends nothing,
 * counts no attempt, arms no wake-up and ends as success, exactly as the in-process path refuses ([runOutboxInProcess]):
 * a write sent now would fail by itself and start a chain of retries while the app already knows the server is out of
 * reach (COR-47). The counted reconnect, "Try again", an answered pull, the wake-up (which asks first) and the next
 * start deliver. [isOffline] reads the offline mode when the worker runs, never at app start.
 */
class OutboxWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    private val isOffline: () -> Boolean = { NetworkGraph.offlineMode.current() },
    private val deliver: suspend () -> Boolean = ::deliverQueuedWrites,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (isOffline()) return Result.success()
        var retry: Boolean
        var passes = 0
        do {
            val seen = requests.get()
            retry = deliver()
            passes++
        } while (!retry && requests.get() != seen && passes < MAX_PASSES)
        return if (retry && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
    }

    companion object {
        /** `retry` only while `runAttemptCount` is below this, like the other workers. */
        const val MAX_ATTEMPTS = FavoriteOutboxWorker.MAX_ATTEMPTS

        /** Passes in one run when requests keep arriving during it. */
        const val MAX_PASSES = 3

        private val requests = AtomicInteger()

        /** Called by the scheduler for every outbox request: tells a running worker that more work may exist. */
        @JvmStatic
        fun noteRequest() {
            requests.incrementAndGet()
        }

        /** One pass over likes, queued writes and playlist edits. True when rows remain that a retry may send. */
        private suspend fun deliverQueuedWrites(): Boolean {
            val favorite = LibraryGraph.favoriteOutboxProcessor.flush()
            val retryFavorite = favorite is SyncOutcome.Failed && favorite.error.retryable
            val serverId = ActiveServer.current()
            val retryOutbox = serverId != null && LibraryGraph.outboxProcessor.run(serverId)
            val retryPlaylist = serverId != null && LibraryGraph.playlistMetadataOutbox.run(serverId)
            return retryFavorite || retryOutbox || retryPlaylist
        }
    }
}
