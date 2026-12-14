package com.gesaracino.cithara.library.bookmark

import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.library.sync.*
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Call

@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkSynchronizerTest {
    private val key = SyncKey("a", SyncResource.BOOKMARKS, SyncScopes.ALL)
    private val state = SyncStateStore(FakeLibrarySyncStateDao()) { now }
    private val changes = ServerChangeCounter()
    private var now = 100_000L
    private var active = "a"
    private var offline = false
    private var hidden = emptySet<String>()
    private var invalidation = 0L
    private var rejectMerge = false
    private var call: Call<ApiResponse> = successCall(okApiResponse { bookmarks = Bookmarks() })
    private val merges = mutableListOf<Map<String, Preferences.ResumePoint>>()
    private var pendingOnMerge = emptyList<Preferences.ResumePoint>()
    private val pendingPoint = Preferences.ResumePoint("local", 20_000, null, null, null, null, null, "podcast", 1, 0, "a", true, "token", "stream")
    private val api = object : LibraryApi by FakeLibraryApi(call) {
        var calls = 0
        override fun bookmarks() = call.also { calls++ }
    }
    private val resume = object : ResumePointState {
        override fun generation(server: String) = 0L
        override fun invalidation(server: String) = invalidation
        override fun merge(server: String, generation: Long, invalidation: Long, points: Map<String, Preferences.ResumePoint>): List<Preferences.ResumePoint>? {
            if (invalidation != this@BookmarkSynchronizerTest.invalidation || rejectMerge) return null
            merges += points
            return pendingOnMerge
        }
    }
    private val tx = object : TransactionRunner {
        override suspend fun <R> run(block: suspend () -> R): R = block()
    }

    private fun bookmark(id: String) = Bookmark().apply { entry = Child(id); position = 100 }
    private fun answer(vararg ids: String) = successCall(okApiResponse { bookmarks = Bookmarks().apply { bookmarks = ids.map(::bookmark) } })

    private fun TestScope.synchronizer(
        provider: LibraryRemoteProvider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api)
        },
    ) = BookmarkSynchronizer(state, SyncPolicy(), SyncCoordinator(backgroundScope), provider, tx, changes,
        { offline }, { active }, { now }, { hidden }, resume)

    /** A call whose answer is delivered by the test. */
    private class Held {
        var callback: retrofit2.Callback<ApiResponse>? = null
        val call: Call<ApiResponse> = object : Call<ApiResponse> by FakeCall() {
            override fun enqueue(cb: retrofit2.Callback<ApiResponse>) { callback = cb }
        }
        fun answer(response: ApiResponse) = callback!!.onResponse(call, retrofit2.Response.success(response, rawResponse()))
    }

    @Test fun offlineNeverRequestsForcedOrNot() = runTest {
        val sync = synchronizer()
        offline = true
        assertEquals(SyncOutcome.Skipped("offline"), sync.sync("a", false))
        assertEquals(SyncOutcome.Skipped("offline"), sync.sync("a", true))
        assertEquals(0, api.calls)
        assertNull(state.get(key))
    }

    @Test fun freshSkipsAndForceSends() = runTest {
        val sync = synchronizer()
        assertEquals(SyncOutcome.Success, sync.sync("a", false))
        now += 4 * 60_000L
        assertEquals(SyncOutcome.Skipped("fresh"), sync.sync("a", false))
        assertEquals(1, api.calls)
        assertEquals(SyncOutcome.Success, sync.sync("a", true))
        assertEquals(2, api.calls)
        now += 5 * 60_000L
        assertEquals(SyncOutcome.Success, sync.sync("a", false))
        assertEquals(3, api.calls)
    }

    @Test fun failureStartsTheCooldownAndRecordsARow() = runTest {
        val sync = synchronizer()
        call = httpErrorCall(503)
        assertEquals(SyncOutcome.Failed(RemoteError.Http(503)), sync.sync("a", false))
        assertEquals(RemoteError.Http(503).code, state.get(key)?.lastError)
        assertNotNull(state.get(key)?.lastAttemptAt)
        assertTrue(merges.isEmpty())
        now += 1
        assertEquals(SyncOutcome.Skipped("cooldown"), sync.sync("a", false))
        assertEquals(1, api.calls)
    }

    @Test fun aSuccessRecordsARow() = runTest {
        assertEquals(SyncOutcome.Success, synchronizer().sync("a", false))
        assertEquals(now, state.get(key)?.lastSuccessAt)
        assertNull(state.get(key)?.lastError)
    }

    @Test fun twoConcurrentCallsMakeOneRequest() = runTest {
        val held = Held()
        call = held.call
        val sync = synchronizer()
        val first = async { sync.sync("a", false) }
        val second = async { sync.sync("a", false) }
        runCurrent()
        held.answer(okApiResponse { bookmarks = Bookmarks() })
        assertEquals(SyncOutcome.Success, first.await())
        assertEquals(SyncOutcome.Success, second.await())
        assertEquals(1, api.calls)
    }

    @Test fun theCommitLockIsNotHeldWhileTheRequestIsInFlight() = runTest {
        val held = Held()
        call = held.call
        val sync = synchronizer()
        val pending = async { sync.sync("a", true) }
        runCurrent()
        assertNotNull(held.callback)
        val epoch = changes.current("a")
        var other = false
        val committed = CompletableDeferred<Boolean>()
        launch { committed.complete(changes.commitIfCurrentSuspending("a", epoch) { other = true }) }
        runCurrent()
        assertTrue("the commit completed during the request", committed.isCompleted)
        assertTrue(other)
        held.answer(okApiResponse { bookmarks = Bookmarks() })
        assertEquals(SyncOutcome.Success, pending.await())
    }

    @Test fun anAnswerAfterAPurgeAnEpochChangeAServerChangeOrAnInvalidationChangesNothing() = runTest {
        for (change in listOf("purge", "epoch", "server", "invalidation")) {
            active = "a"
            val held = Held()
            call = held.call
            val sync = synchronizer()
            val pending = async { sync.sync("a", true) }
            runCurrent()
            assertNotNull(held.callback)
            when (change) {
                "purge" -> changes.beginPurge("a")
                "epoch" -> changes.changedSuspending("a")
                "server" -> active = "b"
                else -> invalidation++
            }
            held.answer(okApiResponse { bookmarks = Bookmarks().apply { bookmarks = listOf(bookmark("x")) } })
            assertEquals(change, SyncOutcome.Skipped("server-changed"), pending.await())
            assertTrue(change, merges.isEmpty())
            assertNull(change, state.get(key))
            if (change == "purge") changes.endPurge("a")
        }
    }

    @Test fun anEpochChangeWhileTheRemoteIsResolvedSendsNothing() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val provider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String): LibraryRemoteDataSource {
                entered.complete(Unit); release.await(); return LibraryRemoteDataSource(api)
            }
        }
        val pending = async { synchronizer(provider).sync("a", true) }
        runCurrent(); entered.await()
        changes.changedSuspending("a")
        release.complete(Unit)
        assertEquals(SyncOutcome.Skipped("server-changed"), pending.await())
        assertEquals(0, api.calls)
        assertNull(state.get(key))
    }

    @Test fun theMergeUsesTheAnswerMinusHiddenIdsAndReportsPendingPoints() = runTest {
        call = answer("keep", "stream")
        hidden = setOf("stream")
        pendingOnMerge = listOf(pendingPoint)
        val pass = synchronizer().syncForUpload("a", false)
        assertEquals(SyncOutcome.Success, pass.outcome)
        assertEquals(listOf(setOf("keep")), merges.map { it.keys })
        assertEquals(100L, merges.single().getValue("keep").position)
        assertEquals(listOf(pendingPoint), pass.pending)
        assertEquals(changes.current("a"), pass.epoch)
    }

    @Test fun aFailedAnswerMergesNothingAndReportsNoPendingPoints() = runTest {
        call = successCall(failedApiResponse(40))
        pendingOnMerge = listOf(pendingPoint)
        val pass = synchronizer().syncForUpload("a", false)
        assertTrue(pass.outcome is SyncOutcome.Failed)
        assertTrue(pass.pending.isEmpty())
        assertTrue(merges.isEmpty())
        assertNotNull(state.get(key)?.lastError)
    }

    @Test fun aStalledRequestFailsAfterTheBound() = runTest {
        val held = Held()
        call = held.call
        val sync = synchronizer()
        val pending = async { sync.sync("a", true) }
        runCurrent()
        testScheduler.advanceTimeBy(BookmarkSynchronizer.REQUEST_TIMEOUT_MILLIS + 1)
        runCurrent()
        assertEquals(SyncOutcome.Failed(RemoteError.Network), pending.await())
        assertEquals(RemoteError.Network.code, state.get(key)?.lastError)
        assertTrue(merges.isEmpty())
    }

    @Test fun aRejectedMergeRecordsNothingReturnsOutdatedAndALaterCallSendsAgain() = runTest {
        call = answer("keep")
        rejectMerge = true
        val sync = synchronizer()
        val pass = sync.syncForUpload("a", false)
        assertEquals(SyncOutcome.Skipped("outdated"), pass.outcome)
        assertTrue(pass.pending.isEmpty())
        assertNull(state.get(key))
        assertEquals(1, api.calls)
        rejectMerge = false
        assertEquals(SyncOutcome.Success, sync.sync("a", false))
        assertEquals(2, api.calls)
        assertEquals(now, state.get(key)?.lastSuccessAt)
    }

    @Test fun anUnsupportedAnswerIsFailedUnsupportedOperation() = runTest {
        call = httpErrorCall(501)
        assertEquals(SyncOutcome.Failed(RemoteError.UnsupportedOperation), synchronizer().sync("a", false))
        assertEquals(RemoteError.UnsupportedOperation.code, state.get(key)?.lastError)
        assertTrue(merges.isEmpty())
    }
}
