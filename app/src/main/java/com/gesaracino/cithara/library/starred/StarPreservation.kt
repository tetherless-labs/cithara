package com.gesaracino.cithara.library.starred

import com.gesaracino.cithara.model.Favorite

/** The stored `starred` of a cached row. */
data class StoredStar(val id: String, val starred: Long?)

/**
 * REM-005 / OBR-003: the album-list, album-catalogue and artist-index passes keep the `starred` value that is
 * already stored. Likes are owned by the starred pass and by the album and artist page refreshes, which also apply
 * the queued likes again. The trade-off: a favourite changed on another client shows with the next starred pass
 * or page refresh, not with one of these three passes.
 *
 * Returns, for the ids of [ids] that need it, the value to write instead of the server's:
 * - a row that is already stored keeps its stored value (which already includes any queued like);
 * - a row that is NOT stored yet takes the server's value, unless a like is queued for it: then the newest queued
 *   intent decides (starred at its timestamp, or not starred). The queued row is the person's latest decision
 *   and must not be hidden by a server answer that predates its delivery.
 * Every other id is absent from the result: its new row gets the server's value.
 */
suspend fun keptStars(
    ids: List<String>,
    stored: suspend (List<String>) -> List<StoredStar>,
    queued: suspend (List<String>) -> List<Favorite>,
    itemId: (Favorite) -> String?,
): Map<String, Long?> {
    val result = HashMap<String, Long?>()
    for (chunk in ids.distinct().chunked(CHUNK)) {
        val have = stored(chunk)
        have.forEach { result[it.id] = it.starred }
        val missing = chunk.filter { it !in result }
        if (missing.isEmpty()) continue
        // Oldest first: the newest queued row of an item wins.
        queued(missing).forEach { row -> itemId(row)?.let { result[it] = if (row.toStar) row.timestamp else null } }
    }
    return result
}

private const val CHUNK = 500
