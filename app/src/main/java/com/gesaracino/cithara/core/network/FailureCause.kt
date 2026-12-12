package com.gesaracino.cithara.core.network

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

/**
 * Why a request to the server failed, as far as the exception says. Pure: no Android, no message
 * of an exception is kept (they can hold the server address or a token).
 *
 * The connect-phase causes ([isConnectPhase]) are evidence that the server cannot be reached: no
 * connection was made. The others do not prove it (one endpoint can stall while the rest answers),
 * so they only start one confirming probe, see [ServerReachabilityInterceptor].
 */
enum class FailureCause(val isConnectPhase: Boolean) {
    /** The host refused the connection (or the connect failed in another way). */
    CONNECT_REFUSED(true),

    /** The host name did not resolve. */
    HOST_NOT_FOUND(true),

    /** No route to the host or the network. */
    NO_ROUTE(true),

    /** The connect did not finish in time. */
    CONNECT_TIMEOUT(true),

    /** The TLS handshake or the certificate check failed. */
    TLS(true),

    /** A failure after the connection was made: read timeout, reset, cut-off answer, call timeout. */
    MID_EXCHANGE(false),

    /** The call was cancelled by the caller. Says nothing about the server. */
    CANCELLED(false),

    /** Another failure. */
    OTHER(false),

    /** A probe that got no answer in time (its call timeout expired, or it failed mid-exchange). */
    NO_ANSWER(false),
    ;

    /** Constants and the cause walk of [FailureCause]. */
    companion object {
        private const val MAX_DEPTH = 8

        /** The [FailureCause] of [error]. Wrapped causes (Media3's, Retrofit's) are followed. */
        @JvmStatic
        fun of(error: Throwable): FailureCause {
            val cause = rootNetworkCause(error) ?: return OTHER
            return when (cause) {
                is SocketTimeoutException ->
                    if (cause.message.orEmpty().contains("connect", ignoreCase = true)) CONNECT_TIMEOUT else MID_EXCHANGE
                is InterruptedIOException -> if (cause.message == "timeout") MID_EXCHANGE else CANCELLED
                is UnknownHostException -> HOST_NOT_FOUND
                is NoRouteToHostException -> NO_ROUTE
                is ConnectException -> connectCause(cause)
                is SSLException -> if (isMidExchangeIoFailure(cause)) MID_EXCHANGE else TLS
                is SocketException -> MID_EXCHANGE
                is EOFException, is ProtocolException -> MID_EXCHANGE
                is IOException -> if (cause.message == "Canceled") CANCELLED else OTHER
                else -> OTHER
            }
        }

        /**
         * True when [error] is a call timeout: OkHttp reports it as a cancelled call with
         * `InterruptedIOException("timeout")`, which is not a socket timeout and not a user cancel.
         */
        @JvmStatic
        fun isCallTimeout(error: Throwable): Boolean {
            // Not the root: OkHttp closes the socket on expiry, so the timeout can wrap a "Socket closed".
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < MAX_DEPTH) {
                if (current is InterruptedIOException && current !is SocketTimeoutException && current.message == "timeout") {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }

        /**
         * The network failure inside [error]: the first connect, timeout, host or TLS failure down
         * the cause chain, else the last `IOException`, else null. Shared with
         * `ServerErrors.noAnswer`, whose text follows it.
         */
        @JvmStatic
        fun rootNetworkCause(error: Throwable): Throwable? {
            var current: Throwable? = error
            var depth = 0
            var lastIo: Throwable? = null
            while (current != null && depth < MAX_DEPTH) {
                if (current is SocketTimeoutException || current is UnknownHostException || current is ConnectException
                    || current is NoRouteToHostException || current is SSLException
                ) return current
                if (current is IOException) lastIo = current
                current = current.cause
                depth++
            }
            return lastIo
        }

        private val IO_FAILURE_MARKERS = listOf(
            "i/o error during system call", "connection reset", "broken pipe", "connection abort", "connection closed by peer",
        )

        /**
         * True for a plain `SSLException` that carries an I/O failure of the connection in the middle of
         * the exchange (Conscrypt reports a reset or abort that way). Every other `SSLException` is a TLS
         * failure: handshake, peer-verification, protocol, certificate, or a plain one such as "Unable to
         * parse TLS packet header" or a client certificate refused after a TLS 1.3 handshake.
         */
        private fun isMidExchangeIoFailure(e: SSLException): Boolean {
            if (e is SSLHandshakeException || e is SSLPeerUnverifiedException || e is SSLProtocolException) return false
            val message = e.message.orEmpty().lowercase()
            var io = IO_FAILURE_MARKERS.any { it in message }
            var current: Throwable? = e
            var depth = 0
            while (current != null && depth < MAX_DEPTH) {
                if (current is CertificateException) return false
                if (current is SocketException || current is EOFException) io = true
                current = current.cause
                depth++
            }
            return io
        }

        private fun connectCause(e: ConnectException): FailureCause {
            val messages = generateSequence<Throwable>(e) { it.cause }.take(6).joinToString(" ") { it.message.orEmpty() }
            return when {
                "ECONNREFUSED" in messages || "refused" in messages.lowercase() -> CONNECT_REFUSED
                "EHOSTUNREACH" in messages || "No route to host" in messages -> NO_ROUTE
                "ENETUNREACH" in messages || "Network is unreachable" in messages -> NO_ROUTE
                "ETIMEDOUT" in messages || "timed out" in messages.lowercase() -> CONNECT_TIMEOUT
                else -> CONNECT_REFUSED
            }
        }
    }
}
