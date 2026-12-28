package com.gesaracino.cithara.library.catalogue

import androidx.lifecycle.LiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.sync.*
import java.util.function.Consumer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** A coherent view of the saved catalogue and the outcome that committed with it. */
data class CatalogueState<T>(
    val serverId: String?,
    val rows: List<T>,
    val isRefreshing: Boolean,
    val settled: Boolean,
    val loadFailed: Boolean,
    val lastErrorCode: String?,
    val lastSuccessAt: Long?,
    internal val epoch: Long = 0,
)

/** Server-wide saved rows, observed independently of an explicit forced refresh. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CatalogueRepository<T>(
    private val resource: SyncResource,
    private val activeServer: StateFlow<String?>,
    private val activeServerId: () -> String?,
    private val rowsChanged: (String) -> Flow<*>,
    private val readRows: suspend (String) -> List<T>,
    private val stateStore: SyncStateStore,
    private val coordinator: SyncCoordinator,
    private val tx: TransactionRunner,
    private val changes: ServerChangeCounter,
    private val reconnect: ReconnectRevalidator,
    private val isOffline: () -> Boolean,
    private val sync: suspend (String, Boolean, RefreshOrigin) -> SyncOutcome,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
) {
    private data class Snapshot<T>(val rows: List<T>, val state: LibrarySyncStateEntity?)

    fun observe(): Flow<CatalogueState<T>> = flow {
        var session = 0L
        emitAll(activeServer.flatMapLatest { serverId ->
            val captured = ++session
            val source = if (serverId == null) flowOf(emptyState(null)) else observedServer(serverId)
            (if (captured > 1 && serverId != null) source.onStart { emit(emptyState(serverId)) } else source)
                .map { captured to it }
        }.buffer(0).filter { (captured, state) ->
            val id = state.serverId
            captured == session && if (id == null) activeServerId() == null else {
                var valid = false
                changes.deliverIfCurrent(id, state.epoch) { valid = activeServerId() == id }
                valid
            }
        }.map { it.second })
    }

    private fun observedServer(serverId: String): Flow<CatalogueState<T>> {
        val key = SyncKey(serverId, resource, SyncScopes.ALL)
        val upstream = channelFlow {
            var started = false
            combine(rowsChanged(serverId), stateStore.observe(key), coordinator.running, changes.counts, changes.purgeCompletions) { _, _, running, _, _ -> key in running }
                .collect { running ->
                    val epoch = changes.current(serverId)
                    val snapshot = tx.run { Snapshot(readRows(serverId), stateStore.get(key)) }
                    val error = snapshot.state?.lastError
                    val refreshing = running
                    val state = CatalogueState(serverId, snapshot.rows, refreshing,
                        snapshot.rows.isNotEmpty() || snapshot.state?.lastSuccessAt != null ||
                            (error != null && !refreshing) || (isOffline() && !refreshing),
                        error != null && !refreshing, error, snapshot.state?.lastSuccessAt, epoch)
                    changes.deliverIfCurrent(serverId, epoch) {
                        if (activeServerId() == serverId) trySend(state)
                    }
                    if (!started) {
                        started = true
                        scope.launch { sync(serverId, false, RefreshOrigin.AUTOMATIC) }
                    }
                }
        }
        return reconnect.track(key, upstream.conflate()) { force -> sync(serverId, force, RefreshOrigin.AUTOMATIC) }
            .filter { state ->
                var valid = false
                changes.deliverIfCurrent(serverId, state.epoch) { valid = activeServerId() == serverId }
                valid
            }
    }

    /** A forced pass; [origin] says who asked, and with it what holds it back. */
    suspend fun refresh(origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome {
        val serverId = activeServerId() ?: return SyncOutcome.Skipped("no-server")
        return sync(serverId, true, origin)
    }

    /** [refresh] in the application scope; [callback] is told how it ended, on the main thread. */
    @JvmOverloads
    fun refreshAsync(origin: RefreshOrigin, callback: Consumer<SyncOutcome>? = null) {
        val serverId = activeServerId()
        val epoch = serverId?.let(changes::current)
        scope.launch {
            val result = if (serverId == null) SyncOutcome.Skipped("no-server")
                else if (activeServerId() != serverId || changes.current(serverId) != epoch) SyncOutcome.Skipped("server-changed")
                else sync(serverId, true, origin)
            if (callback != null) kotlinx.coroutines.withContext(DefaultDispatcherProvider.main) {
                var delivered = false
                if (serverId == null) {
                    if (activeServerId() == null) { callback.accept(result); delivered = true }
                } else {
                    changes.deliverIfCurrent(serverId, epoch!!) {
                        if (activeServerId() == serverId) { callback.accept(result); delivered = true }
                    }
                }
                if (!delivered) callback.accept(SyncOutcome.Skipped("server-changed"))
            }
        }
    }

    /** Resets stale LiveData replay before an inactive observer is reactivated. */
    fun stateLiveData(): LiveData<CatalogueState<T>> = object : LiveData<CatalogueState<T>>() {
        private var job: Job? = null
        override fun onActive() {
            super.onActive()
            val serverId = activeServerId()
            val previous = value
            var valid = previous != null && previous.serverId == serverId
            if (valid && serverId != null) {
                valid = changes.deliverIfCurrent(serverId, previous!!.epoch) {}
            }
            if (!valid) value = emptyState(serverId)
            if (!hasActiveObservers()) return
            job = scope.launch(DefaultDispatcherProvider.main) {
                observe().collect { state ->
                    val id = state.serverId
                    if (id == null) {
                        if (activeServerId() == null) value = state
                    } else {
                        changes.deliverIfCurrent(id, state.epoch) { if (activeServerId() == id) value = state }
                    }
                }
            }
        }
        override fun onInactive() { job?.cancel(); job = null; super.onInactive() }
    }

    fun onServerChanged(serverId: String) = reconnect.onServerChanged(serverId)
    suspend fun cancelServerChanges(serverId: String) = reconnect.cancelServerChanges(serverId)

    private fun emptyState(serverId: String?): CatalogueState<T> = CatalogueState(
        serverId, emptyList(), false, serverId == null || isOffline(), false, null, null,
        serverId?.let(changes::current) ?: 0,
    )
}
