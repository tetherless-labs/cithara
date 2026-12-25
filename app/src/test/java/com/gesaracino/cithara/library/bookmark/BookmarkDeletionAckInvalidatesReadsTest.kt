package com.gesaracino.cithara.library.bookmark

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.FakeLibraryApi
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.rawResponse
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * A bookmark read that started after the deletion cleared the local point, and was answered by the
 * server before the deletion applied, lists the finished bookmark. If it is merged after the deletion's row is gone
 * (nothing hides it any more), the item reappears in Continue Listening. The acknowledgement makes older reads outdated.
 */
@RunWith(AndroidJUnit4::class)
class BookmarkDeletionAckInvalidatesReadsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var db: AppDatabase
    private var invalidation = 0L
    @After fun close() { if (::db.isInitialized) db.close() }

    private class Held {
        val started = CompletableDeferred<Unit>()
        var callback: retrofit2.Callback<ApiResponse>? = null
        val call: Call<ApiResponse> = object : Call<ApiResponse> by FakeCall() {
            override fun enqueue(cb: retrofit2.Callback<ApiResponse>) { callback = cb; started.complete(Unit) }
        }
        fun answer(response: ApiResponse) = callback!!.onResponse(call, retrofit2.Response.success(response, rawResponse()))
    }

    @Test fun aReadThatRacedTheDeletionCannotBringTheFinishedItemBack() = runBlocking {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        // What Preferences does: every clear and the acknowledgement bump the counter; a merge needs the captured value.
        val merges = mutableListOf<Map<String, Preferences.ResumePoint>>()
        val resume = object : com.gesaracino.cithara.library.bookmark.ResumePointState {
            override fun generation(server: String) = 0L
            override fun invalidation(server: String) = invalidation
            override fun merge(server: String, generation: Long, invalidation: Long, points: Map<String, Preferences.ResumePoint>, gone: Set<String>?): List<Preferences.ResumePoint>? {
                if (invalidation != this@BookmarkDeletionAckInvalidatesReadsTest.invalidation) return null
                merges += points
                return emptyList()
            }
        }
        val held = Held()
        val api = object : LibraryApi by FakeLibraryApi(held.call) { override fun bookmarks() = held.call }
        lateinit var deletion: BookmarkDeletionOutbox
        lateinit var sync: BookmarkSynchronizer
        var read: kotlinx.coroutines.Deferred<SyncOutcome>? = null
        deletion = BookmarkDeletionOutbox(db, store, changes,
            // The delivery: the local point is cleared (a bump), then the request is sent; the read starts in between and
            // is answered by the server before the deletion applies.
            { _, revision, _, _ ->
                read = async(Dispatchers.Default) { sync.sync("a", true) }
                held.started.await()
                WriteResult.Confirmed(revision)
            },
            { _, _, _, _ -> invalidation++; true }, { null }, { invalidation++ })
        sync = BookmarkSynchronizer(SyncStateStore(FakeLibrarySyncStateDao()) { 100_000L }, SyncPolicy(), SyncCoordinator(scope),
            object : LibraryRemoteProvider {
                override suspend fun forServer(serverId: String) = LibraryRemoteDataSource(api)
            }, object : TransactionRunner {
                override suspend fun <R> run(block: suspend () -> R): R = block()
            }, changes, { false }, { "a" }, { 100_000L }, deletion::hiddenBookmarkIds, resume)

        assertTrue(deletion.complete("a", 0, "local", "stream", null))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(deletion)).run("a")
        assertTrue("the deletion is acknowledged", db.outboxDao().forServer("a").isEmpty())

        // The server answers the read that was sent before the deletion applied: it still lists the bookmark.
        val stale = okApiResponse { bookmarks = Bookmarks().apply { bookmarks = listOf(Bookmark().apply { entry = Child("stream"); position = 100 }) } }
        held.answer(stale)
        assertEquals(SyncOutcome.Skipped("server-changed"), read!!.await())
        assertTrue("the finished item is not merged back", merges.isEmpty())
    }
}
