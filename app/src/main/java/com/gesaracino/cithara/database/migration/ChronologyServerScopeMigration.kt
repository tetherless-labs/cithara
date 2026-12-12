package com.gesaracino.cithara.database.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * `chronology` v28 to v29 (P5-T4): `server` becomes `NOT NULL DEFAULT ''` and the primary key
 * becomes `(server, id)`, so the play history is kept per server.
 *
 * It is manual on purpose (S-5). An `@AutoMigration` rebuilds the table with a plain
 * `INSERT ... SELECT`, which copies the legacy `NULL` servers into the new `NOT NULL` column and
 * fails with `NOT NULL constraint failed: _new_chronology.server`. Here the copy maps `NULL` to
 * `''`. The `CREATE TABLE` is the one Room exports for v29 (`29.json`), with `_new_chronology` as
 * the table name. It has no index. Every statement works on SQLite 3.9 (Android 7).
 *
 * `AppDatabase.build()` registers it through `addMigrations`; tests pass it to
 * `runMigrationsAndValidate` and to raw builders (see `TestDatabases`).
 */
object ChronologyServerScopeMigration : Migration(28, 29) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `_new_chronology` (`id` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, " +
            "`server` TEXT NOT NULL DEFAULT '', `parent_id` TEXT, `is_dir` INTEGER NOT NULL, `title` TEXT, " +
            "`album` TEXT, `artist` TEXT, `track` INTEGER, `year` INTEGER, `genre` TEXT, " +
            "`cover_art_id` TEXT, `size` INTEGER, `content_type` TEXT, `suffix` TEXT, " +
            "`transcoding_content_type` TEXT, `transcoded_suffix` TEXT, `duration` INTEGER, " +
            "`bitrate` INTEGER, `sampling_rate` INTEGER, `bit_depth` INTEGER, `path` TEXT, " +
            "`is_video` INTEGER NOT NULL, `user_rating` INTEGER, `average_rating` REAL, " +
            "`play_count` INTEGER, `disc_number` INTEGER, `created` INTEGER, `starred` INTEGER, " +
            "`album_id` TEXT, `artist_id` TEXT, `type` TEXT, `bookmark_position` INTEGER, " +
            "`original_width` INTEGER, `original_height` INTEGER, `album_artist` TEXT, `rg_track_gain` REAL, " +
            "`rg_album_gain` REAL, `rg_track_peak` REAL, `rg_album_peak` REAL, `rg_base_gain` REAL, " +
            "`rg_fallback_gain` REAL, PRIMARY KEY(`server`, `id`))",
        )
        db.execSQL(
            "INSERT INTO `_new_chronology` (" +
                "`id`, `timestamp`, `server`, `parent_id`, `is_dir`, `title`, `album`, `artist`, `track`, " +
                "`year`, `genre`, `cover_art_id`, `size`, `content_type`, `suffix`, `transcoding_content_type`, " +
                "`transcoded_suffix`, `duration`, `bitrate`, `sampling_rate`, `bit_depth`, `path`, `is_video`, " +
                "`user_rating`, `average_rating`, `play_count`, `disc_number`, `created`, `starred`, `album_id`, " +
                "`artist_id`, `type`, `bookmark_position`, `original_width`, `original_height`, `album_artist`, " +
                "`rg_track_gain`, `rg_album_gain`, `rg_track_peak`, `rg_album_peak`, `rg_base_gain`, " +
                "`rg_fallback_gain`" +
                ") SELECT " +
                "`id`, `timestamp`, IFNULL(`server`, ''), `parent_id`, `is_dir`, `title`, `album`, `artist`, " +
                "`track`, `year`, `genre`, `cover_art_id`, `size`, `content_type`, `suffix`, " +
                "`transcoding_content_type`, `transcoded_suffix`, `duration`, `bitrate`, `sampling_rate`, " +
                "`bit_depth`, `path`, `is_video`, `user_rating`, `average_rating`, `play_count`, `disc_number`, " +
                "`created`, `starred`, `album_id`, `artist_id`, `type`, `bookmark_position`, `original_width`, " +
                "`original_height`, `album_artist`, `rg_track_gain`, `rg_album_gain`, `rg_track_peak`, " +
                "`rg_album_peak`, `rg_base_gain`, `rg_fallback_gain`" +
                " FROM `chronology`",
        )
        db.execSQL("DROP TABLE `chronology`")
        db.execSQL("ALTER TABLE `_new_chronology` RENAME TO `chronology`")
    }
}
