package com.gesaracino.cithara.core.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * How long a reachability probe waits for the server.
 *
 * - [BACKGROUND]: the ping the app sends by itself (foreground return, network return, the
 *   confirming probe): `min(2t, 10)` seconds, where `t` is the ping-timeout setting.
 * - [USER]: a probe the user is waiting for ("Try again", the probe before a manual pull): 12 s, so
 *   a slow link can still succeed.
 */
enum class ProbeProfile {
    BACKGROUND,
    USER,
    ;

    /** The connect and read timeout of a probe with this profile, in milliseconds. */
    fun timeoutMillis(settingSeconds: Int): Long = when (this) {
        // Long maths: a huge setting must not overflow into a negative timeout (okio throws on one).
        BACKGROUND -> minOf(settingSeconds.toLong() * 2, BACKGROUND_PUBLIC_CAP_SECONDS.toLong()).coerceAtLeast(0L) * 1_000L
        USER -> USER_SECONDS * 1_000L
    }

    /** Constants for [ProbeProfile]. */
    companion object {
        /** The `USER` timeout, in seconds. */
        const val USER_SECONDS = 12

        /** The most a `BACKGROUND` probe waits, in seconds. */
        const val BACKGROUND_PUBLIC_CAP_SECONDS = 10

        /**
         * The call timeout of a probe: only an outer bound above connect plus read, so the connect
         * and read timeouts (which the interceptor records) are what ends a probe.
         */
        fun outerBoundMillis(timeoutMillis: Long): Long = timeoutMillis * 2 + 1_000L
    }
}

/**
 * Tag on a request that sets its own connect and read timeout, in milliseconds (see
 * [ProbeTimeoutInterceptor]).
 */
class ProbeDeadline(val millis: Long)

/** Applies the [ProbeDeadline] of a request, if it has one, as this request's connect and read timeout. */
class ProbeTimeoutInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val deadline = chain.request().tag(ProbeDeadline::class.java) ?: return chain.proceed(chain.request())
        val ms = deadline.millis.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        return chain
            .withConnectTimeout(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
            .withReadTimeout(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
            .proceed(chain.request())
    }
}
