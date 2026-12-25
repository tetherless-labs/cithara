package com.gesaracino.cithara.library.sync

import android.util.Log
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.server.ActiveServer
import kotlin.coroutines.cancellation.CancellationException

/**
 * One background sync pass for the active server (D-4). It runs six steps, in this order, none of
 * them forced (TTL, cool-down and change tokens apply):
 * 1. flush the favorites outbox
 * 2. the starred data
 * 3. the album catalogue of the selected music folder
 * 4. the artist index
 * 5. the playlist catalogue
 * 6. the genre index
 *
 * The steps are independent: each one catches its own exceptions (an exception counts as
 * `Failed(RemoteError.Malformed)`), and a failure does not skip the next steps, except one that asks
 * for a sign-in ([RemoteError.signInRequired]), which stops the run because every later step would
 * fail the same way.
 *
 * Everything is a function parameter, so tests run it without Android.
 *
 * @param activeServerId the stored active server id, read at the start of every run
 * @param serverExists whether a `server` row exists for the id (runs on the IO dispatcher in
 *   production)
 */
class LibrarySyncRunner(
    private val activeServerId: () -> String? = ActiveServer::current,
    private val serverExists: suspend (String) -> Boolean,
    private val flushOutbox: suspend () -> SyncOutcome,
    private val syncStarred: suspend (String) -> SyncOutcome,
    private val syncAlbumCatalogue: suspend (String) -> SyncOutcome,
    private val syncArtistIndex: suspend (String) -> SyncOutcome,
    private val syncPlaylistCatalogue: suspend (String) -> SyncOutcome,
    private val syncGenreIndex: suspend (String) -> SyncOutcome,
) {
    enum class RunResult { SUCCESS, RETRY, SKIPPED_NOT_ACTIVE, SKIPPED_NO_SERVER, STOPPED_AUTH }

    /**
     * Runs the steps for [serverId] and maps their outcomes to one [RunResult]:
     * - [serverId] is not the active server: `SKIPPED_NOT_ACTIVE` (a stale job input after a switch
     *   that the controller has not processed yet)
     * - no `server` row: `SKIPPED_NO_SERVER`
     * - a failure that asks for a sign-in: `STOPPED_AUTH`, and the remaining steps do not run
     * - at the end, `RETRY` if a step failed with a retryable error **or was skipped by the failure
     *   cool-down**, otherwise `SUCCESS`
     *
     * A cool-down skip counts as retryable on purpose. The catch-up job (P6-T2) runs as soon as the
     * network is back, often within the 30 s cool-down of the failure that queued it. Its steps are
     * then skipped, and reporting `SUCCESS` would end the run having done nothing. `RETRY` lets
     * WorkManager try again after its 30 s back-off, within the attempt cap of the worker.
     *
     * Logs one line with the result and the outcome codes (no URLs, no credentials).
     */
    suspend fun run(serverId: String): RunResult {
        if (serverId != activeServerId()) return finish(RunResult.SKIPPED_NOT_ACTIVE, emptyList())
        if (!serverExists(serverId)) return finish(RunResult.SKIPPED_NO_SERVER, emptyList())

        val steps = listOf<suspend () -> SyncOutcome>(
            { flushOutbox() },
            { syncStarred(serverId) },
            { syncAlbumCatalogue(serverId) },
            { syncArtistIndex(serverId) },
            { syncPlaylistCatalogue(serverId) },
            { syncGenreIndex(serverId) },
        )
        val outcomes = mutableListOf<SyncOutcome>()
        var retry = false
        for (step in steps) {
            val outcome = runStep(step)
            outcomes += outcome
            when {
                outcome is SyncOutcome.Failed && outcome.error.signInRequired ->
                    return finish(RunResult.STOPPED_AUTH, outcomes)
                outcome is SyncOutcome.Failed && outcome.error.retryable -> retry = true
                outcome == SyncOutcome.Skipped(COOLDOWN) -> retry = true
            }
        }
        return finish(if (retry) RunResult.RETRY else RunResult.SUCCESS, outcomes)
    }

    private suspend fun runStep(step: suspend () -> SyncOutcome): SyncOutcome =
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncOutcome.Failed(RemoteError.Malformed)
        }

    private fun finish(result: RunResult, outcomes: List<SyncOutcome>): RunResult {
        Log.i(TAG, "run $result steps=[${outcomes.joinToString(",") { describe(it) }}]")
        return result
    }

    private fun describe(outcome: SyncOutcome): String =
        when (outcome) {
            SyncOutcome.Success -> "Success"
            is SyncOutcome.Skipped -> "Skipped(${outcome.reason})"
            is SyncOutcome.Failed -> "Failed(${outcome.error.code})"
        }

    private companion object {
        const val TAG = "LibrarySyncRunner"
        const val COOLDOWN = "cooldown"
    }
}
