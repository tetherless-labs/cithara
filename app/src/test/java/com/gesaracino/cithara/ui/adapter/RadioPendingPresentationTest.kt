package com.gesaracino.cithara.ui.adapter

import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioPendingPresentationTest {
    private fun of(state: String?, reason: String? = null, action: String? = "create", sent: Boolean = false) =
        RadioPendingPresentations.of(state, reason, action, sent)

    @Test fun noQueuedChangeShowsTheAddressAlone() {
        val none = of(null)
        assertNull(none.status); assertNull(none.card)
    }

    @Test fun featureNotSupportedSaysNothingWasSentAndOffersKeepForANewStation() {
        val shown = of("refused", RadioDeliveryReason.NOT_SUPPORTED)
        assertEquals(R.string.radio_pending_not_supported, shown.status)
        assertEquals(RadioCard(R.string.radio_not_supported_title, R.string.radio_not_supported_message, true), shown.card)
        assertFalse(of("refused", RadioDeliveryReason.NOT_SUPPORTED, "update").card!!.keepOnDevice)
        assertFalse(of("delete:refused", RadioDeliveryReason.NOT_SUPPORTED, "delete").card!!.keepOnDevice)
    }

    @Test fun insufficientPermissionDistinguishesWhatWasSentFromWhatWasNot() {
        val before = of("refused", RadioDeliveryReason.PERMISSION_BEFORE_SEND)
        val after = of("refused", RadioDeliveryReason.PERMISSION_AFTER_SEND)
        assertEquals(R.string.radio_pending_not_allowed, before.status)
        assertEquals(R.string.radio_pending_not_allowed, after.status)
        assertEquals(R.string.radio_not_allowed_before_message, before.card!!.message)
        assertEquals(R.string.radio_not_allowed_after_message, after.card!!.message)
        assertTrue(before.card!!.keepOnDevice && after.card!!.keepOnDevice)
    }

    @Test fun authenticationRequiredHasACardOnlyForANewStation() {
        val created = of("auth")
        assertEquals(R.string.sign_in_needed_waiting, created.status)
        assertEquals(RadioCard(R.string.radio_sign_in_title, R.string.radio_sign_in_message, true), created.card)
        val change = RadioCard(R.string.radio_sign_in_title, R.string.radio_sign_in_change_message, false)
        assertEquals(change, of("auth", action = "update").card)
        assertEquals(R.string.sign_in_needed_waiting, of("auth", action = "update").status)
        // A deletion waiting for sign-in shows the sign-in status and card, not "deletion waiting to sync", and never offers Keep.
        val deletion = of("delete:auth", action = "delete")
        assertEquals(R.string.sign_in_needed_waiting, deletion.status)
        assertEquals(change, deletion.card)
    }

    @Test fun serverTemporarilyUnavailableIsNotDeliveredYet() {
        val shown = of("retry", RadioDeliveryReason.SERVER_PROBLEM)
        assertEquals(R.string.radio_pending_server_problem, shown.status)
        assertEquals(RadioCard(R.string.radio_server_problem_title, R.string.radio_server_problem_message, true), shown.card)
        val edit = of("retry", RadioDeliveryReason.SERVER_PROBLEM, "update")
        assertNotNull(edit.card); assertFalse(edit.card!!.keepOnDevice)
    }

    @Test fun pendingSynchronizationHasNoCard() {
        for ((state, reason) in listOf("pending" to null, "sending" to null, "retry" to null, "retry" to RadioDeliveryReason.UNREACHABLE,
            "retry" to "unknown", "sending" to RadioDeliveryReason.SERVER_PROBLEM)) {
            val shown = of(state, reason)
            assertEquals("$state $reason", R.string.radio_pending_waiting, shown.status)
            assertNull("$state $reason", shown.card)
        }
    }

    @Test fun aRefusedStationListSaysNothingWasSentAndOffersKeepForANewStation() {
        val shown = of("refused", RadioDeliveryReason.REFUSED_BEFORE_SEND)
        assertEquals(R.string.radio_pending_failed, shown.status)
        assertEquals(RadioCard(R.string.radio_refused_title, R.string.radio_refused_before_message, true), shown.card)
        assertFalse(of("refused", RadioDeliveryReason.REFUSED_BEFORE_SEND, "update").card!!.keepOnDevice)
        assertEquals(R.string.radio_refused_before_message,
            of("delete:refused", RadioDeliveryReason.REFUSED_BEFORE_SEND, "delete").card!!.message)
        assertFalse(of("refused", RadioDeliveryReason.REFUSED_BEFORE_SEND, "create", sent = true).card!!.keepOnDevice)
        assertFalse(RadioDeliveryReason.requestWasSent(RadioDeliveryReason.REFUSED_BEFORE_SEND))
    }

    @Test fun refusedAfterSendingKeepsTheServerCard() {
        val shown = of("refused", RadioDeliveryReason.REFUSED_AFTER_SEND)
        assertEquals(R.string.radio_pending_failed, shown.status)
        assertEquals(RadioCard(R.string.radio_refused_title, R.string.radio_refused_message, true), shown.card)
        assertFalse(of("refused", RadioDeliveryReason.REFUSED_AFTER_SEND, "update").card!!.keepOnDevice)
        assertEquals(R.string.radio_refused_message, of("delete:refused", RadioDeliveryReason.REFUSED_AFTER_SEND, "delete").card!!.message)
    }

    @Test fun refusedWithoutAReasonOrWithALocalErrorNeverBlamesTheServer() {
        for (reason in listOf(null, RadioDeliveryReason.NOT_SENT_INVALID)) {
            val created = of("refused", reason)
            assertEquals(R.string.radio_pending_failed, created.status)
            assertEquals("$reason", RadioCard(R.string.radio_refused_title, R.string.radio_not_saved_message_new, true), created.card)
            assertEquals("$reason", RadioCard(R.string.radio_refused_title, R.string.radio_not_saved_message, false), of("refused", reason, "update").card)
            assertEquals("$reason", R.string.radio_not_saved_message, of("delete:refused", reason, "delete").card!!.message)
        }
        assertFalse(RadioDeliveryReason.requestWasSent(RadioDeliveryReason.NOT_SENT_INVALID))
    }

    @Test fun conflictAndUncertainStayAsTheyWere() {
        val conflict = of("conflict", null, "update")
        assertNull(conflict.status)
        assertEquals(RadioCard(R.string.radio_pending_conflict, R.string.radio_conflict_message, false, R.string.radio_conflict_discard), conflict.card)
        val uncertain = of("uncertain")
        assertEquals(R.string.radio_pending_attention, uncertain.status)
        assertNull(uncertain.card)
    }

    @Test fun aDeletionNeverOffersKeepAndSaysItIsWaitingOnlyWhileItWaits() {
        for (state in listOf("delete:pending", "delete:retry", "delete:uncertain")) {
            val shown = of(state, null, "delete")
            assertEquals(state, R.string.radio_pending_delete, shown.status)
            assertNull(state, shown.card)
        }
        // Every other state of a deletion keeps the status of that state.
        assertEquals(R.string.radio_pending_failed, of("delete:refused", null, "delete").status)
        assertEquals(R.string.radio_pending_failed, of("delete:refused", RadioDeliveryReason.REFUSED_AFTER_SEND, "delete").status)
        assertEquals(R.string.radio_pending_not_supported, of("delete:refused", RadioDeliveryReason.NOT_SUPPORTED, "delete").status)
        assertEquals(R.string.radio_pending_not_allowed, of("delete:refused", RadioDeliveryReason.PERMISSION_AFTER_SEND, "delete").status)
        assertEquals(R.string.radio_pending_server_problem, of("delete:retry", RadioDeliveryReason.SERVER_PROBLEM, "delete").status)
        assertEquals(R.string.sign_in_needed_waiting, of("delete:auth", null, "delete").status)
        for (state in listOf("delete:pending", "delete:retry", "delete:auth", "delete:uncertain", "delete:refused")) {
            assertFalse(state, of(state, RadioDeliveryReason.REFUSED_AFTER_SEND, "delete").card?.keepOnDevice ?: false)
            assertFalse(state, of(state, null, "create").card?.keepOnDevice ?: false)
        }
    }

    @Test fun theSixPresentationsAreDistinctForEveryAction() {
        for (action in listOf("create", "update", "delete")) {
            val prefix = if (action == "delete") "delete:" else ""
            val statuses = listOf(
                of(prefix + "refused", RadioDeliveryReason.NOT_SUPPORTED, action).status,
                of(prefix + "refused", RadioDeliveryReason.PERMISSION_AFTER_SEND, action).status,
                of(prefix + "auth", null, action).status,
                of(prefix + "retry", RadioDeliveryReason.SERVER_PROBLEM, action).status,
                of(prefix + "pending", null, action).status,
                of(prefix + "refused", RadioDeliveryReason.REFUSED_AFTER_SEND, action).status,
            )
            assertEquals(action, 6, statuses.toSet().size)
        }
    }

    @Test fun keepFollowsTheOneSharedRuleForADispatchedNewStation() {
        assertFalse(of("refused", null, "create", sent = true).card!!.keepOnDevice)
        assertFalse(of("refused", RadioDeliveryReason.NOT_SUPPORTED, "create", sent = true).card!!.keepOnDevice)
        assertFalse(of("refused", RadioDeliveryReason.NOT_SENT_INVALID, "create", sent = true).card!!.keepOnDevice)
        assertTrue(of("refused", RadioDeliveryReason.REFUSED_AFTER_SEND, "create", sent = true).card!!.keepOnDevice)
        assertTrue(of("refused", RadioDeliveryReason.PERMISSION_AFTER_SEND, "create", sent = true).card!!.keepOnDevice)
        assertTrue(of("refused", null, "create", sent = false).card!!.keepOnDevice)
        assertEquals(RadioCard(R.string.radio_refused_title, R.string.radio_not_saved_message, false), of("refused", null, "create", sent = true).card)
    }

    @Test fun onlyTheStatesThatNothingCanHaveCreatedOfferKeep() {
        for (state in listOf("pending", "sending", "uncertain", "conflict", "retry")) {
            assertFalse(state, of(state).card?.keepOnDevice ?: false)
        }
    }

    @Test fun onlyTheConflictCardSaysDiscardMyEdit() {
        assertEquals(R.string.radio_conflict_discard, of("conflict", null, "update").card!!.discardLabel)
        for (shown in listOf(of("refused", RadioDeliveryReason.NOT_SUPPORTED), of("refused", null), of("refused", RadioDeliveryReason.REFUSED_AFTER_SEND), of("auth"), of("retry", RadioDeliveryReason.SERVER_PROBLEM))) {
            assertEquals(R.string.radio_discard_change, shown.card!!.discardLabel)
        }
    }

    private fun assertNotNull(value: Any?) = org.junit.Assert.assertNotNull(value)
}

