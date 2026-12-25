package com.gesaracino.cithara.library.bookmark

import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.BookmarkList
import com.gesaracino.cithara.library.remote.FakeLibraryApi
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.BookmarksDeserializer
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.util.Preferences
import com.google.gson.GsonBuilder
import java.util.Date
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

/**
 * API-003: a bookmark at position 0 (Gonic, LMS and Nextcloud send `"position": 0`; Navidrome omits `position`) is a
 * valid bookmark, not a malformed answer, and never a resume point. The answers below are SYNTHETIC, derived by hand
 * from the C-04 probe of the test servers (positions only); they are not recordings.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkZeroPositionTest {
    private val gson = GsonBuilder().registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter()).setLenient().create()

    private fun parse(bookmarks: String): ApiResponse =
        gson.fromJson("""{"subsonic-response":{"status":"ok","version":"1.16.1","bookmarks":$bookmarks}}""", ApiResponse::class.java)

    // Gonic-style: position 0 present. Navidrome-style: position omitted. Plus a normal bookmark.
    private val mixed = parse(
        """{"bookmark":[
            {"entry":{"id":"zero","title":"Zero"},"position":0,"username":"u","created":"2026-12-18T10:00:00Z","changed":"2026-12-18T10:00:00Z"},
            {"entry":{"id":"omitted","title":"Omitted"},"username":"u","created":"2026-12-18T10:00:00Z","changed":"2026-12-18T10:00:00Z"},
            {"entry":{"id":"normal","title":"Normal"},"position":90000,"username":"u","created":"2026-12-18T10:00:00Z","changed":"2026-12-18T10:00:00Z"}
        ]}""")

    private fun source(response: ApiResponse, fromNetwork: Boolean = true) =
        LibraryRemoteDataSource(FakeLibraryApi(successCall(response, fromNetwork)))

    @Test fun aListWithZeroAndPositionLessBookmarksIsReadAndKeepsThemAsPresent() = runTest {
        val result = source(mixed).getBookmarks()
        assertTrue("$result", result is RemoteResult.Success)
        val bookmarks = (result as RemoteResult.Success).value.entries
        assertEquals(listOf("zero", "omitted", "normal"), bookmarks.map { it.entry?.id })
        assertEquals(listOf(0L, 0L, 90_000L), bookmarks.map { it.position })
    }

    @Test fun anEntryWithoutAnIdIsSkippedWithoutFailingTheList() = runTest {
        val answer = parse("""{"bookmark":[{"position":5000},{"entry":{"title":"no id"},"position":6000},{"entry":{"id":" "},"position":7000},{"entry":{"id":"normal"},"position":90000}]}""")
        val result = source(answer).getBookmarks()
        assertTrue("$result", result is RemoteResult.Success)
        assertEquals(listOf("normal"), (result as RemoteResult.Success).value.entries.map { it.entry?.id })
        // A list of only such entries names nothing: it is not an empty list.
        val only = source(parse("""{"bookmark":[{}]}""")).getBookmarks()
        assertEquals(RemoteError.Malformed, (only as RemoteResult.Failure).error)
    }

    @Test fun aMissingWrapperAndACachedAnswerBehaveAsBefore() = runTest {
        val noWrapper = gson.fromJson("""{"subsonic-response":{"status":"ok"}}""", ApiResponse::class.java)
        assertEquals(RemoteError.Malformed, ((source(noWrapper).getBookmarks()) as RemoteResult.Failure).error)
        assertEquals(RemoteError.NotNetworkFresh, (source(mixed, fromNetwork = false).getBookmarks() as RemoteResult.Failure).error)
    }

    // ---- Continue Listening: the merge ----------------------------------------------------------------------

    private val merges = mutableListOf<Map<String, Preferences.ResumePoint>>()
    private val resume = object : ResumePointState {
        override fun generation(server: String) = 0L
        override fun invalidation(server: String) = 0L
        override fun merge(server: String, generation: Long, invalidation: Long, points: Map<String, Preferences.ResumePoint>, gone: Set<String>?): List<Preferences.ResumePoint>? {
            merges += points
            return emptyList()
        }
    }

    @Test fun aZeroOrPositionLessBookmarkIsNeverAResumePoint() = runTest {
        val now = 100_000L
        val provider = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String) = source(mixed)
        }
        val tx = object : TransactionRunner { override suspend fun <R> run(block: suspend () -> R): R = block() }
        val sync = BookmarkSynchronizer(SyncStateStore(FakeLibrarySyncStateDao()) { now }, SyncPolicy(), SyncCoordinator(backgroundScope),
            provider, tx, ServerChangeCounter(), { false }, { "a" }, { now }, { emptySet() }, resume)
        assertEquals(SyncOutcome.Success, sync.sync("a", false))
        assertEquals(listOf(setOf("normal")), merges.map { it.keys })
        assertEquals(90_000L, merges.single().getValue("normal").position)
    }

    // ---- the deletion outbox ---------------------------------------------------------------------------------

    private fun entry() = OutboxEntry("s", "op", "rev", BookmarkDeletionOutbox.KIND, "k",
        """{"mediaId":"m","bookmarkId":"zero","completedToken":null}""", 0, 0, 0, "PENDING")

    private fun outbox(fresh: ApiResponse?): BookmarkDeletionOutbox {
        val read: suspend (String) -> RemoteResult<BookmarkList>? = { fresh?.let { source(it).getBookmarks() } }
        return BookmarkDeletionOutbox(mock<AppDatabase>(), mock<OutboxStore>(), ServerChangeCounter(),
            { _, rev, _: WriteOperation, _ -> WriteResult.Refused(rev, "SUBSONIC_70") },
            { _, _, _, _ -> true }, read)
    }

    @Test fun aZeroPositionEntryOfTheDeletedItemCountsAsPresent() = runTest {
        val result = outbox(mixed).send(entry())
        assertTrue("a zero-position entry of the item is still on the server: $result", result !is WriteResult.Confirmed)
    }

    @Test fun theDeletionIsConfirmedOnlyWhenTheItemIsAbsentFromAFreshAnswer() = runTest {
        val without = parse("""{"bookmark":[{"entry":{"id":"normal"},"position":90000}]}""")
        assertTrue(outbox(without).send(entry()) is WriteResult.Confirmed)
        assertTrue("no answer", outbox(null).send(entry()) !is WriteResult.Confirmed)
    }
}
