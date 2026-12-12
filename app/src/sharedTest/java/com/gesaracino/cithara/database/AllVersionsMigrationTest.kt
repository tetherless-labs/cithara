package com.gesaracino.cithara.database

import android.content.Context
import android.database.Cursor
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "every version migrates" guard (D-5, S13, AC-10). The narrowed destructive fallback
 * (OD-1) turns any missing migration path from version 10 on into a crash, and this test is what
 * finds such a gap before a user does.
 *
 * The versions are **discovered**: every `N.json` in the committed schema folder
 * (`app/schemas/com.gesaracino.cithara.database.AppDatabase`, served as assets) is a case, and the
 * highest one is the latest version. A new schema version is therefore picked up without editing
 * this class, and the test fails until its migration exists.
 *
 * Seeding: nothing is hard-coded per version. For each version the rows are generated from that
 * version's own schema JSON, **one row in every table the version has**, with a typed value for
 * every column (text `"<table>.<column>"`, a distinct integer, a distinct real), so NOT NULL
 * columns are always filled and a column that a migration drops or shifts is noticed. A few
 * columns get a deliberate value so the keys are consistent: the `server` row carries
 * [SERVER_ID] and [ADDRESS]; `playlist_song` points at the seeded `playlist`; `synced_playlist`
 * holds the server **address** before version 28 (and the server id from then on); every
 * `server_id` column holds [SERVER_ID], except `favorite.server_id` (a legacy outbox row, `NULL`);
 * `chronology.server` is `NULL` where the column allows it.
 *
 * Expectations after the migration to the latest version: every seeded column that still exists
 * has the same value, with the Phase 5 rules on top: the playlist rows of version 27 and older are
 * assigned to the active server ([SERVER_ID], through the provided `PlaylistServerScopeSpec`),
 * `synced_playlist.serverId` is remapped from the address to the server id, `favorite.server_id`
 * stays `NULL`, and `chronology.server` `NULL` becomes `''`. The cases name the version in every
 * failure message (`v17: ...`), and one run reports every failing version.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AllVersionsMigrationTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // MigrationTestHelper creates the files with the target context, so open them with the same one.
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val helper = TestDatabases.migrationHelper(instrumentation) { SERVER_ID }

    private val usedNames = mutableListOf<String>()
    private val openedDatabases = mutableListOf<AppDatabase>()

    @After
    fun tearDown() {
        openedDatabases.forEach { it.close() }
        openedDatabases.clear()
        usedNames.forEach { context.deleteDatabase(it) }
        usedNames.clear()
    }

    // ---------------------------------------------------------------------------------------
    // Cases
    // ---------------------------------------------------------------------------------------

    @Test
    fun theSchemaFolderHoldsEveryVersionFromOneToTheLatestWithoutGaps() {
        val versions = schemaVersions()
        assertEquals("the committed schema versions must be 1..latest", (1..versions.last()).toList(), versions)
        assertTrue("there must be a version of 10 or later", versions.last() >= 10)
    }

    /** Versions 1 to 9 have no migration path (OD-1): the production builder wipes them and creates the latest schema. */
    @Test
    fun everyVersionBefore10IsWipedAndOpensEmptyAtTheLatestVersion() {
        val latest = schemaVersions().last()
        val failures = mutableListOf<String>()
        for (version in schemaVersions().filter { it < FIRST_MIGRATABLE }) {
            attempt(version, failures) {
                val name = newName("v$version-wipe")
                val seeded = seed(name, version)
                assertTrue("v$version: the seed must have written rows", seeded.isNotEmpty())

                val db = openProduction(name)
                assertEquals("v$version: opened at the latest version", latest, userVersion(db))
                for (table in tables(latest)) {
                    assertEquals("v$version: table ${table.name} must be empty after the wipe", 0, db.countRows(table.name))
                }
            }
        }
        assertNoFailures(failures)
    }

    /**
     * Versions 10 to the one before the latest keep every row: the migration chain (auto-migrations
     * plus the manual last step) with the provided spec, validated against the latest schema, then
     * every seeded value is compared.
     */
    @Test
    fun everyVersionFrom10KeepsEverySeededRowThroughTheValidatedChain() {
        val latest = schemaVersions().last()
        val failures = mutableListOf<String>()
        for (version in (FIRST_MIGRATABLE until latest).filter { it in schemaVersions() }) {
            attempt(version, failures) {
                val name = newName("v$version-chain")
                val seeded = seed(name, version)

                // Validates the migrated schema against the latest JSON (the `true` also validates dropped tables).
                val migrated = helper.runMigrationsAndValidate(name, latest, true, *TestDatabases.manualMigrations)
                try {
                    assertSeededRowsSurvive(version, latest, seeded, migrated)
                    migrated.query("PRAGMA foreign_key_check").use {
                        assertEquals("v$version: foreign_key_check must be empty", 0, it.count)
                    }
                } finally {
                    migrated.close()
                }
            }
        }
        assertNoFailures(failures)
    }

    /**
     * The same versions through the **production** builder. The cases above hand the migrations to the
     * test helper, so only this one proves that `AppDatabase.build` itself registers every step: it
     * must open at the latest version, without a wipe, with one row in every seeded table.
     */
    @Test
    fun everyVersionFrom10OpensThroughTheProductionBuilderWithoutLosingARow() {
        val latest = schemaVersions().last()
        val failures = mutableListOf<String>()
        for (version in (FIRST_MIGRATABLE until latest).filter { it in schemaVersions() }) {
            attempt(version, failures) {
                val name = newName("v$version-prod")
                val seeded = seed(name, version)

                val db = openProduction(name)
                assertEquals("v$version: opened at the latest version", latest, userVersion(db))
                for (table in seeded.keys) {
                    assertEquals("v$version: table $table must keep its one row", 1, db.countRows(table))
                }
            }
        }
        assertNoFailures(failures)
    }

    /** A file written by a newer app version is wiped (destructive downgrade) and reopened at the latest version. */
    @Test
    fun aDatabaseAboveTheLatestVersionIsWipedAndOpensEmptyAtTheLatestVersion() {
        val latest = schemaVersions().last()
        val name = newName("downgrade")
        val seeded = seed(name, latest, keepOpen = true)
        assertTrue("the seed must have written rows", seeded.isNotEmpty())
        helperDatabase(name).execSQL("PRAGMA user_version = ${latest + 70}")
        closeHelperDatabase(name)

        val db = openProduction(name)

        assertEquals(latest, userVersion(db))
        for (table in tables(latest)) {
            assertEquals("table ${table.name} must be empty after the downgrade wipe", 0, db.countRows(table.name))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Seeding
    // ---------------------------------------------------------------------------------------

    private class Column(val name: String, val affinity: String, val notNull: Boolean)

    private class TableSchema(val name: String, val columns: List<Column>)

    /** Seeded values per table, as inserted. */
    private typealias Seeded = Map<String, Map<String, Any?>>

    private val openHelperDatabases = HashMap<String, SupportSQLiteDatabase>()

    private fun helperDatabase(name: String): SupportSQLiteDatabase =
        openHelperDatabases.getValue(name)

    private fun closeHelperDatabase(name: String) {
        openHelperDatabases.remove(name)?.close()
    }

    /**
     * Creates [name] at [version] from its exported schema and inserts one generated row in every
     * table. The database is closed again unless [keepOpen].
     */
    private fun seed(name: String, version: Int, keepOpen: Boolean = false): Seeded {
        val schema = tables(version)
        val db = helper.createDatabase(name, version)
        val seeded = LinkedHashMap<String, Map<String, Any?>>()
        // Parents first: playlist_song has a foreign key to playlist from version 18 on.
        for (table in schema.sortedBy { if (it.name == "playlist") 0 else 1 }) {
            val values = LinkedHashMap<String, Any?>()
            table.columns.forEachIndexed { index, column ->
                values[column.name] = valueFor(version, table.name, column, index)
            }
            val names = table.columns.joinToString(", ") { "`${it.name}`" }
            val marks = table.columns.joinToString(", ") { "?" }
            db.execSQL("INSERT INTO `${table.name}` ($names) VALUES ($marks)", values.values.toTypedArray())
            seeded[table.name] = values
        }
        if (keepOpen) openHelperDatabases[name] = db else db.close()
        return seeded
    }

    /** The generated value of one column (see the class comment for the deliberate ones). */
    private fun valueFor(version: Int, table: String, column: Column, index: Int): Any? {
        val key = "$table.${column.name}"
        when (key) {
            "server.id" -> return SERVER_ID
            "server.address" -> return ADDRESS
            "playlist.id", "playlist_song.playlist_id", "pinned_playlist.playlistId", "synced_playlist.playlistId" -> return PLAYLIST_ID
            "synced_playlist.serverId" -> return if (version >= 28) SERVER_ID else ADDRESS
            "favorite.server_id" -> return null
            "chronology.server" -> return if (column.notNull) "" else null
        }
        if (column.name == "server_id") return SERVER_ID
        return when (column.affinity) {
            "INTEGER" -> 1_000L + index
            "REAL" -> 0.5 + index
            "TEXT" -> key
            else -> throw IllegalStateException("v$version: unsupported affinity ${column.affinity} of $key")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Expectations
    // ---------------------------------------------------------------------------------------

    private fun assertSeededRowsSurvive(version: Int, latest: Int, seeded: Seeded, db: SupportSQLiteDatabase) {
        val latestColumns = tables(latest).associate { it.name to it.columns.map { c -> c.name }.toSet() }
        for ((table, values) in seeded) {
            assertTrue("v$version: table $table must still exist at v$latest", table in latestColumns)
            val rows = readRows(db, table)
            assertEquals("v$version: table $table must keep its one row", 1, rows.size)
            val actual = rows.single()

            // Columns that exist now and did before: the value is unchanged, except for the Phase 5 rules.
            val expected = LinkedHashMap<String, Any?>()
            for ((column, value) in values) {
                if (column in latestColumns.getValue(table)) expected[column] = value
            }
            // Columns that appear with the Phase 5 migrations.
            when (table) {
                "playlist", "playlist_song", "pinned_playlist" -> expected["server_id"] = SERVER_ID
                "favorite" -> expected["server_id"] = null
                "synced_playlist" -> expected["serverId"] = SERVER_ID
                "chronology" -> expected["server"] = ""
            }
            assertTrue("v$version: table $table must have columns to compare", expected.isNotEmpty())
            for ((column, value) in expected) {
                assertTrue("v$version: $table.$column must exist at v$latest", column in actual)
                assertEquals("v$version: $table.$column", value, actual[column])
            }
        }
    }

    private fun readRows(db: SupportSQLiteDatabase, table: String): List<Map<String, Any?>> =
        db.query("SELECT * FROM `$table`").use { cursor ->
            val rows = mutableListOf<Map<String, Any?>>()
            while (cursor.moveToNext()) {
                val row = LinkedHashMap<String, Any?>()
                for (i in 0 until cursor.columnCount) {
                    row[cursor.getColumnName(i)] = when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i).contentToString()
                        else -> cursor.getString(i)
                    }
                }
                rows += row
            }
            rows
        }

    // ---------------------------------------------------------------------------------------
    // Schema discovery
    // ---------------------------------------------------------------------------------------

    private val assets
        get() = instrumentation.context.assets

    private fun schemaVersions(): List<Int> {
        val names = assets.list(SCHEMA_FOLDER).orEmpty()
        val versions = names.mapNotNull { it.removeSuffix(".json").toIntOrNull() }.sorted()
        assertTrue("no schema JSON found in the assets folder $SCHEMA_FOLDER", versions.isNotEmpty())
        return versions
    }

    private fun tables(version: Int): List<TableSchema> {
        val json = assets.open("$SCHEMA_FOLDER/$version.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val entities = JSONObject(json).getJSONObject("database").getJSONArray("entities")
        return (0 until entities.length()).map { i ->
            val entity = entities.getJSONObject(i)
            val fields = entity.getJSONArray("fields")
            TableSchema(
                entity.getString("tableName"),
                (0 until fields.length()).map { j ->
                    val field = fields.getJSONObject(j)
                    Column(field.getString("columnName"), field.getString("affinity"), field.optBoolean("notNull", false))
                },
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Plumbing
    // ---------------------------------------------------------------------------------------

    private fun newName(case: String): String {
        val name = "room-all-versions-$case-test.db"
        // A leftover from a crashed run would make createDatabase fail.
        context.deleteDatabase(name)
        usedNames += name
        return name
    }

    /** Opens the file with the production configuration and forces Room to run its open logic. */
    private fun openProduction(name: String): AppDatabase {
        val db = TestDatabases.buildProduction(context, name)
        openedDatabases += db
        db.openHelper.writableDatabase
        return db
    }

    private fun userVersion(db: AppDatabase): Int =
        db.openHelper.readableDatabase.query("PRAGMA user_version").use {
            assertTrue(it.moveToFirst())
            it.getInt(0)
        }

    /** Runs one version, and records a failure with the version instead of stopping the other versions. */
    private fun attempt(version: Int, failures: MutableList<String>, block: () -> Unit) {
        try {
            block()
        } catch (e: AssertionError) {
            failures += "v$version: ${e.message}"
        } catch (e: Exception) {
            failures += "v$version: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun assertNoFailures(failures: List<String>) {
        assertTrue("failing versions:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    private companion object {
        const val SCHEMA_FOLDER = "com.gesaracino.cithara.database.AppDatabase"
        const val FIRST_MIGRATABLE = 10
        const val SERVER_ID = "srv-seed"
        const val ADDRESS = "https://music.test.invalid"
        const val PLAYLIST_ID = "pl-seed"
    }
}
