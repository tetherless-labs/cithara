package com.gesaracino.cithara.library.favorites

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.function.Consumer

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class FavoriteIntentIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private val dispatchers = object : DispatcherProvider {
        override val main = Dispatchers.IO
        override val default = Dispatchers.IO
        override val io = Dispatchers.IO
    }
    private val unusedSender = object : FavoriteSender {
        override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("legacy sender used")
        override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("legacy sender used")
    }

    @Test fun rapidOppositeIntentIsPersistedBeforeFirstReplyAndDeliveredAfterOldAck() = runBlocking {
        val db = TestDatabases.inMemory(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
            val song = Child("s").apply { title = "Synthetic" }
            db.librarySongDao().upsertSongs(listOf(song.toSongEntity("a", null, 1)))
            val changes = ServerChangeCounter(scope)
            val sent = mutableListOf<Boolean>()
            val firstStarted = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val secondSent = CompletableDeferred<Unit>()
            lateinit var processor: FavoriteOutboxProcessor
            val writer = FavoriteIntentWriter(db, changes, { scope.launch { processor.flush() } }, scope, dispatchers,
                now = { 10 }, activeServer = { "a" })
            processor = FavoriteOutboxProcessor(db.favoriteDao(), unusedSender, SyncCoordinator(scope), {},
                activeServerId = MutableStateFlow("a"), scope = scope, dispatchers = dispatchers,
                serverSend = { server, row, _ ->
                    assertEquals("a", server)
                    assertNotNull("intent must exist before send", db.favoriteDao().getAll().find { it.timestamp == row.timestamp })
                    synchronized(sent) { sent.add(row.toStar) }
                    if (row.toStar) { firstStarted.complete(Unit); release.await() } else secondSent.complete(Unit)
                    ApiOutcome.Ok
                }, changes = changes)
            val starSaved = CompletableDeferred<Boolean>()
            writer.enqueue("a", changes.current("a"), "s", null, null, true, null, Consumer { starSaved.complete(it.saved) })
            assertTrue(withTimeout(10_000) { starSaved.await() })
            withTimeout(10_000) { firstStarted.await() }
            assertEquals(listOf("s"), db.librarySongDao().observeStarred("a").first().map { it.song.id })
            val unstarSaved = CompletableDeferred<Boolean>()
            writer.enqueue("a", changes.current("a"), "s", null, null, false, null, Consumer { unstarSaved.complete(it.saved) })
            assertTrue(withTimeout(10_000) { unstarSaved.await() })
            assertTrue(db.librarySongDao().observeStarred("a").first().isEmpty())
            assertEquals(2, db.favoriteDao().getForServer("a").size)
            release.complete(Unit)
            withTimeout(10_000) { secondSent.await() }
            withTimeout(10_000) { while (db.favoriteDao().getForServer("a").isNotEmpty()) delay(10) }
            assertEquals(listOf(true, false), synchronized(sent) { sent.toList() })
        } finally { scope.cancelAndJoinBlocking(); db.close() }
    }

    @Test fun identityReplacementAtomicallyInvalidatesOnlyItsServerRows() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
            db.favoriteDao().insert(Favorite(1, "s", null, null, true, "a"))
            db.favoriteDao().insert(Favorite(2, "s", null, null, true, "b"))
            db.favoriteDao().insert(Favorite(3, "legacy", null, null, true, null))
            assertTrue(db.serverMutationDao().updateAndInvalidate(server("a").copy(username = "new")))
            assertEquals(listOf(2L, 3L), db.favoriteDao().getAll().map { it.timestamp }.sorted())
        } finally { db.close() }
    }
}
