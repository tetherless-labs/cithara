package com.gesaracino.cithara.ui.queue

import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.queue.QueueConflict
import com.gesaracino.cithara.library.server.ActiveServer

/** Owns the active server's unresolved choice for the lifetime of the player view. */
class QueueConflictPrompt internal constructor(
    private val owner: LifecycleOwner,
    private val activeServers: LiveData<String?>,
    private val currentServer: () -> String?,
    private val conflicts: (String) -> LiveData<QueueConflict?>,
    private val deliver: (String, Long, () -> Unit) -> Boolean,
    private val resolve: (String, Long, String, Boolean, (Boolean) -> Unit) -> Unit,
    // "Play queue sync" off: a conflict left from before is not offered (the snapshot waits, see QueueSnapshotOutbox.isReady).
    private val syncEnabled: () -> Boolean = { true },
) {
    constructor(fragment: Fragment) : this(
        fragment.viewLifecycleOwner, ActiveServer.serverIdLiveData(), ActiveServer::current,
        { LibraryGraph.queueSnapshotOutbox.observeConflict(it) },
        { server, epoch, action -> LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, action) },
        { server, epoch, revision, keepDevice, completed -> LibraryGraph.queueSnapshotOutbox.resolveAsync(server, epoch, revision, keepDevice, completed) },
        { com.gesaracino.cithara.util.Preferences.isSyncronizationEnabled() },
    )

    private var source: LiveData<QueueConflict?>? = null
    private var observer: Observer<QueueConflict?>? = null
    private var server: String? = null
    private var cancelled = false
    private var awaitingAnswer = false
    private var chosen: QueueConflict? = null
    private val mutableConflict = MutableLiveData<QueueConflict?>(null)
    val conflict: LiveData<QueueConflict?> = mutableConflict

    fun start() {
        activeServers.observe(owner) { nextServer ->
            source?.let { old -> observer?.let(old::removeObserver) }
            source = null; observer = null; server = nextServer; mutableConflict.value = null
            awaitingAnswer = nextServer != null; chosen = null
            if (nextServer == null || cancelled) return@observe
            val next = conflicts(nextServer)
            val nextObserver = Observer<QueueConflict?> { emitted ->
                if (cancelled || server != nextServer || currentServer() != nextServer) return@Observer
                val value = if (syncEnabled()) emitted else null
                if (value == null) {
                    awaitingAnswer = false; chosen = null; mutableConflict.value = null
                } else deliver(nextServer, value.epoch) {
                    if (!cancelled && currentServer() == nextServer && server == nextServer) {
                        awaitingAnswer = false
                        if (mutableConflict.value != value) chosen = null
                        mutableConflict.value = value
                    }
                }
            }
            source = next; observer = nextObserver
            next.observe(owner, nextObserver)
        }
    }

    /** A conflict consumes Load Queue even when its epoch is being invalidated. */
    fun reopen(): Boolean = awaitingAnswer || mutableConflict.value != null

    fun choose(conflict: QueueConflict, keepDevice: Boolean) {
        val selectedServer = server ?: return
        deliver(selectedServer, conflict.epoch) {
            if (!cancelled && currentServer() == selectedServer && mutableConflict.value == conflict && chosen != conflict) {
                chosen = conflict
                resolve(selectedServer, conflict.epoch, conflict.revision, keepDevice) { success ->
                    if (!success && chosen == conflict && server == selectedServer) chosen = null
                }
            }
        }
    }

    fun cancel() {
        cancelled = true
        source?.let { old -> observer?.let(old::removeObserver) }
        mutableConflict.value = null
    }
}
