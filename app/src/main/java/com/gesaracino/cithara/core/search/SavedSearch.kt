package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child

/** What the phone holds that matches a query: the offline answer of Search (OUX-3.01). */
data class SavedMatches(
    val artists: List<ArtistID3> = emptyList(),
    val albums: List<AlbumID3> = emptyList(),
    val songs: List<Child> = emptyList(),
) {
    companion object {
        val EMPTY = SavedMatches()
    }
}

/** The pieces of the offline search that do not need a database. */
object SavedSearch {
    /** The most rows of each type the results page reads offline. */
    const val RESULT_LIMIT = 50

    /** The SQL escape character used by the `searchByName` and `searchCompletedSync` queries. */
    const val ESCAPE = '\\'

    /**
     * A `LIKE` pattern for "contains [query]": `%`, `_` and the escape character in the text are
     * escaped, so they match themselves. Pair it with `ESCAPE '\'`. SQLite's LIKE ignores the case
     * of ASCII letters.
     */
    @JvmStatic
    fun likePattern(query: String): String {
        val text = query.trim()
        val out = StringBuilder(text.length + 2).append('%')
        for (c in text) {
            if (c == '%' || c == '_' || c == ESCAPE) out.append(ESCAPE)
            out.append(c)
        }
        return out.append('%').toString()
    }
}
