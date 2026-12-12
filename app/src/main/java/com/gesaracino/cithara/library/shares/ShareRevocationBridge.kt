package com.gesaracino.cithara.library.shares

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.util.function.Consumer

/** Java UI bridge. Captures the server and epoch before handing work to the application scope. */
data class PendingRevocation(val id: String, val state: String)
data class PendingShareEdit(val id: String, val description: String, val expires: Long?, val state: String,
    val serverId: String = "", val epoch: Long = 0, val revision: String = "")

object ShareRevocationBridge {
    @OptIn(ExperimentalCoroutinesApi::class)
    @JvmStatic fun pending(): LiveData<List<PendingRevocation>?> {
        val changes = LibraryGraph.serverChangeCounter
        return combine(ActiveServer.serverId, changes.counts, changes.purgeCompletions) { server, _, _ -> server }
            .flatMapLatest { server ->
                if (server == null) flowOf(null)
                else {
                    val epoch = changes.current(server)
                    LibraryGraph.shareRevocation.observe(server).map { rows ->
                        var result: List<PendingRevocation>? = null
                        if (ActiveServer.current() == server) changes.deliverIfCurrent(server, epoch, Runnable {
                            result = rows.mapNotNull { row ->
                                LibraryGraph.shareRevocation.payload(row)?.let { PendingRevocation(it.id, row.state) }
                            }
                        })
                        result
                    }.onStart { emit(null) }
                }
            }.asLiveData()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @JvmStatic fun pendingEdits(): LiveData<List<PendingShareEdit>?> {
        val changes = LibraryGraph.serverChangeCounter
        return combine(ActiveServer.serverId, changes.counts, changes.purgeCompletions) { server, _, _ -> server }
            .flatMapLatest { server ->
                if (server == null) flowOf(null) else {
                    val epoch = changes.current(server)
                    LibraryGraph.shareMetadataOutbox.observe(server).map { rows ->
                        var result: List<PendingShareEdit>? = null
                        if (ActiveServer.current() == server) changes.deliverIfCurrent(server, epoch, Runnable {
                            result = rows.sortedBy { if (it.kind == ShareMetadataOutbox.CONFIRMED_KIND) 0 else 1 }
                                .mapNotNull { row -> LibraryGraph.shareMetadataOutbox.payload(row)?.let {
                                    PendingShareEdit(it.id, it.description, it.expires, row.state, server, epoch, row.revision)
                                } }.associateBy { it.id }.values.toList()
                        })
                        result
                    }.onStart { emit(null) }
                }
            }.asLiveData()
    }

    @JvmStatic fun project(share: com.gesaracino.cithara.subsonic.models.Share, edit: PendingShareEdit?): com.gesaracino.cithara.subsonic.models.Share =
        if (edit == null || edit.state == "refused" || edit.state == "auth") share
        else share.copy(description = edit.description, expires = if (edit.state == "confirmed")
            edit.expires?.let { java.util.Date(it) } else edit.expires?.let { java.util.Date(it) } ?: share.expires)

    @JvmStatic fun refreshConfirmed(rows: List<PendingShareEdit>, shares: List<com.gesaracino.cithara.subsonic.models.Share>) {
        val first = rows.firstOrNull() ?: return
        if (ActiveServer.current() != first.serverId) return
        val revisions = rows.filter { it.state in setOf("confirmed", "confirmed-partial", "absent") && it.serverId == first.serverId && it.epoch == first.epoch }
            .map { it.id to it.revision }
        if (revisions.isEmpty()) return
        AppCoroutines.applicationScope.launch {
            LibraryGraph.shareMetadataOutbox.refreshConfirmed(first.serverId, first.epoch, revisions, shares)
        }
    }

    @JvmStatic fun enqueue(id: String?, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null || id.isNullOrBlank()) { callback.accept(false); return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val saved = try { LibraryGraph.shareRevocation.enqueue(server, epoch, id) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) {
                if (!LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(saved) })) callback.accept(false)
            }
        }
    }

    @JvmStatic fun update(id: String?, description: String, expires: Long?, callback: Consumer<Boolean>) {
        val server = ActiveServer.current()
        if (server == null || id.isNullOrBlank()) { callback.accept(false); return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val accepted = try { LibraryGraph.shareMetadataOutbox.enqueue(server, epoch, id, description, expires) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) {
                if (!LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(accepted) })) callback.accept(false)
            }
        }
    }
}
