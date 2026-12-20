package com.gesaracino.cithara.library.server

import com.gesaracino.cithara.library.fakes.FakeLibraryMaintenanceDao
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A sync pass that starts after `cancelServer` and before the rows are deleted is not
 * stopped by the coordinator, but it cannot write: the purge fence of the change counter (opened first by the cleaner)
 * refuses every commit of the server, whatever epoch the pass captured, until the purge has ended.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PurgeGapPassFenceTest {
    private val scopes = mutableListOf<CoroutineScope>()
    @After fun tearDown() { scopes.forEach { it.cancel() } }
    private fun TestScope.newScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

    @Test fun aPassStartedBetweenTheCancelAndTheDeletionWritesNothing() = runTest {
        val counter = ServerChangeCounter(backgroundScope)
        val coordinator = SyncCoordinator(newScope())
        var row: String? = "cached"
        var gapPass: kotlinx.coroutines.Deferred<SyncOutcome>? = null
        var gapCommit: Boolean? = null
        // The deletion waits for the gap pass, so the pass runs inside the purge window.
        val dao = FakeLibraryMaintenanceDao(onPurge = { gapPass?.await(); row = null })
        val cleaner = LibraryCacheCleaner(coordinator, dao, FakeServerDao(), newScope(),
            // onPurged runs right after cancelServer and before the rows are deleted: the gap.
            onPurged = { server ->
                gapPass = this@runTest.async {
                    coordinator.run(SyncKey(server, SyncResource.ALBUM_CATALOGUE, "all")) {
                        val epoch = counter.current(server) // captured inside the window, so it is the window's own epoch
                        gapCommit = counter.commitIfCurrentSuspending(server, epoch) { row = "gap" }
                        SyncOutcome.Success
                    }
                }
            },
            beginPurge = counter::beginPurge, endPurge = counter::endPurge)
        cleaner.purge("A")
        runCurrent()
        gapPass!!.await()
        assertNotNull("the gap pass ran", gapCommit)
        assertFalse("the purge fence refused its write", gapCommit!!)
        assertNull("no row survives the purge", row)
        // After the purge the fence is open again, with a new epoch.
        assertTrue(counter.commitIfCurrentSuspending("A", counter.current("A")) { row = "fresh" })
    }
}
