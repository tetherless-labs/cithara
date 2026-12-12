package com.gesaracino.cithara.ui.section

import com.gesaracino.cithara.core.network.ReconnectCounter
import com.gesaracino.cithara.core.network.Reachability
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectGateTest {
    @Test
    fun firesOnceWhenTheCountRises() {
        val gate = ReconnectGate(0)
        assertFalse(gate.backOnline(0))
        assertFalse(gate.backOnline(0))
        assertTrue(gate.backOnline(1))
        assertFalse(gate.backOnline(1))
    }

    @Test
    fun startingAtTheCurrentCountNeverFires() {
        val gate = ReconnectGate(7)
        assertFalse(gate.backOnline(7))
        assertFalse(gate.backOnline(7))
    }

    @Test
    fun firesAgainForTheNextReconnect() {
        val gate = ReconnectGate(0)
        assertTrue(gate.backOnline(1))
        assertTrue(gate.backOnline(2))
    }

    @Test
    fun risesThatArriveTogetherFireOnce() {
        val gate = ReconnectGate(0)
        assertTrue(gate.backOnline(3))
        assertFalse(gate.backOnline(3))
    }

    @Test
    fun aFlipThatCompletedBeforeTheFirstValueIsStillSeenOnce() {
        // The view model exists, no view observes yet; offline begins and ends in between (P7-D3).
        val counter = ReconnectCounter()
        val gate = ReconnectGate(counter.count.value)
        counter.reachabilityChanged(Reachability.UNREACHABLE)
        counter.reachabilityChanged(Reachability.REACHABLE)

        // A view is created now and observes the count: it sees the reconnect, once.
        assertTrue(gate.backOnline(counter.count.value))
        // A second view over the same view model sees nothing more.
        assertFalse(gate.backOnline(counter.count.value))
    }

    @Test
    fun aViewModelCreatedAfterTheFlipDoesNotFireForIt() {
        val counter = ReconnectCounter()
        counter.reachabilityChanged(Reachability.UNREACHABLE)
        counter.reachabilityChanged(Reachability.REACHABLE)

        val gate = ReconnectGate(counter.count.value)

        assertFalse(gate.backOnline(counter.count.value))
    }
}
