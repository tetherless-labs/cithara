package com.gesaracino.cithara.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v32 to v33 (TOP-2): the `chronology_play` table, one row per play, so Home's "Your top songs" can count
 * plays. `chronology` keeps one row per song and server, and each play replaces it, so it cannot.
 *
 * Existing history is kept: the table is filled with one play per existing `chronology` row (its
 * `server`, `id` and latest `timestamp`), oldest first so the row ids follow the time. The list then looks
 * as it did, every song counted once, until new plays add up. No existing table changes.
 *
 * It is manual because Room's `@AutoMigration` can only create the table, not fill it. The statements are
 * the ones Room exports for v33 (`33.json`) and work on SQLite 3.9 (Android 7): no window function, no
 * upsert, no `DROP COLUMN`, no `RENAME COLUMN`.
 *
 * `AppDatabase.build()` registers it through `addMigrations`; tests pass it to `runMigrationsAndValidate`
 * and to raw builders (see `TestDatabases.manualMigrations`).
 */
object ChronologyPlayMigration : Migration(32, 33) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `chronology_play` (`play_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`server` TEXT NOT NULL, `song_id` TEXT NOT NULL, `timestamp` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_chronology_play_server_timestamp` ON `chronology_play` (`server`, `timestamp`)")
        db.execSQL(
            "INSERT INTO `chronology_play` (`server`, `song_id`, `timestamp`) " +
                "SELECT `server`, `id`, `timestamp` FROM `chronology` ORDER BY `timestamp` ASC",
        )
    }
}
