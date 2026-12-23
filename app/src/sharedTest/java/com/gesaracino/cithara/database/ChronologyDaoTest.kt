package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.dao.ChronologyDao
import com.gesaracino.cithara.model.Chronology
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.lifecycle.Observer
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [ChronologyDao.getLastPlayedSync] (the one-shot read Android Auto uses instead of an observer),
 * [ChronologyDao.getTopSince] (Home's "Your top songs": the songs of the window ranked by how many
 * plays they have in it) and [ChronologyDao.savePlay] (the song's row and one play row, TOP-2) on an
 * in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ChronologyDaoTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private lateinit var db: AppDatabase
    private lateinit var dao: ChronologyDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.chronologyDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** One play, saved as the app saves it: the song's row and one play row. */
    private fun played(server: String, id: String, timestamp: Long) {
        dao.savePlay(Chronology(id = id, timestamp = timestamp, server = server))
    }

    private fun playRows(server: String): List<Pair<String, Long>> =
        db.query("SELECT song_id, timestamp FROM chronology_play WHERE server = ? ORDER BY play_id", arrayOf<Any?>(server)).use { c ->
            val rows = mutableListOf<Pair<String, Long>>()
            while (c.moveToNext()) rows += c.getString(0) to c.getLong(1)
            rows
        }

    private fun songRows(server: String): Int =
        db.query("SELECT COUNT(*) FROM chronology WHERE server = ?", arrayOf<Any?>(server)).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun returnsAnEmptyListWhenThereIsNoHistory() {
        assertTrue(dao.getLastPlayedSync("server-a", 10).isEmpty())
    }

    @Test
    fun returnsTheNewestRowsFirstAndAtMostCount() {
        played("server-a", "t1", 100)
        played("server-a", "t2", 300)
        played("server-a", "t3", 200)
        played("server-a", "t4", 400)

        assertEquals(listOf("t4", "t2"), dao.getLastPlayedSync("server-a", 2).map { it.id })
        assertEquals(listOf("t4", "t2", "t3", "t1"), dao.getLastPlayedSync("server-a", 10).map { it.id })
    }

    @Test
    fun excludesTheRowsOfOtherServers() {
        played("server-a", "t1", 100)
        played("server-b", "t2", 500)
        played("server-b", "t3", 600)

        val rows = dao.getLastPlayedSync("server-a", 10)

        assertEquals(listOf("t1"), rows.map { it.id })
        assertEquals(listOf("server-a"), rows.map { it.server })
        assertTrue(dao.getLastPlayedSync("server-c", 10).isEmpty())
    }

    @Test
    fun aTrackPlayedAgainIsListedOnceAtItsLatestPlay() {
        played("server-a", "t1", 100)
        played("server-a", "t2", 200)
        // Same primary key (server, id): the insert replaces the row.
        played("server-a", "t1", 300)

        assertEquals(listOf("t1", "t2"), dao.getLastPlayedSync("server-a", 10).map { it.id })
    }

    @Test
    fun givesTheSameRowsInTheSameOrderAsTheLiveDataQuery() {
        played("server-a", "t1", 100)
        played("server-a", "t2", 300)
        played("server-a", "t3", 200)
        played("server-b", "t9", 900)

        val live = dao.getLastPlayed("server-a", 2).getOrAwaitValue()

        assertEquals(live.map { it.id }, dao.getLastPlayedSync("server-a", 2).map { it.id })
    }

    // ---- savePlay for an item that says no album (one a Cast receiver gave back)

    private fun songRow(server: String, id: String) = dao.getLastPlayedSync(server, 10).single { it.id == id }
        .let { listOf(it.title, it.artist, it.album, it.albumId, it.timestamp) }

    private fun song(timestamp: Long, album: String?, server: String = "server-a") =
        Chronology(id = "t1", timestamp = timestamp, server = server).apply {
            title = "Song"
            if (album != null) { artist = "Artist"; this.album = album; albumId = "id of $album" }
        }

    @Test
    fun aPlayWithNoAlbumKeepsWhatTheSongsRowSays_andMovesItUp() {
        dao.savePlay(song(100, "Album"))
        dao.savePlay(song(150, "Other", server = "server-b"))
        played("server-a", "t2", 200)

        dao.savePlay(song(300, album = null))

        assertEquals(listOf("t1", "t2"), dao.getLastPlayedSync("server-a", 10).map { it.id })
        assertEquals(listOf("Song", "Artist", "Album", "id of Album", 300L), songRow("server-a", "t1"))
        assertEquals(listOf("Song", "Artist", "Other", "id of Other", 150L), songRow("server-b", "t1"))
        assertEquals(listOf("t1" to 100L, "t2" to 200L, "t1" to 300L), playRows("server-a"))
    }

    @Test
    fun aPlayWithAnAlbumReplacesTheRow_andOneWithNoneMakesTheFirstRow() {
        dao.savePlay(song(100, album = null))
        assertEquals(listOf("Song", null, null, null, 100L), songRow("server-a", "t1"))

        dao.savePlay(song(200, "Album"))
        dao.savePlay(song(300, "Renamed"))

        assertEquals(listOf("Song", "Artist", "Renamed", "id of Renamed", 300L), songRow("server-a", "t1"))
        assertEquals(3, playRows("server-a").size)
    }

    // ---- getTopSince: Home's "Your top songs"

    private fun top(server: String, since: Long) = dao.getTopSince(server, since).getOrAwaitValue().map { it.id }

    @Test
    fun topSinceListsTheRowsInsideTheWindowOnly() {
        played("server-a", "before", 999)
        played("server-a", "edge", 1_000)
        played("server-a", "inside", 5_000)

        assertEquals(setOf("edge", "inside"), top("server-a", 1_000).toSet())
        assertEquals(listOf("inside"), top("server-a", 1_001))
        assertTrue(top("server-a", 5_001).isEmpty())
    }

    @Test
    fun topSinceHasNoUpperBound() {
        // Far in the future: a play saved after the query was made is inside it.
        played("server-a", "later", Long.MAX_VALUE / 2)

        assertEquals(listOf("later"), top("server-a", 0))
    }

    @Test
    fun topSinceNeverListsAnotherServersRows() {
        played("server-a", "mine", 2_000)
        played("server-b", "theirs", 3_000)
        played("server-b", "mine", 4_000)

        val rows = dao.getTopSince("server-a", 0).getOrAwaitValue()

        assertEquals(listOf("mine"), rows.map { it.id })
        assertEquals(listOf("server-a"), rows.map { it.server })
        assertTrue(top("server-c", 0).isEmpty())
    }

    @Test
    fun aPlayInsertedAfterTheLiveDataIsObservedReachesTheObserver() {
        // Plays of one server are saved close to each other in time, as the prune of old plays expects.
        played("server-a", "t1", System.currentTimeMillis())
        val lists = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val observer = Observer<List<Chronology>> { lists += it.map { c -> c.id } }
        val live = dao.getTopSince("server-a", 1_000)
        live.observeForever(observer)
        try {
            waitUntil("the first list") { lists.isNotEmpty() }
            assertEquals(listOf("t1"), lists.last())

            // The window is "since": the new play is inside it, with a time after the query was made.
            played("server-a", "t2", System.currentTimeMillis() + 60_000)

            waitUntil("the new list") { lists.last().contains("t2") }
            assertEquals(setOf("t1", "t2"), lists.last().toSet())
        } finally {
            live.removeObserver(observer)
        }
    }

    @Test
    fun topSinceTiesGoToTheLatestPlayThenTheId() {
        // One play each, so every count is 1: all songs tie.
        played("server-a", "b", 3_000)
        played("server-a", "a", 3_000)
        played("server-a", "z", 4_000)
        played("server-a", "old", 2_000)

        assertEquals(listOf("z", "a", "b", "old"), top("server-a", 0))
    }

    @Test
    fun topSinceReturnsAtMostTwentyRows() {
        for (i in 1..25) played("server-a", "t%02d".format(i), 1_000L + i)

        val ids = top("server-a", 0)

        assertEquals(20, ids.size)
        assertEquals("t25", ids.first())
        assertEquals("t06", ids.last())
    }

    @Test
    fun aSongPlayedThreeTimesRanksAboveOneStillPlayedOnce() {
        played("server-a", "once-late", 9_000)
        played("server-a", "three", 2_000)
        played("server-a", "three", 3_000)
        played("server-a", "three", 4_000)
        played("server-a", "twice", 5_000)
        played("server-a", "twice", 6_000)

        // Most plays first, however old the plays are, as long as they are in the window: "once-late"
        // has the latest play of all and still comes last.
        assertEquals(listOf("three", "twice", "once-late"), top("server-a", 0))
    }

    @Test
    fun playsBeforeTheWindowDoNotCount() {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        // Five plays three weeks ago and one this week, against two plays this week.
        repeat(5) { played("server-a", "old-favourite", now - 21 * day + it) }
        played("server-a", "old-favourite", now - 2 * day)
        played("server-a", "recent", now - 1 * day)
        played("server-a", "recent", now - 3 * day)

        // The week: the old favourite has 1 play, "recent" has 2.
        assertEquals(listOf("recent", "old-favourite"), top("server-a", now - 7 * day))
        // The month: the old favourite has 6 plays, "recent" 2.
        assertEquals(listOf("old-favourite", "recent"), top("server-a", now - 30 * day))
        // A song with no play in the window is not listed.
        assertEquals(listOf("recent"), top("server-a", now - 1 * day - 1))
    }

    @Test
    fun theCountOfASongNeverIncludesAnotherServersPlays() {
        played("server-a", "x", 2_000)
        played("server-a", "y", 3_000)
        played("server-a", "y", 3_500)
        // The same song ids on another server, many times: they must not lift "x" above "y" on server-a.
        repeat(10) { played("server-b", "x", 4_000L + it) }

        assertEquals(listOf("y", "x"), top("server-a", 0))
        assertEquals(listOf("x"), top("server-b", 0))
    }

    @Test
    fun aPlayInsertedAfterTheLiveDataIsObservedChangesTheRanking() {
        played("server-a", "a", 2_000)
        played("server-a", "a", 2_100)
        played("server-a", "b", 3_000)
        val lists = java.util.concurrent.CopyOnWriteArrayList<List<String>>()
        val observer = Observer<List<Chronology>> { lists += it.map { c -> c.id } }
        val live = dao.getTopSince("server-a", 1_000)
        live.observeForever(observer)
        try {
            waitUntil("the first list") { lists.isNotEmpty() }
            assertEquals(listOf("a", "b"), lists.last())

            // Two more plays of "b" (a play row only, the song's row is replaced): the count moves it first.
            played("server-a", "b", 4_000)
            played("server-a", "b", 5_000)

            waitUntil("the new order") { lists.last() == listOf("b", "a") }
        } finally {
            live.removeObserver(observer)
        }
    }

    @Test
    fun savePlayWritesTheSongRowAndOnePlayRowTogether() {
        played("server-a", "t1", 1_000)
        played("server-a", "t1", 2_000)
        played("server-a", "t2", 3_000)

        // One row per song and server, with its latest play.
        assertEquals(2, songRows("server-a"))
        assertEquals(2_000L, dao.getLastPlayedSync("server-a", 10).single { it.id == "t1" }.timestamp)
        // One row per play.
        assertEquals(listOf("t1" to 1_000L, "t1" to 2_000L, "t2" to 3_000L), playRows("server-a"))
        assertTrue(playRows("server-b").isEmpty())
    }

    @Test
    fun savePlayDeletesThePlaysOlderThanFourHundredDaysOfThatServerOnly() {
        val day = 24L * 60 * 60 * 1000
        val now = 1_000 * day
        played("server-a", "ancient", now - 401 * day)
        played("server-a", "limit", now - 399 * day)
        played("server-b", "other-ancient", now - 401 * day)
        // Nothing is deleted yet: each play only deletes what is older than 400 days before itself.
        assertEquals(listOf("ancient" to now - 401 * day, "limit" to now - 399 * day), playRows("server-a"))

        played("server-a", "fresh", now)

        // The next save of server-a deletes its play older than 400 days, and keeps the one just inside it.
        assertEquals(listOf("limit" to now - 399 * day, "fresh" to now), playRows("server-a"))
        // Another server's old play is not touched by it.
        assertEquals(listOf("other-ancient" to now - 401 * day), playRows("server-b"))
        // The song rows are never deleted: "ancient" is still a song of the server, with no play in a window.
        assertEquals(3, songRows("server-a"))
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(DEVICE_WAIT_SECONDS)
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < deadline)
            Thread.sleep(20)
        }
    }
}
