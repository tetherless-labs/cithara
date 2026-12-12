package com.gesaracino.cithara.library.playlist

import android.util.Log
import androidx.room.RoomDatabase
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable

/**
 * Assigns the playlist rows that have no server yet to the first server that becomes active (D-8).
 *
 * v28 rebuilt `playlist`, `playlist_song` and `pinned_playlist` with a `server_id` key column. The
 * migration assigns the active server to the existing rows, but when the user was logged out during
 * the upgrade there is none, and the rows keep `server_id = ''`. Nothing reads or purges `''` rows,
 * so without this step the user's pins would stay invisible until the next full refresh recreated
 * the playlists (and dropped the pins of the rows that were never assigned).
 *
 * [assign] is idempotent (`WHERE server_id = ''`) and does nothing once no `''` row is left, so it
 * can run on every change of the active server. It moves the three tables in one transaction with
 * deferred foreign keys, because the child rows are updated after their parents. It uses plain
 * `UPDATE OR IGNORE` and `DELETE`, which work on SQLite 3.9 (Android 7).
 *
 * A row whose key already exists on the server (a refresh got there first) stays `''` after the
 * update, because the move would collide with the primary key. Such a row is redundant, so it is
 * deleted, children first. The server's own row always wins.
 */
class LegacyPlaylistAssigner(
    private val database: RoomDatabase,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    /**
     * Assigns every `''` row of the three playlist tables to [serverId].
     *
     * @return true when at least one `''` row existed (and was assigned or dropped), false when
     *   there was nothing to do
     */
    suspend fun assign(serverId: String): Boolean = withContext(dispatchers.io) {
        database.runInTransaction(
            Callable {
                val db = database.openHelper.writableDatabase
                if (!hasLegacyRows(db)) return@Callable false
                // The parent rows move before their songs, so the foreign key is checked at commit.
                db.execSQL("PRAGMA defer_foreign_keys = ON")
                for (table in TABLES) {
                    db.execSQL("UPDATE OR IGNORE $table SET server_id = ? WHERE server_id = ''", arrayOf<Any?>(serverId))
                }
                // What is left collided with a row of the server: drop it, songs before playlists.
                for (table in TABLES_CHILDREN_FIRST) {
                    db.execSQL("DELETE FROM $table WHERE server_id = ''")
                }
                Log.d(TAG, "assigned the legacy playlist rows to the active server")
                true
            },
        )
    }

    private fun hasLegacyRows(db: androidx.sqlite.db.SupportSQLiteDatabase): Boolean =
        TABLES.any { table ->
            db.query("SELECT 1 FROM $table WHERE server_id = '' LIMIT 1").use { it.moveToFirst() }
        }

    private companion object {
        const val TAG = "LegacyPlaylistAssigner"
        val TABLES = listOf("playlist", "playlist_song", "pinned_playlist")
        val TABLES_CHILDREN_FIRST = listOf("playlist_song", "pinned_playlist", "playlist")
    }
}
