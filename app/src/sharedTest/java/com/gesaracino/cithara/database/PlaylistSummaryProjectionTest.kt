package com.gesaracino.cithara.database

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.album.LibraryJson
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlaylistSummaryProjectionTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private lateinit var db: AppDatabase
    @Before fun setup() { db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun close() { db.close() }

    @Test fun listAndPreviewFollowDurableProjectionAndRestoreFreshServerSummary() = runBlocking {
        fun remote(count: Int) = Playlist("p", "Playlist", 50).apply { songCount = count }
        val catalogue = PlaylistCatalogueStore(db)
        catalogue.replaceAll("A", listOf(remote(5), Playlist("q", "Other").apply { songCount = 2 }))
        catalogue.replaceAll("B", listOf(remote(9)))
        val track = Child(id = "one", duration = 7)
        fun save(server: String, tracks: List<Child>) = db.librarySavedSongListDao().saveSync(
            LibrarySavedSongListEntity(server, PlaylistDetailStore.projectionKey("p"), LibraryJson.gson.toJson(tracks), 1))
        suspend fun list(server: String, limit: Int? = null) = PlaylistSummaryProjection.observeFlow(db, server,
            db.playlistCatalogueDao().observe(server), "ORDER_BY_SONGS", limit).first()
        save("A", listOf(track, track, track))
        assertEquals(3, list("A").first().songCount)
        assertEquals(21L, list("A", 1).first().duration)
        assertEquals(9, list("B").single().songCount)
        catalogue.replaceAll("A", listOf(remote(8), Playlist("q", "Other").apply { songCount = 2 }))
        assertEquals(3, list("A").first().songCount)
        save("A", emptyList())
        assertEquals("q", list("A", 1).single().id)
        assertEquals(0, list("A").single { it.id == "p" }.songCount)
        db.librarySavedSongListDao().deleteSync("A", PlaylistDetailStore.projectionKey("p"))
        assertEquals(8, list("A").first().songCount)
        assertEquals(8, db.playlistDao().getAllSync("A").single { it.id == "p" }.songCount)
    }

    private fun deleteRow(server: String, id: String, state: String) = OutboxEntry(server, "delete-$id", "rev-$id",
        PlaylistMetadataOutbox.DELETE, PlaylistMetadataOutbox.key(id), "{\"playlistId\":\"$id\"}", 1, 1, 0, state)

    private suspend fun ids(server: String) = PlaylistSummaryProjection.observeFlow(db, server,
        db.playlistCatalogueDao().observe(server), null, null).first().map { it.id }.sorted()

    @Test fun aPendingDeleteHidesThePlaylistAndItStaysGoneAfterAcknowledgement() = runBlocking {
        val catalogue = PlaylistCatalogueStore(db)
        catalogue.replaceAll("A", listOf(Playlist("p", "Mine"), Playlist("q", "Other")))
        catalogue.replaceAll("B", listOf(Playlist("p", "Mine on B")))
        assertEquals(listOf("p", "q"), ids("A"))
        db.outboxDao().put(deleteRow("A", "p", "pending"))
        assertEquals("hidden at once", listOf("q"), ids("A"))
        assertEquals("another server keeps its own playlist", listOf("p"), ids("B"))
        for (state in listOf("retry", "sending", "auth", "uncertain"))
            db.outboxDao().updateDelivery("A", "delete-p", "rev-p", state, 0, 0).also { assertEquals(listOf("q"), ids("A")) }
        // The delivery confirmed it: the row is acknowledged and the playlist row removed with it.
        db.outboxDao().acknowledge("A", "delete-p", "rev-p")
        db.playlistDao().deleteById("A", "p")
        assertEquals(listOf("q"), ids("A"))
        // A sync that still brings it in is a different matter (the server has it); not hidden by a stale marker.
        catalogue.replaceAll("A", listOf(Playlist("p", "Mine"), Playlist("q", "Other")))
        assertEquals(listOf("p", "q"), ids("A"))
    }

    @Test fun aRefusedDeleteShowsThePlaylistAgain() = runBlocking {
        PlaylistCatalogueStore(db).replaceAll("A", listOf(Playlist("p", "Mine"), Playlist("q", "Other")))
        db.outboxDao().put(deleteRow("A", "p", "pending"))
        assertEquals(listOf("q"), ids("A"))
        db.outboxDao().updateDelivery("A", "delete-p", "rev-p", "refused", 0, 0)
        assertEquals(listOf("p", "q"), ids("A"))
        assertEquals(listOf("q"), PlaylistSummaryProjection.apply(listOf(Playlist("p", "Mine"), Playlist("q", "Other")),
            emptyList(), null, null, setOf("p")).map { it.id })
    }
}
