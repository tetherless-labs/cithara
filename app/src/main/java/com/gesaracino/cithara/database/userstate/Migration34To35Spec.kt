package com.gesaracino.cithara.database.userstate

import androidx.room.DeleteColumn
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Spec of `@AutoMigration(from = 34, to = 35)`, the schema of the ratings and server-key plan.
 *
 * - Ratings now live in `user_item_state`, so `library_song.user_rating` and
 *   `library_album.user_rating` are dropped.
 * - The old outbox rows of kind `rating` and `rating-confirmed` hold a payload the new code cannot
 *   read, so [onPostMigrate] deletes them.
 *
 * - `lyrics_cache` and `queue` gain `server_id` (default `''`) in their primary key. Rows of 34 end up
 *   under `''`, which no server owns, so they are never shown or purged; they are not carried over.
 *
 * - `download` gains `server_id` (default `''`) in its primary key the same way: a row of 34 ends up under
 *   `''`, which no server owns, so it is never shown (and Media3's entries with a bare song id are not
 *   migrated or shown either).
 *
 * No data is carried over from 34. Later tasks of the plan add their changes here.
 */
@DeleteColumn(tableName = "library_song", columnName = "user_rating")
@DeleteColumn(tableName = "library_album", columnName = "user_rating")
class Migration34To35Spec : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        db.execSQL("DELETE FROM outbox_entry WHERE kind IN ('rating', 'rating-confirmed')")
    }
}
