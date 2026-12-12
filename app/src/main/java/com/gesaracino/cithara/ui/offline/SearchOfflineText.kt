package com.gesaracino.cithara.ui.offline

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus

/**
 * What a search says when the phone was searched and nothing saved matches: the cause is the
 * device (no network) or the server (it is not answering), and the text names the one that applies.
 * Pure: a resource id and whether it takes the server name.
 */
object SearchOfflineText {
    data class Text(@StringRes val res: Int, val takesName: Boolean)

    fun noMatch(status: ConnectionStatus, serverName: String?): Text = when (status) {
        ConnectionStatus.NoNetwork -> Text(R.string.search_offline_no_match, false)
        is ConnectionStatus.Unreachable ->
            if (serverName != null) Text(R.string.search_server_silent_no_match, true)
            else Text(R.string.search_server_silent_no_match_no_name, false)
        // Offline for another reason, or the status moved on since the search: the general text.
        else -> Text(R.string.search_suggestion_error, false)
    }
}
