package com.gesaracino.cithara.library.playlist

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.remote.RemoteResult
import kotlinx.coroutines.runBlocking
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Triggers playlist priming for legacy entry points while all reads use the catalogue state. */
open class PlaylistCatalogueGateway(
    private val synchronizer: PlaylistCatalogueSynchronizer,
    private val revisions: PlaylistRevision,
    private val changes: ServerChangeCounter,
    private val stateStore: SyncStateStore,
    private val tx: TransactionRunner,
    private val remoteFactory: LibraryRemoteProvider,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val isOffline: () -> Boolean = { com.gesaracino.cithara.core.network.NetworkGraph.offlineMode.current() },
) {
    open fun prime(serverId: String) {
        scope.launch(dispatchers.io) { synchronizer.sync(serverId, false) }
    }

    /** Resolves the write client from the captured server's saved connection on a worker thread. */
    open fun writeClientBlocking(serverId: String): com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient? =
        runBlocking {
            val client = (remoteFactory as? LibraryRemoteDataSourceFactory)?.clientForServer(serverId) ?: return@runBlocking null
            val formPost = com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get(serverId)
                .extensions["formPost"]?.contains(1) == true
            com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient(
                client, if (formPost) com.gesaracino.cithara.subsonic.protocol.WriteTransport.formPost()
                else com.gesaracino.cithara.subsonic.protocol.WriteTransport.get(),
            )
        }

    /** Read-only fresh lookup for correctness-sensitive duplicate-name checks. */
    open fun freshReadBlocking(serverId: String): List<Playlist>? = runBlocking {
        if (isOffline()) return@runBlocking null
        val remote = remoteFactory.forServer(serverId) ?: return@runBlocking null
        when (val result = remote.getPlaylists()) {
            is RemoteResult.Success -> result.value
            is RemoteResult.Failure -> null
        }
    }

    /** Captures the existing mutation fence when a detail request starts. */
    open fun detailRevision(serverId: String): Long = revisions.current(serverId)

    /** The caller holds the server epoch fence; confirmed edits reject older detail responses. */
    open fun commitDetailBlocking(serverId: String, revision: Long, work: Runnable): Boolean = runBlocking {
        revisions.commitIfCurrent(serverId, revision) { work.run() }
    }

    /** Local changes and revision advance are ordered against any list commit. */
    open fun acceptedMutation(serverId: String, epoch: Long, localChange: Runnable?) =
        scope.launch(dispatchers.io) {
            var revision = 0L
            var applied = false
            changes.commitIfCurrentSuspending(serverId, epoch) {
                revisions.mutate(serverId) {
                    try {
                        localChange?.run()
                    } catch (e: Exception) {
                        android.util.Log.w("PlaylistCatalogue", "Local update failed (${e.javaClass.simpleName})")
                    }
                    try {
                        tx.run { stateStore.invalidate(SyncKey(serverId, SyncResource.PLAYLIST_CATALOGUE, SyncScopes.ALL)) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("PlaylistCatalogue", "Freshness invalidation failed (${e.javaClass.simpleName})")
                    }
                    revision = revisions.current(serverId)
                    applied = true
                }
            }
            if (applied) synchronizer.syncAfterMutation(serverId, revision)
        }
}
