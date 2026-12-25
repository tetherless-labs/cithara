package com.gesaracino.cithara.ui.offline

import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.outbox.PendingChange
import com.gesaracino.cithara.library.outbox.PendingChangeKind
import com.gesaracino.cithara.library.outbox.PendingChangeSource
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.database.outbox.OutboxEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingChangeStateLabelTest {
    private fun change(kind: PendingChangeKind, state: PendingChangeState, reason: String? = null) = PendingChange(
        "k", "a", kind, "name", state, false, 0L,
        PendingChangeSource.Outbox(OutboxEntry("a", "op", "rev", "kind", "op", "{}", 0, 0, 0, "refused")), reason)

    @Test fun aStationChangeThatWasNeverSentIsNotDescribedAsRefusedByTheServer() {
        val refused = PendingChangeState.REFUSED
        assertEquals(R.string.pending_change_state_not_supported, change(PendingChangeKind.RADIO, refused, RadioDeliveryReason.NOT_SUPPORTED).stateLabel())
        assertEquals(R.string.pending_change_state_not_allowed, change(PendingChangeKind.RADIO, refused, RadioDeliveryReason.PERMISSION_BEFORE_SEND).stateLabel())
        assertEquals(R.string.pending_change_state_not_allowed, change(PendingChangeKind.RADIO, refused, RadioDeliveryReason.PERMISSION_AFTER_SEND).stateLabel())
    }

    @Test fun aRefusedStationChangeWithoutAReasonOrWithALocalErrorGetsTheNeutralLabel() {
        for (reason in listOf(null, RadioDeliveryReason.NOT_SENT_INVALID)) {
            assertEquals(R.string.pending_change_state_not_saved, change(PendingChangeKind.RADIO, PendingChangeState.REFUSED, reason).stateLabel())
        }
        assertEquals(R.string.pending_change_state_refused, change(PendingChangeKind.RATING, PendingChangeState.REFUSED).stateLabel())
    }

    @Test fun aStationChangeTheServerRefusedAfterSendingAndAnyOtherKindKeepTheirLabels() {
        assertEquals(R.string.pending_change_state_refused, change(PendingChangeKind.RADIO, PendingChangeState.REFUSED, RadioDeliveryReason.REFUSED_AFTER_SEND).stateLabel())
        assertEquals(R.string.pending_change_state_refused, change(PendingChangeKind.RADIO, PendingChangeState.REFUSED, RadioDeliveryReason.REFUSED_BEFORE_SEND).stateLabel())
        assertEquals(R.string.pending_change_state_refused, change(PendingChangeKind.RATING, PendingChangeState.REFUSED, RadioDeliveryReason.NOT_SUPPORTED).stateLabel())
        assertEquals(R.string.pending_change_state_waiting, change(PendingChangeKind.RADIO, PendingChangeState.WAITING).stateLabel())
        assertEquals(R.string.pending_change_state_waiting, change(PendingChangeKind.RADIO, PendingChangeState.WAITING, RadioDeliveryReason.UNREACHABLE).stateLabel())
        assertEquals(R.string.pending_change_state_sign_in, change(PendingChangeKind.RADIO, PendingChangeState.SIGN_IN).stateLabel())
    }

    @Test fun aStationChangeWaitingOnAServerProblemHasItsOwnLabel() {
        val label = change(PendingChangeKind.RADIO, PendingChangeState.WAITING, RadioDeliveryReason.SERVER_PROBLEM).stateLabel()
        assertEquals(R.string.pending_change_state_server_problem, label)
        org.junit.Assert.assertNotEquals(R.string.pending_change_state_waiting, label)
        // Another kind with the same reason, and a radio change in another state, are unchanged.
        assertEquals(R.string.pending_change_state_waiting, change(PendingChangeKind.RATING, PendingChangeState.WAITING, RadioDeliveryReason.SERVER_PROBLEM).stateLabel())
        assertEquals(R.string.pending_change_state_sign_in, change(PendingChangeKind.RADIO, PendingChangeState.SIGN_IN, RadioDeliveryReason.SERVER_PROBLEM).stateLabel())
    }
}
