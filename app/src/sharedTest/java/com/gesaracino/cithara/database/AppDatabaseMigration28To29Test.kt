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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 28 to 29 (P5-T4, S-5): `chronology.server` becomes `NOT NULL DEFAULT ''` and part of the
 * primary key `(server, id)`. The migration is manual
 * ([com.gesaracino.cithara.database.migration.ChronologyServerScopeMigration]), because an auto-migration
 * would copy the legacy `NULL` servers and fail with `NOT NULL constraint failed`.
 *
 * Each migration test creates the starting version from the exported schema, fills it with raw SQL,
 * migrates it with [MigrationTestHelper.runMigrationsAndValidate] (with dropped-table validation, and
 * the manual migration from [TestDatabases.manualMigrations]), then reopens the file through
 * [AppDatabase]. It never uses `AppDatabase.getInstance()`. The SQL is Android 7 safe.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration28To29Test {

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
    fun nullServerBecomesEmptyAndEveryRowAndColumnIsKept() {
        val v28 = helper.createDatabase(TEST_DB, 28)
        insertChronology(v28, id = "c-null", server = null, timestamp = 1700000010000L, title = "No Server")
        insertChronology(v28, id = "c-s1", server = "s1", timestamp = 1700000020000L, title = "Has Server")
        v28.close()

        // Validates the migrated schema against 29.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 29, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(
            listOf("c-null|", "c-s1|s1"),
            rows(sqlite, "SELECT id, server FROM chronology ORDER BY id").map { it.joinToString("|") { c -> c ?: "<null>" } },
        )
        assertEquals(
            listOf("c-null|1700000010000|No Server|Album X|Artist X|215|0.5|-6.5|1|0|1999|c-null"),
            rows(sqlite, "$SELECT_COLUMNS WHERE id = 'c-null'").map { it.joinToString("|") },
        )
        assertEquals(
            listOf("c-s1|1700000020000|Has Server|Album X|Artist X|215|0.5|-6.5|1|0|1999|c-s1"),
            rows(sqlite, "$SELECT_COLUMNS WHERE id = 'c-s1'").map { it.joinToString("|") },
        )
        assertPrimaryKeyIsServerThenId(sqlite)

        // The DAO reads each partition.
        assertEquals(listOf("c-null"), db.chronologyDao().getLastPlayed("", 10).getOrAwaitValue().map { it.id })
        val s1 = db.chronologyDao().getLastPlayed("s1", 10).getOrAwaitValue()
        assertEquals(listOf("c-s1"), s1.map { it.id })
        assertEquals("s1", s1[0].server)
        assertEquals("Has Server", s1[0].title)
        assertEquals(215, s1[0].duration)
    }

    @Test
    fun chainFrom24To29KeepsTheSampleRows() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        // A legacy row without a server, as old versions wrote before the server id existed.
        v24.execSQL(
            "INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) " +
                "VALUES ('ch-null', 1700000060000, NULL, 0, 0, 'Legacy Row')"
        )
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 29, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db

        val chronology = db.chronologyDao()
        val played = chronology.getLastPlayed(SampleV24Data.SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })
        assertEquals("Played New", played[0].title)
        assertEquals(160, played[0].duration)
        assertEquals(
            listOf("ch-other"),
            chronology.getLastPlayed(SampleV24Data.OTHER_SERVER_ID, 10).getOrAwaitValue().map { it.id },
        )
        val legacy = chronology.getLastPlayed("", 10).getOrAwaitValue()
        assertEquals(listOf("ch-null"), legacy.map { it.id })
        assertEquals("", legacy[0].server)
        assertEquals("Legacy Row", legacy[0].title)
        assertEquals(4, db.countRows("chronology"))

        // The other tables of the fixture are still there (the spec assigns the playlists to the active server).
        val active = SampleV24Data.SERVER_ID
        assertEquals(listOf(SampleV24Data.SERVER_ID), db.serverDao().getAll().getOrAwaitValue().map { it.serverId })
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        assertEquals(2, db.favoriteDao().all.size)
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(active).map { it.id }.sorted())
        assertTrue(db.pinnedPlaylistDao().isPinned(active, "pl-1"))
        assertPrimaryKeyIsServerThenId(db.openHelper.readableDatabase)
    }

    @Test
    fun twoServersKeepSeparateRowsForTheSameSongAndAReplayReplacesPerServer() {
        val db = TestDatabases.inMemory(context)
        roomDb = db
        val dao = db.chronologyDao()

        dao.insert(Chronology("x", timestamp = 1000L, server = "s1").apply { title = "first" })
        dao.insert(Chronology("x", timestamp = 2000L, server = "s2").apply { title = "other" })

        assertEquals(2, db.countRows("chronology"))
        val s1 = dao.getLastPlayed("s1", 10).getOrAwaitValue()
        assertEquals(listOf("x"), s1.map { it.id })
        assertEquals("s1", s1[0].server)
        assertEquals("first", s1[0].title)
        assertEquals(listOf("other"), dao.getLastPlayed("s2", 10).getOrAwaitValue().map { it.title })
        assertTrue(dao.getLastPlayed("s3", 10).getOrAwaitValue().isEmpty())

        // The same song on the same server replaces its row: one row per song per server.
        dao.insert(Chronology("x", timestamp = 3000L, server = "s1").apply { title = "second" })

        assertEquals(2, db.countRows("chronology"))
        val replaced = dao.getLastPlayed("s1", 10).getOrAwaitValue()
        assertEquals(listOf("second"), replaced.map { it.title })
        assertEquals(3000L, replaced[0].timestamp)
        assertEquals(listOf("other"), dao.getLastPlayed("s2", 10).getOrAwaitValue().map { it.title })
    }

    // ---- fixtures and reads

    private fun insertChronology(db: SupportSQLiteDatabase, id: String, server: String?, timestamp: Long, title: String) {
        db.execSQL(
            "INSERT INTO chronology (id, timestamp, server, parent_id, is_dir, title, album, artist, track, year, genre, " +
                "cover_art_id, duration, is_video, average_rating, rg_track_gain, rg_album_gain) " +
                "VALUES (?, ?, ?, 'parent-1', 1, ?, 'Album X', 'Artist X', 3, 1999, 'Rock', ?, 215, 0, 0.5, -6.5, -7.25)",
            arrayOf<Any?>(id, timestamp, server, title, id),
        )
    }

    private fun assertPrimaryKeyIsServerThenId(db: SupportSQLiteDatabase) {
        // PRAGMA table_info: cid, name, type, notnull, dflt_value, pk (the 1-based position in the key, 0 if none).
        val keys = rows(db, "PRAGMA table_info(chronology)").filter { it[5] != "0" }.sortedBy { it[5] }.map { it[1] }
        assertEquals(listOf("server", "id"), keys)
    }

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { cursor ->
            val result = mutableListOf<List<String?>>()
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) }
            }
            result
        }

    private companion object {
        const val TEST_DB = "room-migration-28-29-test.db"

        /** A representative set of columns, in this order. */
        const val SELECT_COLUMNS =
            "SELECT id, timestamp, title, album, artist, duration, average_rating, rg_track_gain, is_dir, is_video, year, cover_art_id " +
                "FROM chronology"
    }
}
