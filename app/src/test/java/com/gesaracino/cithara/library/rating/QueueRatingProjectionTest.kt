package com.gesaracino.cithara.library.rating

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class QueueRatingProjectionTest {
    @get:org.junit.Rule val instant = androidx.arch.core.executor.testing.InstantTaskExecutorRule()

    @Test fun reactivationForTheSameServerAndEpochNeverShowsAnEmptyMap() = runBlocking {
        val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            withContext(Dispatchers.IO) { db.queueDao().insert(Queue(Child("x")).apply { serverId = "a" }) }
            db.userItemStateDao().confirm("a", "SONG", "x", 4, 1)
            val active = kotlinx.coroutines.flow.MutableStateFlow<String?>("a")
            val live = QueueRatingProjection.observe(db, ServerChangeCounter(), active) { "a" }
            val seen = mutableListOf<Map<String, Int?>>()
            val observer = androidx.lifecycle.Observer<Map<String, Int?>> { seen.add(it) }
            fun waitFor(condition: () -> Boolean) {
                val deadline = System.currentTimeMillis() + 5000
                while (!condition()) {
                    org.robolectric.shadows.ShadowLooper.idleMainLooper()
                    check(System.currentTimeMillis() < deadline) { "condition not reached" }
                    Thread.sleep(20)
                }
            }
            live.observeForever(observer)
            waitFor { live.value == mapOf("x" to 4) }
            live.removeObserver(observer)
            live.observeForever(observer)
            try {
                Thread.sleep(300)
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                val firstMap = seen.indexOf(mapOf("x" to 4))
                assertTrue(seen.toString(), firstMap >= 0)
                assertTrue(seen.toString(), seen.drop(firstMap).none { it.isEmpty() })
                assertEquals(mapOf("x" to 4), live.value)
            } finally { live.removeObserver(observer) }
        } finally { db.close() }
    }

    @Test fun queuedRatingsUsePendingThenConfirmedOrRefusedAndRemainServerScoped() = runBlocking {
        val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            withContext(Dispatchers.IO) {
                for (id in listOf("a", "b")) db.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.test", 0, false, null))
                db.queueDao().insert(Queue(Child("song").apply { userRating = 1 }).apply { serverId = "a" })
                db.queueDao().insert(Queue(Child("uncached").apply { userRating = 2 }).apply { trackOrder = 1; serverId = "a" })
            }
            val changes = ServerChangeCounter()
            val store = OutboxStore(db, changes)
            val rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
            suspend fun projected(server: String) = QueueRatingProjection.project(db.userItemStateDao().observeQueueRatings(server).first())
            // No rating row: the queue row keeps its own rating (the id is absent from the map).
            assertFalse(projected("a").containsKey("song"))
            db.userItemStateDao().confirm("a", "SONG", "song", 2, 1)
            assertEquals(2, projected("a")["song"])
            assertTrue(rating.enqueue("a", 0, RatingItemType.SONG, "song", 4, 1))
            assertEquals(4, projected("a")["song"])
            assertFalse(projected("b").containsKey("song"))
            OutboxProcessor(db.outboxDao(), store, changes, listOf(rating)).run("a")
            assertEquals(4, projected("a")["song"])
            val refusing = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Refused(revision, "REFUSED") }, { false })
            assertTrue(refusing.enqueue("a", 0, RatingItemType.SONG, "song", 0, 2))
            assertEquals(0, projected("a")["song"])
            OutboxProcessor(db.outboxDao(), store, changes, listOf(refusing)).run("a")
            assertEquals(4, projected("a")["song"])
            assertTrue(rating.enqueue("a", 0, RatingItemType.SONG, "uncached", 5, 3))
            OutboxProcessor(db.outboxDao(), store, changes, listOf(rating)).run("a")
            assertEquals(5, projected("a")["uncached"])
            assertTrue(refusing.enqueue("a", 0, RatingItemType.SONG, "uncached", 0, 4))
            OutboxProcessor(db.outboxDao(), store, changes, listOf(refusing)).run("a")
            assertEquals(5, projected("a")["uncached"])
            assertFalse(projected("b").containsKey("uncached"))
            // The queue is server A's: a rating of the same song on B is not projected onto it.
            db.userItemStateDao().confirm("b", "SONG", "song", 5, 1)
            assertTrue(projected("b").isEmpty())
            // B's own queue row for the same song is rated with B's rating only.
            withContext(Dispatchers.IO) { db.queueDao().insert(Queue(Child("song")).apply { serverId = "b" }) }
            assertEquals(5, projected("b")["song"])
            assertEquals(4, projected("a")["song"])
        } finally { db.close() }
    }
}
