package com.gesaracino.cithara.repository

import androidx.media3.common.MediaItem
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Constants

/**
 * The rows of one server's saved queue. A song can be in a queue more than once: a row is one occurrence of it, and
 * carries its own "played last" time and position. The song to come back to is the row played last.
 */
internal object SavedQueueRows {
    /** The row of [id] that [index] names: that row if it holds the song, else the one of that song played last. -1: none. */
    @JvmStatic
    fun occurrence(rows: List<Queue>, id: String?, index: Int): Int =
        if (rows.getOrNull(index)?.id == id) index
        else rows.indices.filter { rows[it].id == id }.maxByOrNull { rows[it].lastPlay } ?: -1

    /** The row to come back to, or null when no row was played. */
    private fun current(rows: List<Queue>): Int? = rows.indices.filter { rows[it].lastPlay > 0 }.maxByOrNull { rows[it].lastPlay }

    /**
     * [rows] after the list [shown] became [after]. Each entry keeps the times of the row it was: the very entry of
     * [shown] where the rows hold the shown songs, else the next row of the same song. When the row to come back to is
     * gone, the next one that stays takes its place from the start, or else the last one before it.
     */
    @JvmStatic
    fun edited(rows: List<Queue>, shown: List<Child>, after: List<Child>, now: Long, server: String): List<Queue> {
        val taken = BooleanArray(rows.size)
        val from = IntArray(after.size) { -1 }
        fun take(entry: Int, row: Int?) {
            if (row == null) return
            from[entry] = row
            taken[row] = true
        }
        if (rows.map { it.id } == shown.map { it.id }) {
            after.forEachIndexed { i, song -> take(i, rows.indices.firstOrNull { !taken[it] && shown[it] === song }) }
        }
        after.forEachIndexed { i, song ->
            if (from[i] < 0) take(i, rows.indices.firstOrNull { !taken[it] && rows[it].id == song.id })
        }
        val result = after.mapIndexed { i, song ->
            Queue(song).also { row ->
                row.trackOrder = i
                row.serverId = server
                rows.getOrNull(from[i])?.let {
                    row.lastPlay = it.lastPlay
                    row.playingChanged = it.playingChanged
                    row.streamId = it.streamId
                }
            }
        }
        val current = current(rows)
        if (current != null && !taken[current]) {
            val next = result.indices.filter { from[it] > current }.minByOrNull { from[it] }
                ?: result.indices.filter { from[it] >= 0 }.maxByOrNull { from[it] }
            next?.let {
                result[it].lastPlay = now
                result[it].playingChanged = 0
            }
        }
        return result
    }

    /** What the server is told after an edit: the songs, the one to come back to and its position. Null when empty. */
    @JvmStatic
    fun snapshot(rows: List<Queue>): QueueSnapshot? {
        if (rows.isEmpty()) return null
        val current = current(rows)
        val row = rows[current ?: 0]
        return snapshot(rows, row.id, current ?: 0, if (current == null) 0 else row.playingChanged.coerceAtLeast(0))
    }

    /** [rows] as sent with [current], which stands at [at] in them (-1: not in them), at [position]. */
    @JvmStatic
    fun snapshot(rows: List<Queue>, current: String, at: Int, position: Long): QueueSnapshot =
        QueueSnapshot(
            ArrayList(QueueRepository.windowAt(rows.map { it.id }, at, QueueRepository.MAX_SAVED_ENTRIES)),
            current,
            position,
        )

    /** Where the occurrence of [last] stands in [items], which can lack songs of [rows] that cannot be played. -1: not there. */
    @JvmStatic
    fun indexOfSaved(items: List<MediaItem>, rows: List<Child>, last: Queue): Int {
        val earlier = rows.count { it is Queue && it.id == last.id && it.trackOrder < last.trackOrder }
        val found = items.indices.filter { items[it].mediaId == last.id }
        return found.getOrNull(earlier) ?: found.firstOrNull() ?: -1
    }

    /**
     * Whether an item taken from a player goes into the saved queue: one of the app's own (it says its type), and not a
     * radio station. One without a type is another sender's, or one that could not be verified for the account in use.
     */
    @JvmStatic
    fun isSavable(item: MediaItem): Boolean {
        val type = item.mediaMetadata.extras?.getString("type")
        return type != null && type != Constants.MEDIA_TYPE_RADIO
    }
}
