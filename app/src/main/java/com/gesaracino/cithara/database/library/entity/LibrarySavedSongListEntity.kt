package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * A list of songs that no sync owns, saved as the screen showed it: the last random pick of Home's
 * Discovery section (`list_key = discovery|<music folder scope>`). The primary key is
 * `(server_id, list_key)`; there is no foreign key to the `server` table, and the server's purge
 * deletes the rows (`LibraryMaintenanceDao.purgeServer`).
 *
 * The songs are one JSON array, in order, written by `SavedSongListStore` (`LibraryJson`), which
 * reads a value that cannot be parsed as "nothing saved". The JSON holds the server's answer, never
 * a request URL. [savedAt] is the epoch millis of the save: the screen asks for a new list only
 * when this one is old. An answer with no songs is saved as `[]`.
 */
@Entity(tableName = "library_saved_song_list", primaryKeys = ["server_id", "list_key"])
data class LibrarySavedSongListEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "list_key") val listKey: String,
    @ColumnInfo(name = "songs_json") val songsJson: String,
    @ColumnInfo(name = "saved_at") val savedAt: Long,
)
