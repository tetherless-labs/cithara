package com.gesaracino.cithara.repository

import com.gesaracino.cithara.library.bookmark.BookmarkSynchronizer
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.library.sync.*
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import retrofit2.Call

@kotlinx.coroutines.ExperimentalCoroutinesApi
class ResumeBookmarkSyncTest {
    private val point = Preferences.ResumePoint("local", 20_000, null, null, null, null, null, "podcast", 1, 0, "a", true, "token", "stream")

    private class Api(val read: Call<ApiResponse>, val write: Call<ApiResponse>) : LibraryApi by FakeLibraryApi(read) {
        var writes = 0
        override fun bookmarks() = read
        override fun createBookmark(id: String, position: Long): Call<ApiResponse> {
            assertEquals("stream", id)
            assertEquals(20_000L, position)
            writes++
            return write
        }
    }

    private val changes = ServerChangeCounter()
    private val tx = object : TransactionRunner {
        override suspend fun <R> run(block: suspend () -> R): R = block()
    }

    /** One synchronizer pass against [api]; the read is not subject to freshness here. */
    private suspend fun TestScope.pass(api: LibraryApi, hidden: Set<String> = emptySet(),
        provider: LibraryRemoteProvider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api)
        }) =
        BookmarkSynchronizer(SyncStateStore(FakeLibrarySyncStateDao()), SyncPolicy(), SyncCoordinator(backgroundScope),
            provider, tx, changes, { false }, { "a" }, hiddenIds = { hidden }).syncForUpload("a", true)

    @Test fun freshSyncRetriesPendingOnceAndAcknowledgesOnlyFreshSuccess() = runTest {
        val api = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), successCall(okApiResponse { bookmarks = Bookmarks() }))
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<List<Preferences.ResumePoint>> { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }.thenReturn(listOf(point))
            prefs.`when`<Boolean> { Preferences.isPendingResumePoint("a", point) }.thenReturn(true)
            val synced = pass(api)
            assertEquals(listOf(point), synced.pending)
            // The pending point is uploaded after the commit; the upload acknowledges it on success.
            ResumeBookmarkSync.upload(LibraryRemoteDataSource(api), "a", synced.pending.single())
            assertEquals(1, api.writes)
            prefs.verify { Preferences.acknowledgeResumePoint("a", point) }
        }
    }

    @Test fun theServerAnsweringIsReportedSoTheCooldownStartsOnSuccessOnly() = runTest {
        val answered = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), successCall(okApiResponse()))
        mockStatic(Preferences::class.java).use {
            assertEquals(SyncOutcome.Success, pass(answered).outcome)
        }
        for (read in listOf(successCall(failedApiResponse(40)), successCall(okApiResponse(), false))) {
            val api = Api(read, successCall(okApiResponse()))
            mockStatic(Preferences::class.java).use {
                assertTrue(pass(api).outcome is SyncOutcome.Failed)
            }
        }
    }

    @Test fun failedAndCachedSyncDoNotMergeOrRetry() = runTest {
        for (read in listOf(successCall(failedApiResponse(40)), successCall(okApiResponse(), false))) {
            val api = Api(read, successCall(okApiResponse { bookmarks = Bookmarks() }))
            mockStatic(Preferences::class.java).use { prefs ->
                assertTrue(pass(api).outcome is SyncOutcome.Failed)
                assertEquals(0, api.writes)
                prefs.verify { Preferences.serverResumeGeneration("a") }
                // Captured before the request and checked again at the commit.
                prefs.verify({ Preferences.serverResumeInvalidation("a") }, times(2))
                prefs.verifyNoMoreInteractions()
            }
        }
    }

    @Test fun failedAndCachedRetryDoNotAcknowledge() = runTest {
        for (write in listOf(successCall(failedApiResponse(40)), successCall(okApiResponse(), false))) {
            val api = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), write)
            mockStatic(Preferences::class.java).use { prefs ->
                prefs.`when`<List<Preferences.ResumePoint>> { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }.thenReturn(listOf(point))
                prefs.`when`<Boolean> { Preferences.isPendingResumePoint("a", point) }.thenReturn(true)
                val synced = pass(api)
                ResumeBookmarkSync.upload(LibraryRemoteDataSource(api), "a", synced.pending.single())
                assertEquals(1, api.writes)
                prefs.verify { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }
                prefs.verify { Preferences.serverResumeGeneration("a") }
                prefs.verify({ Preferences.serverResumeInvalidation("a") }, times(2))
                prefs.verify { Preferences.isPendingResumePoint("a", point) }
                prefs.verifyNoMoreInteractions()
            }
        }
    }
    @Test fun pendingDeletionIsExcludedFromFreshServerMerge() = runTest {
        val bookmark = com.gesaracino.cithara.subsonic.models.Bookmark().apply {
            entry = com.gesaracino.cithara.subsonic.models.Child("stream")
            position = 100
        }
        val api = Api(successCall(okApiResponse { bookmarks = Bookmarks().apply { bookmarks = listOf(bookmark) } }), successCall(okApiResponse()))
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<List<Preferences.ResumePoint>> { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }.thenReturn(emptyList())
            assertTrue(pass(api, hidden = setOf("stream")).pending.isEmpty())
            prefs.verify { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }
            assertEquals(0, api.writes)
        }
    }

    @Test fun staleEpochCannotMergeAfterReplacement() = runTest {
        val resolving = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), successCall(okApiResponse()))
        val provider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String): LibraryRemoteDataSource {
                resolving.complete(Unit); release.await(); return LibraryRemoteDataSource(api)
            }
        }
        mockStatic(Preferences::class.java).use { prefs ->
            val pending = async { pass(api, provider = provider) }
            runCurrent(); resolving.await()
            changes.beginPurge("a"); changes.endPurge("a")
            release.complete(Unit)
            assertEquals(SyncOutcome.Skipped("server-changed"), pending.await().outcome)
            prefs.verify({ Preferences.mergeServerResumePointsIfValid(org.mockito.kotlin.any(), org.mockito.kotlin.any(),
                org.mockito.kotlin.any(), org.mockito.kotlin.any(), org.mockito.kotlin.anyOrNull()) }, never())
        }
    }

    @Test fun obsoleteQueuedUploadIsNeverDispatched() = runTest {
        val api = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), successCall(okApiResponse()))
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<Boolean> { Preferences.isPendingResumePoint("a", point) }.thenReturn(false)
            ResumeBookmarkSync.upload(LibraryRemoteDataSource(api), "a", point)
            assertEquals(0, api.writes)
            prefs.verify { Preferences.isPendingResumePoint("a", point) }
            prefs.verifyNoMoreInteractions()
        }
    }

}
