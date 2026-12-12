package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.PendingPlay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The `pending_play` table through its DAO (SYNC-003): the order plays are sent in, the apart
 * partitions of two servers, and the cap of [PendingPlay.MAX_PER_SERVER] rows per server that drops
 * that server's oldest plays.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PendingPlayDaoTest {
    private lateinit var db: AppDatabase
    private val dao get() = db.pendingPlayDao()

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun play(server: String, song: String, at: Long, attempts: Int = 0) =
        PendingPlay(serverId = server, songId = song, playedAt = at, attempts = attempts)

    @Test
    fun playsComeBackOldestFirstAndTiesGoInTheOrderTheyWereQueued() = runBlocking {
        dao.enqueue(play("s1", "c", 3_000L))
        dao.enqueue(play("s1", "a", 1_000L))
        dao.enqueue(play("s1", "b1", 2_000L))
        dao.enqueue(play("s1", "b2", 2_000L))

        assertEquals(listOf("a", "b1", "b2", "c"), dao.getForServer("s1").map { it.songId })
    }

    @Test
    fun theSameSongPlayedTwiceIsTwoRows() = runBlocking {
        dao.enqueue(play("s1", "song", 1_000L))
        dao.enqueue(play("s1", "song", 2_000L))

        assertEquals(listOf(1_000L, 2_000L), dao.getForServer("s1").map { it.playedAt })
        assertEquals(2, dao.count("s1"))
    }

    @Test
    fun twoServersKeepApartPartitions() = runBlocking {
        dao.enqueue(play("s1", "a", 1_000L))
        dao.enqueue(play("s2", "b", 2_000L))

        assertEquals(listOf("a"), dao.getForServer("s1").map { it.songId })
        assertEquals(listOf("b"), dao.getForServer("s2").map { it.songId })
        assertEquals(0, dao.count("s3"))
        assertTrue(dao.getForServer("s3").isEmpty())
    }

    @Test
    fun aServerKeepsItsNewest1000PlaysAndTheOldestOnesAreDropped() = runBlocking {
        for (i in 1..PendingPlay.MAX_PER_SERVER) dao.enqueue(play("s1", "song-$i", i.toLong()))
        dao.enqueue(play("s2", "other", 1L))
        assertEquals(PendingPlay.MAX_PER_SERVER, dao.count("s1"))

        // One more drops exactly the oldest of that server.
        dao.enqueue(play("s1", "song-new", 5_000L))

        val kept = dao.getForServer("s1")
        assertEquals(PendingPlay.MAX_PER_SERVER, kept.size)
        assertEquals("song-2", kept.first().songId)
        assertEquals("song-new", kept.last().songId)
        // The other server is not touched by the cap of the first.
        assertEquals(listOf("other"), dao.getForServer("s2").map { it.songId })
    }

    @Test
    fun theCapDropsTheOldestByTimeNotByInsertionOrder() = runBlocking {
        for (i in 1..PendingPlay.MAX_PER_SERVER) dao.enqueue(play("s1", "song-$i", 10_000L + i))

        // A play queued late but made long ago is the oldest: it is the one that goes.
        dao.enqueue(play("s1", "ancient", 1L))

        val kept = dao.getForServer("s1")
        assertEquals(PendingPlay.MAX_PER_SERVER, kept.size)
        assertTrue(kept.none { it.songId == "ancient" })
        assertEquals("song-1", kept.first().songId)
    }

    @Test
    fun attemptsAreStoredAndUpdatedPerRow() = runBlocking {
        val first = dao.enqueue(play("s1", "a", 1_000L, attempts = 1))
        val second = dao.enqueue(play("s1", "b", 2_000L))

        dao.setAttempts(second, 5, 1_800_000_000_000L)

        val rows = dao.getForServer("s1").associateBy { it.id }
        assertEquals(1, rows.getValue(first).attempts)
        assertEquals(5, rows.getValue(second).attempts)
        assertEquals("the other row keeps its wait", 0L, rows.getValue(first).nextAttemptAt)
        assertEquals(1_800_000_000_000L, rows.getValue(second).nextAttemptAt)
    }

    @Test
    fun theWaitIsStoredWithTheRowAndDefaultsToDueNow() = runBlocking {
        val held = dao.enqueue(PendingPlay(serverId = "s1", songId = "a", playedAt = 1_000L, attempts = 1, nextAttemptAt = 1_800_000_900_000L))
        val due = dao.enqueue(play("s1", "b", 2_000L))

        val rows = dao.getForServer("s1").associateBy { it.id }
        assertEquals(1_800_000_900_000L, rows.getValue(held).nextAttemptAt)
        assertEquals(0L, rows.getValue(due).nextAttemptAt)
        // The wait does not change the order the plays are listed in: the oldest play first.
        assertEquals(listOf("a", "b"), dao.getForServer("s1").map { it.songId })
    }
}
