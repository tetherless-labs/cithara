package com.gesaracino.cithara.ui.offline

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.core.network.NetworkTransport
import com.gesaracino.cithara.core.network.ServerProblem

/**
 * The texts of the offline sheet and of the toolbar chip for a [ConnectionStatus]. Pure: resource
 * ids and arguments only, so every status and cause is testable on the JVM.
 */
object OfflineStatusText {
    /**
     * What the sheet shows. [title] takes the server name when [titleTakesName] is true, and
     * [body] takes [httpStatus] when it is not null.
     */
    data class SheetText(
        @StringRes val title: Int,
        val titleTakesName: Boolean,
        @StringRes val body: Int,
        val httpStatus: Int?,
        @StringRes val network: Int,
        val showTryAgain: Boolean,
        val showSwitchServer: Boolean,
        /** "Sign in again": the server refused the saved credentials. */
        val showSignIn: Boolean = false,
        /** The text [body] takes as its argument instead of [httpStatus] (the origin a write was redirected to). */
        val bodyArgument: String? = null,
        /** "Edit server": the saved address needs fixing. */
        val showEditServer: Boolean = false,
    )

    /** What the chip shows: the label with and without the server name, and what a screen reader says. */
    data class ChipText(
        @StringRes val label: Int,
        @StringRes val labelNoServer: Int,
        @StringRes val description: Int,
    )

    /** The sheet's texts for [status]; [snapshot] is the default network, null when there is none or it is unknown. */
    fun of(status: ConnectionStatus, snapshot: NetworkSnapshot?, serverName: String?): SheetText {
        val named = serverName != null
        val network = networkRow(status, snapshot)
        // Signing out cannot help without a network, and would only lock the user out.
        val switchServer = status !is ConnectionStatus.NoNetwork
        val tryAgain = status !is ConnectionStatus.NoNetwork
        fun text(title: Int, titleNoName: Int, body: Int, httpStatus: Int? = null) = SheetText(
            title = if (named) title else titleNoName,
            titleTakesName = named,
            body = body,
            httpStatus = httpStatus,
            network = network,
            showTryAgain = tryAgain,
            showSwitchServer = switchServer,
        )
        return when (status) {
            ConnectionStatus.NoNetwork -> text(
                R.string.offline_sheet_network_title, R.string.offline_sheet_network_title, R.string.offline_sheet_network_body,
            ).copy(titleTakesName = false)
            is ConnectionStatus.Unreachable -> when (status.cause) {
                FailureCause.HOST_NOT_FOUND -> text(
                    R.string.offline_sheet_host_title, R.string.offline_sheet_host_title_no_server, R.string.offline_sheet_host_body,
                )
                FailureCause.TLS -> text(
                    R.string.offline_sheet_tls_title, R.string.offline_sheet_tls_title_no_server, R.string.offline_sheet_tls_body,
                )
                else -> text(
                    R.string.offline_sheet_server_title, R.string.offline_sheet_server_title_no_server, R.string.offline_sheet_server_body,
                )
            }
            is ConnectionStatus.ServerProblem -> when (val problem = status.problem) {
                is ServerProblem.GatewayError -> text(
                    R.string.offline_sheet_problem_title, R.string.offline_sheet_problem_title_no_server,
                    R.string.offline_sheet_problem_body, problem.status,
                )
                ServerProblem.NotSubsonic -> text(
                    R.string.offline_sheet_not_subsonic_title, R.string.offline_sheet_not_subsonic_title_no_server,
                    R.string.offline_sheet_not_subsonic_body,
                )
                is ServerProblem.AddressRedirects -> text(
                    R.string.offline_sheet_redirect_title, R.string.offline_sheet_redirect_title_no_server,
                    R.string.offline_sheet_redirect_body,
                // No "Try again": a read follows the redirect and would answer, so it cannot show the problem is gone.
                // The address is fixed with "Edit server", or the next confirmed write ends it.
                ).copy(bodyArgument = problem.origin, showEditServer = true, showTryAgain = false)
            }
            ConnectionStatus.SignInNeeded -> text(
                R.string.offline_sheet_sign_in_title, R.string.offline_sheet_sign_in_title_no_server, R.string.offline_sheet_sign_in_body,
            ).copy(showSignIn = true)
            // Not shown by the sheet (it closes on Online): the generic server texts.
            ConnectionStatus.Online -> text(
                R.string.offline_sheet_server_title, R.string.offline_sheet_server_title_no_server, R.string.offline_sheet_server_body,
            )
        }
    }

    /** The network row: what the device is connected through, and whether that network works. */
    @StringRes
    fun networkRow(status: ConnectionStatus, snapshot: NetworkSnapshot?): Int {
        if (status is ConnectionStatus.NoNetwork) return R.string.offline_sheet_network_none
        val transport = snapshot?.transport ?: NetworkTransport.OTHER
        return when {
            snapshot == null -> R.string.offline_sheet_network_other
            snapshot.captivePortal -> when (transport) {
                NetworkTransport.WIFI -> R.string.offline_sheet_network_wifi_portal
                NetworkTransport.CELLULAR -> R.string.offline_sheet_network_mobile_portal
                NetworkTransport.ETHERNET -> R.string.offline_sheet_network_ethernet_portal
                NetworkTransport.OTHER -> R.string.offline_sheet_network_other_portal
            }
            !snapshot.validated -> when (transport) {
                NetworkTransport.WIFI -> R.string.offline_sheet_network_wifi_no_internet
                NetworkTransport.CELLULAR -> R.string.offline_sheet_network_mobile_no_internet
                NetworkTransport.ETHERNET -> R.string.offline_sheet_network_ethernet_no_internet
                NetworkTransport.OTHER -> R.string.offline_sheet_network_other_no_internet
            }
            else -> when (transport) {
                NetworkTransport.WIFI -> R.string.offline_sheet_network_wifi
                NetworkTransport.CELLULAR -> R.string.offline_sheet_network_mobile
                NetworkTransport.ETHERNET -> R.string.offline_sheet_network_ethernet
                NetworkTransport.OTHER -> R.string.offline_sheet_network_other
            }
        }
    }

    /** The chip for [status], or null when no chip shows (online). */
    fun chip(status: ConnectionStatus): ChipText? = when (status) {
        ConnectionStatus.Online -> null
        ConnectionStatus.SignInNeeded -> ChipText(
            R.string.sign_in_chip_label, R.string.sign_in_chip_label_no_server, R.string.sign_in_chip_description,
        )
        ConnectionStatus.NoNetwork, is ConnectionStatus.Unreachable -> ChipText(
            R.string.offline_chip_label, R.string.offline_chip_label_no_server, R.string.offline_chip_description,
        )
        is ConnectionStatus.ServerProblem -> ChipText(
            R.string.problem_chip_label, R.string.problem_chip_label_no_server, R.string.problem_chip_description,
        )
    }
}
