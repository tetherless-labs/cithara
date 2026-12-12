package com.gesaracino.cithara.subsonic.protocol

/**
 * What a server's answer means, whatever carried it: one value for every answer, so a caller
 * decides on the meaning and not on the transport (HTTP status, Subsonic error code, text of the
 * message). [ApiOutcomeClassifier] makes it; each answer gives exactly one outcome.
 *
 * Nothing here keeps a URL, a request line or a credential. [Network] keeps the exception that
 * stopped the request, and only for the caller to look at its type: its message can hold the
 * server address, so it is never to be logged or saved.
 */
sealed interface ApiOutcome {
    /** The server answered and the answer is good: a Subsonic `ok`, or real media bytes. */
    data object Ok : ApiOutcome

    /** Subsonic error 70: the data is not on the server. */
    data object NotFound : ApiOutcome

    /** Subsonic error 50: this user may not do this. It says nothing about the sign-in. */
    data object NotAuthorized : ApiOutcome

    /** Subsonic error 40: wrong user name or password. */
    data object WrongCredentials : ApiOutcome

    /** Subsonic error 41 (token sign-in not supported) or 42 (the given sign-in method is not supported). */
    data class MethodRefused(val code: Int) : ApiOutcome

    /** Subsonic error 43 (several sign-in methods sent) or 44 (invalid API key). */
    data class AuthConflict(val code: Int) : ApiOutcome

    /** Subsonic error 10: a required parameter is missing. */
    data object MissingParameter : ApiOutcome

    /** Subsonic error 20 (the client is too old) or 30 (the server is too old). */
    data class VersionMismatch(val code: Int) : ApiOutcome

    /**
     * The server does not have this operation, however it says so: HTTP 501, HTTP 410 or HTTP 404
     * without a Subsonic answer (the last two not for media), or one of the error messages in [ApiOutcomeClassifier.DEFAULT_NOT_SUPPORTED]
     * (never a plain error 0).
     */
    data object NotSupported : ApiOutcome

    /** Any other Subsonic error, with the code and the message the server gave. */
    data class ServerError(val code: Int, val message: String?) : ApiOutcome

    /** An HTTP error status (4xx, 5xx, or one that is not success) that none of the other outcomes explains. */
    data class Http(val status: Int) : ApiOutcome

    /** The request got no answer (timeout, connection failure, TLS failure, cut answer). Retrying later may work. */
    data class Network(val cause: Throwable) : ApiOutcome {
        // The cause's text can hold the address or the login token: the outcome's text keeps only its type.
        override fun toString(): String = "Network(${cause.javaClass.simpleName})"
    }

    /**
     * OkHttp's own synthetic 504 for a request that may only be answered from the cache
     * (`only-if-cached`, what the offline interceptor asks for) when the cache cannot answer. The
     * server was not asked, so it says nothing about the server.
     */
    data object CacheOnly : ApiOutcome

    /** An answer that is not a usable Subsonic answer (or not media): no body, no wrapper, a failed answer with no code, text where bytes were due. */
    data object Malformed : ApiOutcome
}
