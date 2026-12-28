package com.gesaracino.cithara.library.bookmark

import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** The saved resume-point state a bookmark read is merged into (`Preferences` in production). */
interface ResumePointState {
    fun generation(server: String): Long
    fun invalidation(server: String): Long

    /**
     * The pending local points when the merge applied, null when the answer was outdated. [gone] is null for a whole
     * answer: a synced point that [points] does not name is removed. For an answer that is not whole it holds the
     * bookmark ids whose synced point may be removed, and every other point stays.
     */
    fun merge(
        server: String, generation: Long, invalidation: Long, points: Map<String, Preferences.ResumePoint>, gone: Set<String>?,
    ): List<Preferences.ResumePoint>?
}

internal object PreferencesResumePointState : ResumePointState {
    override fun generation(server: String) = Preferences.serverResumeGeneration(server)
    override fun invalidation(server: String) = Preferences.serverResumeInvalidation(server)
    override fun merge(
        server: String, generation: Long, invalidation: Long, points: Map<String, Preferences.ResumePoint>, gone: Set<String>?,
    ) = Preferences.mergeServerResumePointsIfValid(server, generation, invalidation, points, gone)
}

/**
 * The result of one bookmark read: the [outcome], the [epoch] the pass was started in, and the
 * local [pending] points the merge returned. The caller uploads them after the commit, never
 * under the server's commit lock. A caller that joined a pass already running gets no [pending].
 */
class BookmarkPass(val outcome: SyncOutcome, val epoch: Long, val pending: List<Preferences.ResumePoint>)

/**
 * Reads the server's bookmarks for "Continue listening" as a standard sync pass. The request is
 * sent with no lock held. The server's commit lock is taken only to record the attempt in
 * [SyncStateStore] and to merge the answer into the resume points, and an answer that arrives
 * after a purge, an epoch change, a server change or an invalidation changes nothing.
 */
class BookmarkSynchronizer(
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val changes: ServerChangeCounter,
    private val isOffline: () -> Boolean,
    private val activeServerId: () -> String? = ActiveServer::current,
    private val clock: () -> Long = System::currentTimeMillis,
    private val hiddenIds: suspend (String) -> Set<String> = { emptySet() },
    private val resumePoints: ResumePointState = PreferencesResumePointState,
    private val requestTimeoutMillis: Long = REQUEST_TIMEOUT_MILLIS,
    private val hasNoNetwork: () -> Boolean = isOffline,
) {
    suspend fun sync(serverId: String, force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome =
        syncForUpload(serverId, force, origin).outcome

    /** Like [sync], and also returns the pending local points of the merge. */
    suspend fun syncForUpload(serverId: String, force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): BookmarkPass {
        val key = SyncKey(serverId, SyncResource.BOOKMARKS, SyncScopes.ALL)
        var epoch = 0L
        var pending: List<Preferences.ResumePoint> = emptyList()
        val outcome = coordinator.run(key, force, origin) {
            runPass(key, force, origin) { e, p -> epoch = e; pending = p }
        }
        return BookmarkPass(outcome, epoch, pending)
    }

    private suspend fun runPass(
        key: SyncKey,
        force: Boolean,
        origin: RefreshOrigin,
        report: (Long, List<Preferences.ResumePoint>) -> Unit,
    ): SyncOutcome {
        val serverId = key.serverId
        if (activeServerId() != serverId) return SyncOutcome.Skipped("server-changed")
        val epoch = changes.current(serverId)
        report(epoch, emptyList())
        val state = stateStore.get(key)
        val now = clock()
        if (!force) {
            if (!policy.shouldAttempt(state, now, false)) return SyncOutcome.Skipped("cooldown")
            if (policy.freshness(state, now) == Freshness.FRESH) return SyncOutcome.Skipped("fresh")
        }
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (activeServerId() != serverId || changes.current(serverId) != epoch) return SyncOutcome.Skipped("server-changed")
        val generation = resumePoints.generation(serverId)
        val invalidation = resumePoints.invalidation(serverId)
        val remote = remoteFactory.forServer(serverId) ?: return SyncOutcome.Skipped("no-server")
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (activeServerId() != serverId || changes.current(serverId) != epoch) return SyncOutcome.Skipped("server-changed")
        val result = try {
            withTimeout(requestTimeoutMillis) { remote.getBookmarks() }
        } catch (_: TimeoutCancellationException) {
            RemoteResult.Failure(RemoteError.Network)
        }
        var applied = false
        var outdated = false
        var merged: List<Preferences.ResumePoint> = emptyList()
        changes.commitIfCurrentSuspending(serverId, epoch) {
            if (activeServerId() != serverId || resumePoints.invalidation(serverId) != invalidation) return@commitIfCurrentSuspending
            if (result is RemoteResult.Success) {
                // A bookmark at position 0 is present on the server but is no resume point.
                val points = result.value.entries.filter { it.position > 0L }.associate { bm ->
                    val entry = requireNotNull(bm.entry)
                    val id = entry.id
                    id to Preferences.ResumePoint(id, bm.position, entry.title, entry.album, entry.artist,
                        entry.albumId, entry.coverArtId, entry.type,
                        bm.changed?.time ?: System.currentTimeMillis(), (entry.duration ?: 0) * 1000L)
                }
                // An answer that is not whole proves no absence: only a bookmark it names without a position is gone.
                val gone = if (result.value.whole) null else {
                    result.value.entries.map { requireNotNull(it.entry).id }.toSet() - points.keys
                }
                // Merge first: an answer the resume state moved past is recorded as nothing, so the
                // next call asks again.
                val applied0 = resumePoints.merge(serverId, generation, invalidation, points - hiddenIds(serverId), gone)
                if (applied0 == null) {
                    outdated = true
                    return@commitIfCurrentSuspending
                }
                merged = applied0
                tx.run {
                    stateStore.beginAttempt(key)
                    stateStore.markSuccess(key, fullPass = result.value.whole, changeToken = null)
                }
            } else if (result is RemoteResult.Failure) {
                tx.run {
                    stateStore.beginAttempt(key)
                    stateStore.markFailure(key, result.error)
                }
            }
            applied = true
        }
        if (outdated) return SyncOutcome.Skipped("outdated")
        if (!applied) return SyncOutcome.Skipped("server-changed")
        report(epoch, merged)
        return when (result) {
            is RemoteResult.Success -> SyncOutcome.Success
            is RemoteResult.Failure -> SyncOutcome.Failed(result.error, result.noAnswer)
        }
    }

    companion object {
        /** Bound of one `getBookmarks` request, as before the sync-pass move. */
        const val REQUEST_TIMEOUT_MILLIS = 110_000L
    }
}
