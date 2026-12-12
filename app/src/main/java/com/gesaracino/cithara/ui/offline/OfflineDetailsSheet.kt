package com.gesaracino.cithara.ui.offline

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.app.Activity
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.LiveData
import com.gesaracino.cithara.library.outbox.UnsentChanges
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.library.LibraryRuntime
import com.gesaracino.cithara.database.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.gesaracino.cithara.databinding.BottomSheetOfflineDetailsBinding
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.server.OfflineEntry
import com.gesaracino.cithara.util.Preferences
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormat

/**
 * Why the app is offline and what can be done, opened from the offline chip of the toolbar.
 *
 * - It tells the current cause (see [OfflineStatusText]): no network, the server not answering
 *   (not found, certificate, no answer), a server problem, or a refusal of the saved credentials
 *   ("Sign in again" opens the server form at the password). It follows every change of the
 *   status and of the network while open. The rule for being offline stays the one of
 *   `OfflineMode`; the sheet only explains it.
 * - It closes by itself as soon as the app is back online.
 * - "Try again" probes the server once; "Switch to another server" signs out to the server list,
 *   as the Sign out button of Settings does.
 */
@OptIn(markerClass = [UnstableApi::class])
class OfflineDetailsSheet : BottomSheetDialogFragment() {
    private var _binding: BottomSheetOfflineDetailsBinding? = null
    private val binding get() = _binding!!

    private var retry: Job? = null

    // The delivery of the waiting changes was requested for the current "Try again": it is asked for once.
    private var deliveredForTry = false

    // What the sheet shows now: null until the first status arrives.
    private var currentStatus: ConnectionStatus? = null
    private var currentSnapshot: NetworkSnapshot? = null
    private var boundStatusKind: kotlin.reflect.KClass<out ConnectionStatus>? = null
    private var libraryUpdatedAt: Long? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = BottomSheetOfflineDetailsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // Every change of the status or of the network rebinds the whole sheet, so it never keeps
        // a cause that is no longer the current one. Online closes it.
        environment.statusChanges().observe(viewLifecycleOwner) { status ->
            if (status == ConnectionStatus.Online) {
                // The probe of "Try again" got the answer that ends the problem: closing the sheet cancels the wait
                // for it, so the delivery is requested here (the code after the probe covers a problem that stays).
                if (retry?.isActive == true && !deliveredForTry) {
                    deliveredForTry = true
                    environment.deliverNow()
                }
                dismissAllowingStateLoss()
            } else {
                currentStatus = status
                bindState()
            }
        }
        environment.snapshotChanges().observe(viewLifecycleOwner) { snapshot ->
            currentSnapshot = snapshot
            bindState()
        }
        // The saved library's age, read off the main thread; shown only where "Last reached" is unknown.
        viewLifecycleOwner.lifecycleScope.launch {
            libraryUpdatedAt = try {
                environment.libraryUpdatedAtMillis()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                null
            }
            bindState()
        }

        // "Changes waiting to sync (N)": only while something waits; it opens the list.
        environment.waitingCount().observe(viewLifecycleOwner) { count ->
            val b = _binding ?: return@observe
            b.offlineWaitingChanges.isVisible = count > 0
            if (count > 0) b.offlineWaitingChanges.text = resources.getQuantityString(R.plurals.pending_changes_count, count, count)
        }
        binding.offlineWaitingChanges.setOnClickListener {
            val host = activity ?: return@setOnClickListener
            dismissAllowingStateLoss()
            environment.openPendingChanges(host)
        }
        binding.offlineTryAgain.setOnClickListener { tryAgain() }
        binding.offlineSwitchServer.setOnClickListener { switchServer() }
        binding.offlineSignIn.setOnClickListener {
            val host = activity ?: return@setOnClickListener
            dismissAllowingStateLoss()
            environment.signIn(host)
        }
        binding.offlineEditServer.setOnClickListener {
            val host = activity ?: return@setOnClickListener
            // The origin a write was redirected to goes with the form: an edit that points at it keeps the unsent changes.
            val problem = (currentStatus as? ConnectionStatus.ServerProblem)?.problem
            val redirectOrigin = (problem as? ServerProblem.AddressRedirects)?.origin
            dismissAllowingStateLoss()
            environment.editServer(host, redirectOrigin)
        }
    }

    override fun onStart() {
        super.onStart()
        // Open at full height: the actions are at the bottom, and a phone on its side has little room.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        retry = null
        boundStatusKind = null
        _binding = null
    }

    /** The switch is a sign-out: it counts what is unsent, asks, and only on confirmation leaves. */
    private fun switchServer() {
        environment.countUnsent { unsent ->
            val host = activity ?: return@countUnsent
            if (!isAdded || _binding == null) return@countUnsent
            environment.canReopenOffline { reopenable ->
                if (!isAdded || _binding == null) return@canReopenOffline
                SignOutConfirmation.show(
                    host, requireArguments().getString(ARG_SERVER_NAME), environment.status(), unsent, reopenable,
                ) {
                    dismissAllowingStateLoss()
                    environment.signOut(host)
                }
            }
        }
    }

    /** Fills the sheet from the state right now. Called on every change of the status or the network. */
    private fun bindState() {
        val b = _binding ?: return
        val status = currentStatus ?: return
        val serverName = requireArguments().getString(ARG_SERVER_NAME)
        val text = OfflineStatusText.of(status, currentSnapshot, serverName)

        // A "Try again" result belongs to the kind of status it was told for: another kind drops it.
        if (boundStatusKind != status::class) {
            boundStatusKind = status::class
            b.offlineRetryResult.visibility = View.GONE
        }

        b.offlineTitle.text = if (text.titleTakesName) getString(text.title, serverName) else getString(text.title)
        b.offlineBody.text = when {
            text.bodyArgument != null -> getString(text.body, text.bodyArgument)
            text.httpStatus != null -> getString(text.body, text.httpStatus)
            else -> getString(text.body)
        }
        b.offlineSignIn.isVisible = text.showSignIn
        b.offlineEditServer.isVisible = text.showEditServer
        b.offlineTryAgain.isVisible = text.showTryAgain
        b.offlineSwitchServer.isVisible = text.showSwitchServer

        val address = environment.serverAddress()
        b.offlineRowServer.visibility = if (address.isNullOrBlank()) View.GONE else View.VISIBLE
        b.offlineServerAddress.text = address

        b.offlineNetwork.setText(text.network)

        val lastReached = environment.lastReachedAtMillis()
        b.offlineRowLastReached.visibility = if (lastReached == null) View.GONE else View.VISIBLE
        if (lastReached != null) b.offlineLastReached.text = formatTime(lastReached)

        // After a restart the in-process "Last reached" is unknown: say how old the saved library is.
        val updated = libraryUpdatedAt
        val showUpdated = lastReached == null && updated != null
        b.offlineRowLibraryUpdated.visibility = if (showUpdated) View.VISIBLE else View.GONE
        if (showUpdated) b.offlineLibraryUpdated.text = formatTime(updated!!)
    }

    private fun formatTime(millis: Long): String =
        DateUtils.formatSameDayTime(millis, System.currentTimeMillis(), DateFormat.MEDIUM, DateFormat.SHORT).toString()

    /** One probe now. The sheet closes by itself if it worked; otherwise it says so. */
    private fun tryAgain() {
        if (retry?.isActive == true) return
        val b = _binding ?: return

        b.offlineTryAgain.isEnabled = false
        b.offlineTryAgain.setText(R.string.offline_sheet_checking)
        b.offlineRetryResult.visibility = View.GONE
        val kindAtTap = environment.status()::class
        deliveredForTry = false

        retry = viewLifecycleOwner.lifecycleScope.launch {
            // The user waits: the long profile, so a slow link can still succeed.
            environment.probe(ProbeProfile.USER)
            // A probe that got an answer (the app is not offline): what waits for a retry is made due and sent.
            if (!environment.offline() && !deliveredForTry) {
                deliveredForTry = true
                environment.deliverNow()
            }
            val after = _binding ?: return@launch
            after.offlineTryAgain.isEnabled = true
            after.offlineTryAgain.setText(R.string.offline_sheet_try_again)
            // Back online closes the sheet by itself. A probe that changed the kind of status (or a
            // network lost meanwhile) shows nothing: the rebind already shows the new state.
            val now = environment.status()
            if (now != ConnectionStatus.Online && now::class == kindAtTap) {
                after.offlineRetryResult.setText(
                    when {
                        now == ConnectionStatus.SignInNeeded -> R.string.offline_sheet_still_sign_in
                        environment.offline() -> R.string.offline_sheet_still_offline
                        else -> R.string.offline_sheet_still_problem
                    },
                )
                after.offlineRetryResult.visibility = View.VISIBLE
            }
        }
    }

    companion object {
        const val TAG = "OfflineDetailsSheet"

        /** What the sheet reads from the app. Tests replace it; production keeps the default. */
        @VisibleForTesting
        internal class Environment(
            val offline: () -> Boolean = { NetworkGraph.offlineMode.current() },
            val status: () -> ConnectionStatus = { NetworkGraph.offlineMode.currentStatus() },
            val statusChanges: () -> LiveData<ConnectionStatus> = { NetworkGraph.offlineMode.statusLiveData() },
            val snapshotChanges: () -> LiveData<NetworkSnapshot?> = { NetworkGraph.networkSnapshotLiveData() },
            val lastReachedAtMillis: () -> Long? = { NetworkGraph.serverReachability.lastReachedAtMillis },
            /** The newest successful sync of the active server's library, read off the main thread. */
            val libraryUpdatedAtMillis: suspend () -> Long? = {
                val serverId = Preferences.getServerId()
                if (serverId == null) null else withContext(Dispatchers.IO) {
                    AppDatabase.getInstance().librarySyncStateDao().newestSuccessAt(serverId)
                }
            },
            /** One probe of the server, for "Try again". */
            val probe: suspend (ProbeProfile) -> Unit = { NetworkGraph.serverReachability.probeNow(it) },
            val serverAddress: () -> String? = { Preferences.getServer() },
            val countUnsent: ((Int) -> Unit) -> Unit = { done ->
                UnsentChanges.shared.countAsync(Preferences.getServerId()) { done(it) }
            },
            /** Whether the active server could be opened offline again after a sign-out (stored password, saved library). */
            val canReopenOffline: ((Boolean) -> Unit) -> Unit = { done ->
                val password = Preferences.getPassword()
                OfflineEntry.shared.reopenableAsync(Preferences.getServerId(), !password.isNullOrEmpty()) { done(it) }
            },
            /** How many changes made on this phone wait to sync, following the active server. */
            val waitingCount: () -> LiveData<Int> = { UnsentChangesList.activeServerCountLiveData() },
            /** Opens the list of those changes. */
            val openPendingChanges: (Activity) -> Unit = { (it as? MainActivity)?.openPendingChanges() },
            val signOut: (Activity) -> Unit = { (it as? MainActivity)?.quit() },
            /** "Sign in again": the server form of the server in use, in edit mode, at the password. */
            val signIn: (Activity) -> Unit = { SignInAgain.open(it) },
            /** "Edit server": the same form, in edit mode, to fix the saved address (an address change asks to confirm there). */
            val editServer: (Activity, String?) -> Unit = { activity, redirectOrigin -> SignInAgain.openToEdit(activity, redirectOrigin) },
            /**
             * The server answered a "Try again" probe: the changes that wait for a retry are made due and sent, as after a
             * reconnect (a 502, 503, 504, 429 or redirect never takes the app offline, so no reconnect would send them).
             */
            val deliverNow: () -> Unit = { LibraryRuntime.deliverNow() },
        )

        @VisibleForTesting
        internal var environment = Environment()
        private const val ARG_SERVER_NAME = "server_name"

        @JvmStatic
        fun newInstance(serverName: String?) = OfflineDetailsSheet().apply {
            arguments = bundleOf(ARG_SERVER_NAME to serverName)
        }
    }
}
