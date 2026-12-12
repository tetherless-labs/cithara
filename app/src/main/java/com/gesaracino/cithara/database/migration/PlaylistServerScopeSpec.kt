package com.gesaracino.cithara.database.migration

import androidx.room.ProvidedAutoMigrationSpec
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Post-migration hook of `@AutoMigration(from = 27, to = 28)` (P5-T3, D-7).
 *
 * Room rebuilds `playlist`, `pinned_playlist` and `playlist_song` with a `server_id` key column
 * (`''` for the existing rows). This hook then:
 * 1. remaps `synced_playlist.serverId` from the server URL it held to the `server.id` (matching
 *    `address` or `local_address`, ignoring a trailing `/`; the active server first, then the
 *    newest entry; `UPDATE OR IGNORE`, so a duplicate key falls through), and deletes the flags
 *    that match no server
 * 2. when an active server id is known, assigns it to the `''` rows of the three tables, with
 *    deferred foreign keys. Without one the rows stay `''` until `LegacyPlaylistAssigner` assigns
 *    them (D-8).
 *
 * It is a [ProvidedAutoMigrationSpec]: `AppDatabase.build()` has to pass an instance, or Room
 * fails at runtime. Every statement works on SQLite 3.9 (Android 7).
 *
 * @param activeServerId the active server id, read when the migration runs
 */
@ProvidedAutoMigrationSpec
class PlaylistServerScopeSpec(private val activeServerId: () -> String?) : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        val active = activeServerId()
        val match = "rtrim(s.address,'/') = rtrim(synced_playlist.serverId,'/') " +
            "OR rtrim(IFNULL(s.local_address,''),'/') = rtrim(synced_playlist.serverId,'/')"
        db.execSQL(
            "UPDATE OR IGNORE synced_playlist SET serverId = (SELECT s.id FROM server s WHERE $match " +
                "ORDER BY (s.id = ?) DESC, s.timestamp DESC LIMIT 1) " +
                "WHERE EXISTS (SELECT 1 FROM server s WHERE $match)",
            arrayOf<Any?>(active ?: "")
        )
        db.execSQL("DELETE FROM synced_playlist WHERE serverId NOT IN (SELECT id FROM server)")
        if (active != null) {
            db.execSQL("PRAGMA defer_foreign_keys = ON")
            db.execSQL("UPDATE playlist SET server_id = ? WHERE server_id = ''", arrayOf<Any?>(active))
            db.execSQL("UPDATE playlist_song SET server_id = ? WHERE server_id = ''", arrayOf<Any?>(active))
            db.execSQL("UPDATE pinned_playlist SET server_id = ? WHERE server_id = ''", arrayOf<Any?>(active))
        }
    }
}
