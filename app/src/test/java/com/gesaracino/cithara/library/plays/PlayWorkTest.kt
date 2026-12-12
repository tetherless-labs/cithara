package com.gesaracino.cithara.library.plays

import androidx.work.NetworkType
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SYNC-003: the `play-outbox` work. The retry rule of the worker (the same as the favorite one), and
 * the requester that enqueues it only while the background-work kill switch is on. The scheduler
 * itself (constraint, unique name, `KEEP`) is covered on a device by `WorkManagerSyncSchedulerTest`;
 * the kill switch cancelling the work by `BackgroundSyncControllerTest`.
 */
class PlayWorkTest {
    // ---- the worker's retry rule

    @Test
    fun aRetryableFailureRetriesBelowTheAttemptCap() {
        val retryable = listOf(RemoteError.Network, RemoteError.NotNetworkFresh, RemoteError.Http(503), RemoteError.Http(429))
        for (error in retryable) {
            for (attempt in 0 until PlayOutboxWorker.MAX_ATTEMPTS) {
                assertTrue("$error attempt $attempt", PlayOutboxWorker.shouldRetry(SyncOutcome.Failed(error), attempt))
            }
        }
    }

    @Test
    fun aRetryableFailureAtTheCapIsNotRetried() {
        assertFalse(PlayOutboxWorker.shouldRetry(SyncOutcome.Failed(RemoteError.Network), PlayOutboxWorker.MAX_ATTEMPTS))
        assertFalse(PlayOutboxWorker.shouldRetry(SyncOutcome.Failed(RemoteError.Network), PlayOutboxWorker.MAX_ATTEMPTS + 1))
    }

    @Test
    fun everyOtherOutcomeIsNotRetried() {
        val others = listOf(
            SyncOutcome.Success,
            SyncOutcome.Skipped("empty"),
            SyncOutcome.Skipped("no-server"),
            SyncOutcome.Skipped("server-changed"),
            SyncOutcome.Skipped("scrobbling-off"),
            SyncOutcome.Failed(RemoteError.Subsonic(40)),
            SyncOutcome.Failed(RemoteError.Subsonic(50)),
            SyncOutcome.Failed(RemoteError.Malformed),
            SyncOutcome.Failed(RemoteError.Http(404)),
        )
        for (outcome in others) assertFalse("$outcome", PlayOutboxWorker.shouldRetry(outcome, 0))
    }

    @Test
    fun theAttemptCapIsThree() {
        assertEquals(3, PlayOutboxWorker.MAX_ATTEMPTS)
    }

    // ---- the requester and the kill switch

    private class RecordingScheduler : SyncScheduler {
        var playFlushes = 0
        var failing = false
        var others = 0

        override fun requestPlayFlush() {
            if (failing) throw IllegalStateException("WorkManager is not available")
            playFlushes++
        }

        override fun ensurePeriodic(serverId: String, networkType: NetworkType) { others++ }
        override fun cancelPeriodic() { others++ }
        override fun requestCatchUp(serverId: String, networkType: NetworkType) { others++ }
        override fun cancelCatchUp() { others++ }
        override fun requestFavoriteFlush() { others++ }
        override fun cancelFavoriteFlush() { others++ }
        override fun cancelPlayFlush() { others++ }
        override suspend fun isPeriodicScheduled(): Boolean = false
    }

    @Test
    fun theWorkIsRequestedWhileTheKillSwitchIsOn() {
        val scheduler = RecordingScheduler()

        PlayFlushWork({ scheduler }, killSwitch = true).request()

        assertEquals(1, scheduler.playFlushes)
        assertEquals(0, scheduler.others)
    }

    @Test
    fun nothingIsEnqueuedWithTheKillSwitchOff() {
        val scheduler = RecordingScheduler()
        var resolved = false

        PlayFlushWork({ resolved = true; scheduler }, killSwitch = false).request()

        assertEquals(0, scheduler.playFlushes)
        assertFalse("not even the scheduler is touched", resolved)
    }

    @Test
    fun aSchedulerThatFailsIsLoggedAndNeverThrowsIntoPlayback() {
        val scheduler = RecordingScheduler().apply { failing = true }

        PlayFlushWork({ scheduler }, killSwitch = true).request()

        assertEquals(0, scheduler.playFlushes)
    }

    @Test
    fun theSchedulerIsResolvedAtTheRequestNotWhenTheRequesterIsBuilt() {
        var resolved = 0
        val work = PlayFlushWork({ resolved++; RecordingScheduler() }, killSwitch = true)
        assertEquals(0, resolved)

        work.request()

        assertEquals(1, resolved)
    }
}
