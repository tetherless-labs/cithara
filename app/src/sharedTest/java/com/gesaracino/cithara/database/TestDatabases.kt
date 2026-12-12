package com.gesaracino.cithara.database

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import com.gesaracino.cithara.database.migration.ChronologyPlayMigration
import com.gesaracino.cithara.database.migration.ChronologyServerScopeMigration
import com.gesaracino.cithara.database.migration.PlaylistServerScopeSpec

/**
 * Test builders for [AppDatabase].
 *
 * Since v28 `PlaylistServerScopeSpec` is a `@ProvidedAutoMigrationSpec`: Room requires an instance
 * on **every** builder of the database, including fresh in-memory ones, and on every
 * `MigrationTestHelper`. Test code must not call `Room.inMemoryDatabaseBuilder(...)` or
 * `MigrationTestHelper(...)` for [AppDatabase] directly; use this object.
 *
 * Version 29 (P5-T4) is reached through a **manual** migration, [ChronologyServerScopeMigration]
 * (S-5), and version 33 (TOP-2) through another, [ChronologyPlayMigration]. Pass [manualMigrations]
 * to `runMigrationsAndValidate` for every target of 29 or later, and
 * to every raw `Room.databaseBuilder` that opens an older file (`addMigrations(*manualMigrations)`).
 * `AppDatabase.build(...)` already registers it.
 */
object TestDatabases {

    /** The manual migrations of [AppDatabase] (the auto-migrations are found by Room itself). */
    val manualMigrations: Array<Migration> = arrayOf(ChronologyServerScopeMigration, ChronologyPlayMigration)

    /** A spec with no active server: the migration leaves the `''` rows to `LegacyPlaylistAssigner`. */
    fun noActiveServerSpec() = PlaylistServerScopeSpec { null }

    /** A fresh in-memory [AppDatabase] (version 36, so neither the spec nor the manual migration runs). */
    fun inMemory(context: Context): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addAutoMigrationSpec(noActiveServerSpec())
            .addMigrations(*manualMigrations)
            // Under Robolectric the test thread is the main thread, where Room refuses blocking DAO calls.
            .allowMainThreadQueries()
            .build()

    /**
     * `AppDatabase.build(...)` (the production configuration) for a test that may run on
     * Robolectric's main thread, where Room refuses blocking DAO calls. The configuration is not
     * changed; only the main-thread assertion is switched off on the built instance.
     */
    fun buildProduction(context: Context, name: String): AppDatabase =
        AppDatabase.build(context, name).also { db ->
            RoomDatabase::class.java.getDeclaredField("allowMainThreadQueries").apply {
                isAccessible = true
                setBoolean(db, true)
            }
        }

    /** A [MigrationTestHelper] for [AppDatabase] that carries the provided spec. */
    fun migrationHelper(
        instrumentation: android.app.Instrumentation,
        activeServerId: () -> String? = { null },
    ) = MigrationTestHelper(
        instrumentation,
        AppDatabase::class.java,
        listOf(PlaylistServerScopeSpec(activeServerId)),
    )
}
