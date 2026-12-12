package com.gesaracino.cithara.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkRequestQueueTest {
    @Test fun gatedOlderUploadFinishesBeforeNewerUploadAndCompletionDelete() = runTest {
        val queue = BookmarkRequestQueue(this)
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        queue.enqueue("server") { events += "old-start"; gate.await(); events += "old-finish" }
        runCurrent()
        queue.enqueue("server") { events += "new-upload" }
        queue.enqueue("server") { events += "delete" }
        runCurrent()
        assertEquals(listOf("old-start"), events)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("old-start", "old-finish", "new-upload", "delete"), events)
    }

    @Test fun localCompletionWaitsForSaveAndRejectsAnObsoleteEpoch() = runTest {
        val queue = BookmarkRequestQueue(this)
        val changes = com.gesaracino.cithara.library.sync.ServerChangeCounter(backgroundScope)
        val epoch = changes.current("server")
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        queue.enqueue("server") { gate.await(); events += "save" }
        queue.enqueue("server") { ResumeBookmarkSync.clearLocalIfCurrent("server", epoch, changes) { events += "clear" } }
        runCurrent()
        assertEquals(emptyList<String>(), events)
        gate.complete(Unit); runCurrent()
        assertEquals(listOf("save", "clear"), events)
        changes.beginPurge("server"); changes.endPurge("server")
        ResumeBookmarkSync.clearLocalIfCurrent("server", epoch, changes) { events += "obsolete" }
        assertEquals(listOf("save", "clear"), events)
    }

    @Test fun gatedReadFinishesBeforeCompletionDeleteAndLaterRead() = runTest {
        val queue = BookmarkRequestQueue(this)
        val gate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        queue.enqueue("server") { events += "read-start"; gate.await(); events += "read-finish" }
        runCurrent()
        queue.enqueue("server") { events += "delete" }
        queue.enqueue("server") { events += "next-read" }
        runCurrent()
        assertEquals(listOf("read-start"), events)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("read-start", "read-finish", "delete", "next-read"), events)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkUploadOrderingTest {
    private class HeldCall : retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> by com.gesaracino.cithara.library.remote.FakeCall() {
        lateinit var callback: retrofit2.Callback<com.gesaracino.cithara.subsonic.base.ApiResponse>
        override fun enqueue(callback: retrofit2.Callback<com.gesaracino.cithara.subsonic.base.ApiResponse>) {
            this.callback = callback
        }
        fun succeed() = callback.onResponse(this, retrofit2.Response.success(com.gesaracino.cithara.library.remote.okApiResponse(), com.gesaracino.cithara.library.remote.rawResponse()))
    }

    private fun point(pos: Long, token: String) = com.gesaracino.cithara.util.Preferences.ResumePoint(
        "episode", pos, null, null, null, null, null, "podcast", 1, 0, "a", true, token, "stream")

    @Test fun delayedOldRequestCannotArriveAfterNewRequest() = runTest {
        val first = point(100, "first")
        val second = point(200, "second")
        var current = first
        val calls = mutableListOf<Pair<Long, HeldCall>>()
        val base = com.gesaracino.cithara.library.remote.FakeLibraryApi(com.gesaracino.cithara.library.remote.successCall(com.gesaracino.cithara.library.remote.okApiResponse()))
        val api = object : com.gesaracino.cithara.library.remote.LibraryApi by base {
            override fun createBookmark(id: String, position: Long): retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> =
                HeldCall().also { calls += position to it }
        }
        val remote = com.gesaracino.cithara.library.remote.LibraryRemoteDataSource(api)
        org.mockito.Mockito.mockStatic(com.gesaracino.cithara.util.Preferences::class.java).use { prefs ->
            prefs.`when`<Boolean> { com.gesaracino.cithara.util.Preferences.isPendingResumePoint("a", first) }.thenAnswer { current == first }
            prefs.`when`<Boolean> { com.gesaracino.cithara.util.Preferences.isPendingResumePoint("a", second) }.thenAnswer { current == second }
            val queue = BookmarkRequestQueue(this)
            queue.enqueue("a") { ResumeBookmarkSync.upload(remote, "a", first) }
            runCurrent()
            assertEquals(listOf(100L), calls.map { it.first })
            current = second
            queue.enqueue("a") { ResumeBookmarkSync.upload(remote, "a", second) }
            runCurrent()
            assertEquals(listOf(100L), calls.map { it.first })
            calls[0].second.succeed()
            runCurrent()
            assertEquals(listOf(100L, 200L), calls.map { it.first })
            calls[1].second.succeed()
            runCurrent()
        }
    }

    @Test fun completionDeleteWaitsForInFlightUploadAndSkipsOlderQueuedUpload() = runTest {
        val first = point(100, "first")
        val stale = point(200, "stale")
        var current: com.gesaracino.cithara.util.Preferences.ResumePoint? = first
        val calls = mutableListOf<Pair<String, HeldCall>>()
        val base = com.gesaracino.cithara.library.remote.FakeLibraryApi(com.gesaracino.cithara.library.remote.successCall(com.gesaracino.cithara.library.remote.okApiResponse()))
        val api = object : com.gesaracino.cithara.library.remote.LibraryApi by base {
            override fun createBookmark(id: String, position: Long): retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> = HeldCall().also { calls += "create:$position" to it }
            override fun deleteBookmark(id: String): retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> = HeldCall().also { calls += "delete" to it }
        }
        val remote = com.gesaracino.cithara.library.remote.LibraryRemoteDataSource(api)
        org.mockito.Mockito.mockStatic(com.gesaracino.cithara.util.Preferences::class.java).use { prefs ->
            prefs.`when`<Boolean> { com.gesaracino.cithara.util.Preferences.isPendingResumePoint("a", first) }.thenAnswer { current == first }
            prefs.`when`<Boolean> { com.gesaracino.cithara.util.Preferences.isPendingResumePoint("a", stale) }.thenAnswer { current == stale }
            val queue = BookmarkRequestQueue(this)
            queue.enqueue("a") { ResumeBookmarkSync.upload(remote, "a", first) }
            runCurrent()
            current = stale
            queue.enqueue("a") { ResumeBookmarkSync.upload(remote, "a", stale) }
            current = null
            queue.enqueue("a") { remote.deleteBookmark("stream") }
            runCurrent()
            assertEquals(listOf("create:100"), calls.map { it.first })
            calls[0].second.succeed()
            runCurrent()
            assertEquals(listOf("create:100", "delete"), calls.map { it.first })
            calls[1].second.succeed()
            runCurrent()
        }
    }
}
