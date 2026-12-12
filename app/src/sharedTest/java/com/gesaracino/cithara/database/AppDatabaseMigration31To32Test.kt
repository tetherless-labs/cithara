package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 31 to 32 (AOS-2, AOS-3, AOS-6, AOS-11): the new tables `library_artist_extras`, the saved top songs,
 * similar artists and biography of the artist page, `library_album_extras`, the saved notes of
 * the album page, `library_genre`, the saved genres, and `library_saved_song_list`, the saved last
 * pick of Home's Discovery. It is one `@AutoMigration(from = 31, to = 32)` that only creates the four
 * tables: no existing table changes, so every row of every table stays as it was. (All four belong to
 * version 32, which was not released when the album, genre and song list tables were added.)
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL, migrates it
 * with [MigrationTestHelper.runMigrationsAndValidate] (with dropped-table validation, which also checks
 * the migrated schema against `32.json`), then reopens the file through [AppDatabase]. It never uses
 * `AppDatabase.getInstance()`. The SQL is Android 7 safe.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration31To32Test {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // MigrationTestHelper creates the file with the target context, so open it with the same one.
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val helper = TestDatabases.migrationHelper(instrumentation) { SampleV24Data.SERVER_ID }

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private var roomDb: AppDatabase? = null

    @After
    fun tearDown() {
        roomDb?.close()
        roomDb = null
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun theTablesAreCreatedEmptyWithTheirKeyAndNoForeignKeyAndTheExistingRowsAreKept() {
        val v31 = helper.createDatabase(TEST_DB, 31)
        v31.execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (1700000010000, 'song-9', NULL, NULL, 1, 's1')")
        v31.execSQL("INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) VALUES ('ch-1', 1700000030000, 's1', 0, 0, 'Played')")
        v31.execSQL("INSERT INTO internet_radio_station_cache (id, server_id, name, stream_url) VALUES ('r1', 's1', 'Radio', 'https://radio.example/r1')")
        v31.execSQL("INSERT INTO pending_play (server_id, song_id, played_at) VALUES ('s1', 'song-7', 1700000040000)")
        v31.execSQL("INSERT INTO library_artist (server_id, id, name, cover_art_id, album_count, starred, updated_at) VALUES ('s1', 'ar1', 'Artist', NULL, 2, NULL, 1700000050000)")
        v31.close()

        // Validates the migrated schema against 32.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 32, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(0, db.countRows("library_artist_extras"))
        // PRAGMA table_info: cid, name, type, notnull, dflt_value, pk. Both parts are nullable: NULL is "never answered".
        assertEquals(
            listOf(
                "server_id|TEXT|1|<null>|1", "artist_id|TEXT|1|<null>|2",
                "info_json|TEXT|0|<null>|0", "info_saved_at|INTEGER|0|<null>|0",
                "top_songs_json|TEXT|0|<null>|0", "top_songs_saved_at|INTEGER|0|<null>|0",
            ),
            rows(sqlite, "PRAGMA table_info(library_artist_extras)").map { listOf(it[1], it[2], it[3], it[4], it[5]).joinToString("|") { c -> c ?: "<null>" } },
        )
        assertTrue("no index but the key", rows(sqlite, "PRAGMA index_list(library_artist_extras)").none { it[3] != "pk" })
        assertTrue("no foreign key on the table", rows(sqlite, "PRAGMA foreign_key_list(library_artist_extras)").isEmpty())

        // The album notes table (AOS-3): the same key shape, one nullable part with its save time.
        assertEquals(0, db.countRows("library_album_extras"))
        assertEquals(
            listOf(
                "server_id|TEXT|1|<null>|1", "album_id|TEXT|1|<null>|2",
                "info_json|TEXT|0|<null>|0", "info_saved_at|INTEGER|0|<null>|0",
            ),
            rows(sqlite, "PRAGMA table_info(library_album_extras)").map { listOf(it[1], it[2], it[3], it[4], it[5]).joinToString("|") { c -> c ?: "<null>" } },
        )
        assertTrue("no index but the key", rows(sqlite, "PRAGMA index_list(library_album_extras)").none { it[3] != "pk" })
        assertTrue("no foreign key on the table", rows(sqlite, "PRAGMA foreign_key_list(library_album_extras)").isEmpty())

        // The saved genres table (AOS-6): key (server_id, value), the counts and the place in the server's order, all NOT NULL.
        assertEquals(0, db.countRows("library_genre"))
        assertEquals(
            listOf(
                "server_id|TEXT|1|<null>|1", "value|TEXT|1|<null>|2",
                "song_count|INTEGER|1|<null>|0", "album_count|INTEGER|1|<null>|0",
                "position|INTEGER|1|<null>|0",
            ),
            rows(sqlite, "PRAGMA table_info(library_genre)").map { listOf(it[1], it[2], it[3], it[4], it[5]).joinToString("|") { c -> c ?: "<null>" } },
        )
        assertTrue("no index but the key", rows(sqlite, "PRAGMA index_list(library_genre)").none { it[3] != "pk" })
        assertTrue("no foreign key on the table", rows(sqlite, "PRAGMA foreign_key_list(library_genre)").isEmpty())

        // The saved song lists table (AOS-11): key (server_id, list_key), the songs as JSON and the save time, all NOT NULL.
        assertEquals(0, db.countRows("library_saved_song_list"))
        assertEquals(
            listOf(
                "server_id|TEXT|1|<null>|1", "list_key|TEXT|1|<null>|2",
                "songs_json|TEXT|1|<null>|0", "saved_at|INTEGER|1|<null>|0",
            ),
            rows(sqlite, "PRAGMA table_info(library_saved_song_list)").map { listOf(it[1], it[2], it[3], it[4], it[5]).joinToString("|") { c -> c ?: "<null>" } },
        )
        assertTrue("no index but the key", rows(sqlite, "PRAGMA index_list(library_saved_song_list)").none { it[3] != "pk" })
        assertTrue("no foreign key on the table", rows(sqlite, "PRAGMA foreign_key_list(library_saved_song_list)").isEmpty())

        assertEquals(1, db.countRows("favorite"))
        assertEquals("song-9", db.favoriteDao().all.single().songId)
        assertEquals(1, db.countRows("chronology"))
        assertEquals("Radio", db.internetRadioStationDao().getAll("s1").single().name)
        assertEquals(1, db.countRows("pending_play"))
        assertEquals("song-7", runBlocking { db.pendingPlayDao().getForServer("s1") }.single().songId)
        assertEquals("Artist", runBlocking { db.libraryArtistDao().getArtist("s1", "ar1") }?.name)
    }

    @Test
    fun chainFrom24To32KeepsTheSampleRows() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 32, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val active = SampleV24Data.SERVER_ID

        assertEquals(0, db.countRows("library_artist_extras"))
        assertEquals(0, db.countRows("library_album_extras"))
        assertEquals(0, db.countRows("library_genre"))
        assertEquals(0, db.countRows("library_saved_song_list"))
        assertEquals(listOf(SampleV24Data.SERVER_ID), db.serverDao().getAll().getOrAwaitValue().map { it.serverId })
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        assertEquals(2, db.favoriteDao().all.size)
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(active).map { it.id }.sorted())
        assertEquals(3, db.countRows("chronology"))
    }

    @Test
    fun theDaoWorksOnTheMigratedDatabase() = runBlocking {
        helper.createDatabase(TEST_DB, 31).close()
        helper.runMigrationsAndValidate(TEST_DB, 32, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val dao = db.libraryArtistExtrasDao()

        assertNull(dao.get("s1", "ar1"))

        // One part without the other: the row is created by the first save, the other part stays NULL.
        dao.saveInfo("s1", "ar1", "{\"biography\":\"Bio\"}", 1_000L)
        dao.get("s1", "ar1")!!.let {
            assertEquals("{\"biography\":\"Bio\"}", it.infoJson)
            assertEquals(1_000L, it.infoSavedAt)
            assertNull(it.topSongsJson)
            assertNull(it.topSongsSavedAt)
        }

        // The second part leaves the first as it is, and an answer with nothing is saved as such.
        dao.saveTopSongs("s1", "ar1", "[]", 2_000L)
        dao.get("s1", "ar1")!!.let {
            assertEquals("{\"biography\":\"Bio\"}", it.infoJson)
            assertEquals(1_000L, it.infoSavedAt)
            assertEquals("[]", it.topSongsJson)
            assertEquals(2_000L, it.topSongsSavedAt)
        }

        // A new answer replaces its part only; another server and another artist are apart.
        dao.saveInfo("s1", "ar1", "{}", 3_000L)
        dao.saveInfo("s2", "ar1", "{\"biography\":\"Other\"}", 4_000L)
        assertEquals("{}", dao.get("s1", "ar1")!!.infoJson)
        assertEquals("[]", dao.get("s1", "ar1")!!.topSongsJson)
        assertEquals("{\"biography\":\"Other\"}", dao.get("s2", "ar1")!!.infoJson)
        assertNull(dao.get("s1", "ar2"))
        assertEquals(2, db.countRows("library_artist_extras"))
    }

    @Test
    fun theAlbumExtrasDaoWorksOnTheMigratedDatabase() = runBlocking {
        helper.createDatabase(TEST_DB, 31).close()
        helper.runMigrationsAndValidate(TEST_DB, 32, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val dao = db.libraryAlbumExtrasDao()

        assertNull(dao.get("s1", "al1"))

        dao.save(LibraryAlbumExtrasEntity("s1", "al1", "{\"notes\":\"Notes\"}", 1_000L))
        dao.get("s1", "al1")!!.let {
            assertEquals("{\"notes\":\"Notes\"}", it.infoJson)
            assertEquals(1_000L, it.infoSavedAt)
        }

        // A new answer replaces the row (an answer with nothing is saved as such); another server and another album are apart.
        dao.save(LibraryAlbumExtrasEntity("s1", "al1", "{}", 2_000L))
        dao.save(LibraryAlbumExtrasEntity("s2", "al1", "{\"notes\":\"Other\"}", 3_000L))
        assertEquals("{}", dao.get("s1", "al1")!!.infoJson)
        assertEquals(2_000L, dao.get("s1", "al1")!!.infoSavedAt)
        assertEquals("{\"notes\":\"Other\"}", dao.get("s2", "al1")!!.infoJson)
        assertNull(dao.get("s1", "al2"))
        assertEquals(2, db.countRows("library_album_extras"))

        // A row never answered (NULL) is allowed, and the album's cascade and the server's purge delete rows.
        dao.save(LibraryAlbumExtrasEntity("s1", "al3"))
        assertNull(dao.get("s1", "al3")!!.infoJson)
        db.libraryAlbumDao().deleteAlbumCascade("s1", "al1")
        assertNull(dao.get("s1", "al1"))
        db.libraryMaintenanceDao().purgeServer("s2")
        assertEquals(1, db.countRows("library_album_extras"))
    }

    @Test
    fun theGenreDaoWorksOnTheMigratedDatabase() = runBlocking {
        helper.createDatabase(TEST_DB, 31).close()
        helper.runMigrationsAndValidate(TEST_DB, 32, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val dao = db.libraryGenreDao()

        assertEquals(emptyList<LibraryGenreEntity>(), dao.getAll("s1"))

        // A server's genres are replaced as a whole, read back in the server's order; another server is apart.
        dao.replaceAll("s1", listOf(LibraryGenreEntity("s1", "Rock", 10, 2, 0), LibraryGenreEntity("s1", "Blues", 4, 1, 1)))
        dao.replaceAll("s2", listOf(LibraryGenreEntity("s2", "Rock", 99, 9, 0)))
        assertEquals(listOf("Rock", "Blues"), dao.getAll("s1").map { it.value })
        assertEquals(listOf(10, 4), dao.getAll("s1").map { it.songCount })

        dao.replaceAll("s1", listOf(LibraryGenreEntity("s1", "Jazz", 7, 3, 0)))
        assertEquals(listOf("Jazz"), dao.getAll("s1").map { it.value })
        assertEquals(listOf(99), dao.getAll("s2").map { it.songCount })
        assertEquals(2, db.countRows("library_genre"))

        // The server's purge deletes its rows.
        db.libraryMaintenanceDao().purgeServer("s2")
        assertEquals(1, db.countRows("library_genre"))
    }

    @Test
    fun theSavedSongListDaoWorksOnTheMigratedDatabase() = runBlocking {
        helper.createDatabase(TEST_DB, 31).close()
        helper.runMigrationsAndValidate(TEST_DB, 32, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val dao = db.librarySavedSongListDao()

        assertNull(dao.get("s1", "discovery|all"))

        dao.save(LibrarySavedSongListEntity("s1", "discovery|all", "[{\"id\":\"a\"}]", 1_000L))
        dao.get("s1", "discovery|all")!!.let {
            assertEquals("[{\"id\":\"a\"}]", it.songsJson)
            assertEquals(1_000L, it.savedAt)
        }

        // A new pick replaces the row (an answer with nothing is saved as such); another server and another folder are apart.
        dao.save(LibrarySavedSongListEntity("s1", "discovery|all", "[]", 2_000L))
        dao.save(LibrarySavedSongListEntity("s2", "discovery|all", "[{\"id\":\"o\"}]", 3_000L))
        dao.save(LibrarySavedSongListEntity("s1", "discovery|F1", "[{\"id\":\"f\"}]", 4_000L))
        assertEquals("[]", dao.get("s1", "discovery|all")!!.songsJson)
        assertEquals(2_000L, dao.get("s1", "discovery|all")!!.savedAt)
        assertEquals("[{\"id\":\"o\"}]", dao.get("s2", "discovery|all")!!.songsJson)
        assertEquals("[{\"id\":\"f\"}]", dao.get("s1", "discovery|F1")!!.songsJson)
        assertNull(dao.get("s1", "discovery|F2"))
        assertEquals(3, db.countRows("library_saved_song_list"))

        // The server's purge deletes its rows.
        db.libraryMaintenanceDao().purgeServer("s2")
        assertEquals(2, db.countRows("library_saved_song_list"))
    }

    // ---- reads

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { cursor ->
            val result = mutableListOf<List<String?>>()
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) }
            }
            result
        }

    private companion object {
        const val TEST_DB = "room-migration-31-32-test.db"
    }
}
