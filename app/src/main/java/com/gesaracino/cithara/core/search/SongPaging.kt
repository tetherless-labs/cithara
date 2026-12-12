package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.Child

/** Collects every song of a query by asking for pages one after the other. */
object SongPaging {
    /** Songs per request when "Play all" collects every match. */
    const val PAGE_SIZE = 1000

    /**
     * Calls [page] with growing offsets and joins the answers in order. It stops after a page with
     * fewer than [pageSize] songs (that was the last one), after an empty page, and after a failed
     * one (a null answer): the songs collected so far are kept.
     *
     * @param page the songs at `offset`, at most `limit`, or null when the request failed
     */
    suspend fun fetchAll(
        pageSize: Int = PAGE_SIZE,
        page: suspend (offset: Int, limit: Int) -> List<Child>?,
    ): List<Child> {
        val all = ArrayList<Child>()
        var offset = 0
        while (true) {
            val songs = page(offset, pageSize) ?: break
            if (songs.isEmpty()) break
            all += songs
            offset += songs.size
            if (songs.size < pageSize) break
        }
        return all
    }
}
