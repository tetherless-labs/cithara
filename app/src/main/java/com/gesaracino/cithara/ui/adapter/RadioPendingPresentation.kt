package com.gesaracino.cithara.ui.adapter

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.library.radio.RadioKeepOnDevice

/**
 * A card under a station row: what happened and what the person can do. Discard is always offered; [keepOnDevice]
 * adds "Keep on this device", only for a new station that no attempt can have created on the server.
 */
data class RadioCard(
    @StringRes val title: Int, @StringRes val message: Int, val keepOnDevice: Boolean,
    /** "Discard my edit" for a conflict (the saved edit is kept for review); "Discard" for every other card. */
    @StringRes val discardLabel: Int = R.string.radio_discard_change,
)

/** What a station row says about its queued change: the [status] after the stream address (null: the address alone) and the [card], if any. */
data class RadioPendingPresentation(@StringRes val status: Int?, val card: RadioCard?)

/**
 * The presentation of a queued station change, from its outbox state, the reason it was not delivered
 * ([RadioDeliveryReason]) and what it does (`create`, `update`, `delete`):
 *
 * | state, reason | status | card | Keep on this device |
 * | --- | --- | --- | --- |
 * | refused, not supported | not supported | not supported (nothing was sent) | new station |
 * | refused, permission before or after sending | not allowed | no permission (sent or not) | new station |
 * | refused before sending | couldn't save | the server refused, nothing was sent | new station |
 * | auth | waiting for sign-in | sign-in needed | new station |
 * | retry, server problem | server not answering | server not answering, will try again | new station |
 * | pending, sending, retry (no reason or unreachable) | waiting to sync | none | - |
 * | refused after sending | couldn't save | not accepted by the server | new station |
 * | refused without a reason, or a local data error | couldn't save | couldn't be saved (no one is blamed) | new station, if never dispatched |
 * | conflict | the address alone | conflict | - |
 * | uncertain | needs attention | none | - |
 *
 * Keep on this device is offered by [RadioKeepOnDevice] alone (the same rule as the action itself): a new station that
 * was dispatched needs a refusal that guarantees the server did not create it, so [pendingSent] matters.
 * A deletion has the same cards and never offers Keep. It says "deletion waiting to sync" only while it is waiting
 * (or needs attention); a deletion that is refused, waits for sign-in or waits on a server problem shows that status,
 * so the six statuses (not supported, not allowed, sign-in, server not answering, waiting, refused) stay distinct.
 */
object RadioPendingPresentations {
    private const val CREATE = "create"
    private const val DELETE_PREFIX = "delete:"

    @JvmStatic
    fun of(pendingState: String?, reason: String?, action: String?, pendingSent: Boolean): RadioPendingPresentation {
        if (pendingState == null) return RadioPendingPresentation(null, null)
        if (pendingState == "conflict") {
            return RadioPendingPresentation(null, RadioCard(R.string.radio_pending_conflict, R.string.radio_conflict_message, false, R.string.radio_conflict_discard))
        }
        val deletion = pendingState.startsWith(DELETE_PREFIX)
        val state = pendingState.removePrefix(DELETE_PREFIX)
        val canKeep = !deletion && RadioKeepOnDevice.allowed(action, state, reason, pendingSent)
        fun card(title: Int, message: Int) = RadioCard(title, message, canKeep)
        val (status, card) = when {
            state == "refused" -> when (reason) {
                RadioDeliveryReason.NOT_SUPPORTED -> R.string.radio_pending_not_supported to
                    card(R.string.radio_not_supported_title, R.string.radio_not_supported_message)
                RadioDeliveryReason.PERMISSION_BEFORE_SEND -> R.string.radio_pending_not_allowed to
                    card(R.string.radio_not_allowed_title, R.string.radio_not_allowed_before_message)
                RadioDeliveryReason.PERMISSION_AFTER_SEND -> R.string.radio_pending_not_allowed to
                    card(R.string.radio_not_allowed_title, R.string.radio_not_allowed_after_message)
                RadioDeliveryReason.REFUSED_BEFORE_SEND -> R.string.radio_pending_failed to
                    card(R.string.radio_refused_title, R.string.radio_refused_before_message)
                // The request was sent and refused: the server's own answer.
                RadioDeliveryReason.REFUSED_AFTER_SEND -> R.string.radio_pending_failed to
                    card(R.string.radio_refused_title, R.string.radio_refused_message)
                // No reason (a change refused by an older version of the app) or a local data error: it may never have been
                // sent, so the text does not say who refused it.
                else -> R.string.radio_pending_failed to card(R.string.radio_refused_title,
                    if (!deletion && action == CREATE && canKeep) R.string.radio_not_saved_message_new else R.string.radio_not_saved_message)
            }
            state == "auth" -> R.string.sign_in_needed_waiting to
                if (canKeep) card(R.string.radio_sign_in_title, R.string.radio_sign_in_message)
                else card(R.string.radio_sign_in_title, R.string.radio_sign_in_change_message)
            state == "retry" && reason == RadioDeliveryReason.SERVER_PROBLEM -> R.string.radio_pending_server_problem to
                card(R.string.radio_server_problem_title, R.string.radio_server_problem_message)
            state == "uncertain" -> R.string.radio_pending_attention to null
            else -> R.string.radio_pending_waiting to null
        }
        // A deletion that is merely waiting (or needs attention) says so; every other state keeps its own status.
        val waiting = status == R.string.radio_pending_waiting || status == R.string.radio_pending_attention
        return RadioPendingPresentation(if (deletion && waiting) R.string.radio_pending_delete else status, card)
    }
}
