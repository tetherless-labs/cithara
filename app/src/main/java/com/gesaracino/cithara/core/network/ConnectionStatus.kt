package com.gesaracino.cithara.core.network

/** A condition of the active server that is not "unreachable": it answers, but not well. */
sealed interface ServerProblem {
    /** A gateway answered 502, 503 or 504 instead of the server. */
    data class GatewayError(val status: Int) : ServerProblem

    /** The address answers, but not as a Subsonic server. Set by a later task. */
    data object NotSubsonic : ServerProblem

    /**
     * A write was answered with a redirect: the saved address is not the server's final one. Only
     * [origin] (`scheme://host`) is kept; never the path, the query or the full `Location`, which
     * can carry credentials.
     */
    data class AddressRedirects(val origin: String) : ServerProblem
}

/**
 * What the evidence says about the active server besides [Reachability]: why it is unreachable,
 * a problem of an answering server, and whether the server refused the sign-in. Reset with the
 * state when the active server changes.
 */
data class ServerCondition(
    /** Why the server is [Reachability.UNREACHABLE]; null in any other state. */
    val cause: FailureCause? = null,
    /** A problem of a server that answers, or null. */
    val problem: ServerProblem? = null,
    /** The server refused the credentials (HTTP 401). */
    val signInNeeded: Boolean = false,
)

/**
 * The one detail the app can give about its connection, in this precedence: [NoNetwork], then
 * [Unreachable], [SignInNeeded], [ServerProblem], else [Online]. It sits beside the offline formula
 * (`!connected || UNREACHABLE`) and never changes it: only [NoNetwork] and [Unreachable] are offline.
 */
sealed interface ConnectionStatus {
    /** Nothing wrong is known. */
    data object Online : ConnectionStatus

    /** The device has no usable network. Offline. */
    data object NoNetwork : ConnectionStatus

    /** The device has a network, but the server did not answer. Offline. */
    data class Unreachable(val cause: FailureCause) : ConnectionStatus

    /** The server answers but refuses the credentials. Not offline. */
    data object SignInNeeded : ConnectionStatus

    /** The server answers with a problem. Not offline. */
    data class ServerProblem(val problem: com.gesaracino.cithara.core.network.ServerProblem) : ConnectionStatus
}

/** Whether the status just left [ConnectionStatus.SignInNeeded] for another one (the sign-in problem is over). */
fun leftSignInNeeded(previous: ConnectionStatus, current: ConnectionStatus): Boolean =
    previous == ConnectionStatus.SignInNeeded && current != ConnectionStatus.SignInNeeded
