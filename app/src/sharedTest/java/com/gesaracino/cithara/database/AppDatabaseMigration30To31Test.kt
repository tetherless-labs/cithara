package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.PendingPlay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 30 to 31 (SYNC-003, F-26): the new table `pending_play` for the plays made while the
 * server could not be reached. It is one `@AutoMigration(from = 30, to = 31)` that only creates a
 * table (and its index): no existing table changes, so every row of every table stays as it was.
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL, migrates it
 * with [MigrationTestHelper.runMigrationsAndValidate] (with dropped-table validation, which also checks
 * the migrated schema against `31.json`), then reopens the file through [AppDatabase]. It never uses
 * `AppDatabase.getInstance()`. The SQL is Android 7 safe.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration30To31Test {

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
    fun theTableIsCreatedEmptyWithItsIndexAndTheExistingRowsAreKept() {
        val v30 = helper.createDatabase(TEST_DB, 30)
        v30.execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar, server_id) VALUES (1700000010000, 'song-9', NULL, NULL, 1, 's1')")
        v30.execSQL("INSERT INTO chronology (id, timestamp, server, is_dir, is_video, title) VALUES ('ch-1', 1700000030000, 's1', 0, 0, 'Played')")
        v30.execSQL("INSERT INTO internet_radio_station_cache (id, server_id, name, stream_url) VALUES ('r1', 's1', 'Radio', 'https://radio.example/r1')")
        v30.close()

        // Validates the migrated schema against 31.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 31, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(0, db.countRows("pending_play"))
        // PRAGMA table_info: cid, name, type, notnull, dflt_value, pk.
        assertEquals(
            listOf(
                "id|INTEGER|1|<null>|1", "server_id|TEXT|1|<null>|0", "song_id|TEXT|1|<null>|0", "played_at|INTEGER|1|<null>|0",
                "attempts|INTEGER|1|0|0", "next_attempt_at|INTEGER|1|0|0",
            ),
            rows(sqlite, "PRAGMA table_info(pending_play)").map { listOf(it[1], it[2], it[3], it[4], it[5]).joinToString("|") { c -> c ?: "<null>" } },
        )
        assertEquals(
            listOf("index_pending_play_server_id_played_at:server_id,played_at"),
            rows(sqlite, "PRAGMA index_list(pending_play)").filter { it[3] != "pk" }.map { index ->
                index[1] + ":" + rows(sqlite, "PRAGMA index_info(${index[1]})").sortedBy { it[0]!!.toInt() }.joinToString(",") { it[2]!! }
            },
        )
        assertTrue("no foreign key on the table", rows(sqlite, "PRAGMA foreign_key_list(pending_play)").isEmpty())

        assertEquals(1, db.countRows("favorite"))
        assertEquals("song-9", db.favoriteDao().all.single().songId)
        assertEquals(1, db.countRows("chronology"))
        assertEquals("Radio", db.internetRadioStationDao().getAll("s1").single().name)
    }

    @Test
    fun chainFrom24To31KeepsTheSampleRows() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 31, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val active = SampleV24Data.SERVER_ID

        assertEquals(0, db.countRows("pending_play"))
        assertEquals(listOf(SampleV24Data.SERVER_ID), db.serverDao().getAll().getOrAwaitValue().map { it.serverId })
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        assertEquals(2, db.favoriteDao().all.size)
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(active).map { it.id }.sorted())
        assertEquals(3, db.countRows("chronology"))
    }

    @Test
    fun theDaoWorksOnTheMigratedDatabase() = runBlocking {
        helper.createDatabase(TEST_DB, 30).close()
        helper.runMigrationsAndValidate(TEST_DB, 31, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val dao = db.pendingPlayDao()

        dao.enqueue(PendingPlay(serverId = "s1", songId = "song-b", playedAt = 2_000L))
        dao.enqueue(PendingPlay(serverId = "s1", songId = "song-a", playedAt = 1_000L, attempts = 2))
        dao.enqueue(PendingPlay(serverId = "s2", songId = "song-c", playedAt = 500L))

        // The oldest play first, whatever the order they were queued in; the other server's play is apart.
        val s1 = dao.getForServer("s1")
        assertEquals(listOf("song-a", "song-b"), s1.map { it.songId })
        assertEquals(listOf(2, 0), s1.map { it.attempts })
        assertEquals(1, dao.count("s2"))
        // The ids are generated.
        assertEquals(3, db.countRows("pending_play"))
        assertEquals(3, (s1.map { it.id } + dao.getForServer("s2").map { it.id }).toSet().size)

        // A row queued without a wait is due now (0); a counted failure stores the new count and the wait.
        assertEquals(listOf(0L, 0L), s1.map { it.nextAttemptAt })
        dao.setAttempts(s1[1].id, 4, 1_800_000_900_000L)
        assertEquals(listOf(2, 4), dao.getForServer("s1").map { it.attempts })
        assertEquals(listOf(0L, 1_800_000_900_000L), dao.getForServer("s1").map { it.nextAttemptAt })
        dao.delete(s1[0].id)
        assertEquals(listOf("song-b"), dao.getForServer("s1").map { it.songId })
        assertEquals(1, dao.count("s2"))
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
        const val TEST_DB = "room-migration-30-31-test.db"
    }
}
