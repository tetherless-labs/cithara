package com.gesaracino.cithara.database.outbox

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.PendingPlay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** `ServerMutationDao.countUnsent`: every unacknowledged row of one server, across the three tables. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class UnsentChangesCountTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun outbox(server: String, op: String) = OutboxEntry(
        serverId = server, operationId = op, revision = "r", kind = "rating", orderingKey = "k-$op",
        payload = "{}", createdAt = 1L, nextAttemptAt = 0L, attempts = 0, state = "pending",
    )

    @Test
    fun noRowsCountZero() {
        assertEquals(0, db.serverMutationDao().countUnsent("A"))
    }

    @Test
    fun rowsOfTheThreeTablesAreCountedPerServer() = runBlocking {
        db.outboxDao().put(outbox("A", "1"))
        db.outboxDao().put(outbox("A", "2"))
        db.outboxDao().put(outbox("B", "3"))
        db.favoriteDao().insert(Favorite(1L, "song-a", null, null, true, "A"))
        db.favoriteDao().insert(Favorite(2L, "song-b", null, null, true, "B"))
        db.favoriteDao().insert(Favorite(3L, "song-c", null, null, false, "B"))
        db.pendingPlayDao().enqueue(PendingPlay(serverId = "A", songId = "x", playedAt = 1L))
        db.pendingPlayDao().enqueue(PendingPlay(serverId = "B", songId = "y", playedAt = 2L))

        assertEquals(4, db.serverMutationDao().countUnsent("A"))
        assertEquals(4, db.serverMutationDao().countUnsent("B"))
        assertEquals(0, db.serverMutationDao().countUnsent("C"))
    }

    @Test
    fun bookkeepingRowsAndRepeatedLikesOfOneItemAreNotCounted() = runBlocking {
        db.outboxDao().put(outbox("A", "1"))
        // The saved queue's baseline, the confirmed share and podcast markers and the station mapping are not changes.
        for (kind in listOf("play-queue-baseline", "share-revoked", "share-edit-confirmed", "podcast-refresh", "podcast-channel-removed", "radio-mapping")) {
            db.outboxDao().put(outbox("A", "bk-$kind").copy(kind = kind, state = "confirmed"))
        }
        // The same song liked, unliked and liked again: one change.
        db.favoriteDao().insert(Favorite(1L, "song-a", null, null, true, "A"))
        db.favoriteDao().insert(Favorite(2L, "song-a", null, null, false, "A"))
        db.favoriteDao().insert(Favorite(3L, "song-a", null, null, true, "A"))
        db.favoriteDao().insert(Favorite(4L, null, "album-a", null, true, "A"))

        assertEquals(3, db.serverMutationDao().countUnsent("A"))
        assertEquals(3, db.pendingChangesDao().observeCount("A").first())
    }

    @Test
    fun aServerWithOneKindOnlyCountsThatKind() = runBlocking {
        db.favoriteDao().insert(Favorite(1L, "song-a", null, null, true, "A"))
        db.pendingPlayDao().enqueue(PendingPlay(serverId = "B", songId = "y", playedAt = 2L))

        assertEquals(1, db.serverMutationDao().countUnsent("A"))
        assertEquals(1, db.serverMutationDao().countUnsent("B"))
    }
}
