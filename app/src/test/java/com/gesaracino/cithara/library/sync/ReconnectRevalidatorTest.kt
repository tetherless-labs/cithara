package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.core.network.ReconnectCounter
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectRevalidatorTest {
    private val keyA = SyncKey("s1", SyncResource.ALBUM_CATALOGUE, "all")
    private val keyB = SyncKey("s1", SyncResource.STARRED, "all")

    private class Fixture(val testScope: TestScope, startOffline: Boolean = false) {
        val offline = ReconnectCounter().also { if (startOffline) it.connectedChanged(false) }
        val states = HashMap<SyncKey, LibrarySyncStateEntity?>()
        val calls = mutableListOf<Pair<SyncKey, Boolean>>()
        val scope = CoroutineScope(StandardTestDispatcher(testScope.testScheduler))
        var isBeingRead: (SyncKey) -> Boolean = { false }
        val revalidator = ReconnectRevalidator(offline.count, scope, { states[it] }) { isBeingRead(it) }

        /** Collects `track(key)` over an upstream that never completes, until the returned job is cancelled. */
        fun collect(key: SyncKey, failWith: Exception? = null): Job = scope.launch {
            revalidator.track(key, openUpstream) { force ->
                calls += key to force
                failWith?.let { throw it }
                null
            }.collect { }
        }

        /** A write of the offline state at its source, collectors not run. */
        fun writeOffline(value: Boolean) = offline.connectedChanged(!value)

        /** A write of the offline state, then every pending collector runs. */
        fun setOffline(value: Boolean) {
            writeOffline(value)
            testScope.testScheduler.advanceUntilIdle()
        }
    }

    private companion object {
        /** Never completes, so the key stays registered until the collector is cancelled. */
        val openUpstream = flow {
            emit(Unit)
            awaitCancellation()
        }
    }

    private fun failedState(key: SyncKey) = LibrarySyncStateEntity(
        serverId = key.serverId, resource = key.resource.name, scope = key.scope,
        lastAttemptAt = 5_000L, lastSuccessAt = null, lastFullPassAt = null,
        lastError = "network", generation = 1L, changeToken = null,
    )

    private fun healthyState(key: SyncKey) = failedState(key).copy(lastSuccessAt = 5_000L, lastError = null)

    /**
     * The reconnect that a forced pass's own first answer caused finds that pass still running, with the
     * failure of the earlier read still recorded. Nothing more is sent for it.
     */
    @Test
    fun aKeyWhoseForcedPassRunsAtTheReconnectIsNotReadAgain() = runTest {
        val f = Fixture(this, startOffline = true)
        f.states[keyA] = failedState(keyA)
        f.collect(keyA)
        val coordinator = SyncCoordinator(f.scope)
        f.isBeingRead = coordinator::isForcedPassRunning
        val answer = CompletableDeferred<SyncOutcome>()
        f.scope.launch { coordinator.run(keyA, force = true) { answer.await() } }
        advanceUntilIdle()

        f.setOffline(false)
        answer.complete(SyncOutcome.Success)
        advanceUntilIdle()

        assertEquals(emptyList<Pair<SyncKey, Boolean>>(), f.calls)
    }

    /** The control of the case above: a pass that is not forced, and a forced one that ended, do not hold a read back. */
    @Test
    fun aPassThatIsNotForcedOrThatHasEndedDoesNotHoldTheReadBack() = runTest {
        val f = Fixture(this, startOffline = true)
        f.states[keyA] = failedState(keyA)
        f.collect(keyA)
        val coordinator = SyncCoordinator(f.scope)
        f.isBeingRead = coordinator::isForcedPassRunning
        coordinator.run(keyA, force = true) { SyncOutcome.Success }
        val answer = CompletableDeferred<SyncOutcome>()
        f.scope.launch { coordinator.run(keyA, force = false) { answer.await() } }
        advanceUntilIdle()

        f.setOffline(false)
        answer.complete(SyncOutcome.Success)
        advanceUntilIdle()

        assertEquals(listOf(keyA to true), f.calls)
    }

    @Test
    fun changeForcesEachRegisteredKeyOnceForOnlyThatServer() = runTest {
        val f = Fixture(this)
        f.collect(keyA); f.collect(keyA); f.collect(keyB)
        val other = SyncKey("other", SyncResource.ARTIST_INDEX, "all")
        f.collect(other)
        advanceUntilIdle()
        f.revalidator.onServerChanged("s1")
        advanceUntilIdle()
        assertEquals(setOf(keyA to true, keyB to true), f.calls.toSet())
        assertEquals(2, f.calls.size)
    }

    @Test
    fun oneRevalidationPerOfflineToOnlineTransition() = runTest {
        val f = Fixture(this, startOffline = true)
        f.collect(keyA)
        advanceUntilIdle()
        assertTrue(f.calls.isEmpty())

        f.setOffline(false)

        assertEquals(listOf(keyA), f.calls.map { it.first })
    }

    @Test
    fun nothingHappensAtStartOrForOnlineToOnline() = runTest {
        val f = Fixture(this, startOffline = false)
        f.collect(keyA)
        advanceUntilIdle()
        assertTrue("no call at start", f.calls.isEmpty())

        f.setOffline(false) // online to online: the StateFlow does not even emit
        assertTrue(f.calls.isEmpty())

        f.setOffline(true) // online to offline is not a reconnect
        assertTrue(f.calls.isEmpty())
    }

    @Test
    fun startingOfflineAndStayingOfflineCallsNothing() = runTest {
        val f = Fixture(this, startOffline = true)
        f.collect(keyA)
        advanceUntilIdle()
        assertTrue(f.calls.isEmpty())
    }

    @Test
    fun nothingHappensWithoutCollectors() = runTest {
        val f = Fixture(this, startOffline = true)
        advanceUntilIdle()

        f.setOffline(false)

        assertTrue(f.calls.isEmpty())
    }

    @Test
    fun nothingHappensAfterTheCollectorCancels() = runTest {
        val f = Fixture(this, startOffline = true)
        val job = f.collect(keyA)
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()
        f.setOffline(false)

        assertTrue(f.calls.isEmpty())
    }

    @Test
    fun twoCollectorsOfTheSameKeyCountOnce() = runTest {
        val f = Fixture(this, startOffline = true)
        f.collect(keyA)
        f.collect(keyA)
        advanceUntilIdle()

        f.setOffline(false)

        assertEquals(1, f.calls.size)
    }

    @Test
    fun theKeyStaysRegisteredWhileOneOfTwoCollectorsRemains() = runTest {
        val f = Fixture(this, startOffline = true)
        val first = f.collect(keyA)
        f.collect(keyA)
        advanceUntilIdle()

        first.cancel()
        advanceUntilIdle()
        f.setOffline(false)

        assertEquals(1, f.calls.size)
    }

    @Test
    fun twoKeysAreRevalidatedOnceEach() = runTest {
        val f = Fixture(this, startOffline = true)
        f.collect(keyA)
        f.collect(keyB)
        advanceUntilIdle()

        f.setOffline(false)

        assertEquals(setOf(keyA, keyB), f.calls.map { it.first }.toSet())
        assertEquals(2, f.calls.size)
    }

    @Test
    fun repeatedFlapsGiveOneCallPerTransition() = runTest {
        val f = Fixture(this, startOffline = false)
        f.collect(keyA)
        advanceUntilIdle()

        repeat(3) {
            f.setOffline(true)
            f.setOffline(false)
        }

        assertEquals(3, f.calls.size)
    }

    @Test
    fun aFailedKeyIsForcedAndAHealthyOrUnknownKeyIsNot() = runTest {
        val f = Fixture(this, startOffline = true)
        f.states[keyA] = failedState(keyA)
        f.states[keyB] = healthyState(keyB)
        f.collect(keyA)
        f.collect(keyB)
        val unknown = SyncKey("s1", SyncResource.ARTIST_INDEX, "all")
        f.collect(unknown)
        advanceUntilIdle()

        f.setOffline(false)

        assertEquals(
            mapOf(keyA to true, keyB to false, unknown to false),
            f.calls.toMap(),
        )
    }

    @Test
    fun aFailingRevalidationDoesNotBreakTheCollectorNorTheOtherKeys() = runTest {
        val f = Fixture(this, startOffline = true)
        f.collect(keyA, failWith = IllegalStateException("boom"))
        f.collect(keyB)
        advanceUntilIdle()

        f.setOffline(false)
        assertEquals(2, f.calls.size)

        f.setOffline(true)
        f.setOffline(false)
        assertEquals("the collector still reacts", 4, f.calls.size)
    }

    @Test
    fun aFlipThatCompletesBeforeTheCollectorRunsIsNotLost() = runTest {
        val f = Fixture(this, startOffline = false)
        f.states[keyA] = failedState(keyA)
        f.collect(keyA)
        advanceUntilIdle()

        // Offline and back online with no chance for any collector to run in between (P7-D3).
        f.writeOffline(true)
        f.writeOffline(false)
        advanceUntilIdle()

        assertEquals(listOf(keyA to true), f.calls)
    }

    @Test
    fun severalFastFlipsBeforeTheCollectorRunsGiveOnePass() = runTest {
        val f = Fixture(this, startOffline = false)
        f.collect(keyA)
        advanceUntilIdle()

        repeat(3) {
            f.writeOffline(true)
            f.writeOffline(false)
        }
        advanceUntilIdle()

        assertEquals(1, f.calls.size)
    }

    @Test
    fun anUnreadableStateIsTheNormalCheck() = runTest {
        val offline = ReconnectCounter().also { it.connectedChanged(false) }
        val calls = mutableListOf<Boolean>()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val revalidator = ReconnectRevalidator(offline.count, scope, { throw IllegalStateException("db") })
        scope.launch {
            revalidator.track(keyA, openUpstream) { force -> calls += force; null }.collect { }
        }
        advanceUntilIdle()

        offline.connectedChanged(true)
        advanceUntilIdle()

        assertEquals(listOf(false), calls)
        assertFalse(calls.single())
    }
}
