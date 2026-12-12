package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Play all" collects every matching song page by page. */
class SongPagingTest {
    /** A server with [total] songs "s0".."s{total-1}" that answers pages like search3 does. */
    private class FakeServer(val total: Int, val failAtOffset: Int? = null) {
        val calls = mutableListOf<Pair<Int, Int>>()

        suspend fun page(offset: Int, limit: Int): List<Child>? {
            calls += offset to limit
            if (offset == failAtOffset) return null
            return (offset until minOf(total, offset + limit)).map { Child(id = "s$it", title = "t$it") }
        }
    }

    @Test
    fun aShortFirstPageIsTheOnlyRequest() = runTest {
        val server = FakeServer(total = 37)
        val songs = SongPaging.fetchAll(pageSize = 100) { o, l -> server.page(o, l) }

        assertEquals(37, songs.size)
        assertEquals(listOf(0 to 100), server.calls)
    }

    @Test
    fun fullPagesAreFollowedByTheNextOneUntilAShortPageAndJoinedInOrder() = runTest {
        val server = FakeServer(total = 250)
        val songs = SongPaging.fetchAll(pageSize = 100) { o, l -> server.page(o, l) }

        assertEquals((0 until 250).map { "s$it" }, songs.map { it.id })
        assertEquals(listOf(0 to 100, 100 to 100, 200 to 100), server.calls)
    }

    @Test
    fun anExactMultipleNeedsOneMoreRequestWhichComesBackEmpty() = runTest {
        val server = FakeServer(total = 200)
        val songs = SongPaging.fetchAll(pageSize = 100) { o, l -> server.page(o, l) }

        assertEquals(200, songs.size)
        assertEquals(listOf(0 to 100, 100 to 100, 200 to 100), server.calls)
    }

    @Test
    fun noMatchesIsAnEmptyList() = runTest {
        val server = FakeServer(total = 0)
        assertTrue(SongPaging.fetchAll(pageSize = 100) { o, l -> server.page(o, l) }.isEmpty())
        assertEquals(1, server.calls.size)
    }

    @Test
    fun aFailedPageKeepsWhatWasCollectedAndStops() = runTest {
        val server = FakeServer(total = 500, failAtOffset = 200)
        val songs = SongPaging.fetchAll(pageSize = 100) { o, l -> server.page(o, l) }

        assertEquals(200, songs.size)
        assertEquals(listOf(0 to 100, 100 to 100, 200 to 100), server.calls)
    }

    @Test
    fun thePageSizeDefaultsToAThousand() = runTest {
        val server = FakeServer(total = 1500)
        val songs = SongPaging.fetchAll { o, l -> server.page(o, l) }

        assertEquals(1500, songs.size)
        assertEquals(listOf(0 to 1000, 1000 to 1000), server.calls)
    }
}

/** The "Play all" label names a number only when the results request did not hit its cap. */
class PlayAllCountTest {
    private fun results(songs: Int) = SearchResults(
        "q", emptyList(), emptyList(), (1..songs).map { Child(id = "s$it", title = "t$it") }, emptyList(),
    )

    @Test
    fun belowTheCapTheNumberIsKnown() {
        assertEquals(37, SearchResultsLayout.playAllCount(results(37), 100))
        assertEquals(99, SearchResultsLayout.playAllCount(results(99), 100))
    }

    @Test
    fun atTheCapThereMayBeMoreSoNoNumber() {
        assertNull(SearchResultsLayout.playAllCount(results(100), 100))
    }
}
