package com.gesaracino.cithara.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The step before a pull: it asks only whether the device has a network. No probe, no wait, no
 * follow-up, and a server marked unreachable does not hold the pull back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualRefreshTest {
    private class FakeConnectivity(connected: Boolean) : ConnectivityMonitor {
        override val isConnected = MutableStateFlow(connected)
    }

    private class Setup(test: TestScope, connected: Boolean) {
        val profiles = mutableListOf<ProbeProfile>()
        val reachability = ServerReachability(MutableStateFlow<String?>("a"), test.backgroundScope, { profiles += it })
        val manual = ManualRefresh(
            OfflineMode(FakeConnectivity(connected), reachability.state, test.backgroundScope),
        )
    }

    @Test
    fun aServerMarkedUnreachableDoesNotHoldAPullBackAndNothingProbesIt() = runTest {
        val s = Setup(this, connected = true)
        s.reachability.recordUnreachable()

        assertEquals(true, s.manual.prepare())
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()

        assertEquals(emptyList<ProbeProfile>(), s.profiles)
        assertEquals("the pull changes nothing by itself", Reachability.UNREACHABLE, s.reachability.state.value)
    }

    @Test
    fun withoutADeviceNetworkThePullEndsAtOnce() = runTest {
        val s = Setup(this, connected = false)

        assertEquals(false, s.manual.prepare())
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(emptyList<ProbeProfile>(), s.profiles)
    }
}
