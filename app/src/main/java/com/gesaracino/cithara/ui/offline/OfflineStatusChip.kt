package com.gesaracino.cithara.ui.offline

import android.view.View
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.map
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.ui.fragment.OfflineChipFeed
import com.gesaracino.cithara.util.Preferences
import com.google.android.material.chip.Chip
import java.util.function.Consumer

/**
 * The connection status chip of every screen that depends on the server: the toolbar of Home,
 * Library and Downloads and the header of the album, artist and playlist pages, the album and song
 * lists, the catalogues and Search. One component, so every screen shows the same labels and
 * description, after the same debounce, and opens the same sheet.
 *
 * The status is the process-wide, already debounced `OfflineChipFeed`; the texts are
 * `OfflineStatusText.chip`. Announcements to screen readers are not made here (one chip per screen
 * would repeat them): see [OfflineStatusAnnouncer], attached once by the main activity.
 */
object OfflineStatusChip {
    /**
     * Makes [chip] follow the status: its text and description, its visibility and a tap that opens
     * the details sheet.
     *
     * @param serverName the name shown after the state word; null shows the state alone
     * @param hiddenVisibility what the chip is while online: `GONE` where the header may grow when
     *   the chip appears, `INVISIBLE` where it must not move. Not used when [inToolbar]
     * @param inToolbar the toolbar decides the chip's visibility itself (the chip takes the place of
     *   the library line, and its row must not move) and takes the taps on its whole title row, so
     *   the chip keeps its own size; elsewhere the chip gets the 48 dp touch target
     * @param onStatus called with every status the chip gets (null when hidden), after the chip is
     *   updated; the toolbar uses it to decide its line and to expand
     * @param source the debounced status to follow: the process-wide `OfflineChipFeed` (tests give their own)
     */
    @JvmStatic
    @JvmOverloads
    fun bind(
        chip: Chip,
        owner: LifecycleOwner,
        fragmentManager: FragmentManager,
        serverName: LiveData<String?>,
        hiddenVisibility: Int = View.GONE,
        inToolbar: Boolean = false,
        onStatus: Consumer<ConnectionStatus?>? = null,
        source: LiveData<ConnectionStatus?> = OfflineChipFeed.shared.chip(),
    ) {
        if (!inToolbar) chip.setEnsureMinTouchTargetSize(true)
        var status: ConnectionStatus? = null
        var name: String? = null

        fun render() {
            val text = status?.let { OfflineStatusText.chip(it) }
            if (text != null) {
                val current = name
                chip.text = if (current != null) {
                    chip.context.getString(text.label, current)
                } else {
                    chip.context.getString(text.labelNoServer)
                }
                chip.contentDescription = chip.context.getString(text.description)
            }
            if (!inToolbar) chip.visibility = if (text != null) View.VISIBLE else hiddenVisibility
        }

        chip.setOnClickListener { showDetails(fragmentManager, name) }
        serverName.observe(owner) {
            name = it
            render()
        }
        source.observe(owner) {
            status = it
            render()
            onStatus?.accept(it)
        }
    }

    /**
     * [bind] for a page header: the chip follows the fragment's view, shows the active server's
     * name, and opens the sheet on the activity's fragment manager (one sheet whichever screen
     * opened it). Call it from `onViewCreated`.
     */
    @JvmStatic
    fun bindPage(chip: Chip, fragment: Fragment) {
        bind(chip, fragment.viewLifecycleOwner, fragment.requireActivity().supportFragmentManager, activeServerName())
    }

    /** Opens the details sheet, once: there is one at a time whichever screen's chip was tapped. */
    @JvmStatic
    fun showDetails(fragmentManager: FragmentManager, serverName: String?) {
        if (fragmentManager.isStateSaved || fragmentManager.findFragmentByTag(OfflineDetailsSheet.TAG) != null) return
        OfflineDetailsSheet.newInstance(serverName).show(fragmentManager, OfflineDetailsSheet.TAG)
    }

    /** The name of the active server, null while the server table has not answered or holds no match. */
    @JvmStatic
    fun activeServerName(): LiveData<String?> = ServerRepository().liveServer.map { nameOf(it) }

    /** The name of the server whose id is stored as the active one in [servers]. */
    @JvmStatic
    fun nameOf(servers: List<Server>?): String? {
        val serverId = Preferences.getServerId()
        if (servers == null || serverId == null) return null
        return servers.firstOrNull { it.serverId == serverId }?.serverName
    }
}

/**
 * What a screen reader hears when the chip's status changes: "Offline", "Server problem", "Sign in
 * needed", and "Back online" when the chip hides after "Offline" (the app has no message bar for
 * it: the chip disappearing is the visual cue). Pure: feed it every value of
 * `OfflineChipFeed.chip()` in order.
 *
 * The first value only sets the baseline, so a screen created while offline, or recreated by a
 * rotation, says nothing; but if that baseline was "Offline", the hide that follows is spoken. A
 * change that keeps the same words (no network, then server unreachable: both "Offline") says
 * nothing: one announcement per change. "Server problem" or "Sign in needed" hiding is silent (they
 * were never offline), and so is an "Offline" that hides because the active server changed: the id
 * from [currentServer] is recorded with every shown status and compared when the chip hides.
 *
 * @param currentServer the active server id, read synchronously (exact, not the lagging flow)
 */
class OfflineStatusAnnouncer(private val currentServer: () -> String? = { ActiveServer.current() }) {
    private var started = false
    private var lastMessage = 0
    private var serverWhenShown: String? = null

    /** The string to announce for [status] (null when the chip hides), or 0 for none. */
    @StringRes
    fun onStatus(status: ConnectionStatus?): Int {
        val message = messageFor(status)
        val announce = when {
            !started -> 0
            message == lastMessage -> 0
            // The chip hiding says "Back online" only when it was "Offline", and not for a server
            // switch (the active id changes before the reachability resets, so it differs by now).
            message == 0 ->
                if (lastMessage == R.string.offline_announcement && currentServer() == serverWhenShown) {
                    R.string.back_online
                } else {
                    0
                }
            else -> message
        }
        if (message != 0) serverWhenShown = currentServer()
        started = true
        lastMessage = message
        return announce
    }

    @StringRes
    private fun messageFor(status: ConnectionStatus?): Int = when (status) {
        null, ConnectionStatus.Online -> 0
        ConnectionStatus.NoNetwork, is ConnectionStatus.Unreachable -> R.string.offline_announcement
        is ConnectionStatus.ServerProblem -> R.string.problem_announcement
        ConnectionStatus.SignInNeeded -> R.string.sign_in_announcement
    }

    companion object {
        /**
         * Announces the changes of [status] through [announce], for as long as [owner] lives. Attach
         * it once per activity, not per chip, so a screen with a chip and a toolbar says it once and
         * a new activity (rotation) starts from the current value.
         */
        @JvmStatic
        @JvmOverloads
        fun attach(
            owner: LifecycleOwner,
            status: LiveData<ConnectionStatus?>,
            currentServer: () -> String? = { ActiveServer.current() },
            announce: (Int) -> Unit,
        ) {
            val announcer = OfflineStatusAnnouncer(currentServer)
            status.observe(owner, Observer { value ->
                val message = announcer.onStatus(value)
                if (message != 0) announce(message)
            })
        }
    }
}
