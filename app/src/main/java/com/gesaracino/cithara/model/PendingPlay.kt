package com.gesaracino.cithara.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Legacy queued-play format. Rows migrate as uncertain events before any new delivery. */
@Keep
@Entity(
    tableName = "pending_play",
    indices = [Index(value = ["server_id", "played_at"])],
)
data class PendingPlay(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** The server the play was made on (the active server at that moment). */
    @ColumnInfo(name = "server_id")
    val serverId: String,

    /** The media file id the play is about: what `scrobble` sends as `id`. */
    @ColumnInfo(name = "song_id")
    val songId: String,

    /** When the song was played, in milliseconds since 1970: what `scrobble` sends as `time`. */
    @ColumnInfo(name = "played_at")
    val playedAt: Long,

    /** How many times the server answered with a failure that counts against the row. Persisted, so a restart keeps it. */
    @ColumnInfo(name = "attempts", defaultValue = "0")
    val attempts: Int = 0,

    /**
     * Not before this moment, in milliseconds since 1970 (wall clock): a pass skips the row, without
     * sending or counting it, while it is later than now. 0 means due now. Set after every counted
     * the old processor's delay; retained during migration for later reconciliation. Persisted, so a restart keeps the wait.
     */
    @ColumnInfo(name = "next_attempt_at", defaultValue = "0")
    val nextAttemptAt: Long = 0,
) {
    companion object {
        /** The most rows kept for one server: past it the oldest plays of that server are dropped. */
        const val MAX_PER_SERVER = 1000
    }
}
