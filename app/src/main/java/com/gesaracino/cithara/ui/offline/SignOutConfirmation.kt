package com.gesaracino.cithara.ui.offline

import android.app.Activity
import android.app.Dialog
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Asks before signing out when that would lock the user out (the server does not answer properly:
 * offline, unreachable, with a problem, or refusing the saved account) or when changes made on
 * this phone are waiting to be sent. Online with nothing unsent, it signs out at once. While offline,
 * a server that can be opened offline again (stored password, saved library) says so.
 */
object SignOutConfirmation {
    /** The first sentence for a status, or null when the server answers properly. */
    private fun statusSentence(activity: Activity, status: ConnectionStatus, reopenable: Boolean): String? = when (status) {
        ConnectionStatus.Online -> null
        ConnectionStatus.NoNetwork, is ConnectionStatus.Unreachable ->
            // A server with a stored password and a saved library is offered "Open offline" again.
            activity.getString(if (reopenable) R.string.sign_out_confirm_offline_reopenable else R.string.sign_out_confirm_offline)
        is ConnectionStatus.ServerProblem -> activity.getString(R.string.sign_out_confirm_server_problem)
        ConnectionStatus.SignInNeeded -> activity.getString(R.string.sign_out_confirm_sign_in_needed)
    }

    /** The dialog text: the sentence for the status, then the unsent-changes sentence. */
    @JvmStatic
    @JvmOverloads
    fun message(activity: Activity, status: ConnectionStatus, unsent: Int, reopenable: Boolean = false): String =
        listOfNotNull(
            statusSentence(activity, status, reopenable),
            if (unsent > 0) activity.resources.getQuantityString(R.plurals.unsent_changes_kept, unsent, unsent) else null,
        ).joinToString(" ")

    /** Returns the dialog shown, or null when [onConfirmed] ran at once or the activity is gone. */
    @JvmStatic
    fun show(
        activity: Activity,
        serverName: String?,
        status: ConnectionStatus,
        unsent: Int,
        reopenable: Boolean,
        onConfirmed: Runnable,
    ): Dialog? {
        if (status == ConnectionStatus.Online && unsent == 0) {
            onConfirmed.run()
            return null
        }
        if (activity.isFinishing || activity.isDestroyed) return null
        val name = serverName?.takeIf { it.isNotBlank() } ?: activity.getString(R.string.app_name)
        return MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.sign_out_confirm_title, name))
            .setMessage(message(activity, status, unsent, reopenable))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sign_out_confirm) { _, _ -> onConfirmed.run() }
            .show()
    }
}
