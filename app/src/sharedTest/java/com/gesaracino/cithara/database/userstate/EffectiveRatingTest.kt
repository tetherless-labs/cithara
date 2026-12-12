package com.gesaracino.cithara.database.userstate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class EffectiveRatingTest {
    private lateinit var db: com.gesaracino.cithara.database.AppDatabase
    private val dao get() = db.userItemStateDao()

    @Before fun open() { db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun close() { db.close() }

    private suspend fun outbox(state: String) =
        db.outboxDao().put(OutboxEntry("a", "rating:SONG:s", "rev1", "rating", "rating:SONG:s", "{}", 1, 1, 0, state))

    @Test fun noRowIsNull() = runBlocking {
        assertNull(dao.get("a", "SONG", "s"))
        assertNull(dao.observe("a", "SONG", "s").first())
    }

    @Test fun confirmedOnlyShowsTheConfirmedValue() = runBlocking {
        dao.confirm("a", "SONG", "s", 3, 10)
        val row = dao.get("a", "SONG", "s")!!
        assertEquals(3, row.rating); assertEquals(3, row.confirmedRating)
        assertNull(row.pendingRating); assertNull(row.outboxState); assertNull(row.outboxRevision)
    }

    @Test fun pendingShowsThePendingValueAndKeepsTheConfirmedOne() = runBlocking {
        dao.confirm("a", "SONG", "s", 3, 10)
        dao.setPending("a", "SONG", "s", 5)
        outbox("pending")
        val row = dao.get("a", "SONG", "s")!!
        assertEquals(5, row.rating); assertEquals(5, row.pendingRating); assertEquals(3, row.confirmedRating)
        assertEquals("pending", row.outboxState); assertEquals("rev1", row.outboxRevision)
    }

    @Test fun pendingWithoutAConfirmedValueCreatesTheRow() = runBlocking {
        dao.setPending("a", "ALBUM", "x", 2)
        val row = dao.get("a", "ALBUM", "x")!!
        assertEquals(2, row.rating); assertNull(row.confirmedRating)
        assertNull(dao.get("a", "SONG", "x")); assertNull(dao.get("b", "ALBUM", "x"))
    }

    @Test fun refusedShowsTheConfirmedValueAndNoPending() = runBlocking {
        dao.confirm("a", "SONG", "s", 3, 10)
        dao.setPending("a", "SONG", "s", 0)
        outbox("refused")
        val row = dao.observe("a", "SONG", "s").first()!!
        assertEquals(3, row.rating); assertEquals(3, row.confirmedRating)
        assertNull(row.pendingRating); assertEquals("refused", row.outboxState)
    }

    @Test fun confirmClearsPendingAndStampsTime() = runBlocking {
        dao.setPending("a", "SONG", "s", 4)
        dao.confirm("a", "SONG", "s", 4, 99)
        val stored = db.openHelper.readableDatabase.query("SELECT rating, pending_rating, rating_confirmed_at FROM user_item_state").use {
            it.moveToFirst(); Triple(it.getInt(0), it.isNull(1), it.getLong(2))
        }
        assertEquals(Triple(4, true, 99L), stored)
    }

    @Test fun queueJoinOnlyListsRatedSongsOfTheGivenServer() = runBlocking {
        // The same song is queued on A and on B (the queue key is (server_id, track_order)).
        db.queueDao().insert(com.gesaracino.cithara.model.Queue(com.gesaracino.cithara.subsonic.models.Child("s")).apply { serverId = "a" })
        db.queueDao().insert(com.gesaracino.cithara.model.Queue(com.gesaracino.cithara.subsonic.models.Child("s")).apply { serverId = "b" })
        dao.confirm("a", "SONG", "s", 2, 1)
        dao.confirm("b", "SONG", "s", 5, 1)
        dao.confirm("a", "ALBUM", "s", 4, 1)
        assertEquals(listOf(QueueRating("s", 2)), dao.observeQueueRatings("a").first())
        assertEquals(listOf(QueueRating("s", 5)), dao.observeQueueRatings("b").first())
        assertEquals(emptyList<QueueRating>(), dao.observeQueueRatings("c").first())
    }
}
