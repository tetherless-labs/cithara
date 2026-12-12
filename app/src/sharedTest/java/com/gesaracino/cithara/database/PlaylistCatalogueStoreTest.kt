package com.gesaracino.cithara.database

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistCatalogueStoreTest {
    private lateinit var db: AppDatabase
    private lateinit var store: PlaylistCatalogueStore

    @Before fun setup() {
        db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        store = PlaylistCatalogueStore(db)
        for (server in listOf("A", "B")) {
            for (id in listOf("keep", "remove")) {
                db.playlistDao().insertFor(server, Playlist(id, "$server $id").apply { lastPlayed = 123 })
                db.playlistSongDao().insertAllFor(server, listOf(PlaylistSong(id, "song", "Title", "Artist", "Album", 1, null, 100, null, null)))
                db.pinnedPlaylistDao().pin(server, id)
                db.syncedPlaylistDao().add(id, server)
            }
        }
    }

    @After fun close() = db.close()

    @Test fun replacementPreservesLocalStateAndOtherServer() = runBlocking {
        store.replaceAll("A", listOf(Playlist("keep", "Updated").apply {
            owner = "owner"; readonly = true; isUniversal = true; allowedUsers = listOf("editor")
        }, Playlist("new", "New")))
        val retained = db.playlistDao().getAllSync("A").single { it.id == "keep" }
        assertEquals("Updated", retained.name)
        assertEquals(123L, retained.lastPlayed)
        assertEquals("owner", retained.owner)
        assertEquals(true, retained.readonly)
        assertEquals(true, retained.isUniversal)
        assertEquals(listOf("editor"), retained.allowedUsers)
        assertEquals(setOf("keep", "new"), db.playlistDao().getAllSync("A").map { it.id }.toSet())
        assertEquals(1, db.playlistSongDao().getSongsForPlaylistSync("A", "keep").size)
        assertTrue(db.pinnedPlaylistDao().isPinned("A", "keep"))
        assertEquals(listOf("keep"), db.syncedPlaylistDao().getAllSynced("A").map { it.id })
        assertTrue(db.playlistSongDao().getSongsForPlaylistSync("A", "remove").isEmpty())
        assertFalse(db.pinnedPlaylistDao().isPinned("A", "remove"))
        assertEquals(setOf("keep", "remove"), db.playlistDao().getAllSync("B").map { it.id }.toSet())
        assertEquals(1, db.playlistSongDao().getSongsForPlaylistSync("B", "remove").size)
        assertTrue(db.pinnedPlaylistDao().isPinned("B", "remove"))
        assertEquals(2, db.syncedPlaylistDao().getAllSynced("B").size)
    }

    @Test fun pendingMetadataSurvivesFreshCatalogueAndRemoteOmission() = runBlocking {
        val gson = com.google.gson.Gson()
        fun row(id: String, sequence: Long, name: String) = com.gesaracino.cithara.database.outbox.OutboxEntry(
            "A", "op-$sequence", "revision-$sequence", com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.KIND,
            com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.key(id),
            gson.toJson(com.gesaracino.cithara.library.playlist.PlaylistMetadataIntent(id, name, null, null)),
            sequence, sequence, 0, "pending")
        db.outboxDao().put(row("keep", 1, "First"))
        db.outboxDao().put(row("keep", 2, "Latest"))
        db.outboxDao().put(row("remove", 3, "Pending elsewhere"))
        db.playlistDao().updateName("A", "remove", "Pending elsewhere")
        store.replaceAll("A", listOf(Playlist("keep", "Server old")))
        val rows = db.playlistDao().getAllSync("A").associateBy { it.id }
        assertEquals("Latest", rows.getValue("keep").name)
        assertEquals("Pending elsewhere", rows.getValue("remove").name)
        assertEquals(1, db.playlistSongDao().getSongsForPlaylistSync("A", "remove").size)
        assertEquals("B keep", db.playlistDao().getAllSync("B").single { it.id == "keep" }.name)
    }

    @Test fun failureRollsBackReconciliationAndDependencies() = runBlocking {
        try {
            db.withTransaction {
                store.reconcile("A", listOf(Playlist("keep", "Changed")))
                error("controlled failure")
            }
            fail("transaction should fail")
        } catch (_: IllegalStateException) { }
        assertEquals(setOf("A keep", "A remove"), db.playlistDao().getAllSync("A").map { it.name }.toSet())
        assertEquals(1, db.playlistSongDao().getSongsForPlaylistSync("A", "remove").size)
        assertTrue(db.pinnedPlaylistDao().isPinned("A", "remove"))
        assertEquals(2, db.syncedPlaylistDao().getAllSynced("A").size)
    }
}
