package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The playlist DAOs on an in-memory [AppDatabase] (P5-T3): every partition is one server, equal
 * playlist ids on two servers do not meet, and the `*For` wrappers assign the server (D-9).
 * Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistDaoTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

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

    private fun playlist(id: String, name: String, songCount: Int = 0) =
        Playlist(id).apply {
            this.name = name
            this.songCount = songCount
        }

    private fun song(playlistId: String, id: String) =
        PlaylistSong(playlistId, id, "Title $id", "Artist", "Album", 1, null, 100, null, null)

    private fun seedTwoServersWithTheSameIds() {
        db.playlistDao().insertAllFor("A", listOf(playlist("p1", "A one"), playlist("p2", "A two")))
        db.playlistDao().insertAllFor("B", listOf(playlist("p1", "B one"), playlist("p2", "B two")))
    }

    @Test
    fun equalPlaylistIdsOnTwoServersAreIndependentRows() {
        seedTwoServersWithTheSameIds()
        val dao = db.playlistDao()

        assertEquals(listOf("A one", "A two"), dao.getAllSync("A").sortedBy { it.id }.map { it.name })
        assertEquals(listOf("B one", "B two"), dao.getAllSync("B").sortedBy { it.id }.map { it.name })
        assertTrue(dao.getAllSync("C").isEmpty())

        dao.updateName("A", "p1", "Renamed")
        dao.updateLastPlayed("A", "p1", 555)
        dao.updateVisibility("A", "p1", true)
        assertEquals("B one", dao.getAllSync("B").first { it.id == "p1" }.name)
        assertEquals(0L, dao.getAllSync("B").first { it.id == "p1" }.lastPlayed)
        assertEquals(555L, dao.getAllSync("A").first { it.id == "p1" }.lastPlayed)
        assertEquals(true, dao.isPlaylistPublic("A", "p1"))
        assertEquals(null, dao.isPlaylistPublic("B", "p1"))

        dao.deleteById("A", "p1")
        assertEquals(listOf("p2"), dao.getAllSync("A").map { it.id })
        assertEquals(listOf("p1", "p2"), dao.getAllSync("B").map { it.id }.sorted())
        assertEquals(listOf("A two").toString(), dao.getAll("A").getOrAwaitValue().map { it.name }.toString())
    }

    @Test
    fun songsAreKeptPerServerAndPlaylist() {
        seedTwoServersWithTheSameIds()
        val songs = db.playlistSongDao()
        songs.insertAllFor("A", listOf(song("p1", "s1"), song("p1", "s2")))
        songs.insertAllFor("B", listOf(song("p1", "s1")))

        assertEquals(listOf("s1", "s2"), songs.getSongsForPlaylistSync("A", "p1").map { it.id }.sorted())
        assertEquals(listOf("s1"), songs.getSongsForPlaylistSync("B", "p1").map { it.id })
        assertEquals(2, songs.getSongsForPlaylist("A", "p1").getOrAwaitValue().size)

        songs.deleteForPlaylist("A", "p1")
        assertTrue(songs.getSongsForPlaylistSync("A", "p1").isEmpty())
        assertEquals(1, songs.getSongsForPlaylistSync("B", "p1").size)
    }

    @Test
    fun theSavedSongsComeBackInTheOrderTheyWereSaved() {
        // The page shows this list at once, and the cache compares it with the server's list in order.
        seedTwoServersWithTheSameIds()
        val songs = db.playlistSongDao()
        songs.insertAllFor("A", listOf(song("p1", "s3"), song("p1", "s1"), song("p1", "s2")))
        songs.insertAllFor("A", listOf(song("p2", "z1"), song("p2", "a1")))

        assertEquals(listOf("s3", "s1", "s2"), songs.getSongsForPlaylistSync("A", "p1").map { it.id })
        assertEquals(listOf("z1", "a1"), songs.getSongsForPlaylistSync("A", "p2").map { it.id })
    }

    @Test
    fun theForeignKeyFollowsTheServer() {
        db.playlistDao().insertFor("A", playlist("p1", "A one"))
        try {
            // B has no playlist p1: the song cannot hang on A's.
            db.playlistSongDao().insertAllFor("B", listOf(song("p1", "s1")))
            fail("a song of a playlist that does not exist on its server must be rejected")
        } catch (expected: android.database.sqlite.SQLiteConstraintException) {
            // expected
        }
        assertEquals(0, db.countRows("playlist_song"))
    }

    @Test
    fun theSortedQueriesJoinThePinsOfTheSameServer() {
        seedTwoServersWithTheSameIds()
        db.pinnedPlaylistDao().pin("A", "p2")
        db.pinnedPlaylistDao().pin("B", "p1")

        val a = db.playlistDao().getSortedPlaylists("A", "ORDER_BY_PINNED").getOrAwaitValue()
        assertEquals(listOf("p2", "p1"), a.map { it.id })
        assertEquals(setOf("A"), a.map { it.serverId }.toSet())
        val b = db.playlistDao().getSortedPlaylistsPreview("B", "ORDER_BY_PINNED", 1).getOrAwaitValue()
        assertEquals(listOf("p1"), b.map { it.id })
        assertEquals(listOf("B one"), b.map { it.name })

        assertEquals(listOf("p2"), db.pinnedPlaylistDao().getAllPinnedIds("A").getOrAwaitValue().map { it.playlistId })
        assertEquals(listOf("p1"), db.pinnedPlaylistDao().getAllPinnedIds("B").getOrAwaitValue().map { it.playlistId })
        assertEquals(listOf("A"), db.pinnedPlaylistDao().getAllPinnedIds("A").getOrAwaitValue().map { it.serverId })
        assertTrue(db.pinnedPlaylistDao().getAllPinnedIds("C").getOrAwaitValue().isEmpty())
        assertTrue(db.pinnedPlaylistDao().isPinned("A", "p2"))
        assertFalse(db.pinnedPlaylistDao().isPinned("B", "p2"))

        db.pinnedPlaylistDao().unpin("A", "p2")
        assertFalse(db.pinnedPlaylistDao().isPinned("A", "p2"))
        assertTrue(db.pinnedPlaylistDao().isPinned("B", "p1"))
    }

    @Test
    fun theKeptSyncedJoinMatchesThePlaylistOfTheSameServer() {
        seedTwoServersWithTheSameIds()
        db.syncedPlaylistDao().add("p1", "A")

        assertEquals(listOf("A one"), db.syncedPlaylistDao().getAllSynced("A").map { it.name })
        assertTrue(db.syncedPlaylistDao().getAllSynced("B").isEmpty())
        assertTrue(db.syncedPlaylistDao().isSynced("p1", "A").getOrAwaitValue())
        assertFalse(db.syncedPlaylistDao().isSynced("p1", "B").getOrAwaitValue())
    }

    @Test
    fun theWrappersAssignTheServerWhateverTheObjectCarries() {
        val dao = db.playlistDao()
        val parsed = playlist("p1", "One")
        assertEquals("", parsed.serverId)

        dao.insertFor("A", parsed)
        assertEquals("A", parsed.serverId)
        assertEquals(listOf("A"), db.query("SELECT server_id FROM playlist", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.toList() })

        // insertIfAbsentFor leaves an existing row alone, and assigns the server of a new one.
        dao.insertIfAbsentFor("A", playlist("p1", "Changed"))
        dao.insertIfAbsentFor("B", playlist("p1", "B copy"))
        assertEquals("One", dao.getAllSync("A").single().name)
        assertEquals("B copy", dao.getAllSync("B").single().name)

        // insertAllFor replaces by key and sets every row, including one that carries another id.
        val first = playlist("p1", "Again").also { it.serverId = "Z" }
        val second = playlist("p2", "Two")
        dao.insertAllFor("A", listOf(first, second))
        assertEquals(listOf("A", "A"), listOf(first.serverId, second.serverId))
        assertEquals(listOf("Again", "Two"), dao.getAllSync("A").sortedBy { it.id }.map { it.name })
        assertEquals(0, dao.getAllSync("Z").size)

        val songs = listOf(song("p1", "s1"), song("p1", "s2"))
        db.playlistSongDao().insertAllFor("A", songs)
        assertEquals(listOf("A", "A"), songs.map { it.serverId })
    }

    @Test
    fun aRawInsertOfAGsonBuiltPlaylistWithANullServerIdLandsInTheEmptyPartition() {
        // Gson creates the object without running a constructor, so the Kotlin initializer of
        // serverId never runs and the field is null (F-2). Simulate that with reflection.
        val gsonLike = playlist("p9", "From the server")
        Playlist::class.java.getDeclaredField("serverId").apply {
            isAccessible = true
            set(gsonLike, null)
        }

        // The REPLACE strategy turns the NOT NULL violation into the column default (SQLite
        // semantics), so the raw write does not fail: the row lands in the '' partition, which no
        // server reads. The raw methods are only called from the *For wrappers (nothing else in the
        // app calls them), which is what keeps this from happening.
        db.playlistDao().insert(gsonLike)
        assertEquals(1, db.countRows("playlist"))
        assertEquals(1, db.countRows("playlist", ""))
        assertEquals(0, db.playlistDao().getAllSync("A").size)

        // IGNORE keeps the violation: nothing is written.
        db.playlistDao().insertIfAbsent(playlist("p8", "Other").also {
            Playlist::class.java.getDeclaredField("serverId").apply {
                isAccessible = true
                set(it, null)
            }
        })
        assertEquals(1, db.countRows("playlist"))

        // The wrapper is the way in: it assigns the server first.
        db.playlistDao().insertFor("A", gsonLike)
        assertEquals(listOf("p9"), db.playlistDao().getAllSync("A").map { it.id })
    }
}
