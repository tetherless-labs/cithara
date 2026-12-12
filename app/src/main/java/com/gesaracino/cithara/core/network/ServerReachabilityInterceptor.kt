package com.gesaracino.cithara.core.network

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Tag on a request that is a reachability probe (the ping). Its own failure is evidence: a probe
 * that gets no answer in time records the server as unreachable, even when the call timeout that
 * stopped it is reported as a cancelled call. Put it on a request with `Request.Builder.tag` or a
 * Retrofit `@Tag` parameter.
 */
object ReachabilityProbe

/**
 * Application interceptor that records the outcome of each Subsonic request in [reachability].
 *
 * Evidence rules (only for requests whose URL passes [isActiveServerUrl]):
 * - a response with a `networkResponse` (any HTTP status) means the server answered: reachable.
 *   502, 503 and 504 also set the server problem `GatewayError(status)`, a 2xx clears a gateway error
 *   (and no other problem: reads follow redirects, so a 2xx does not disprove the redirect of a
 *   write), and 401 sets the sign-in flag;
 * - a cache-only response (no `networkResponse`, including the synthetic 504 of the offline
 *   interceptor) changes nothing;
 * - a connect-phase failure (see [FailureCause.isConnectPhase]) records UNREACHABLE with its cause;
 * - any other failure (read timeout, reset, cut-off answer, call timeout) proves nothing about the
 *   server, because one endpoint can stall while the rest answers: it only calls
 *   [ServerReachability.suspect], which runs one confirming probe;
 * - a failure of a [ReachabilityProbe] request records UNREACHABLE (cause NO_ANSWER when it was not
 *   a connect failure), including a probe whose call timeout expired;
 * - a failure of a request that started, or ended, while [isDeviceConnected] is false records
 *   nothing: the phone had no network, which says nothing about the server;
 * - a cancelled call records nothing, unless it is the call timeout expiring;
 *
 * The exception is rethrown unchanged and the response body is never touched.
 */
class ServerReachabilityInterceptor(
    private val reachability: ServerReachability,
    private val isActiveServerUrl: (HttpUrl) -> Boolean,
    private val isDeviceConnected: () -> Boolean,
    private val nanoClock: () -> Long = System::nanoTime,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val connectedAtStart = isDeviceConnected()
        val startNanos = nanoClock()
        val response = try {
            chain.proceed(request)
        } catch (e: IOException) {
            if (isActiveServerUrl(request.url)) {
                val call = chain.call()
                val cancelled = call.isCanceled()
                val timedOut = FailureCause.isCallTimeout(e) || (cancelled && callTimeoutExpired(call.timeout().timeoutNanos(), nanoClock() - startNanos))
                recordFailure(e, cancelled, timedOut, request.tag(ReachabilityProbe::class.java) != null, connectedAtStart)
            }
            throw e
        }
        if (response.networkResponse != null && isActiveServerUrl(request.url)) {
            reachability.recordReachable()
            when (val code = response.code) {
                502, 503, 504 -> reachability.recordServerProblem(ServerProblem.GatewayError(code))
                401 -> reachability.recordSignInRefused()
                in 200..299 -> reachability.clearGatewayError()
            }
        }
        return response
    }

    /**
     * Inside the chain the expiry of the call timeout is only a cancel (a `Socket closed` failure):
     * OkHttp turns it into `InterruptedIOException("timeout")` after the interceptors. It is told
     * apart from a user cancel by the clock: the call has run for its whole timeout. The deadline
     * starts a little before this interceptor does, hence the slack.
     */
    private fun callTimeoutExpired(timeoutNanos: Long, elapsedNanos: Long): Boolean =
        timeoutNanos > 0 && elapsedNanos >= timeoutNanos - EXPIRY_SLACK_NANOS

    private fun recordFailure(error: IOException, cancelled: Boolean, timedOut: Boolean, probe: Boolean, connectedAtStart: Boolean) {
        if (!connectedAtStart || !isDeviceConnected()) return
        if (cancelled && !timedOut) return
        var cause = FailureCause.of(error)
        // The cancel that the expiry causes can read "Canceled": it is still a mid-exchange failure.
        if (timedOut && (cause == FailureCause.CANCELLED || cause == FailureCause.OTHER)) cause = FailureCause.MID_EXCHANGE
        if (cause == FailureCause.CANCELLED) return
        when {
            cause.isConnectPhase -> reachability.recordUnreachable(cause)
            probe -> reachability.recordUnreachable(if (cause == FailureCause.OTHER) cause else FailureCause.NO_ANSWER)
            else -> reachability.suspect()
        }
    }

    private companion object {
        const val EXPIRY_SLACK_NANOS = 50_000_000L
    }
}
