package com.gesaracino.cithara.core.network

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome

/**
 * Reports the sign-in evidence of library work to [ServerReachability]. The flag describes the
 * active server only, so everything about another server is ignored.
 *
 * - a sync that failed asking for a sign-in (as `RemoteError.signInRequired` says) or
 *   an outbox write that needs authentication sets the flag;
 * - a sync that fetched successfully clears it.
 *
 * The HTTP 401 source is the interceptor; the ping answer is read by [PingSignInState]; a
 * successful sign-in calls `LibraryGraph.onOutboxAuthenticated`.
 */
class SignInSignals(
    private val activeServerId: () -> String? = ActiveServer::current,
    private val reachability: () -> ServerReachability = { NetworkGraph.serverReachability },
) {
    /** The outcome of a sync pass of [key]. */
    fun onSyncOutcome(key: SyncKey, outcome: SyncOutcome) {
        if (key.serverId != activeServerId()) return
        when {
            outcome is SyncOutcome.Failed && outcome.error.signInRequired -> reachability().recordSignInRefused()
            outcome == SyncOutcome.Success -> reachability().recordSignedIn()
        }
    }

    /** An outbox write of [serverId] was classified as needing authentication. */
    fun onWriteNeedsAuthentication(serverId: String) {
        if (serverId == activeServerId()) reachability().recordSignInRefused()
    }

    /** A sign-in to [serverId] was accepted. */
    fun onSignedIn(serverId: String) {
        if (serverId == activeServerId()) reachability().recordSignedIn()
    }
}
