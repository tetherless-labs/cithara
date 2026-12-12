package com.gesaracino.cithara.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** REM-009: `UserItemStateDao.observeSongRatings` reports the effective rating of a server's songs. */
@RunWith(AndroidJUnit4::class)
class SongRatingsDaoTest {
    @Test fun refusedRatingOfASongWithNoConfirmedRatingReportsNull() = runBlocking {
        val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            val dao = db.userItemStateDao()
            val changes = ServerChangeCounter()
            val store = OutboxStore(db, changes)
            val refusing = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Refused(revision, "REFUSED") }, { false })
            assertEquals(true, refusing.enqueue("a", 0, RatingItemType.SONG, "fresh", 4, 1))
            assertEquals(4, dao.observeSongRatings("a").first().single { it.id == "fresh" }.rating) // pending
            OutboxProcessor(db.outboxDao(), store, changes, listOf(refusing)).run("a")
            val row = dao.observeSongRatings("a").first().single { it.id == "fresh" }
            assertNull(row.rating) // the list's own value shows again (see SongHorizontalAdapterRatingTest)
        } finally { db.close() }
    }

    @Test fun pendingShowsRefusedFallsBackAndOtherServersAndTypesAreExcluded() = runBlocking {
        val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            for (id in listOf("a", "b")) db.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.test", 0, false, null))
            val dao = db.userItemStateDao()
            suspend fun songs(server: String) = dao.observeSongRatings(server).first().associate { it.id to it.rating }
            val changes = ServerChangeCounter()
            val store = OutboxStore(db, changes)
            val accepting = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
            val refusing = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Refused(revision, "REFUSED") }, { false })

            dao.confirm("a", "SONG", "confirmed", 2, 1)
            dao.confirm("a", "SONG", "pending", 2, 1)
            assertEquals(2, songs("a")["pending"])
            assertEquals(true, accepting.enqueue("a", 0, RatingItemType.SONG, "pending", 5, 2))
            assertEquals(5, songs("a")["pending"]) // waiting: the queued value shows
            dao.confirm("a", "SONG", "refused", 3, 1)
            assertEquals(true, refusing.enqueue("a", 0, RatingItemType.SONG, "refused", 1, 3))
            assertEquals(1, songs("a")["refused"])
            OutboxProcessor(db.outboxDao(), store, changes, listOf(refusing)).run("a")
            assertEquals(3, songs("a")["refused"]) // refused: the confirmed value again

            dao.confirm("b", "SONG", "other", 4, 1)
            dao.confirm("a", "ALBUM", "album", 4, 1)
            val a = songs("a")
            assertEquals(2, a["confirmed"])
            assertFalse(a.containsKey("other"))
            assertFalse(a.containsKey("album"))
            assertEquals(mapOf("other" to 4), songs("b"))
        } finally { db.close() }
    }
}
