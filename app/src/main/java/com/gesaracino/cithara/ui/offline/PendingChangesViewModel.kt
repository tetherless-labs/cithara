package com.gesaracino.cithara.ui.offline

import androidx.annotation.StringRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.asLiveData
import androidx.lifecycle.switchMap
import androidx.lifecycle.viewModelScope
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.outbox.LibraryPendingChangeActions
import com.gesaracino.cithara.library.outbox.PendingChange
import com.gesaracino.cithara.library.outbox.PendingChangeActions
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionStateLiveData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The list of changes that wait to sync, for the active server, with Retry and Discard (OUX-3.09). It reads
 * the phone only (`SectionStateLiveData.local`): loading, then the rows, or "nothing is waiting". Retry and
 * Discard go to the owning outbox ([PendingChangeActions]); what the row shows changes because the list is
 * observed from the database.
 */
class PendingChangesViewModel(
    activeServer: LiveData<String?>,
    list: (String) -> Flow<List<PendingChange>>,
    private val actions: PendingChangeActions,
    private val signInNeeded: () -> Boolean,
) : ViewModel() {
    /** Null until the first read of the database. */
    val changes: LiveData<List<PendingChange>?> = activeServer.switchMap { id ->
        if (id == null) MutableLiveData<List<PendingChange>?>(emptyList())
        else list(id).asLiveData() as LiveData<List<PendingChange>?>
    }

    val state: LiveData<SectionState> = SectionStateLiveData.local(changes)

    /** A short line the screen shows once per event. */
    class Message(@StringRes val text: Int)

    private val mutableMessages = MutableLiveData<Message?>()

    /** What the last Retry or Discard has to say; the screen takes it with [messageShown]. */
    val messages: LiveData<Message?> = mutableMessages

    fun messageShown() {
        mutableMessages.value = null
    }

    /**
     * Sends a stuck change again. A change that waits for sign-in while the server still wants one says so (one
     * message): sending it now would only be refused again. It resumes by itself after the sign-in.
     */
    fun retry(change: PendingChange) {
        if (!change.canRetry) return
        if (change.state == PendingChangeState.SIGN_IN && signInNeeded()) {
            mutableMessages.value = Message(R.string.pending_changes_sign_in_needed)
            return
        }
        viewModelScope.launch {
            val done = try { actions.retry(change) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            if (!done) mutableMessages.value = Message(R.string.pending_changes_retry_failed)
        }
    }

    /** Drops a change and reverts what it showed. */
    fun discard(change: PendingChange) {
        viewModelScope.launch {
            val done = try { actions.discard(change) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            if (!done) mutableMessages.value = Message(R.string.pending_changes_discard_failed)
        }
    }

    class Factory : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val rows = UnsentChangesList()
            return PendingChangesViewModel(
                ActiveServer.serverIdLiveData(), rows::observe, LibraryPendingChangeActions,
            ) { NetworkGraph.offlineMode.currentStatus() == com.gesaracino.cithara.core.network.ConnectionStatus.SignInNeeded } as T
        }
    }
}
