package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.Chronology
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 32 to 33 (TOP-2): the `chronology_play` table, one row per play, filled with one play per
 * existing `chronology` row (its `server`, `id` and latest `timestamp`), so the history of a user is
 * kept and "Your top songs" looks as it did until new plays add up. The migration is manual
 * ([com.gesaracino.cithara.database.migration.ChronologyPlayMigration]), since an auto-migration
 * cannot fill the table. No existing table changes.
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL, migrates it
 * with [MigrationTestHelper.runMigrationsAndValidate] (with dropped-table validation, which also checks
 * the migrated schema against `33.json`), then reopens the file through [AppDatabase]. It never uses
 * `AppDatabase.getInstance()`. The SQL is Android 7 safe.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration32To33Test {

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
    fun everyChronologyRowGivesOnePlayWithItsServerAndTheOtherTablesAreKept() {
        val v32 = helper.createDatabase(TEST_DB, 32)
        v32.execSQL("INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) VALUES ('c1', 3000, 's1', 0, 0, 'One')")
        v32.execSQL("INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) VALUES ('c2', 1000, 's1', 0, 0, 'Two')")
        // The same song on another server, and a row from before v29 that belongs to none.
        v32.execSQL("INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) VALUES ('c1', 2000, 's2', 0, 0, 'One')")
        v32.execSQL("INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) VALUES ('c3', 500, '', 0, 0, 'Legacy')")
        v32.execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (1700000010000, 'song-9', NULL, NULL, 1, 's1')")
        v32.execSQL("INSERT INTO pending_play (server_id, song_id, played_at) VALUES ('s1', 'song-7', 1700000040000)")
        v32.execSQL("INSERT INTO library_artist (server_id, id, name, cover_art_id, album_count, starred, updated_at) VALUES ('s1', 'ar1', 'Artist', NULL, 2, NULL, 1700000050000)")
        v32.close()

        // Validates the migrated schema against 33.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 33, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        // One play per chronology row, with its server, song and timestamp, the ids following the time.
        assertEquals(
            listOf("|c3|500", "s1|c2|1000", "s2|c1|2000", "s1|c1|3000"),
            rows(sqlite, "SELECT server, song_id, timestamp FROM chronology_play ORDER BY play_id").map { it.joinToString("|") },
        )
        // PRAGMA table_info: cid, name, type, notnull, dflt_value, pk.
        assertEquals(
            listOf("play_id|INTEGER|1|<null>|1", "server|TEXT|1|<null>|0", "song_id|TEXT|1|<null>|0", "timestamp|INTEGER|1|<null>|0"),
            rows(sqlite, "PRAGMA table_info(chronology_play)").map { listOf(it[1], it[2], it[3], it[4], it[5]).joinToString("|") { c -> c ?: "<null>" } },
        )
        // The index on (server, timestamp), in that order.
        val index = rows(sqlite, "PRAGMA index_list(chronology_play)").single { it[3] != "pk" }[1]!!
        assertEquals(listOf("server", "timestamp"), rows(sqlite, "PRAGMA index_info($index)").map { it[2] })

        // Nothing else changed.
        assertEquals(4, db.countRows("chronology"))
        assertEquals(listOf("One", "Two"), rows(sqlite, "SELECT title FROM chronology WHERE server = 's1' ORDER BY id").map { it[0] })
        assertEquals("song-9", db.favoriteDao().all.single().songId)
        assertEquals("song-7", runBlocking { db.pendingPlayDao().getForServer("s1") }.single().songId)
        assertEquals("Artist", runBlocking { db.libraryArtistDao().getArtist("s1", "ar1") }?.name)

        // The list looks as it did: every song counted once, the latest play first.
        assertEquals(listOf("c1", "c2"), db.chronologyDao().getTopSince("s1", 0).getOrAwaitValue().map { it.id })
        assertEquals(listOf("c1"), db.chronologyDao().getTopSince("s2", 0).getOrAwaitValue().map { it.id })

        // And new plays add up from there.
        db.chronologyDao().savePlay(Chronology(id = "c2", timestamp = 4000, server = "s1"))
        db.chronologyDao().savePlay(Chronology(id = "c2", timestamp = 5000, server = "s1"))
        assertEquals(listOf("c2", "c1"), db.chronologyDao().getTopSince("s1", 0).getOrAwaitValue().map { it.id })
        assertEquals(6, db.countRows("chronology_play"))
    }

    @Test
    fun anEmptyHistoryGivesAnEmptyTable() {
        helper.createDatabase(TEST_DB, 32).close()

        helper.runMigrationsAndValidate(TEST_DB, 33, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        assertEquals(0, db.countRows("chronology_play"))
        assertTrue(db.chronologyDao().getTopSince("s1", 0).getOrAwaitValue().isEmpty())
    }

    @Test
    fun aFreshInstallAtVersion33Opens() {
        helper.createDatabase(TEST_DB, 33).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        assertEquals(0, db.countRows("chronology_play"))
        db.chronologyDao().savePlay(Chronology(id = "c1", timestamp = 1000, server = "s1"))
        assertEquals(listOf("c1"), db.chronologyDao().getTopSince("s1", 0).getOrAwaitValue().map { it.id })
    }

    @Test
    fun chainFrom24To33GivesOnePlayPerSampleRow() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 33, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        assertEquals(3, db.countRows("chronology"))
        assertEquals(3, db.countRows("chronology_play"))
        assertEquals(
            rows(db.openHelper.readableDatabase, "SELECT server, id, timestamp FROM chronology ORDER BY id").map { it.joinToString("|") },
            rows(db.openHelper.readableDatabase, "SELECT server, song_id, timestamp FROM chronology_play ORDER BY song_id").map { it.joinToString("|") },
        )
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
        const val TEST_DB = "room-migration-32-33-test.db"
    }
}
