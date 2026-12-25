package com.gesaracino.cithara.library.genre

import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.library.sync.*
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Genres
import com.gesaracino.cithara.testutil.FakeGenreDao
import com.gesaracino.cithara.testutil.genreStore
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GenreIndexSynchronizerTest {
    private val key = SyncKey("a", SyncResource.GENRE_INDEX, SyncScopes.ALL)
    private val dao = FakeGenreDao()
    private val state = SyncStateStore(FakeLibrarySyncStateDao()) { now }
    private val changes = ServerChangeCounter()
    private var now = 100_000L
    private var active = "a"
    private var offline = false
    private var call: retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> = successCall(okApiResponse { genres = Genres() })
    private val api = object : LibraryApi by FakeLibraryApi(call) {
        var calls = 0
        override fun genresForSync() = call.also { calls++ }
    }
    private val tx = object : TransactionRunner {
        override suspend fun <R> run(block: suspend () -> R): R = block()
    }

    @Test fun freshnessForceEmptyFailureAndServerIsolation() = runTest {
        val sync = synchronizer(SyncCoordinator(backgroundScope))
        call = successCall(okApiResponse { genres = Genres().apply { genres = listOf(Genre("Jazz"), Genre("Jazz"), Genre("Rock")) } })
        assertEquals(SyncOutcome.Success, sync.sync("a", false))
        assertEquals(listOf("Jazz", "Rock"), dao.rowsOf("a").map { it.value })
        assertEquals(SyncOutcome.Skipped("fresh"), sync.sync("a", false))
        assertEquals(1, api.calls)
        now += 1
        call = httpErrorCall(501)
        assertEquals(SyncOutcome.Failed(RemoteError.Http(501)), sync.sync("a", true))
        assertEquals("HTTP_501", state.get(key)?.lastError)
        assertEquals(2, dao.rowsOf("a").size)
        // A server fault like any other 5xx: the background run tries again, within the attempt cap of its worker.
        assertTrue(RemoteError.Http(501).retryable)
        assertEquals("one request for this load", 2, api.calls)
        assertEquals(SyncOutcome.Skipped("cooldown"), sync.sync("a", false))
        call = successCall(okApiResponse { genres = Genres() })
        assertEquals(SyncOutcome.Success, sync.sync("a", true))
        assertTrue(dao.rowsOf("a").isEmpty())
        assertNull(state.get(key)?.lastError)
        active = "b"
        call = successCall(okApiResponse { genres = Genres().apply { genres = listOf(Genre("Pop")) } })
        assertEquals(SyncOutcome.Success, sync.sync("b", true))
        assertEquals(listOf("Pop"), dao.rowsOf("b").map { it.value })
        assertTrue(dao.rowsOf("a").isEmpty())
    }

    @Test fun offlineNeverRequestsAndFreshDataSkips() = runTest {
        val sync = synchronizer(SyncCoordinator(backgroundScope))
        offline = true
        assertEquals(SyncOutcome.Skipped("offline"), sync.sync("a", true))
        assertEquals(0, api.calls)
        offline = false
        assertEquals(SyncOutcome.Success, sync.sync("a", true))
        assertEquals(SyncOutcome.Skipped("fresh"), sync.sync("a", false))
    }

    @Test fun factorySuspensionRechecksEpoch() = runTest {
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val provider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String): LibraryRemoteDataSource {
                entered.complete(Unit); release.await(); return LibraryRemoteDataSource(api)
            }
        }
        val sync = synchronizer(SyncCoordinator(backgroundScope), provider)
        val pending = async { sync.sync("a", true) }
        runCurrent(); entered.await()
        changes.changedSuspending("a")
        release.complete(Unit)
        assertEquals(SyncOutcome.Skipped("server-changed"), pending.await())
        assertEquals(0, api.calls)
        assertNull(state.get(key))
    }

    @Test fun heldResponseCannotCommitAfterSelectionReplacementOrPurge() = runTest {
        for (change in listOf("selection", "replacement", "purge")) {
            active = "a"
            val response = okApiResponse { genres = Genres().apply { genres = listOf(Genre("New")) } }
            var callback: retrofit2.Callback<com.gesaracino.cithara.subsonic.base.ApiResponse>? = null
            val delegate = FakeCall()
            val held = object : retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> by delegate {
                override fun enqueue(cb: retrofit2.Callback<com.gesaracino.cithara.subsonic.base.ApiResponse>) { callback = cb }
            }
            call = held
            val sync = synchronizer(SyncCoordinator(backgroundScope))
            val pending = async { sync.sync("a", true) }
            runCurrent()
            assertNotNull(callback)
            when (change) {
                "selection" -> active = "b"
                "replacement" -> changes.changedSuspending("a")
                else -> changes.beginPurge("a")
            }
            callback!!.onResponse(held, retrofit2.Response.success(response, rawResponse()))
            assertEquals(SyncOutcome.Skipped("server-changed"), pending.await())
            assertTrue(dao.rowsOf("a").isEmpty())
            assertNull(state.get(key))
            if (change == "purge") changes.endPurge("a")
        }
    }

    private fun synchronizer(coordinator: SyncCoordinator, provider: LibraryRemoteProvider = object : LibraryRemoteProvider {
        override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api)
    }) = GenreIndexSynchronizer(genreStore(dao) { active }, state, SyncPolicy(), coordinator, provider, tx, changes, { offline }, { active }, { now })
}
