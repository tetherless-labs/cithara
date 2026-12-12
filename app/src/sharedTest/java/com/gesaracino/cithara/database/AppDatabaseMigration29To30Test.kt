package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.models.Playlist
import com.google.gson.Gson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 29 to 30 (ARCH-005, F-18, F-24): `playlist` gets the nullable `readonly` column, and
 * `internet_radio_station_cache` gets `server_id TEXT NOT NULL DEFAULT ''` and the primary key
 * `(server_id, id)`. Both steps are one `@AutoMigration(from = 29, to = 30)`: the new key column is
 * NOT NULL with a default, so Room's rebuild of the table (`INSERT ... SELECT` of the old columns)
 * works without a manual step, and every existing station lands in the `''` partition.
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL, migrates it
 * with [MigrationTestHelper.runMigrationsAndValidate] (with dropped-table validation, which also checks
 * the migrated schema against `30.json`), then reopens the file through [AppDatabase]. It never uses
 * `AppDatabase.getInstance()`. The SQL is Android 7 safe.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration29To30Test {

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
    fun existingRadioStationsSurviveInThePartitionOfNoServerAndEveryColumnIsKept() {
        val v29 = helper.createDatabase(TEST_DB, 29)
        insertRadio(v29, "r-server", name = "Server Radio", source = "subsonic", cover = "https://radio.example/cover.png")
        insertRadio(v29, "local_1", name = "My Station", source = "local", cover = null)
        v29.close()

        // Validates the migrated schema against 30.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 30, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(
            listOf(
                "local_1||My Station|https://radio.example/local_1/stream|https://radio.example/local_1|local|<null>",
                "r-server||Server Radio|https://radio.example/r-server/stream|https://radio.example/r-server|subsonic|https://radio.example/cover.png",
            ),
            rows(sqlite, "SELECT id, server_id, name, stream_url, home_page_url, source, cover_art_url FROM internet_radio_station_cache ORDER BY id")
                .map { it.joinToString("|") { c -> c ?: "<null>" } },
        )
        assertPrimaryKeyIsServerThenId(sqlite)

        // The DAO methods without a server keep reading every row, whatever its server.
        val dao = db.internetRadioStationDao()
        assertEquals(listOf("local_1", "r-server"), dao.all.map { it.id }.sorted())
        assertEquals(listOf("local_1"), dao.local.map { it.id })
        assertEquals("Server Radio", dao.getById("r-server").name)
        assertEquals("", dao.getById("r-server").serverId)
        // ... and the variants read the partition of the server they name: no server has rows yet.
        assertEquals(listOf("local_1", "r-server"), dao.getAll("").map { it.id }.sorted())
        assertTrue(dao.getAll("s1").isEmpty())
        assertTrue(dao.getLocal("s1").isEmpty())
    }

    @Test
    fun existingPlaylistsKeepEveryValueAndReadonlyIsNull() {
        val v29 = helper.createDatabase(TEST_DB, 29)
        insertPlaylist(v29, "s1", "pl-1", "Road Trip", isUniversal = 1)
        insertPlaylist(v29, "s1", "pl-2", "Empty", isUniversal = null)
        insertPlaylist(v29, "s2", "pl-1", "Same Id On Another Server", isUniversal = 0)
        v29.execSQL(
            "INSERT INTO playlist_song (server_id, playlist_id, id, title, track) VALUES ('s1', 'pl-1', 'song-1', 'Song One', 1)",
        )
        v29.close()

        helper.runMigrationsAndValidate(TEST_DB, 30, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(
            listOf(
                "s1|pl-1|Road Trip|380|cover-1|a comment|test-user|1|2|1700000100000|1700000200000|1700000300000|<null>",
                "s1|pl-2|Empty|380|cover-1|a comment|test-user|<null>|2|1700000100000|1700000200000|1700000300000|<null>",
                "s2|pl-1|Same Id On Another Server|380|cover-1|a comment|test-user|0|2|1700000100000|1700000200000|1700000300000|<null>",
            ),
            rows(
                sqlite,
                "SELECT server_id, id, name, duration, coverArt, comment, owner, isUniversal, songCount, created, changed, lastPlayed, readonly " +
                    "FROM playlist ORDER BY server_id, id",
            ).map { it.joinToString("|") { c -> c ?: "<null>" } },
        )
        assertEquals(listOf("song-1"), db.playlistSongDao().getSongsForPlaylistSync("s1", "pl-1").map { it.id })
        sqlite.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }

        // Through the entity: readonly is null (not false) for a playlist cached before v30.
        val old = db.playlistDao().getAllSync("s1").first { it.id == "pl-1" }
        assertNull(old.readonly)
        assertEquals(true, old.isUniversal)
    }

    @Test
    fun chainFrom24To30KeepsTheSampleRows() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        insertRadioV24(v24, "legacy-radio")
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 30, true, *TestDatabases.manualMigrations).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val active = SampleV24Data.SERVER_ID

        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(active).map { it.id }.sorted())
        assertTrue(db.playlistDao().getAllSync(active).all { it.readonly == null })
        val radio = db.internetRadioStationDao().all
        assertEquals(listOf("legacy-radio"), radio.map { it.id })
        assertEquals("", radio[0].serverId)
        assertEquals("Legacy Radio", radio[0].name)
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertPrimaryKeyIsServerThenId(db.openHelper.readableDatabase)
    }

    @Test
    fun theKeyAcceptsTheSameStationIdForTwoServersAndReplacesPerServer() {
        val db = TestDatabases.inMemory(context)
        roomDb = db
        val dao = db.internetRadioStationDao()

        dao.insertFor("s1", InternetRadioStationCache(id = "r1", name = "first"))
        dao.insertFor("s2", InternetRadioStationCache(id = "r1", name = "other"))

        assertEquals(2, db.countRows("internet_radio_station_cache"))
        assertEquals(listOf("first"), dao.getAll("s1").map { it.name })
        assertEquals("s1", dao.getAll("s1")[0].serverId)
        assertEquals(listOf("other"), dao.getAll("s2").map { it.name })
        assertNotNull(dao.getById("s2", "r1"))
        assertNull(dao.getById("s3", "r1"))

        // The same station on the same server replaces its row: one row per station per server.
        dao.insertFor("s1", InternetRadioStationCache(id = "r1", name = "second"))
        assertEquals(2, db.countRows("internet_radio_station_cache"))
        assertEquals(listOf("second"), dao.getAll("s1").map { it.name })
        assertEquals(listOf("other"), dao.getAll("s2").map { it.name })
    }

    @Test
    fun theServerVariantsTouchOnlyTheirServerAndTheOldMethodsKeepTheirReach() {
        val db = TestDatabases.inMemory(context)
        roomDb = db
        val dao = db.internetRadioStationDao()

        dao.insertAllFor(
            "s1",
            listOf(InternetRadioStationCache(id = "a", name = "A1"), InternetRadioStationCache(id = "b", name = "B1")),
        )
        dao.insertAllFor("s2", listOf(InternetRadioStationCache(id = "a", name = "A2")))
        // The caller that names no server (RadioRepository today) writes the '' partition.
        dao.insert(InternetRadioStationCache(id = "local_1", name = "Mine", source = InternetRadioStationCache.SOURCE_LOCAL))
        dao.insert(InternetRadioStationCache(id = "old", name = "Old"))

        assertEquals(5, dao.all.size)
        assertEquals(listOf("local_1"), dao.local.map { it.id })

        dao.deleteSubsonic("s1")
        assertEquals(listOf("A2"), dao.getAll("s2").map { it.name })
        assertTrue(dao.getAll("s1").isEmpty())
        assertEquals(listOf("local_1", "old"), dao.getAll("").map { it.id }.sorted())

        dao.deleteById("s2", "a")
        assertTrue(dao.getAll("s2").isEmpty())
        assertEquals(2, db.countRows("internet_radio_station_cache"))

        // The old methods still reach every server.
        dao.insertFor("s3", InternetRadioStationCache(id = "old", name = "Old of s3"))
        dao.deleteById("old")
        assertEquals(listOf("local_1"), dao.all.map { it.id })
        dao.insertFor("s3", InternetRadioStationCache(id = "z", name = "Z"))
        dao.deleteSubsonic()
        assertEquals(listOf("local_1"), dao.all.map { it.id })
        dao.deleteAll("s9")
        assertEquals(1, dao.all.size)
        dao.deleteAll()
        assertTrue(dao.all.isEmpty())
    }

    @Test
    fun readonlyIsMappedFromTheOpenSubsonicFieldAndStoredAsNullableBoolean() {
        val gson = Gson()
        val readOnly = gson.fromJson("""{"id":"p1","name":"Smart","readonly":true}""", Playlist::class.java)
        val writable = gson.fromJson("""{"id":"p2","name":"Mine","readonly":false}""", Playlist::class.java)
        val unknown = gson.fromJson("""{"id":"p3","name":"Plain"}""", Playlist::class.java)
        assertEquals(true, readOnly.readonly)
        assertEquals(false, writable.readonly)
        assertNull(unknown.readonly)

        val db = TestDatabases.inMemory(context)
        roomDb = db
        db.playlistDao().insertAllFor("s1", listOf(readOnly, writable, unknown))

        val stored = db.playlistDao().getAllSync("s1").associateBy { it.id }
        assertEquals(true, stored.getValue("p1").readonly)
        assertEquals(false, stored.getValue("p2").readonly)
        assertNull(stored.getValue("p3").readonly)
    }

    // ---- fixtures and reads

    private fun insertRadio(db: SupportSQLiteDatabase, id: String, name: String, source: String, cover: String?) {
        db.execSQL(
            "INSERT INTO internet_radio_station_cache (id, name, stream_url, home_page_url, source, cover_art_url) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(id, name, "https://radio.example/$id/stream", "https://radio.example/$id", source, cover),
        )
    }

    /** A row as an old version wrote it: no source and no cover given, so the column default `subsonic` applies. */
    private fun insertRadioV24(db: SupportSQLiteDatabase, id: String) {
        db.execSQL(
            "INSERT INTO internet_radio_station_cache (id, name, stream_url, home_page_url) VALUES (?, 'Legacy Radio', 'https://radio.example/legacy', NULL)",
            arrayOf<Any?>(id),
        )
    }

    private fun insertPlaylist(db: SupportSQLiteDatabase, serverId: String, id: String, name: String, isUniversal: Int?) {
        db.execSQL(
            "INSERT INTO playlist (server_id, id, name, duration, coverArt, comment, owner, isUniversal, songCount, created, changed, lastPlayed) " +
                "VALUES (?, ?, ?, 380, 'cover-1', 'a comment', 'test-user', ?, 2, 1700000100000, 1700000200000, 1700000300000)",
            arrayOf<Any?>(serverId, id, name, isUniversal),
        )
    }

    private fun assertPrimaryKeyIsServerThenId(db: SupportSQLiteDatabase) {
        // PRAGMA table_info: cid, name, type, notnull, dflt_value, pk (the 1-based position in the key, 0 if none).
        val keys = rows(db, "PRAGMA table_info(internet_radio_station_cache)").filter { it[5] != "0" }.sortedBy { it[5] }.map { it[1] }
        assertEquals(listOf("server_id", "id"), keys)
        // No foreign key and no declared index on the radio table (only the automatic one of the key).
        assertTrue(rows(db, "PRAGMA foreign_key_list(internet_radio_station_cache)").isEmpty())
        assertTrue(rows(db, "PRAGMA index_list(internet_radio_station_cache)").none { it[3] != "pk" })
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
        const val TEST_DB = "room-migration-29-30-test.db"
    }
}
