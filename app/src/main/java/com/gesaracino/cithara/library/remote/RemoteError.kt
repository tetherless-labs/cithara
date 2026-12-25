package com.gesaracino.cithara.library.remote

/**
 * Classified outcome of a failed library request. Only [code] is ever persisted (as
 * `library_sync_state.last_error`); URLs and raw error messages are never stored or logged.
 */
sealed interface RemoteError {
    /** Stable code persisted in `library_sync_state.last_error`. */
    val code: String

    /** Whether trying the same request again later may succeed. */
    val retryable: Boolean

    /** Whether the server asks for a sign-in: every other request of the same kind would be refused too. */
    val signInRequired: Boolean get() = false

    /** The request failed with an `IOException` (no connection, timeout, cancelled socket). */
    data object Network : RemoteError {
        override val code: String = "NETWORK"
        override val retryable: Boolean = true
    }

    /**
     * The response was not served by the network (`raw().networkResponse == null`): an HTTP cache
     * hit or OkHttp's synthetic 504 from the offline interceptor.
     */
    data object NotNetworkFresh : RemoteError {
        override val code: String = "NOT_NETWORK_FRESH"
        override val retryable: Boolean = true
    }

    /** A non-2xx HTTP status. Retryable for 5xx and 429. */
    data class Http(val status: Int) : RemoteError {
        override val code: String get() = "HTTP_$status"
        override val retryable: Boolean get() = status in 500..599 || status == 429
        override val signInRequired: Boolean get() = status == 401
    }

    /**
     * A Subsonic-level failure (`status != ok`). The sign-in codes 40, 41, 42 and 44 map to `"AUTH"`.
     * Error 43 (several sign-in methods sent) is a client error that no sign-in cures. Error
     * 50 ("not authorised for this operation") is not a sign-in failure: the credentials are
     * accepted and only this operation is refused, so it keeps its own code `"SUBSONIC_50"` and does
     * not stop the background run. A missing code is stored as `"SUBSONIC_UNKNOWN"`. Never retryable.
     */
    data class Subsonic(val subsonicCode: Int?) : RemoteError {
        override val code: String
            get() = if (signInRequired) "AUTH" else "SUBSONIC_${subsonicCode ?: "UNKNOWN"}"
        override val retryable: Boolean get() = false
        override val signInRequired: Boolean get() = subsonicCode in AUTH_CODES

        private companion object {
            val AUTH_CODES = setOf(40, 41, 42, 44)
        }
    }

    /** Missing body or required wrapper, or a JSON error. Not retryable. */
    data object Malformed : RemoteError {
        override val code: String = "MALFORMED"
        override val retryable: Boolean = false
    }
}
