package com.gesaracino.cithara.repository

import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.mockStatic
import retrofit2.Call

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

    @Test fun freshSyncRetriesPendingOnceAndAcknowledgesOnlyFreshSuccess() = runTest {
        val api = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), successCall(okApiResponse { bookmarks = Bookmarks() }))
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<List<Preferences.ResumePoint>> { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }.thenReturn(listOf(point))
            prefs.`when`<Boolean> { Preferences.isPendingResumePoint("a", point) }.thenReturn(true)
            ResumeBookmarkSync.syncServer("a", LibraryRemoteDataSource(api))
            assertEquals(1, api.writes)
            prefs.verify { Preferences.acknowledgeResumePoint("a", point) }
        }
    }

    @Test fun theServerAnsweringIsReportedSoTheCooldownStartsOnSuccessOnly() = runTest {
        val answered = Api(successCall(okApiResponse { bookmarks = Bookmarks() }), successCall(okApiResponse()))
        mockStatic(Preferences::class.java).use {
            assertTrue(ResumeBookmarkSync.syncServer("a", LibraryRemoteDataSource(answered)))
        }
        for (read in listOf(successCall(failedApiResponse(40)), successCall(okApiResponse(), false))) {
            val api = Api(read, successCall(okApiResponse()))
            mockStatic(Preferences::class.java).use {
                assertFalse(ResumeBookmarkSync.syncServer("a", LibraryRemoteDataSource(api)))
            }
        }
    }

    @Test fun failedAndCachedSyncDoNotMergeOrRetry() = runTest {
        for (read in listOf(successCall(failedApiResponse(40)), successCall(okApiResponse(), false))) {
            val api = Api(read, successCall(okApiResponse { bookmarks = Bookmarks() }))
            mockStatic(Preferences::class.java).use { prefs ->
                ResumeBookmarkSync.syncServer("a", LibraryRemoteDataSource(api))
                assertEquals(0, api.writes)
                prefs.verify { Preferences.serverResumeGeneration("a") }
                prefs.verify { Preferences.serverResumeInvalidation("a") }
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
                ResumeBookmarkSync.syncServer("a", LibraryRemoteDataSource(api))
                assertEquals(1, api.writes)
                prefs.verify { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }
                prefs.verify { Preferences.serverResumeGeneration("a") }
                prefs.verify { Preferences.serverResumeInvalidation("a") }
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
            ResumeBookmarkSync.syncServer("a", LibraryRemoteDataSource(api), hidden = { setOf("stream") })
            prefs.verify { Preferences.mergeServerResumePointsIfValid("a", 0, 0, emptyMap()) }
            assertEquals(0, api.writes)
        }
    }

    @Test fun staleEpochCannotResolveRemoteOrMergeAfterReplacement() = runTest {
        val changes = com.gesaracino.cithara.library.sync.ServerChangeCounter(backgroundScope)
        val epoch = changes.current("a")
        changes.beginPurge("a"); changes.endPurge("a")
        var resolved = false
        mockStatic(Preferences::class.java).use { prefs ->
            ResumeBookmarkSync.syncIfCurrent("a", epoch, changes, 0,
                remoteFor = { resolved = true; null }, hidden = { emptySet() }, beforeUpload = { true })
            assertFalse(resolved)
            prefs.verifyNoInteractions()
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
