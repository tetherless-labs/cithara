package com.gesaracino.cithara.testutil

import com.gesaracino.cithara.util.ConnectionUtil
import java.util.concurrent.atomic.AtomicInteger

/**
 * For the tear-down of a test that starts the main screen: a screen closed before its ping answered leaves it counted
 * for the whole process, and a later test that waits for no ping to be out would wait on a clock that does not move.
 */
fun forgetOutstandingPings() {
    val pings = ConnectionUtil.javaClass.getDeclaredField("pingsInFlight").apply { isAccessible = true }.get(null) as AtomicInteger
    pings.set(0)
    ConnectionUtil.endPingDeferral()
}
