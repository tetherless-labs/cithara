package com.gesaracino.cithara.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * SYNC-003: `NetworkGraph.reconnects` is the count of `OfflineMode.reconnects`, readable at app start
 * without building offline mode (which, being one object per JVM, would put the connectivity monitor
 * on the first `Application`). These tests build nothing of the graph but the counter: no Application,
 * no monitor, no reachability. The global counter is only read, never written.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NetworkGraphReconnectsTest {
    @Test
    fun theGraphsReconnectsIsTheCounterTheTwoSourcesWriteTo() {
        assertSame(NetworkGraph.reconnectCounter.count, NetworkGraph.reconnects)
        assertSame("the same flow on every read", NetworkGraph.reconnects, NetworkGraph.reconnects)
    }

    @Test
    fun anOfflineModeBuiltOnACounterExposesThatCountersFlowAndSeesItsRises() {
        val counter = ReconnectCounter()
        val scope = TestScope(UnconfinedTestDispatcher())
        val connectivity = object : ConnectivityMonitor {
            override val isConnected = MutableStateFlow(true)
        }
        val mode = OfflineMode(connectivity, MutableStateFlow(Reachability.UNKNOWN), scope.backgroundScope, counter)

        // OfflineMode.reconnects and the graph's reconnects are both `counter.count` of their counter.
        assertSame(counter.count, mode.reconnects)

        // What a source writes reaches whoever collects that flow (the play flush collector collects the graph's).
        assertEquals(0L, mode.reconnects.value)
        counter.connectedChanged(false)
        counter.connectedChanged(true)
        assertEquals(1L, mode.reconnects.value)
        assertEquals(1L, counter.count.value)
    }
}
