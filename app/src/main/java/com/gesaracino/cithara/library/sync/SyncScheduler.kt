package com.gesaracino.cithara.library.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.plays.PlayOutboxWorker
import com.gesaracino.cithara.library.outbox.HeldRetryWorker
import com.gesaracino.cithara.library.outbox.OutboxWorker
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * The background work of the offline library, behind an interface so the controller and the
 * catch-up router are tested on the JVM (D-7).
 *
 * Five unique works exist (names in [WorkManagerSyncScheduler]):
 * - `library-sync`: the periodic refresh of the active server
 * - `library-sync-now`: the one-time catch-up that runs when the network constraint is met
 * - `favorite-outbox`: the one-time delivery of every queued change (likes, then the outbox and playlist
 *   edits), always run by `OutboxWorker`, enqueued with `KEEP`
 * - `play-outbox`: the one-time flush of the queued plays (SYNC-003)
 * - `outbox-held-retry`: the one delayed wake-up of the active server's retries (the earliest backed-off row below the
 *   attempt limit, a like waiting for its delay, or a held uncertain-play retry); it only requests `favorite-outbox`
 */
interface SyncScheduler {
    /** Creates or updates in place the periodic refresh of [serverId] with the [networkType] constraint. */
    fun ensurePeriodic(serverId: String, networkType: NetworkType)

    /** Cancels the periodic refresh. */
    fun cancelPeriodic()

    /** Enqueues the catch-up for [serverId], unless one is already waiting (the existing one is kept). */
    fun requestCatchUp(serverId: String, networkType: NetworkType)

    /** Cancels the catch-up. */
    fun cancelCatchUp()

    /**
     * Enqueues the delivery work (`OutboxWorker`, which flushes likes first and then every other
     * queued change), unless one is already enqueued or running (the existing one is kept). A
     * change queued while a run is in progress is picked up by that run's extra pass, or by the next
     * trigger (app start, a server switch, a reconnect or a new change).
     */
    fun requestFavoriteFlush()

    /** The same delivery work as [requestFavoriteFlush]; also tells a running worker to go round again. */
    fun requestOutboxFlush() = requestFavoriteFlush()

    /** Cancels the favorite flush. Only the kill switch does this: logout keeps it (D-8). */
    fun cancelFavoriteFlush()

    /**
     * Enqueues a flush of the queued plays (SYNC-003), unless one is already enqueued or running (the
     * existing one is kept). A play queued while a run is in progress is sent by the next trigger.
     */
    fun requestPlayFlush()

    /** Cancels the play flush. Only the kill switch does this: logout keeps it, as for the favorites. */
    fun cancelPlayFlush()

    /**
     * One wake-up in [delayMillis] for the earliest retry (`outbox-held-retry`, its own name, replacing any earlier
     * one): a held uncertain-play retry, or a backed-off row that has not used up its attempts. It only requests the
     * outbox work, so the retry is sent at its time and not at the next trigger.
     */
    fun scheduleHeldRetry(delayMillis: Long) {}

    /** Cancels the wake-up of the held retry (none is held any more). */
    fun cancelHeldRetry() {}

    /** Whether the periodic refresh exists and is not finished (enqueued, running or blocked). */
    suspend fun isPeriodicScheduled(): Boolean
}

/**
 * [SyncScheduler] on WorkManager. All four jobs carry the tag [TAG], back off exponentially from
 * 30 s, and never ask to run in the foreground or to be expedited (D-5). WorkManager is resolved at
 * use time, so building this class touches nothing.
 */
class WorkManagerSyncScheduler(
    context: Context,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) : SyncScheduler {
    private val appContext = context.applicationContext
    private val workManager: WorkManager get() = WorkManager.getInstance(appContext)

    override fun ensurePeriodic(serverId: String, networkType: NetworkType) {
        val request = PeriodicWorkRequestBuilder<LibrarySyncWorker>(
            PERIOD_HOURS, TimeUnit.HOURS,
            FLEX_HOURS, TimeUnit.HOURS,
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(workDataOf(LibrarySyncWorker.KEY_SERVER_ID to serverId))
            .addTag(TAG)
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    override fun cancelPeriodic() {
        workManager.cancelUniqueWork(PERIODIC)
    }

    override fun requestCatchUp(serverId: String, networkType: NetworkType) {
        val request = OneTimeWorkRequestBuilder<LibrarySyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(networkType).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(workDataOf(LibrarySyncWorker.KEY_SERVER_ID to serverId))
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(CATCH_UP, ExistingWorkPolicy.KEEP, request)
    }

    override fun cancelCatchUp() {
        workManager.cancelUniqueWork(CATCH_UP)
    }

    // Every request under `favorite-outbox` enqueues the worker that flushes all kinds (likes first),
    // so whichever request KEEP retains delivers everything.
    override fun requestFavoriteFlush() = requestOutboxFlush()

    override fun requestOutboxFlush() {
        val request = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        // Lets a running worker know that more work may exist: KEEP drops this request, the worker goes round again.
        OutboxWorker.noteRequest()
        workManager.enqueueUniqueWork(FAVORITES, ExistingWorkPolicy.KEEP, request)
    }

    override fun cancelFavoriteFlush() {
        workManager.cancelUniqueWork(FAVORITES)
    }

    override fun requestPlayFlush() {
        val request = OneTimeWorkRequestBuilder<PlayOutboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(PLAYS, ExistingWorkPolicy.KEEP, request)
    }

    override fun cancelPlayFlush() {
        workManager.cancelUniqueWork(PLAYS)
    }

    // Its own unique name and REPLACE: a delayed request under `favorite-outbox` would, with KEEP, swallow the
    // immediate requests. One wake-up per hold; it only calls the request path, never a pass of its own.
    override fun scheduleHeldRetry(delayMillis: Long) {
        val request = OneTimeWorkRequestBuilder<HeldRetryWorker>()
            .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(HELD_RETRY, ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancelHeldRetry() {
        workManager.cancelUniqueWork(HELD_RETRY)
    }

    override suspend fun isPeriodicScheduled(): Boolean =
        withContext(dispatchers.io) {
            workManager.getWorkInfosForUniqueWork(PERIODIC).get().any { it.state in LIVE_STATES }
        }

    companion object {
        /** Unique name of the periodic refresh. */
        const val PERIODIC = "library-sync"

        /** Unique name of the one-time catch-up. */
        const val CATCH_UP = "library-sync-now"

        /** Unique name of the favorite flush. */
        const val FAVORITES = "favorite-outbox"

        /** Unique name of the play flush. */
        const val PLAYS = "play-outbox"

        /** Unique name of the wake-up of a held uncertain-play retry. */
        const val HELD_RETRY = "outbox-held-retry"

        /** Tag on all the jobs, for diagnostics. */
        const val TAG = "library-sync"

        const val PERIOD_HOURS = 24L
        const val FLEX_HOURS = 6L
        const val BACKOFF_SECONDS = 30L

        private val LIVE_STATES = setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)
    }
}
