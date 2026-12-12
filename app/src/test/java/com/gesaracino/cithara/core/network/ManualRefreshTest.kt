package com.gesaracino.cithara.core.network

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The step before a user-forced refresh: no probe without a network; one USER probe when
 * unreachable, waited for up to the grace. The probe and the waiting share one virtual clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualRefreshTest {
    private class FakeConnectivity(connected: Boolean) : ConnectivityMonitor {
        override val isConnected = MutableStateFlow(connected)
    }

    private class Setup(
        scheduler: TestCoroutineScheduler,
        connected: Boolean,
        answer: suspend (ServerReachability) -> Unit,
    ) {
        val dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(scheduler)
        val scope = TestScope(dispatcher)
        val connectivity = FakeConnectivity(connected)
        val profiles = mutableListOf<ProbeProfile>()
        private lateinit var reachabilityRef: ServerReachability
        val reachability: ServerReachability by lazy { reachabilityRef }
        val offlineMode: OfflineMode
        val manual: ManualRefresh

        init {
            reachabilityRef = ServerReachability(
                MutableStateFlow<String?>("a"),
                scope.backgroundScope,
                { profile ->
                    profiles += profile
                    answer(reachabilityRef)
                },
            )
            offlineMode = OfflineMode(connectivity, reachabilityRef.state, scope.backgroundScope)
            manual = ManualRefresh(
                offlineMode, reachabilityRef, scope.backgroundScope,
                object : DispatcherProvider {
                    override val main = dispatcher
                    override val default = dispatcher
                    override val io = dispatcher
                },
                GRACE,
            )
        }
    }

    private companion object {
        const val GRACE = 1_500L
    }

    // advanceUntilIdle ignores background tasks, and the probe runs in a background scope.
    private fun TestScope.settle() {
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
    }

    @Test
    fun aProbeThatAnswersWithinTheGraceMakesThePullOnlineWithoutABackOnlineCall() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(true, s.manual.prepare { backOnline++ })
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
        assertEquals(0, backOnline)
        assertEquals(false, s.offlineMode.current())
    }

    @Test
    fun aProbeThatFailsWithinTheGraceAnswersOfflineAndSchedulesNothing() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordUnreachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(false, s.manual.prepare { backOnline++ })
        settle()

        assertEquals(0, backOnline)
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aProbeSlowerThanTheGraceAnswersOfflineThenCallsBackOnlineOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(false, s.manual.prepare { backOnline++ })
        assertEquals(GRACE, testScheduler.currentTime)
        assertEquals(0, backOnline)

        settle()
        assertEquals(1, backOnline)
        assertEquals(false, s.offlineMode.current())
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aProbeThatEndsJustAfterTheGraceStillCallsBackOnline() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(GRACE + 1); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(false, s.manual.prepare { backOnline++ })
        settle()

        assertEquals(1, backOnline)
    }

    @Test
    fun aProbeSlowerThanTheGraceThatFailsCallsNothing() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordUnreachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(false, s.manual.prepare { backOnline++ })
        settle()

        assertEquals(0, backOnline)
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun twoPullsDuringOneSlowProbeShareItAndBothAreToldOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        var first = 0
        var second = 0

        val a = async { s.manual.prepare { first++ } }
        val b = async { s.manual.prepare { second++ } }
        assertEquals(false, a.await())
        assertEquals(false, b.await())
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
        assertEquals(1, first)
        assertEquals(1, second)
    }

    @Test
    fun aCallerCancelledDuringTheGraceLeavesTheProbeRunningAndCallsNothing() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(1_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        val pull = async(start = CoroutineStart.UNDISPATCHED) { s.manual.prepare { backOnline++ } }
        advanceTimeBy(500)
        runCurrent()
        pull.cancel()
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
        assertEquals(Reachability.REACHABLE, s.reachability.state.value)
        assertEquals(0, backOnline)
    }

    @Test
    fun withoutADeviceNetworkNothingIsProbed() = runTest {
        val s = Setup(testScheduler, connected = false) { it.recordReachable() }
        s.reachability.recordUnreachable()

        assertEquals(false, s.manual.prepare())
        assertEquals(emptyList<ProbeProfile>(), s.profiles)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun onlineSendsNoProbeAndAnswersAtOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { it.recordReachable() }

        assertEquals(true, s.manual.prepare())
        assertEquals(emptyList<ProbeProfile>(), s.profiles)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun theJavaBridgeAnswersOnlineAfterAFastProbeWithoutABackOnlineCall() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordReachable() }
        s.reachability.recordUnreachable()
        val answers = mutableListOf<Boolean>()
        var backOnline = 0

        s.manual.prepareThen({ answers += it }, { backOnline++ })
        assertEquals(emptyList<Boolean>(), answers)
        settle()

        assertEquals(listOf(true), answers)
        assertEquals(0, backOnline)
        assertEquals(1, s.profiles.size)
    }

    @Test
    fun theJavaBridgeAnswersOfflineAfterTheGraceAndCallsBackWhenASlowProbeBringsTheAppOnline() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        val answers = mutableListOf<Boolean>()
        var backOnline = 0

        s.manual.prepareThen({ answers += it }, { backOnline++ })
        advanceTimeBy(GRACE + 1)
        runCurrent()

        assertEquals(listOf(false), answers)
        assertEquals(0, backOnline)
        settle()
        assertEquals(1, backOnline)
        assertEquals(1, s.profiles.size)
    }

    @Test
    fun aProbeSlowerThanTheCallersWaitAnswersOfflineAtThatWaitThenCallsBackOnlineOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(false, s.manual.prepare(2_650L) { backOnline++ })
        assertEquals(2_650L, testScheduler.currentTime)
        assertEquals(0, backOnline)

        settle()
        assertEquals(1, backOnline)
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aProbeFasterThanTheCallersWaitEndsTheWaitEarly() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(true, s.manual.prepare(2_650L) { backOnline++ })
        assertEquals(300L, testScheduler.currentTime)
        settle()
        assertEquals(0, backOnline)
    }

    @Test
    fun aNegativeCallerWaitCountsAsZero() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordReachable() }
        s.reachability.recordUnreachable()
        var backOnline = 0

        assertEquals(false, s.manual.prepare(-5L) { backOnline++ })
        assertEquals(0L, testScheduler.currentTime)
        settle()
        assertEquals(1, backOnline)
    }

    @Test
    fun theJavaBridgeUsesTheCallersWaitForThisCallOnly() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        val answers = mutableListOf<Boolean>()

        s.manual.prepareThen({ answers += it }, null, 2_650L)
        advanceTimeBy(2_649)
        runCurrent()
        assertEquals(emptyList<Boolean>(), answers)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(false), answers)
    }

    @Test
    fun willProbeFirstIsTrueOnlyWithANetworkAndAnUnreachableServer() = runTest {
        val online = Setup(testScheduler, connected = true) { it.recordReachable() }
        assertEquals(false, online.manual.willProbeFirst())
        online.reachability.recordUnreachable()
        assertEquals(true, online.manual.willProbeFirst())

        val noNetwork = Setup(testScheduler, connected = false) { it.recordReachable() }
        noNetwork.reachability.recordUnreachable()
        assertEquals(false, noNetwork.manual.willProbeFirst())
    }

    @Test
    fun theJavaBridgeAcceptsNoCallback() = runTest {
        val s = Setup(testScheduler, connected = true) { it.recordReachable() }
        val answers = mutableListOf<Boolean>()

        s.manual.prepareThen({ answers += it }, null)

        assertEquals(listOf(true), answers)
    }

    @Test
    fun theJavaBridgeAcceptsNoCallbackWhenTheServerIsUnreachable() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        val answers = mutableListOf<Boolean>()

        s.manual.prepareThen({ answers += it }, null)
        settle()

        assertEquals(listOf(false), answers)
    }
}
