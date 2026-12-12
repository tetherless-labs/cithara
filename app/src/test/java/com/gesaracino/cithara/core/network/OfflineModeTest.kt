package com.gesaracino.cithara.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OfflineModeTest {
    /** Like the real monitor: every write also goes to the reconnect counter. */
    private class FakeConnectivity(connected: Boolean, private val counter: ReconnectCounter? = null) : ConnectivityMonitor {
        override val isConnected = MutableStateFlow(connected)

        fun set(value: Boolean) {
            isConnected.value = value
            counter?.connectedChanged(value)
        }
    }

    private fun mode(connected: Boolean, r: Reachability): Triple<OfflineMode, FakeConnectivity, MutableStateFlow<Reachability>> {
        val c = FakeConnectivity(connected)
        val reach = MutableStateFlow(r)
        val scope = TestScope(UnconfinedTestDispatcher())
        return Triple(OfflineMode(c, reach as StateFlow<Reachability>, scope.backgroundScope), c, reach)
    }

    @Test
    fun combinations() {
        val table = listOf(
            Triple(true, Reachability.UNKNOWN, false),
            Triple(true, Reachability.REACHABLE, false),
            Triple(true, Reachability.UNREACHABLE, true),
            Triple(false, Reachability.UNKNOWN, true),
            Triple(false, Reachability.REACHABLE, true),
            Triple(false, Reachability.UNREACHABLE, true),
        )
        for ((connected, r, expected) in table) {
            val (m, _, _) = mode(connected, r)
            assertEquals("$connected $r current", expected, m.current())
            assertEquals("$connected $r flow", expected, m.isOffline.value)
        }
    }

    @Test
    fun followsChanges() {
        val (m, c, r) = mode(true, Reachability.UNKNOWN)
        assertEquals(false, m.isOffline.value)
        r.value = Reachability.UNREACHABLE
        assertEquals(true, m.isOffline.value)
        r.value = Reachability.REACHABLE
        assertEquals(false, m.isOffline.value)
        c.isConnected.value = false
        assertEquals(true, m.isOffline.value)
        assertEquals(true, m.current())
    }

    // ------------------------------------------------------------------------- reconnect count (P7-D3)

    private fun counting(connected: Boolean = true): Triple<OfflineMode, FakeConnectivity, ServerReachability> {
        val counter = ReconnectCounter()
        val c = FakeConnectivity(connected, counter)
        if (!connected) counter.connectedChanged(false)
        val scope = TestScope(UnconfinedTestDispatcher())
        val reach = ServerReachability(
            MutableStateFlow<String?>("a"), scope.backgroundScope, { }, reconnects = counter,
        )
        return Triple(OfflineMode(c, reach.state, scope.backgroundScope, counter), c, reach)
    }

    @Test
    fun aFastUnreachableThenReachableFlipRaisesTheCountOnce() {
        val (m, _, reach) = counting()

        reach.recordUnreachable()
        reach.recordReachable()

        assertEquals(1L, m.reconnects.value)
        assertEquals(1L, m.currentReconnects())
        assertEquals(false, m.current())
    }

    @Test
    fun aFastDisconnectedThenConnectedFlipRaisesTheCountOnce() {
        val (m, c, _) = counting()

        c.set(false)
        c.set(true)

        assertEquals(1L, m.reconnects.value)
    }

    @Test
    fun theCountIgnoresTheFirstValueOnlineToOnlineAndStillOffline() {
        val (m, c, reach) = counting(connected = false)
        assertEquals("first value, offline", 0L, m.reconnects.value)

        reach.recordUnreachable() // still offline
        reach.recordReachable() // still offline: not connected
        assertEquals(0L, m.reconnects.value)

        c.set(true) // offline to online
        assertEquals(1L, m.reconnects.value)

        reach.recordReachable() // online to online
        c.set(true)
        assertEquals(1L, m.reconnects.value)
    }

    @Test
    fun bothSourcesOfflineEndsOnlyWhenBothAreBackOnline() {
        val (m, c, reach) = counting()

        reach.recordUnreachable()
        c.set(false)
        reach.recordReachable() // the device is still offline
        assertEquals(0L, m.reconnects.value)

        c.set(true)
        assertEquals(1L, m.reconnects.value)
    }

    @Test
    fun theOfflineValueItselfStillConflatesWhileTheCountDoesNot() {
        // The reason for the count: a collector that only runs later sees no transition at all.
        val counter = ReconnectCounter()
        val c = FakeConnectivity(true, counter)
        val scope = TestScope(StandardTestDispatcher())
        val reach = ServerReachability(MutableStateFlow<String?>("a"), scope.backgroundScope, { }, reconnects = counter)
        val m = OfflineMode(c, reach.state, scope.backgroundScope, counter)
        scope.runCurrent()

        reach.recordUnreachable()
        reach.recordReachable()
        scope.runCurrent()

        assertEquals(false, m.isOffline.value)
        assertEquals(1L, m.reconnects.value)
    }

    // ------------------------------------------------------------------------- status (OUX-1.01)

    private val gateway = ServerProblem.GatewayError(503)

    @Test
    fun statusPrecedenceTable() {
        val refused = FailureCause.CONNECT_REFUSED
        class Case(
            val connected: Boolean,
            val r: Reachability,
            val c: ServerCondition,
            val status: ConnectionStatus,
            val offline: Boolean,
        )
        val table = listOf(
            // NoNetwork first, whatever else is known.
            Case(false, Reachability.UNREACHABLE, ServerCondition(refused, gateway, true), ConnectionStatus.NoNetwork, true),
            Case(false, Reachability.REACHABLE, ServerCondition(null, gateway, true), ConnectionStatus.NoNetwork, true),
            // then Unreachable with its cause (OTHER when none was kept)
            Case(true, Reachability.UNREACHABLE, ServerCondition(refused, gateway, true), ConnectionStatus.Unreachable(refused), true),
            Case(true, Reachability.UNREACHABLE, ServerCondition(), ConnectionStatus.Unreachable(FailureCause.OTHER), true),
            // then SignInNeeded, then ServerProblem, else Online: none of them offline
            Case(true, Reachability.REACHABLE, ServerCondition(null, gateway, true), ConnectionStatus.SignInNeeded, false),
            Case(true, Reachability.REACHABLE, ServerCondition(null, gateway, false), ConnectionStatus.ServerProblem(gateway), false),
            Case(true, Reachability.UNKNOWN, ServerCondition(null, null, true), ConnectionStatus.SignInNeeded, false),
            Case(true, Reachability.REACHABLE, ServerCondition(), ConnectionStatus.Online, false),
            Case(true, Reachability.UNKNOWN, ServerCondition(), ConnectionStatus.Online, false),
        )
        for (case in table) {
            val scope = TestScope(UnconfinedTestDispatcher())
            val m = OfflineMode(
                FakeConnectivity(case.connected), MutableStateFlow(case.r), scope.backgroundScope,
                condition = MutableStateFlow(case.c),
            )
            val label = "${case.connected} ${case.r} ${case.c}"
            assertEquals(label, case.status, m.currentStatus())
            assertEquals(label, case.status, m.status.value)
            assertEquals(label, case.offline, m.current())
        }
    }

    @Test
    fun statusFollowsTheSources() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val c = FakeConnectivity(true)
        val reach = ServerReachability(MutableStateFlow<String?>("a"), scope.backgroundScope, { })
        val m = OfflineMode(c, reach.state, scope.backgroundScope, condition = reach.condition)
        assertEquals(ConnectionStatus.Online, m.status.value)

        reach.recordServerProblem(gateway)
        assertEquals(ConnectionStatus.ServerProblem(gateway), m.status.value)
        assertEquals(false, m.current())

        reach.recordUnreachable(FailureCause.TLS)
        assertEquals(ConnectionStatus.Unreachable(FailureCause.TLS), m.status.value)

        reach.recordReachable()
        reach.clearServerProblem()
        assertEquals(ConnectionStatus.Online, m.status.value)
        c.isConnected.value = false
        assertEquals(ConnectionStatus.NoNetwork, m.status.value)
    }
}
