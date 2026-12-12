package com.gesaracino.cithara.service

/**
 * OUX-3.03: where a queue started offline begins. The queue keeps every song (the unavailable ones stay, dimmed, and
 * come back with the connection); only the start moves, to a song that can play with no server.
 *
 * The rule, offline only:
 * - the chosen index is kept when that song can play offline;
 * - otherwise the first playable song after it, then the first playable song from the top of the list;
 * - when no song can play, the chosen index is kept (the player then reports the failure, as before).
 *
 * Online, and for a chosen index outside the list, nothing changes.
 */
object QueueStartIndex {
    @JvmStatic
    fun choose(offline: Boolean, chosen: Int, ids: List<String>, playable: Set<String>): Int {
        if (!offline || chosen !in ids.indices || playable.isEmpty()) return chosen
        if (ids[chosen] in playable) return chosen
        for (index in chosen + 1 until ids.size) if (ids[index] in playable) return index
        for (index in 0 until chosen) if (ids[index] in playable) return index
        return chosen
    }
}
