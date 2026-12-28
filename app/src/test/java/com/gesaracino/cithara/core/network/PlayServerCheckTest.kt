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
 * The check before a play request: no probe without a network; one USER probe when unreachable,
 * waited for up to the grace. The probe and the waiting share one virtual clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayServerCheckTest {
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
        val check: PlayServerCheck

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
            check = PlayServerCheck(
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
    fun aProbeThatAnswersWithinTheGraceMakesTheAnswerOnline() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordReachable() }
        s.reachability.recordUnreachable()

        assertEquals(true, s.check.check())
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
        assertEquals(false, s.offlineMode.current())
    }

    @Test
    fun aProbeThatFailsWithinTheGraceAnswersOfflineAndSchedulesNothing() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordUnreachable() }
        s.reachability.recordUnreachable()

        assertEquals(false, s.check.check())
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aProbeSlowerThanTheGraceAnswersOfflineAtTheGraceAndGoesOnByItself() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()

        assertEquals(false, s.check.check())
        assertEquals(GRACE, testScheduler.currentTime)

        settle()
        assertEquals(false, s.offlineMode.current())
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aProbeThatEndsJustAfterTheGraceStillRecordsItsAnswer() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(GRACE + 1); it.recordReachable() }
        s.reachability.recordUnreachable()

        assertEquals(false, s.check.check())
        settle()

        assertEquals(Reachability.REACHABLE, s.reachability.state.value)
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aProbeSlowerThanTheGraceThatFailsLeavesTheServerUnreachable() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordUnreachable() }
        s.reachability.recordUnreachable()

        assertEquals(false, s.check.check())
        settle()

        assertEquals(Reachability.UNREACHABLE, s.reachability.state.value)
        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun twoPressesDuringOneSlowProbeShareIt() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()

        val a = async { s.check.check() }
        val b = async { s.check.check() }
        assertEquals(false, a.await())
        assertEquals(false, b.await())
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
    }

    @Test
    fun aCallerCancelledDuringTheGraceLeavesTheProbeRunning() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(1_000); it.recordReachable() }
        s.reachability.recordUnreachable()

        val press = async(start = CoroutineStart.UNDISPATCHED) { s.check.check() }
        advanceTimeBy(500)
        runCurrent()
        press.cancel()
        settle()

        assertEquals(listOf(ProbeProfile.USER), s.profiles)
        assertEquals(Reachability.REACHABLE, s.reachability.state.value)
    }

    @Test
    fun withoutADeviceNetworkNothingIsProbed() = runTest {
        val s = Setup(testScheduler, connected = false) { it.recordReachable() }
        s.reachability.recordUnreachable()

        assertEquals(false, s.check.check())
        assertEquals(emptyList<ProbeProfile>(), s.profiles)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun onlineSendsNoProbeAndAnswersAtOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { it.recordReachable() }

        assertEquals(true, s.check.check())
        assertEquals(emptyList<ProbeProfile>(), s.profiles)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun theCallbackGetsOnlineAfterAFastProbeOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(300); it.recordReachable() }
        s.reachability.recordUnreachable()
        val answers = mutableListOf<Boolean>()

        s.check.checkThen { answers += it }
        assertEquals(emptyList<Boolean>(), answers)
        settle()

        assertEquals(listOf(true), answers)
        assertEquals(1, s.profiles.size)
    }

    @Test
    fun theCallbackGetsOfflineExactlyAtTheGraceAndOnlyOnce() = runTest {
        val s = Setup(testScheduler, connected = true) { delay(4_000); it.recordReachable() }
        s.reachability.recordUnreachable()
        val answers = mutableListOf<Boolean>()

        s.check.checkThen { answers += it }
        advanceTimeBy(GRACE - 1)
        runCurrent()
        assertEquals(emptyList<Boolean>(), answers)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(false), answers)

        settle()
        assertEquals(listOf(false), answers)
        assertEquals(1, s.profiles.size)
    }

    @Test
    fun aCheckIsNeededOnlyWithANetworkAndAnUnreachableServer() = runTest {
        val online = Setup(testScheduler, connected = true) { it.recordReachable() }
        assertEquals(false, online.check.isNeeded())
        online.reachability.recordUnreachable()
        assertEquals(true, online.check.isNeeded())

        val noNetwork = Setup(testScheduler, connected = false) { it.recordReachable() }
        noNetwork.reachability.recordUnreachable()
        assertEquals(false, noNetwork.check.isNeeded())
    }

    @Test
    fun theCallbackGetsOnlineWithoutAProbeWhenNothingIsInDoubt() = runTest {
        val s = Setup(testScheduler, connected = true) { it.recordReachable() }
        val answers = mutableListOf<Boolean>()

        s.check.checkThen { answers += it }

        assertEquals(listOf(true), answers)
        assertEquals(emptyList<ProbeProfile>(), s.profiles)
    }
}
