package com.gesaracino.cithara.ui.feedback

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** One notice per continuous offline period with queued playback work, including after a restart. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlaybackSyncNoticeViewModel : ViewModel() {
    private val notice = PlaybackSyncNoticeState()

    fun takeNotice(): Boolean = notice.take()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val queued = ActiveServer.serverId.flatMapLatest { server ->
        if (server == null) flowOf(false) else LibraryGraph.database.outboxDao().observeQueuedPlayback(server)
    }

    val waiting: LiveData<Boolean> = combine(queued, NetworkGraph.offlineMode.isOffline) { pending, offline ->
        notice.update(pending, offline)
    }.distinctUntilChanged().asLiveData()
}

/** Retained by the activity ViewModel, so rotations cannot repeat a pending notice. */
internal class PlaybackSyncNoticeState {
    private var announced = false
    private var waiting = false

    fun update(pending: Boolean, offline: Boolean): Boolean {
        val active = pending && offline
        val result = active && !announced
        announced = active
        if (result) waiting = true
        return result
    }

    fun take(): Boolean = waiting.also { waiting = false }
}
