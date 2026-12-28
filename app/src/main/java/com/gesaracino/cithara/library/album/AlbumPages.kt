package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.subsonic.models.AlbumID3

/**
 * The page rule of `getAlbumList2` for a read of the whole list, shared by the saved catalogue and
 * the network-only list. `size` is only the most a server is asked to return: nothing documented
 * says that a shorter page is the last one, and a server may cap it.
 *
 * - The pass ends only at an empty page, which the caller sees and does not give here.
 * - The next page starts at [offset]: the number of entries received so far, entries without an id
 *   included.
 * - A page that brings no id not seen before is no progress: the pass must fail. This also ends a
 *   pass against a server that ignores `offset`.
 * - A page that repeats an id of an earlier page and brings new ones too sets [overlapped]: the
 *   list changed, or its order is not stable, while it was read, so an album may have been missed.
 */
internal class AlbumPages {
    private val seen = HashSet<String>()

    var offset = 0
        private set

    var overlapped = false
        private set

    /**
     * Takes the next non-empty [page]. Returns its albums not seen before, each once, in server
     * order; or null when there is none.
     */
    fun accept(page: List<AlbumID3>): List<AlbumID3>? {
        val albums = page.filter { !it.id.isNullOrBlank() }.distinctBy { it.id }
        val new = albums.filter { seen.add(it.id!!) }
        if (new.isEmpty()) return null
        if (new.size < albums.size) overlapped = true
        offset += page.size
        return new
    }
}
