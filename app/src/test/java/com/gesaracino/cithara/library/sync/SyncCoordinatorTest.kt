package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.library.remote.RemoteError
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoordinatorTest {
    private val keyA1 = SyncKey("A", SyncResource.ALBUM_CATALOGUE, "all")
    private val keyA2 = SyncKey("A", SyncResource.ALBUM_LIST, "all")
    private val keyB = SyncKey("B", SyncResource.ALBUM_CATALOGUE, "all")

    private var coordinatorScope: CoroutineScope? = null

    @After
    fun tearDown() {
        coordinatorScope?.cancel()
    }

    /** The coordinator's own scope, sharing the test scheduler so virtual time controls it. */
    private fun TestScope.newCoordinator(): SyncCoordinator {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        coordinatorScope = scope
        return SyncCoordinator(scope)
    }

    @Test
    fun tenConcurrentCallsRunTheBlockOnce() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()

        val results = (1..10).map {
            async {
                coordinator.run(keyA1) {
                    runs.incrementAndGet()
                    gate.await()
                    SyncOutcome.Success
                }
            }
        }
        runCurrent()
        assertEquals(setOf(keyA1), coordinator.running.value)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, runs.get())
        assertEquals(List(10) { SyncOutcome.Success }, results.map { it.await() })
    }

    @Test
    fun secondCallGetsTheOutcomeOfTheFirstBlock() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val first = async { coordinator.run(keyA1) { gate.await(); SyncOutcome.Skipped("first") } }
        runCurrent()
        val second = async { coordinator.run(keyA1) { SyncOutcome.Skipped("second") } }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("first"), first.await())
        assertEquals(SyncOutcome.Skipped("first"), second.await())
    }

    @Test
    fun twoKeysRunConcurrently() = runTest {
        val coordinator = newCoordinator()
        val startedA = CompletableDeferred<Unit>()
        val startedB = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val a = async { coordinator.run(keyA1) { startedA.complete(Unit); startedB.await(); release.await(); SyncOutcome.Success } }
        val b = async { coordinator.run(keyB) { startedB.complete(Unit); startedA.await(); release.await(); SyncOutcome.Success } }
        runCurrent()

        // Each block only proceeds once the other has started, so both are in flight together.
        assertTrue(startedA.isCompleted && startedB.isCompleted)
        assertEquals(setOf(keyA1, keyB), coordinator.running.value)
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, a.await())
        assertEquals(SyncOutcome.Success, b.await())
    }

    @Test
    fun runningReflectsActiveKeysAndClearsAfterCompletion() = runTest {
        val coordinator = newCoordinator()
        assertEquals(emptySet<SyncKey>(), coordinator.running.value)
        val gate = CompletableDeferred<Unit>()

        val a = async { coordinator.run(keyA1) { gate.await(); SyncOutcome.Success } }
        val b = async { coordinator.run(keyB) { gate.await(); SyncOutcome.Failed(RemoteError.Network) } }
        runCurrent()
        assertEquals(setOf(keyA1, keyB), coordinator.running.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, a.await())
        assertEquals(SyncOutcome.Failed(RemoteError.Network), b.await())
        assertEquals(emptySet<SyncKey>(), coordinator.running.value)
    }

    @Test
    fun aKeyCanRunAgainAfterItCompleted() = runTest {
        val coordinator = newCoordinator()
        val runs = AtomicInteger()
        repeat(2) { coordinator.run(keyA1) { runs.incrementAndGet(); SyncOutcome.Success } }
        assertEquals(2, runs.get())
    }

    @Test
    fun cancellingOneAwaitingCallerDoesNotCancelTheJobForOthers() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        var jobCancelled = false

        val first = launch {
            coordinator.run(keyA1) {
                try {
                    gate.await()
                    SyncOutcome.Success
                } catch (e: kotlinx.coroutines.CancellationException) {
                    jobCancelled = true
                    throw e
                }
            }
        }
        val second = async { coordinator.run(keyA1) { SyncOutcome.Skipped("unused") } }
        runCurrent()

        first.cancel()
        runCurrent()
        assertTrue(first.isCancelled)
        assertFalse(jobCancelled)
        assertEquals(setOf(keyA1), coordinator.running.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, second.await())
        assertFalse(jobCancelled)
    }

    @Test
    fun cancelServerCancelsOnlyThatServersJobsAndJoinsThem() = runTest {
        val coordinator = newCoordinator()
        val finished = mutableListOf<String>()
        val gateB = CompletableDeferred<Unit>()

        suspend fun cancellableJob(name: String): SyncOutcome = try {
            awaitCancellation()
        } finally {
            // Cleanup that must complete before cancelServer returns.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                kotlinx.coroutines.yield()
                finished += name
            }
        }

        val a1 = async { coordinator.run(keyA1) { cancellableJob("a1") } }
        val a2 = async { coordinator.run(keyA2) { cancellableJob("a2") } }
        val b = async { coordinator.run(keyB) { gateB.await(); SyncOutcome.Success } }
        runCurrent()
        assertEquals(setOf(keyA1, keyA2, keyB), coordinator.running.value)

        coordinator.cancelServer("A")

        // Returned only after both jobs finished their cleanup.
        assertEquals(setOf("a1", "a2"), finished.toSet())
        assertEquals(setOf(keyB), coordinator.running.value)
        runCurrent()
        assertEquals(SyncOutcome.Skipped("cancelled"), a1.await())
        assertEquals(SyncOutcome.Skipped("cancelled"), a2.await())

        gateB.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, b.await())
    }

    @Test
    fun cancelServerWithoutJobsReturnsImmediately() = runTest {
        val coordinator = newCoordinator()
        val call = async { coordinator.cancelServer("A") }
        runCurrent()
        assertTrue("there is nothing to wait for", call.isCompleted)
    }

    @Test
    fun newCallerWaitingAtChangeFenceDoesNotRunAfterPurge() = runTest {
        val coordinator = newCoordinator()
        val entered = CompletableDeferred<Unit>()
        val fence = launch { coordinator.withServerChangeFence("A") { entered.complete(Unit); awaitCancellation() } }
        entered.await()
        val runs = AtomicInteger()
        val caller = async { coordinator.run(keyA1) { runs.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()
        assertFalse(caller.isCompleted)

        fence.cancel()
        coordinator.cancelServer("A")
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("cancelled"), caller.await())
        assertEquals(0, runs.get())
        assertTrue(coordinator.running.value.isEmpty())
    }

    @Test
    fun abortedChangeFenceDoesNotStartWaitingCallerEvenWithoutPurge() = runTest {
        val coordinator = newCoordinator()
        val entered = CompletableDeferred<Unit>()
        val fence = launch { coordinator.withServerChangeFence("A") { entered.complete(Unit); awaitCancellation() } }
        entered.await()
        val runs = AtomicInteger()
        val caller = async { coordinator.run(keyA1) { runs.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()

        fence.cancel()
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("cancelled"), caller.await())
        assertEquals(0, runs.get())
    }

    @Test
    fun purgeDuringSuccessfulChangeFenceStillCancelsWaitingCaller() = runTest {
        val coordinator = newCoordinator()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fence = launch { coordinator.withServerChangeFence("A") { entered.complete(Unit); release.await() } }
        entered.await()
        val runs = AtomicInteger()
        val caller = async { coordinator.run(keyA1) { runs.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()

        coordinator.cancelServer("A")
        release.complete(Unit)
        advanceUntilIdle()

        fence.join()
        assertEquals(SyncOutcome.Skipped("cancelled"), caller.await())
        assertEquals(0, runs.get())
    }

    @Test
    fun successfulChangeFenceLetsWaitingCallerRun() = runTest {
        val coordinator = newCoordinator()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val fence = launch { coordinator.withServerChangeFence("A") { entered.complete(Unit); release.await() } }
        entered.await()
        val runs = AtomicInteger()
        val caller = async { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()
        assertEquals(0, runs.get())

        release.complete(Unit)
        advanceUntilIdle()

        fence.join()
        assertEquals(SyncOutcome.Success, caller.await())
        assertEquals(1, runs.get())
    }

    // ------------------------------------------------------------------------ forced calls (FU-82)

    @Test
    fun aForcedCallJoiningASlowNonForcedPassThatSkippedRunsItsOwnBlockOnce() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val forcedRuns = AtomicInteger()

        val nonForced = async { coordinator.run(keyA1) { gate.await(); SyncOutcome.Skipped("fresh") } }
        runCurrent()
        val forced = async { coordinator.run(keyA1, force = true) { forcedRuns.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()
        assertEquals(0, forcedRuns.get())

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("fresh"), nonForced.await())
        assertEquals(SyncOutcome.Success, forced.await())
        assertEquals(1, forcedRuns.get())
        assertEquals(emptySet<SyncKey>(), coordinator.running.value)
    }

    @Test
    fun severalForcedCallsJoiningASkippedPassShareOneForcedPass() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val forcedGate = CompletableDeferred<Unit>()
        val forcedRuns = AtomicInteger()
        val concurrent = AtomicInteger()
        var maxConcurrent = 0

        val nonForced = async { coordinator.run(keyA1) { gate.await(); SyncOutcome.Skipped("cooldown") } }
        runCurrent()
        val forced = (1..3).map {
            async {
                coordinator.run(keyA1, force = true) {
                    forcedRuns.incrementAndGet()
                    maxConcurrent = maxOf(maxConcurrent, concurrent.incrementAndGet())
                    forcedGate.await()
                    concurrent.decrementAndGet()
                    SyncOutcome.Success
                }
            }
        }
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        // The skipped pass is over and the one forced pass is the only pass of the key.
        assertEquals(1, forcedRuns.get())
        assertEquals(setOf(keyA1), coordinator.running.value)
        forcedGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("cooldown"), nonForced.await())
        assertEquals(List(3) { SyncOutcome.Success }, forced.map { it.await() })
        assertEquals(1, forcedRuns.get())
        assertEquals(1, maxConcurrent)
    }

    @Test
    fun aForcedCallJoiningAForcedPassDoesNotRunTwice() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()

        val first = async { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); gate.await(); SyncOutcome.Skipped("no-server") } }
        runCurrent()
        val second = async { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        // Even a forced pass that ended as a skip is taken as it is.
        assertEquals(SyncOutcome.Skipped("no-server"), first.await())
        assertEquals(SyncOutcome.Skipped("no-server"), second.await())
        assertEquals(1, runs.get())
    }

    @Test
    fun aForcedCallJoiningANonForcedPassThatFetchedDoesNotRunAgain() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val forcedRuns = AtomicInteger()

        val nonForced = async { coordinator.run(keyA1) { gate.await(); SyncOutcome.Success } }
        val failing = async { coordinator.run(keyB) { gate.await(); SyncOutcome.Failed(RemoteError.Network) } }
        runCurrent()
        val forced = async { coordinator.run(keyA1, force = true) { forcedRuns.incrementAndGet(); SyncOutcome.Success } }
        val forcedAfterFailure = async { coordinator.run(keyB, force = true) { forcedRuns.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Success, nonForced.await())
        assertEquals(SyncOutcome.Success, forced.await())
        assertEquals(SyncOutcome.Failed(RemoteError.Network), failing.await())
        assertEquals(SyncOutcome.Failed(RemoteError.Network), forcedAfterFailure.await())
        assertEquals(0, forcedRuns.get())
    }

    // ------------------------------------------------------------- a pull joining an automatic pass

    @Test
    fun aUsersCallJoiningAnAutomaticPassThatWasHeldBackRunsItsOwnBlockOnce() = runTest {
        listOf(false to false, false to true, true to true).forEachIndexed { index, (automaticForced, usersForced) ->
            val coordinator = newCoordinator()
            val gate = CompletableDeferred<Unit>()
            val runs = AtomicInteger()
            val held = SyncOutcome.Skipped("offline")

            val automatic = async { coordinator.run(keyA1, force = automaticForced) { gate.await(); held } }
            runCurrent()
            val users = (1..2).map {
                async {
                    coordinator.run(keyA1, usersForced, RefreshOrigin.USER) { runs.incrementAndGet(); SyncOutcome.Success }
                }
            }
            runCurrent()
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals("case $index", held, automatic.await())
            assertEquals("case $index", List(2) { SyncOutcome.Success }, users.map { it.await() })
            assertEquals("case $index", 1, runs.get())
            coordinatorScope?.cancel()
        }
    }

    @Test
    fun aUsersCallTakesTheOutcomeOfAUsersPassAndOfAnAutomaticOneThatFetched() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()

        val users = async { coordinator.run(keyA1, true, RefreshOrigin.USER) { gate.await(); SyncOutcome.Skipped("offline") } }
        val automatic = async { coordinator.run(keyB, force = true) { gate.await(); SyncOutcome.Failed(RemoteError.Network) } }
        runCurrent()
        val joined = listOf(keyA1, keyB).map { key ->
            async { coordinator.run(key, true, RefreshOrigin.USER) { runs.incrementAndGet(); SyncOutcome.Success } }
        }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("offline"), users.await())
        assertEquals(
            listOf(SyncOutcome.Skipped("offline"), SyncOutcome.Failed(RemoteError.Network)),
            joined.map { it.await() },
        )
        assertEquals(SyncOutcome.Failed(RemoteError.Network), automatic.await())
        assertEquals(0, runs.get())
    }

    @Test
    fun anAutomaticForcedCallTakesTheSkipOfTheAutomaticForcedPassThatWasHeldBack() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()

        val first = async { coordinator.run(keyA1, force = true) { gate.await(); SyncOutcome.Skipped("offline") } }
        runCurrent()
        val second = async { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("offline"), first.await())
        assertEquals(SyncOutcome.Skipped("offline"), second.await())
        assertEquals(0, runs.get())
    }

    @Test
    fun aForcedCallJoiningAPassThatWasCancelledGetsCancelledAndDoesNotRun() = runTest {
        val coordinator = newCoordinator()
        val forcedRuns = AtomicInteger()

        val nonForced = async { coordinator.run(keyA1) { awaitCancellation() } }
        runCurrent()
        val forced = async { coordinator.run(keyA1, force = true) { forcedRuns.incrementAndGet(); SyncOutcome.Success } }
        runCurrent()

        coordinator.cancelServer("A")
        advanceUntilIdle()

        assertEquals(SyncOutcome.Skipped("cancelled"), nonForced.await())
        assertEquals(SyncOutcome.Skipped("cancelled"), forced.await())
        assertEquals(0, forcedRuns.get())
    }

    @Test
    fun aForcedCallOnAnIdleKeyRunsItsBlockAndCancellingItDoesNotStopThePassForOthers() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()

        val owner = launch { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); gate.await(); SyncOutcome.Success } }
        val other = async { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); SyncOutcome.Skipped("unused") } }
        runCurrent()
        owner.cancel()
        runCurrent()
        assertTrue(owner.isCancelled)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, other.await())
        assertEquals(1, runs.get())
    }

    @Test
    fun aThrowingBlockBecomesFailedMalformedAndTheScopeStaysUsable() = runTest {
        val coordinator = newCoordinator()

        val outcome = coordinator.run(keyA1) { throw IllegalStateException("boom") }
        assertEquals(SyncOutcome.Failed(RemoteError.Malformed), outcome)
        assertEquals(emptySet<SyncKey>(), coordinator.running.value)

        assertEquals(SyncOutcome.Success, coordinator.run(keyA1) { SyncOutcome.Success })
        assertEquals(SyncOutcome.Success, coordinator.run(keyB) { SyncOutcome.Success })
    }

    // ---- a finished pass that is still in the map

    /**
     * The window between a job's state turning final and its completion handler removing the pass:
     * in production the handler runs on the pool thread that finished the job, while the caller
     * that was about to await it resumes at once and can call `run` again.
     *
     * The window is made without timing luck. The dispatcher hands the job to a pool thread and,
     * still inside `start` (so with the coordinator's lock held), waits until the job is final.
     * The pool thread then runs the completion handler, which blocks on the lock. The test thread
     * holds that same lock (reflection on the private field: the monitor is re-entrant for it) for
     * the whole of [inWindow], so every pass finishes there and none is removed before the block
     * ends.
     */
    private class WindowDispatcher : CoroutineDispatcher() {
        val pool: ExecutorService = Executors.newCachedThreadPool()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            pool.execute(block)
            val job = checkNotNull(context[Job])
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!job.isCompleted) {
                check(System.nanoTime() < deadline) { "the job did not complete" }
                Thread.onSpinWait()
            }
        }
    }

    private fun inWindow(body: (SyncCoordinator) -> Unit) {
        val dispatcher = WindowDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val coordinator = SyncCoordinator(scope)
        val lock = SyncCoordinator::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(coordinator)
        try {
            synchronized(lock) { body(coordinator) }
            // The lock is free: the handlers of the finished passes run now.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (coordinator.running.value.isNotEmpty()) {
                check(System.nanoTime() < deadline) { "a finished pass was never removed" }
                Thread.sleep(5)
            }
        } finally {
            scope.cancel()
            dispatcher.pool.shutdown()
            dispatcher.pool.awaitTermination(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun aForcedCallNeverJoinsAFinishedPassThatIsStillInTheMapAndRunsItsOwnBlock() {
        inWindow { coordinator ->
            assertEquals(SyncOutcome.Success, runBlocking { coordinator.run(keyA1) { SyncOutcome.Success } })
            assertEquals("the finished pass is still in the map", setOf(keyA1), coordinator.running.value)

            val outcome = runBlocking { coordinator.run(keyA1, force = true) { SyncOutcome.Failed(RemoteError.Network) } }

            assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
        }
    }

    @Test
    fun aNonForcedCallNeverJoinsAFinishedPassThatIsStillInTheMapAndRunsItsOwnBlock() {
        inWindow { coordinator ->
            assertEquals(SyncOutcome.Success, runBlocking { coordinator.run(keyA1) { SyncOutcome.Success } })
            assertEquals("the finished pass is still in the map", setOf(keyA1), coordinator.running.value)

            val outcome = runBlocking { coordinator.run(keyA1) { SyncOutcome.Failed(RemoteError.Network) } }

            assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
        }
    }

    @Test
    fun aPassThatIsStillRunningIsStillJoinedByForcedAndNonForcedCalls() = runTest {
        val coordinator = newCoordinator()
        val gate = CompletableDeferred<Unit>()
        val runs = AtomicInteger()

        val first = async { coordinator.run(keyA1) { runs.incrementAndGet(); gate.await(); SyncOutcome.Success } }
        runCurrent()
        val nonForced = async { coordinator.run(keyA1) { runs.incrementAndGet(); SyncOutcome.Failed(RemoteError.Network) } }
        val forced = async { coordinator.run(keyA1, force = true) { runs.incrementAndGet(); SyncOutcome.Failed(RemoteError.Network) } }
        runCurrent()
        assertEquals(setOf(keyA1), coordinator.running.value)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, runs.get())
        assertEquals(listOf(SyncOutcome.Success, SyncOutcome.Success, SyncOutcome.Success), listOf(first.await(), nonForced.await(), forced.await()))
        assertEquals(emptySet<SyncKey>(), coordinator.running.value)
    }
}
