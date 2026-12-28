package com.gesaracino.cithara.library.genre

import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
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

/** Refreshes the complete server-wide genre index without discarding saved data on failure. */
class GenreIndexSynchronizer(
    private val store: GenreStore,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val changes: ServerChangeCounter,
    private val isOffline: () -> Boolean,
    private val activeServerId: () -> String? = ActiveServer::current,
    private val clock: () -> Long = System::currentTimeMillis,
    private val hasNoNetwork: () -> Boolean = isOffline,
) {
    suspend fun sync(serverId: String, force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome {
        val key = SyncKey(serverId, SyncResource.GENRE_INDEX, SyncScopes.ALL)
        return coordinator.run(key, force, origin) { runPass(key, force, origin) }
    }

    private suspend fun runPass(key: SyncKey, force: Boolean, origin: RefreshOrigin): SyncOutcome {
        val serverId = key.serverId
        if (activeServerId() != serverId) return SyncOutcome.Skipped("server-changed")
        val epoch = changes.current(serverId)
        val state = stateStore.get(key)
        val now = clock()
        if (!force) {
            if (!policy.shouldAttempt(state, now, false)) return SyncOutcome.Skipped("cooldown")
            if (policy.freshness(state, now) == Freshness.FRESH) return SyncOutcome.Skipped("fresh")
        }
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (activeServerId() != serverId || changes.current(serverId) != epoch) return SyncOutcome.Skipped("server-changed")
        val remote = remoteFactory.forServer(serverId) ?: return SyncOutcome.Skipped("no-server")
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (activeServerId() != serverId || changes.current(serverId) != epoch) return SyncOutcome.Skipped("server-changed")
        val result = remote.getGenres()
        var applied = false
        changes.commitIfCurrentSuspending(serverId, epoch) {
            if (activeServerId() == serverId) {
                tx.run {
                    stateStore.beginAttempt(key)
                    when (result) {
                        is RemoteResult.Success -> {
                            store.replaceAll(serverId, result.value)
                            stateStore.markSuccess(key, fullPass = true, changeToken = null)
                        }
                        is RemoteResult.Failure -> stateStore.markFailure(key, result.error)
                    }
                }
                applied = true
            }
        }
        if (!applied) return SyncOutcome.Skipped("server-changed")
        return when (result) {
            is RemoteResult.Success -> SyncOutcome.Success
            is RemoteResult.Failure -> SyncOutcome.Failed(result.error, result.noAnswer)
        }
    }
}
