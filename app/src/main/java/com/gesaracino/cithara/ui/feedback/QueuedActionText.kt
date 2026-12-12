package com.gesaracino.cithara.ui.feedback

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus

/**
 * Picks the text for a change that was just saved on this phone to be sent to the server (an
 * outbox enqueue), by the connection status at that moment:
 *
 * - [ConnectionStatus.Online]: the success text. The change goes out at once, so the answer is
 *   "done" (an action that says nothing when it works passes 0, e.g. likes and ratings, where the
 *   optimistic update is the confirmation).
 * - Offline ([ConnectionStatus.NoNetwork], [ConnectionStatus.Unreachable]) or a server that
 *   answers badly ([ConnectionStatus.ServerProblem]): the pending text ("saved on this device").
 * - [ConnectionStatus.SignInNeeded]: the sign-in text ("sent after you sign in again").
 *
 * Pure: [choose] reads nothing; [now] reads the same sources as [OfflineNotice].
 */
object QueuedActionText {
    /** The text for [status]: [success], [pending] or [signIn]. Any of them may be 0 (nothing to say). */
    @StringRes
    @JvmStatic
    fun choose(status: ConnectionStatus, @StringRes success: Int, @StringRes pending: Int, @StringRes signIn: Int): Int =
        when (status) {
            ConnectionStatus.Online -> success
            ConnectionStatus.SignInNeeded -> signIn
            else -> pending
        }

    /**
     * The status as the notice sources report it now: offline first, then sign-in needed, then a
     * server that answers badly, else online. Only the kind matters to [choose], so the offline
     * cause is not kept.
     */
    @JvmStatic
    fun currentStatus(): ConnectionStatus {
        if (OfflineNotice.isOffline()) return ConnectionStatus.NoNetwork
        if (OfflineNotice.signInNeededSource()) return ConnectionStatus.SignInNeeded
        val problem = OfflineNotice.serverProblemSource()
        return if (problem != null) ConnectionStatus.ServerProblem(problem) else ConnectionStatus.Online
    }

    /**
     * Whether a change just queued can still be taken back: not when [status] is online, because the
     * change is sent about a second later and an Undo would almost always come too late.
     */
    @JvmStatic
    fun offersUndo(status: ConnectionStatus): Boolean = status != ConnectionStatus.Online

    /** [choose] with the status right now and the common sign-in text. */
    @StringRes
    @JvmStatic
    fun now(@StringRes success: Int, @StringRes pending: Int): Int =
        choose(currentStatus(), success, pending, R.string.sign_in_needed_saved)
}
