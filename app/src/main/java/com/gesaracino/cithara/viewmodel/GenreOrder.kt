package com.gesaracino.cithara.viewmodel

import com.gesaracino.cithara.subsonic.models.Genre

/** The order the Genres screen and the genre filter list the saved genres in. */
internal object GenreOrder {
    /**
     * A copy of [genres] sorted by name, as the strings compare (a name with no text first). The
     * saved list is in the server's order and is shared, so it is never sorted in place.
     */
    @JvmStatic
    fun byName(genres: List<Genre>?): List<Genre> = genres.orEmpty().sortedBy { it.genre.orEmpty() }
}
