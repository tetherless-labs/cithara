package com.gesaracino.cithara.ui.server

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.section.ReconnectGate

/**
 * The state of the server list that is not in the database: the status of each server, and the
 * server a sign-in is in progress for. It is kept here so that a rotation shows the results again
 * instead of checking again.
 *
 * A server is checked when it has no result yet, or when what a check depends on was edited
 * (see [Fingerprint]); [refresh] checks all of them, and [recheck] one. A server with no password is
 * never checked: its status is [ServerStatus.PasswordNeeded]. A check that is overtaken
 * by a newer one for the same server is dropped.
 */
class ServerListViewModel(
    private val checker: ServerConnectionChecker = SystemServerConnectionChecker(),
    private val isDeviceConnected: () -> Boolean = NetworkGraph::isDeviceConnected,
    reconnectsAtStart: Long = NetworkGraph.offlineMode.currentReconnects(),
) : ViewModel() {

    private val reconnectGate = ReconnectGate(reconnectsAtStart)

    /**
     * Feed it every value of the reconnect count (`OfflineMode.reconnectsLiveData()`). When the phone is back online,
     * every server of [servers] is checked again, once, with no pull. Main thread.
     */
    fun onReconnects(reconnects: Long, servers: List<Server>) {
        if (reconnectGate.backOnline(reconnects)) refresh(servers)
    }

    private val lock = Any()
    private val state = HashMap<String, Entry>()
    private val _statuses = MutableLiveData<Map<String, ServerStatus>>(emptyMap())

    /** The status of every server that was checked, by server id. */
    val statuses: LiveData<Map<String, ServerStatus>> = _statuses

    private val _signingIn = MutableLiveData<String?>(null)

    /** The id of the server being signed in to, or null. Taps on the cards are ignored meanwhile. */
    val signingIn: LiveData<String?> = _signingIn

    /** Sets or, with null, clears the server being signed in to. Main thread, so a second tap sees it at once. */
    fun setSigningIn(serverId: String?) {
        _signingIn.value = serverId
    }

    /**
     * The server a sign-in waits for the "Nearby devices" answer for, or null. Kept here so that a
     * rotation while the system asks does not lose it.
     */
    var pendingSignIn: Server? = null

    /** What a check of a server depends on: change any of it and the result is not valid any more. */
    private data class Fingerprint(
        val address: String,
        val username: String,
        val password: String,
        val legacySignIn: Boolean,
        val customHeaders: String?,
    )

    private class Entry(val fingerprint: Fingerprint, val generation: Int, var status: ServerStatus)

    private var generation = 0

    /** Checks the servers that were not checked or were edited, and forgets the ones that are gone. */
    fun ensureChecked(servers: List<Server>) {
        val toCheck = ArrayList<Server>()
        var removed = false
        synchronized(lock) {
            val ids = servers.mapTo(HashSet()) { it.serverId }
            removed = state.keys.retainAll(ids)
            servers.filterTo(toCheck) { state[it.serverId]?.fingerprint != fingerprintOf(it) }
        }
        if (removed) publish()
        toCheck.forEach { start(it) }
    }

    /** Checks every server again (pull to refresh). */
    fun refresh(servers: List<Server>) {
        servers.forEach { start(it) }
    }

    /** Checks one server again (the "Test connection" action). */
    fun recheck(server: Server) {
        start(server)
    }

    /** Shows [status] for [server] without a check: the answer of a sign-in that was just tried. */
    fun report(server: Server, status: ServerStatus) {
        synchronized(lock) {
            state[server.serverId] = Entry(fingerprintOf(server), ++generation, status)
        }
        publish()
    }

    private fun start(server: Server) {
        val fingerprint = fingerprintOf(server)
        // No password (added from a backup): a check would send a sign-in with an empty one. Nothing is sent.
        if (ServerSignIn.needsPassword(server)) {
            synchronized(lock) {
                state[server.serverId] = Entry(fingerprint, ++generation, ServerStatus.PasswordNeeded)
            }
            publish()
            return
        }
        // No network: nothing is sent, and the server is not marked unreachable for it. The list says "You're offline".
        if (!isDeviceConnected()) {
            synchronized(lock) {
                state[server.serverId] = Entry(fingerprint, ++generation, ServerStatus.DeviceOffline)
            }
            publish()
            return
        }
        val mine: Int
        synchronized(lock) {
            mine = ++generation
            state[server.serverId] = Entry(fingerprint, mine, ServerStatus.Checking)
        }
        publish()
        checker.check(server) { status ->
            val current = synchronized(lock) {
                val entry = state[server.serverId]
                if (entry != null && entry.generation == mine) {
                    entry.status = status
                    true
                } else false
            }
            if (current) publish()
        }
    }

    private fun publish() {
        // Posted under the lock, so two snapshots cannot reach the main thread out of order.
        synchronized(lock) { _statuses.postValue(state.mapValues { it.value.status }) }
    }

    private fun fingerprintOf(server: Server) = Fingerprint(
        address = server.address,
        username = server.username,
        password = server.password,
        legacySignIn = server.isLowSecurity,
        customHeaders = server.customHeaders,
    )
}
