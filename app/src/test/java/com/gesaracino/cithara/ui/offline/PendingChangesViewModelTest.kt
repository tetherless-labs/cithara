package com.gesaracino.cithara.ui.offline

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.PendingChange
import com.gesaracino.cithara.library.outbox.PendingChangeActions
import com.gesaracino.cithara.library.outbox.PendingChangeKind
import com.gesaracino.cithara.library.outbox.PendingChangeSource
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.testutil.MainDispatcherRule
import com.gesaracino.cithara.ui.section.SectionState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The list of changes waiting to sync: its rows and state, and that Retry and Discard reach the owning outbox (OUX-3.09). */
class PendingChangesViewModelTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    @get:Rule val main = MainDispatcherRule()

    private class FakeActions(var retried: Boolean = true, var discarded: Boolean = true) : PendingChangeActions {
        val retries = mutableListOf<String>()
        val discards = mutableListOf<String>()
        override suspend fun retry(change: PendingChange): Boolean { retries += change.key; return retried }
        override suspend fun discard(change: PendingChange): Boolean { discards += change.key; return discarded }
    }

    private val rows = MutableStateFlow<List<PendingChange>>(emptyList())
    private val server = MutableLiveData<String?>("A")
    private val actions = FakeActions()
    private var signInNeeded = false
    private lateinit var model: PendingChangesViewModel

    private fun change(
        key: String, state: PendingChangeState = PendingChangeState.WAITING, retrySafe: Boolean = true,
        kind: PendingChangeKind = PendingChangeKind.RATING, name: String? = "So What",
    ) = PendingChange(key, "A", kind, name, state, retrySafe, 1L,
        PendingChangeSource.Outbox(OutboxEntry("A", key, "rev", "rating", key, "{}", 1L, 1L, 0, "pending")))

    @Before fun setUp() {
        model = PendingChangesViewModel(server, { rows }, actions, { signInNeeded })
        model.changes.observeForever { }
        model.state.observeForever { }
        model.messages.observeForever { }
    }

    @Test fun anEmptyListIsKnownEmptyAndRowsAreTheContent() {
        assertEquals(SectionState.EMPTY, model.state.value)

        rows.value = listOf(change("a"), change("b", PendingChangeState.REFUSED))

        assertEquals(SectionState.DATA, model.state.value)
        assertEquals(listOf("a", "b"), model.changes.value!!.map { it.key })

        rows.value = emptyList()
        assertEquals(SectionState.EMPTY, model.state.value)
    }

    @Test fun noServerIsAnEmptyList() {
        server.value = null
        assertEquals(emptyList<PendingChange>(), model.changes.value)
    }

    @Test fun retryIsOfferedOnlyForAStuckChangeWhoseNewAttemptIsSafe() {
        assertFalse("waiting", change("a", PendingChangeState.WAITING).canRetry)
        assertTrue("refused and safe", change("b", PendingChangeState.REFUSED).canRetry)
        assertTrue("not confirmed and safe", change("c", PendingChangeState.UNCERTAIN).canRetry)
        assertTrue("needs sign-in and safe", change("d", PendingChangeState.SIGN_IN).canRetry)
        assertFalse("refused but not safe", change("e", PendingChangeState.REFUSED, retrySafe = false).canRetry)
        assertFalse("conflict", change("f", PendingChangeState.CONFLICT).canRetry)
    }

    @Test fun retryReachesTheOwnerOnlyWhereItIsOffered() {
        model.retry(change("waiting"))
        model.retry(change("unsafe", PendingChangeState.REFUSED, retrySafe = false))
        model.retry(change("refused", PendingChangeState.REFUSED))

        assertEquals(listOf("refused"), actions.retries)
        assertNull(model.messages.value)
    }

    @Test fun discardReachesTheOwnerForAnyChange() {
        model.discard(change("waiting"))
        model.discard(change("unsafe", PendingChangeState.REFUSED, retrySafe = false))

        assertEquals(listOf("waiting", "unsafe"), actions.discards)
        assertNull(model.messages.value)
    }

    @Test fun aChangeWaitingForSignInSaysSignInIsNeededOnceAndSendsNothingWhileTheServerStillWantsIt() {
        signInNeeded = true

        model.retry(change("auth", PendingChangeState.SIGN_IN))

        assertEquals(R.string.pending_changes_sign_in_needed, model.messages.value!!.text)
        assertEquals(emptyList<String>(), actions.retries)
        model.messageShown()
        assertNull(model.messages.value)

        signInNeeded = false
        model.retry(change("auth", PendingChangeState.SIGN_IN))
        assertEquals(listOf("auth"), actions.retries)
    }

    @Test fun aRefusedRetryOrDiscardSaysSo() {
        actions.retried = false
        model.retry(change("a", PendingChangeState.REFUSED))
        assertEquals(R.string.pending_changes_retry_failed, model.messages.value!!.text)

        model.messageShown()
        actions.discarded = false
        model.discard(change("a"))
        assertEquals(R.string.pending_changes_discard_failed, model.messages.value!!.text)
    }
}
