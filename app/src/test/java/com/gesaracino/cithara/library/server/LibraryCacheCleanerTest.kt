package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.library.fakes.FakeLibraryMaintenanceDao
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncResource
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryCacheCleanerTest {
    private val keyA = SyncKey("A", SyncResource.ALBUM_CATALOGUE, "all")
    private val keyB = SyncKey("B", SyncResource.ALBUM_CATALOGUE, "all")
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private fun TestScope.newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

    @Test
    fun purgeCancelsTheServersJobsBeforeDeletingItsRows() = runTest {
        val coordinator = SyncCoordinator(newScope())
        var aRunningAtPurge: Boolean? = null
        var bRunningAtPurge: Boolean? = null
        val dao = FakeLibraryMaintenanceDao(onPurge = {
            aRunningAtPurge = keyA in coordinator.running.value
            bRunningAtPurge = keyB in coordinator.running.value
        })
        val cleaner = LibraryCacheCleaner(coordinator, dao, FakeServerDao(), newScope())

        val blocker = CompletableDeferred<Unit>()
        val jobA = async { coordinator.run(keyA) { awaitCancellation() } }
        val jobB = async { coordinator.run(keyB) { blocker.await(); SyncOutcome.Success } }
        runCurrent()
        assertEquals(setOf(keyA, keyB), coordinator.running.value)

        cleaner.purge("A")

        assertEquals(listOf("purgeServer(A)"), dao.calls)
        assertEquals("A's job must be gone when purgeServer runs", false, aRunningAtPurge)
        assertEquals("B's job is untouched", true, bRunningAtPurge)
        assertEquals(SyncOutcome.Skipped("cancelled"), jobA.await())

        blocker.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, jobB.await())
    }

    @Test
    fun purgeAsyncLaunchesInTheGivenScope() = runTest {
        val dao = FakeLibraryMaintenanceDao()
        val cleaner = LibraryCacheCleaner(SyncCoordinator(newScope()), dao, FakeServerDao(), newScope())

        val job = cleaner.purgeAsync("A")
        // Standard dispatcher: nothing ran yet, so the call did not purge synchronously.
        assertTrue(dao.calls.isEmpty())
        assertFalse(job.isCompleted)

        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertEquals(listOf("purgeServer(A)"), dao.calls)
    }

    @Test
    fun purgeCallsOnPurgedAfterTheJobsAreCancelled() = runTest {
        val coordinator = SyncCoordinator(newScope())
        val events = mutableListOf<String>()
        val dao = FakeLibraryMaintenanceDao(onPurge = { events += "purgeServer" })
        val cleaner = LibraryCacheCleaner(
            coordinator, dao, FakeServerDao(), newScope(),
            onPurged = { serverId -> events += "onPurged($serverId) running=${keyA in coordinator.running.value}" },
        )
        val job = async { coordinator.run(keyA) { awaitCancellation() } }
        runCurrent()

        cleaner.purge("A")

        assertEquals(listOf("onPurged(A) running=false", "purgeServer"), events)
        assertEquals(SyncOutcome.Skipped("cancelled"), job.await())
    }
    @Test
    fun purgeClosesFenceUntilAllConcurrentDeletionsFinish() = runTest {
        val counter = com.gesaracino.cithara.library.sync.ServerChangeCounter(backgroundScope)
        val enteredWrite = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val purgeEntered = mutableListOf<Int>()
        val releases = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        var row: String? = null
        val dao = FakeLibraryMaintenanceDao {
            val index = purgeEntered.size
            purgeEntered += index
            releases[index].await()
            row = null
        }
        val cleaner = LibraryCacheCleaner(SyncCoordinator(newScope()), dao, FakeServerDao(), newScope(),
            beginPurge = counter::beginPurge, endPurge = counter::endPurge)
        val old = async {
            counter.commitIfCurrentSuspending("A", 0) {
                enteredWrite.complete(Unit); releaseWrite.await(); row = "old"
            }
        }
        enteredWrite.await()
        val first = async { cleaner.purge("A") }
        runCurrent()
        val windowEpoch = counter.current("A")
        val windowWrite = async { counter.commitIfCurrentSuspending("A", windowEpoch) { row = "window" } }
        val second = async { cleaner.purge("A") }
        runCurrent()
        assertTrue(purgeEntered.isEmpty())
        releaseWrite.complete(Unit)
        runCurrent()
        assertTrue(old.await())
        assertEquals(2, purgeEntered.size)
        assertFalse(windowWrite.await())
        releases[0].complete(Unit)
        runCurrent()
        assertTrue(first.isCompleted || second.isCompleted)
        val stillPurgingEpoch = counter.current("A")
        assertFalse(counter.commitIfCurrentSuspending("A", stillPurgingEpoch) { row = "during" })
        releases[1].complete(Unit)
        first.await(); second.await()
        assertEquals(null, row)
        assertFalse(counter.commitIfCurrentSuspending("A", windowEpoch) { row = "late" })
        assertTrue(counter.commitIfCurrentSuspending("A", counter.current("A")) { row = "fresh" })
        assertEquals("fresh", row)
    }

    @Test
    fun failedDeletionStillReopensTheFenceWithANewEpoch() = runTest {
        val counter = com.gesaracino.cithara.library.sync.ServerChangeCounter(backgroundScope)
        val dao = FakeLibraryMaintenanceDao { throw IllegalStateException("synthetic failure") }
        val cleaner = LibraryCacheCleaner(SyncCoordinator(newScope()), dao, FakeServerDao(), newScope(),
            beginPurge = counter::beginPurge, endPurge = counter::endPurge)
        val oldEpoch = counter.current("A")
        assertTrue(runCatching { cleaner.purge("A") }.isFailure)
        assertFalse(counter.commitIfCurrentSuspending("A", oldEpoch) { error("stale commit") })
        assertTrue(counter.commitIfCurrentSuspending("A", counter.current("A")) {})
    }

}
