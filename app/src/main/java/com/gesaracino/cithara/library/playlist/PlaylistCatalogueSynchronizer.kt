package com.gesaracino.cithara.library.playlist

import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** Serializes catalogue commits with confirmed local playlist mutations, and keeps the order of each playlist's reads. */
class PlaylistRevision {
    private class State { val mutex = Mutex(); @Volatile var revision = 0L }
    private val states = ConcurrentHashMap<String, State>()
    private fun state(id: String) = states.computeIfAbsent(id) { State() }
    fun current(id: String): Long = state(id).revision
    private val orders = ConcurrentHashMap<Pair<String, String>, AnswerOrder>()
    /** The order of the reads of one playlist of the server, for every repository. */
    fun order(id: String, playlistId: String): AnswerOrder = orders.computeIfAbsent(id to playlistId) { AnswerOrder() }
    suspend fun <T> mutate(id: String, work: suspend () -> T): T = state(id).let { state ->
        state.mutex.withLock { state.revision++; work() }
    }
    suspend fun commitIfCurrent(id: String, revision: Long, work: suspend () -> Unit): Boolean = state(id).let { state ->
        state.mutex.withLock {
            if (state.revision != revision) false else { work(); true }
        }
    }
}

class PlaylistCatalogueSynchronizer(
    private val store: PlaylistCatalogueStore,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val changes: ServerChangeCounter,
    private val revisions: PlaylistRevision,
    private val isOffline: () -> Boolean,
    private val activeServerId: () -> String? = ActiveServer::current,
    private val clock: () -> Long = System::currentTimeMillis,
    private val hasNoNetwork: () -> Boolean = isOffline,
) {
    private val startedRevisions = ConcurrentHashMap<String, Long>()
    private val completedRevisions = ConcurrentHashMap<String, Long>()

    suspend fun sync(serverId: String, force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome {
        val key = SyncKey(serverId, SyncResource.PLAYLIST_CATALOGUE, SyncScopes.ALL)
        return coordinator.run(key, force, origin) {
            val revision = revisions.current(serverId)
            startedRevisions[serverId] = revision
            runPass(key, force, revision, origin)
        }
    }

    /** A mutation may join an older forced pass; repeat until a post-mutation pass ran. */
    suspend fun syncAfterMutation(serverId: String, revision: Long): SyncOutcome {
        while (true) {
            val result = sync(serverId, true)
            if (result is SyncOutcome.Skipped && result.reason != "playlist-changed") return result
            if (startedRevisions[serverId]?.let { it >= revision } == true) return result
        }
    }

    private suspend fun runPass(key: SyncKey, force: Boolean, revision: Long, origin: RefreshOrigin): SyncOutcome {
        val id = key.serverId
        if (activeServerId() != id) return SyncOutcome.Skipped("server-changed")
        val epoch = changes.current(id)
        val state = stateStore.get(key)
        if (!force) {
            if (!policy.shouldAttempt(state, clock(), false)) return SyncOutcome.Skipped("cooldown")
            val noPendingMutation = revision == 0L || (completedRevisions[id] ?: -1L) >= revision
            if (noPendingMutation && policy.freshness(state, clock()) == Freshness.FRESH) return SyncOutcome.Skipped("fresh")
        }
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (activeServerId() != id || changes.current(id) != epoch) return SyncOutcome.Skipped("server-changed")
        val remote = remoteFactory.forServer(id) ?: return SyncOutcome.Skipped("no-server")
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (activeServerId() != id || changes.current(id) != epoch) return SyncOutcome.Skipped("server-changed")
        val result = remote.getPlaylists()
        var applied = false
        var revisionCurrent = false
        val epochAccepted = changes.commitIfCurrentSuspending(id, epoch) {
            if (activeServerId() == id) {
                revisionCurrent = revisions.commitIfCurrent(id, revision) {
                    tx.run {
                        stateStore.beginAttempt(key)
                        when (result) {
                            is RemoteResult.Success -> {
                                store.reconcile(id, result.value)
                                stateStore.markSuccess(key, fullPass = true, changeToken = null)
                            }
                            is RemoteResult.Failure -> stateStore.markFailure(key, result.error)
                        }
                    }
                    if (result is RemoteResult.Success) completedRevisions[id] = revision
                    applied = true
                }
            }
        }
        if (!epochAccepted) return SyncOutcome.Skipped("server-changed")
        if (!revisionCurrent && activeServerId() == id) return SyncOutcome.Skipped("playlist-changed")
        if (!applied) return SyncOutcome.Skipped("server-changed")
        return when (result) {
            is RemoteResult.Success -> SyncOutcome.Success
            is RemoteResult.Failure -> SyncOutcome.Failed(result.error, result.noAnswer)
        }
    }
}
