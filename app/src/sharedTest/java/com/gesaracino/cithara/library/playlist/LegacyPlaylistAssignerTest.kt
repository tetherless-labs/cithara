package com.gesaracino.cithara.library.playlist

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LegacyPlaylistAssigner] (D-8) on an in-memory [AppDatabase]: the rows that v28 could not assign
 * (`server_id = ''`) go to the first active server, once, with the foreign key intact. The rows are
 * written with raw SQL, because no writer produces `''` any more. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LegacyPlaylistAssignerTest {

    private lateinit var db: AppDatabase
    private lateinit var sqlite: SupportSQLiteDatabase
    private lateinit var assigner: LegacyPlaylistAssigner

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        sqlite = db.openHelper.writableDatabase
        assigner = LegacyPlaylistAssigner(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun theEmptyServerRowsGoToTheActiveServerOnce() = runBlocking {
        legacyPlaylist("p1", songs = listOf("a", "b"), pinned = true)
        legacyPlaylist("p2", songs = emptyList(), pinned = false)

        assertTrue(assigner.assign("s1"))

        assertEquals(listOf("p1|s1", "p2|s1"), table("SELECT id, server_id FROM playlist ORDER BY id"))
        assertEquals(listOf("a|s1", "b|s1"), table("SELECT id, server_id FROM playlist_song ORDER BY id"))
        assertEquals(listOf("p1|s1"), table("SELECT playlistId, server_id FROM pinned_playlist"))
        assertEquals(0, count("SELECT COUNT(*) FROM playlist WHERE server_id = ''"))
        assertNoForeignKeyProblems()
        // The assigned rows are what the DAOs of the server read.
        assertEquals(2, db.playlistDao().getAllSync("s1").size)
        assertEquals(2, db.playlistSongDao().getSongsForPlaylistSync("s1", "p1").size)
        assertTrue(db.pinnedPlaylistDao().isPinned("s1", "p1"))
    }

    @Test
    fun aSecondRunAndAnotherServerChangeNothing() = runBlocking {
        legacyPlaylist("p1", songs = listOf("a"), pinned = true)
        assertTrue(assigner.assign("s1"))
        sqlite.execSQL("INSERT INTO playlist (server_id, id, name, duration) VALUES ('s2', 'q1', 'Other', 1)")

        assertFalse(assigner.assign("s1"))
        assertFalse("rows already assigned are not moved to the next server", assigner.assign("s2"))

        assertEquals(listOf("p1|s1", "q1|s2"), table("SELECT id, server_id FROM playlist ORDER BY id"))
        assertEquals(listOf("a|s1"), table("SELECT id, server_id FROM playlist_song"))
        assertEquals(listOf("p1|s1"), table("SELECT playlistId, server_id FROM pinned_playlist"))
        assertNoForeignKeyProblems()
    }

    @Test
    fun withoutEmptyServerRowsItIsANoOp() = runBlocking {
        sqlite.execSQL("INSERT INTO playlist (server_id, id, name, duration) VALUES ('s1', 'p1', 'One', 1)")
        sqlite.execSQL("INSERT INTO pinned_playlist (server_id, playlistId) VALUES ('s1', 'p1')")

        assertFalse(assigner.assign("s2"))

        assertEquals(listOf("p1|s1"), table("SELECT id, server_id FROM playlist"))
        assertEquals(listOf("p1|s1"), table("SELECT playlistId, server_id FROM pinned_playlist"))
    }

    @Test
    fun aRowThatAlreadyExistsOnTheServerWinsAndTheEmptyDuplicateGoes() = runBlocking {
        // A refresh wrote the server's own p1 before the assigner ran.
        sqlite.execSQL("INSERT INTO playlist (server_id, id, name, duration) VALUES ('s1', 'p1', 'Fresh', 5)")
        sqlite.execSQL("INSERT INTO playlist_song (server_id, playlist_id, id, title) VALUES ('s1', 'p1', 'a', 'Fresh song')")
        legacyPlaylist("p1", songs = listOf("a", "b"), pinned = true)
        legacyPlaylist("p2", songs = listOf("c"), pinned = false)

        assertTrue(assigner.assign("s1"))

        assertEquals(listOf("p1|s1|Fresh", "p2|s1|Legacy p2"), table("SELECT id, server_id, name FROM playlist ORDER BY id"))
        // The song of the same key keeps the server's row, the other legacy song moves with its playlist.
        assertEquals(
            listOf("p1|a|s1|Fresh song", "p1|b|s1|Song b", "p2|c|s1|Song c"),
            table("SELECT playlist_id, id, server_id, title FROM playlist_song ORDER BY playlist_id, id"),
        )
        assertEquals(listOf("p1|s1"), table("SELECT playlistId, server_id FROM pinned_playlist"))
        assertEquals(0, count("SELECT COUNT(*) FROM playlist_song WHERE server_id = ''"))
        assertNoForeignKeyProblems()
    }

    // ---- helpers

    private fun legacyPlaylist(id: String, songs: List<String>, pinned: Boolean) {
        sqlite.execSQL("INSERT INTO playlist (server_id, id, name, duration) VALUES ('', '$id', 'Legacy $id', 10)")
        songs.forEach { song ->
            sqlite.execSQL("INSERT INTO playlist_song (server_id, playlist_id, id, title) VALUES ('', '$id', '$song', 'Song $song')")
        }
        if (pinned) sqlite.execSQL("INSERT INTO pinned_playlist (server_id, playlistId) VALUES ('', '$id')")
    }

    private fun table(sql: String): List<String> =
        sqlite.query(sql).use { cursor ->
            val result = mutableListOf<String>()
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).joinToString("|") { cursor.getString(it) }
            }
            result
        }

    private fun count(sql: String): Int = sqlite.query(sql).use { it.moveToFirst(); it.getInt(0) }

    private fun assertNoForeignKeyProblems() {
        sqlite.query("PRAGMA foreign_key_check").use { assertEquals("foreign_key_check must be empty", 0, it.count) }
    }
}
