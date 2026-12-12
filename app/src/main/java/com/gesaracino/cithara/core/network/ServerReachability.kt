package com.gesaracino.cithara.core.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Whether the active Navidrome server answered the last request that reached the network. */
enum class Reachability {
    /** Nothing is known yet for the active server. Treated as reachable. */
    UNKNOWN,

    /** The server answered (with any HTTP status). */
    REACHABLE,

    /** A connect-phase failure or a failed confirming probe (see [ServerReachabilityInterceptor]). */
    UNREACHABLE,
}

/** Sends one lightweight request to the active server. Its outcome is recorded by the interceptor. */
fun interface ServerProber {
    suspend fun probe(profile: ProbeProfile)
}

/**
 * App-wide reachability of the active server, fed by [ServerReachabilityInterceptor].
 *
 * - Every change of [state] is also reported to [reconnects], synchronously and in write order, so
 *   a quick UNREACHABLE then REACHABLE is counted even if nobody collected [state] in between.
 * - [state] resets to [Reachability.UNKNOWN] when [activeServerId] changes. The id flow is
 *   eventually consistent, so a result recorded just before the reset can be dropped; that only
 *   ever turns a state into UNKNOWN, which counts as reachable.
 * - Nothing polls the server while [state] is UNREACHABLE. It returns to REACHABLE at the next
 *   request to the active server that gets an answer: a pull-to-refresh, a screen load, the ping
 *   when the app comes to the foreground, "Try again" ([probeNow]), or the one probe that
 *   follows a network change ([recheckAfterNetworkChange]).
 * - Probe failures are swallowed: the interceptor already recorded the outcome.
 * - [lastReachedAtMillis] is when the active server last answered, in this process only. It is
 *   cleared on a server change.
 * - [condition] keeps the detail beside [state]: why the server is unreachable, a problem of an
 *   answering server, and the sign-in flag. Changes to it never reach [reconnects]; only [state]
 *   does. It is reset with [state] on a server change.
 * - [suspect] is the only way a request failure that is not connect-level evidence leads to a
 *   check: one probe, single-flight, at most one per [CONFIRM_FLOOR_MILLIS], never while the state
 *   is UNREACHABLE, and nothing is scheduled after it fails.
 */
class ServerReachability(
    private val activeServerId: StateFlow<String?>,
    private val scope: CoroutineScope,
    private val prober: ServerProber,
    private val reconnects: ReconnectCounter = ReconnectCounter(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val isDeviceConnected: () -> Boolean = { true },
    private val onSignedIn: () -> Unit = {},
    private val isSessionUnverified: () -> Boolean = { false },
) {
    private val _state = MutableStateFlow(Reachability.UNKNOWN)
    private val _condition = MutableStateFlow(ServerCondition())
    private val writeLock = Any()
    private val probeLock = Any()
    private var confirmJob: Job? = null
    private var lastConfirmAtMillis: Long? = null
    private var networkJob: Job? = null
    private var userProbeJob: Job? = null
    private var backgroundProbeJob: Job? = null

    /** The current reachability of the active server. */
    val state: StateFlow<Reachability> = _state

    /** Cause, server problem and sign-in flag of the active server. */
    val condition: StateFlow<ServerCondition> = _condition

    private val _signInCleared = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The id of the active server each time its sign-in flag goes from set to cleared. Paused
     * changes of that server resume on it (see `OutboxAuthResume`). Nothing is replayed.
     */
    val signInCleared: SharedFlow<String> = _signInCleared

    private val _gatewayCleared = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * The id of the active server each time a recorded [ServerProblem.GatewayError] is cleared by a request that
     * got a 2xx. Changes waiting for the server are delivered on it (COR-46). Nothing is replayed.
     */
    val gatewayCleared: SharedFlow<String> = _gatewayCleared

    /** When the active server last answered (wall clock), or null if it has not in this process. */
    @Volatile
    var lastReachedAtMillis: Long? = null
        private set

    @Volatile
    private var knownServerId: String? = activeServerId.value

    init {
        scope.launch {
            activeServerId.collect { id ->
                if (id != knownServerId) {
                    knownServerId = id
                    lastReachedAtMillis = null
                    synchronized(probeLock) {
                        confirmJob?.cancel()
                        confirmJob = null
                        lastConfirmAtMillis = null
                        networkJob?.cancel()
                        networkJob = null
                        userProbeJob?.cancel()
                        userProbeJob = null
                        backgroundProbeJob?.cancel()
                        backgroundProbeJob = null
                    }
                    synchronized(writeLock) {
                        _condition.value = ServerCondition()
                        set(Reachability.UNKNOWN)
                    }
                }
            }
        }
    }

    /** A request got an answer from the network. */
    fun recordReachable() {
        lastReachedAtMillis = clock()
        set(Reachability.REACHABLE)
    }

    /** The server cannot be reached, for [cause]. Evidence: a connect-phase failure or a failed probe. */
    fun recordUnreachable(cause: FailureCause = FailureCause.OTHER) {
        synchronized(writeLock) {
            _condition.update { it.copy(cause = cause) }
            set(Reachability.UNREACHABLE)
        }
    }

    /** The server answers, with [problem]. Does not change [state]. */
    fun recordServerProblem(problem: ServerProblem) {
        _condition.update { it.copy(problem = problem) }
    }

    /** Clears whatever problem is recorded: an edit of the saved address says nothing is known any more. */
    fun clearServerProblem() {
        _condition.update { it.copy(problem = null) }
    }

    /**
     * A read got a 2xx from the network: that disproves a gateway error, and only that. A redirect of a write
     * ([ServerProblem.AddressRedirects]) stays, because reads follow redirects and answer 2xx on an address that
     * still redirects every write (COR-34).
     */
    fun clearGatewayError() {
        // getAndUpdate: the emit is decided from the value that was really replaced, because a CAS retry may run the lambda twice.
        val before = _condition.getAndUpdate { if (it.problem is ServerProblem.GatewayError) it.copy(problem = null) else it }
        if (before.problem is ServerProblem.GatewayError) {
            val id = knownServerId
            if (id != null) _gatewayCleared.tryEmit(id)
        }
    }

    /** A write was confirmed on the active server: the address works for writes, so the redirect problem is over. */
    fun clearAddressRedirects() {
        _condition.update { if (it.problem is ServerProblem.AddressRedirects) it.copy(problem = null) else it }
    }

    /** The server refused the credentials. */
    fun recordSignInRefused() {
        _condition.update { it.copy(signInNeeded = true) }
    }

    /**
     * The credentials are accepted again: a successful sign-in, a ping answered `ok`, a successful
     * sync. When this clears a flag that was set, the active server's id goes out on [signInCleared].
     * [onSignedIn] runs every time (the app uses it to clear the "opened offline" flag).
     */
    fun recordSignedIn() {
        var cleared = false
        synchronized(writeLock) {
            cleared = _condition.value.signInNeeded
            if (cleared) _condition.update { it.copy(signInNeeded = false) }
        }
        val id = knownServerId
        if (cleared && id != null) _signInCleared.tryEmit(id)
        // Also when the flag was not set: an authenticated answer verifies a session opened offline.
        onSignedIn()
    }

    /**
     * A request to the active server failed in a way that does not prove it is down (read timeout,
     * reset, cut-off answer). Starts one confirming [probeNow] in this class's scope. Skipped while
     * the state is UNREACHABLE, while a confirming probe is running, and when the last one started
     * less than [CONFIRM_FLOOR_MILLIS] ago. The probe records its own outcome; a failed one
     * schedules nothing.
     */
    fun suspect() {
        if (_state.value == Reachability.UNREACHABLE) return
        synchronized(probeLock) {
            if (confirmJob?.isActive == true) return
            val now = clock()
            val last = lastConfirmAtMillis
            if (last != null && now - last in 0 until CONFIRM_FLOOR_MILLIS) return
            lastConfirmAtMillis = now
            confirmJob = scope.launch { probeNow(ProbeProfile.BACKGROUND) }
        }
    }

    /**
     * The device got a usable network, or its default network changed (called by the connectivity
     * monitor). If the server is marked UNREACHABLE, or the session was opened offline and is still
 * unverified, and the device is connected, probes it once
     * with [ProbeProfile.BACKGROUND] after [NETWORK_DEBOUNCE_MILLIS], re-checking both conditions
     * then. Single-flight: events inside the debounce start no second probe. A probe that fails
     * schedules nothing; it is the only trigger, so nothing polls.
     */
    fun recheckAfterNetworkChange() {
        if (!needsCheckAfterNetworkChange() || !isDeviceConnected()) return
        synchronized(probeLock) {
            if (networkJob?.isActive == true) return
            networkJob = scope.launch {
                delay(NETWORK_DEBOUNCE_MILLIS)
                if (needsCheckAfterNetworkChange() && isDeviceConnected()) probeNow(ProbeProfile.BACKGROUND)
            }
        }
    }

    // UNREACHABLE, or a session opened offline that no server answer has verified yet (OUX-3.11, COR-33):
    // the answer to this one probe verifies it or sets "Sign in needed".
    private fun needsCheckAfterNetworkChange(): Boolean =
        _state.value == Reachability.UNREACHABLE || isSessionUnverified()

    /**
     * Probes the active server once, now. [ProbeProfile.USER] for "Try again", where the user
     * waits. The interceptor records the outcome, so the caller reads [state] afterwards. A failure
     * is swallowed and schedules nothing.
     *
     * Single-flight: a call while a probe is in flight waits for it instead of sending another
     * ping. A BACKGROUND call joins any in-flight probe; a USER call joins an in-flight USER probe,
     * but while only a BACKGROUND probe runs it starts its own USER probe (so the user's longer wait
     * is never cut short), which later calls then join. At most one probe per profile is in flight.
     * The probe runs in this class's scope: a caller cancelled while waiting does not cancel it for
     * the others; a server change cancels it.
     */
    suspend fun probeNow(profile: ProbeProfile = ProbeProfile.BACKGROUND) {
        val job = synchronized(probeLock) {
            val user = userProbeJob?.takeIf { it.isActive }
            val background = backgroundProbeJob?.takeIf { it.isActive }
            val joinable = if (profile == ProbeProfile.USER) user else user ?: background
            joinable ?: scope.launch { runProbe(profile) }.also {
                if (profile == ProbeProfile.USER) userProbeJob = it else backgroundProbeJob = it
            }
        }
        job.join()
    }

    private suspend fun runProbe(profile: ProbeProfile) {
        try {
            prober.probe(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "probe failed: ${e.javaClass.simpleName}")
        }
    }

    /** The one place [_state] is written: the flow and the [reconnects] mirror change together. */
    private fun set(value: Reachability) {
        synchronized(writeLock) {
            if (value != Reachability.UNREACHABLE && _condition.value.cause != null) {
                _condition.update { it.copy(cause = null) }
            }
            _state.value = value
            reconnects.reachabilityChanged(value)
        }
    }

    /** Constants for [ServerReachability]. */
    companion object {
        private const val TAG = "ServerReachability"

        /** The least time between two confirming probes started by [suspect]. */
        const val CONFIRM_FLOOR_MILLIS = 30_000L

        /** How long [recheckAfterNetworkChange] waits for the network to settle before it probes. */
        const val NETWORK_DEBOUNCE_MILLIS = 1_500L
    }
}
