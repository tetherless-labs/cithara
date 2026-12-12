package com.gesaracino.cithara.util

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

object ConnectionUtil {
    private val pingsInFlight = AtomicInteger(0)

    @Volatile
    private var lastPingIssuedAt = 0L

    @Volatile
    private var pingDeferredUntil = 0L

    @JvmStatic
    fun deferPing() {
        pingDeferredUntil = Long.MAX_VALUE
    }

    @JvmStatic
    fun endPingDeferral() {
        pingDeferredUntil = 0L
    }

    @JvmStatic
    fun isPingDeferred(): Boolean = pingDeferredUntil == Long.MAX_VALUE

    @JvmStatic
    fun expirePingDeferral() {
        if (pingDeferredUntil == Long.MAX_VALUE) pingDeferredUntil = SystemClock.elapsedRealtime() + pingWaitMs()
    }

    private fun pingWaitMs(): Long = Preferences.getNetworkPingTimeout() * 1000L + 1_000L

    @JvmStatic
    fun markPingIssued() {
        lastPingIssuedAt = SystemClock.elapsedRealtime()
        pingsInFlight.incrementAndGet()
    }

    @JvmStatic
    fun markPingAnswered() {
        pingsInFlight.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    @JvmStatic
    fun pingsOutstanding(): Boolean {
        return SystemClock.elapsedRealtime() < pingDeferredUntil || (pingsInFlight.get() > 0 &&
                SystemClock.elapsedRealtime() - lastPingIssuedAt < pingWaitMs())
    }

    @JvmStatic
    fun isUnderAddress(url: String?, address: String?): Boolean {
        if (url == null || address.isNullOrEmpty()) return false

        val base = address.trimEnd('/')
        if (base.isEmpty() || !url.startsWith(base)) return false

        return url.length == base.length || url[base.length] == '/'
    }
}
