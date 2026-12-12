package com.gesaracino.cithara.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One play of a song on a server: the row Home's "Your top songs" counts (TOP-2).
 *
 * `chronology` keeps one row per song and server (the details of the song and its latest play), so it
 * cannot say how many times a song was played. Every play Cithara saves adds a row here, in the same
 * transaction as the `chronology` row (`ChronologyDao.savePlay`), and the top list counts the rows of
 * the window. [songId] names the song of the `chronology` row with the same [server] and `id`.
 *
 * Only the last 400 days of a server are kept (`ChronologyDao.savePlay` deletes older ones), since the
 * longest window of the list is 365 days. The server's purge deletes the server's rows (no foreign key).
 */
@Keep
@Entity(
    tableName = "chronology_play",
    indices = [Index(value = ["server", "timestamp"])],
)
data class ChronologyPlay(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "play_id")
    val playId: Long = 0,

    /** The server the play was made on (the active server at that moment). */
    @ColumnInfo(name = "server")
    val server: String,

    /** The id of the song, as in `chronology.id`. */
    @ColumnInfo(name = "song_id")
    val songId: String,

    /** When the song was played, in milliseconds since 1970. */
    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
) {
    companion object {
        /** How long the plays of a server are kept: a little more than the longest window of the list (365 days). */
        const val KEEP_DAYS = 400L
    }
}
