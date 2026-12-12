package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.library.remote.RemoteError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoordinatorRetryHookTest {
    private val key = SyncKey("A", SyncResource.ALBUM_CATALOGUE, "all")
    private val seen = mutableListOf<Pair<SyncKey, RemoteError>>()
    private var scope: CoroutineScope? = null

    @After
    fun tearDown() {
        scope?.cancel()
    }

    private fun TestScope.coordinator(hook: (SyncKey, RemoteError) -> Unit = { k, e -> seen += k to e }): SyncCoordinator {
        val coordinatorScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        scope = coordinatorScope
        return SyncCoordinator(coordinatorScope, hook)
    }

    @Test
    fun aRetryableFailureCallsTheHookOnce() = runTest {
        val outcome = coordinator().run(key) { SyncOutcome.Failed(RemoteError.Network) }
        advanceUntilIdle()

        assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
        assertEquals(listOf(key to RemoteError.Network), seen)
    }

    @Test
    fun everyRetryableErrorKindCallsTheHook() = runTest {
        val coordinator = coordinator()
        val errors = listOf(RemoteError.Network, RemoteError.NotNetworkFresh, RemoteError.Http(503), RemoteError.Http(429))
        errors.forEach { error -> coordinator.run(key) { SyncOutcome.Failed(error) } }

        assertEquals(errors, seen.map { it.second })
    }

    @Test
    fun twoCallersJoinedToOneJobCallTheHookOnce() = runTest {
        val coordinator = coordinator()
        val gate = CompletableDeferred<Unit>()
        val first = async { coordinator.run(key) { gate.await(); SyncOutcome.Failed(RemoteError.Http(503)) } }
        runCurrent()
        val second = async { coordinator.run(key) { SyncOutcome.Success } }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Failed(RemoteError.Http(503)), first.await())
        assertEquals(SyncOutcome.Failed(RemoteError.Http(503)), second.await())
        assertEquals(1, seen.size)
    }

    @Test
    fun successSkippedAndNonRetryableFailuresNeverCallTheHook() = runTest {
        val coordinator = coordinator()
        val outcomes = listOf(
            SyncOutcome.Success,
            SyncOutcome.Skipped("cooldown"),
            SyncOutcome.Failed(RemoteError.Subsonic(40)),
            SyncOutcome.Failed(RemoteError.Subsonic(70)),
            SyncOutcome.Failed(RemoteError.Malformed),
            SyncOutcome.Failed(RemoteError.Http(404)),
        )
        for (outcome in outcomes) {
            assertEquals(outcome, coordinator.run(key) { outcome })
        }
        // A throwing block becomes Failed(Malformed), which is not retryable.
        assertEquals(SyncOutcome.Failed(RemoteError.Malformed), coordinator.run(key) { error("boom") })

        assertEquals(emptyList<Pair<SyncKey, RemoteError>>(), seen)
    }

    @Test
    fun aCancelledJobNeverCallsTheHook() = runTest {
        val coordinator = coordinator()
        val job = async { coordinator.run(key) { awaitCancellation() } }
        runCurrent()
        coordinator.cancelServer("A")

        assertEquals(SyncOutcome.Skipped("cancelled"), job.await())
        assertEquals(emptyList<Pair<SyncKey, RemoteError>>(), seen)
    }

    @Test
    fun aCancelledJobWhoseBlockReportsAFailureNeverCallsTheHook() = runTest {
        val coordinator = coordinator()
        // A block that turns the cancellation of its socket into a network error, as the
        // synchronizers do for an IOException.
        val job = async {
            coordinator.run(key) {
                try {
                    awaitCancellation()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    SyncOutcome.Failed(RemoteError.Network)
                }
            }
        }
        runCurrent()
        coordinator.cancelServer("A")

        assertEquals(SyncOutcome.Skipped("cancelled"), job.await())
        assertEquals(emptyList<Pair<SyncKey, RemoteError>>(), seen)
    }

    @Test
    fun aThrowingHookDoesNotChangeTheOutcomeOrBreakTheCoordinator() = runTest {
        val coordinator = coordinator { _, _ -> throw IllegalStateException("boom") }

        assertEquals(SyncOutcome.Failed(RemoteError.Network), coordinator.run(key) { SyncOutcome.Failed(RemoteError.Network) })
        // The scope is intact and the key is free again.
        assertEquals(SyncOutcome.Success, coordinator.run(key) { SyncOutcome.Success })
        assertEquals(emptySet<SyncKey>(), coordinator.running.value)
    }
}
