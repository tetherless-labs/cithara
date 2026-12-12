package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.SearchResult3

/** The chips of the results page. The declaration order is the order of the chips. */
enum class SearchFilter { ALL, SONGS, ALBUMS, ARTISTS, PLAYLISTS }

/** The answer for one query: what the server found plus the saved playlists whose name matches. */
data class SearchResults(
    val query: String,
    val artists: List<ArtistID3>,
    val albums: List<AlbumID3>,
    val songs: List<Child>,
    val playlists: List<Playlist>,
    /** True when the phone answered offline: the page says "Showing what's saved on this phone". */
    val savedOnly: Boolean = false,
) {
    fun isEmpty(): Boolean = artists.isEmpty() && albums.isEmpty() && songs.isEmpty() && playlists.isEmpty()

    companion object {
        /** The most playlists a results page lists (a name match, so rarely more than a few). */
        const val MAX_PLAYLISTS = 50

        @JvmStatic
        fun of(query: String, result: SearchResult3?, savedPlaylists: List<Playlist>): SearchResults = SearchResults(
            query,
            result?.artists.orEmpty().filterNotNull(),
            result?.albums.orEmpty().filterNotNull(),
            result?.songs.orEmpty().filterNotNull(),
            PlaylistMatcher.match(savedPlaylists, query, MAX_PLAYLISTS),
        )

        /** The offline answer: what is saved on the phone, plus the saved playlists whose name matches. */
        @JvmStatic
        fun saved(query: String, matches: SavedMatches, savedPlaylists: List<Playlist>): SearchResults = SearchResults(
            query,
            matches.artists,
            matches.albums,
            matches.songs,
            PlaylistMatcher.match(savedPlaylists, query, MAX_PLAYLISTS),
            savedOnly = true,
        )
    }
}

/** What the results page shows now. */
sealed class ResultsState {
    /** No search yet, or the query was cleared: the empty page with the recent searches. */
    object Idle : ResultsState()

    data class Loading(val query: String) : ResultsState()

    data class Loaded(val results: SearchResults) : ResultsState()

    /** Offline and nothing saved on the phone matches: no request was sent. */
    data class Offline(val query: String) : ResultsState()

    /** Online, but the server did not answer or answered with an error; the saved playlists that match are still shown. */
    data class Failed(val query: String, val playlists: List<Playlist>) : ResultsState()
}

/** What each chip of the results page shows, and the top result of "All". */
object SearchResultsLayout {
    const val ALL_ARTISTS = 3
    const val ALL_ALBUMS = 3
    const val ALL_SONGS = 5
    const val ALL_PLAYLISTS = 3

    /**
     * The number "Play all" can name: the songs found, or null when the request hit its [cap] of
     * songs, since there may be more than were returned.
     */
    @JvmStatic
    fun playAllCount(results: SearchResults, cap: Int): Int? =
        if (results.songs.size >= cap) null else results.songs.size

    /** "All" first, then the types that have results; none when there is nothing to filter. */
    @JvmStatic
    fun filters(results: SearchResults): List<SearchFilter> {
        if (results.isEmpty()) return emptyList()
        val filters = mutableListOf(SearchFilter.ALL)
        if (results.songs.isNotEmpty()) filters += SearchFilter.SONGS
        if (results.albums.isNotEmpty()) filters += SearchFilter.ALBUMS
        if (results.artists.isNotEmpty()) filters += SearchFilter.ARTISTS
        if (results.playlists.isNotEmpty()) filters += SearchFilter.PLAYLISTS
        return filters
    }

    /** The chip to show: [wanted] if it still has results, else "All". */
    @JvmStatic
    fun effectiveFilter(results: SearchResults, wanted: SearchFilter): SearchFilter =
        if (wanted in filters(results)) wanted else SearchFilter.ALL

    @JvmStatic
    fun artists(results: SearchResults, filter: SearchFilter): List<ArtistID3> = when (filter) {
        SearchFilter.ALL -> results.artists.take(ALL_ARTISTS)
        SearchFilter.ARTISTS -> results.artists
        else -> emptyList()
    }

    @JvmStatic
    fun albums(results: SearchResults, filter: SearchFilter): List<AlbumID3> = when (filter) {
        SearchFilter.ALL -> results.albums.take(ALL_ALBUMS)
        SearchFilter.ALBUMS -> results.albums
        else -> emptyList()
    }

    @JvmStatic
    fun songs(results: SearchResults, filter: SearchFilter): List<Child> = when (filter) {
        SearchFilter.ALL -> results.songs.take(ALL_SONGS)
        SearchFilter.SONGS -> results.songs
        else -> emptyList()
    }

    @JvmStatic
    fun playlists(results: SearchResults, filter: SearchFilter): List<Playlist> = when (filter) {
        SearchFilter.ALL -> results.playlists.take(ALL_PLAYLISTS)
        SearchFilter.PLAYLISTS -> results.playlists
        else -> emptyList()
    }

    /** Whether the section of [type] in "All" leaves out results, so its "See all" link shows. */
    @JvmStatic
    fun hasMore(results: SearchResults, type: SuggestionType): Boolean = when (type) {
        SuggestionType.ARTIST -> results.artists.size > ALL_ARTISTS
        SuggestionType.ALBUM -> results.albums.size > ALL_ALBUMS
        SuggestionType.SONG -> results.songs.size > ALL_SONGS
        SuggestionType.PLAYLIST -> results.playlists.size > ALL_PLAYLISTS
    }

    /** The chip a "See all" link of [type] selects. */
    @JvmStatic
    fun filterOf(type: SuggestionType): SearchFilter = when (type) {
        SuggestionType.ARTIST -> SearchFilter.ARTISTS
        SuggestionType.ALBUM -> SearchFilter.ALBUMS
        SuggestionType.SONG -> SearchFilter.SONGS
        SuggestionType.PLAYLIST -> SearchFilter.PLAYLISTS
    }

    /**
     * The best match, shown first in "All": the first artist whose name equals the query (case and
     * accents ignored), else the first album whose name equals it, else the first artist, album or
     * song returned, in that order. Playlists are never the top result.
     */
    @JvmStatic
    fun topResult(results: SearchResults): SearchSuggestion? {
        val wanted = PlaylistMatcher.normalize(results.query)
        val artists = results.artists.mapNotNull(::artistRow)
        val albums = results.albums.mapNotNull(::albumRow)
        val songs = results.songs.mapNotNull(::songRow)
        return artists.firstOrNull { PlaylistMatcher.normalize(it.title) == wanted }
            ?: albums.firstOrNull { PlaylistMatcher.normalize(it.title) == wanted }
            ?: artists.firstOrNull()
            ?: albums.firstOrNull()
            ?: songs.firstOrNull()
    }

    private fun artistRow(artist: ArtistID3): SearchSuggestion? {
        val id = artist.id
        val name = artist.name
        return if (id.isNullOrBlank() || name.isNullOrBlank()) null
        else SearchSuggestion(SuggestionType.ARTIST, id, name, null, 0, artist.coverArtId, artist)
    }

    private fun albumRow(album: AlbumID3): SearchSuggestion? {
        val id = album.id
        val name = album.name
        return if (id.isNullOrBlank() || name.isNullOrBlank()) null
        else SearchSuggestion(SuggestionType.ALBUM, id, name, album.artist, 0, album.coverArtId, album)
    }

    private fun songRow(song: Child): SearchSuggestion? {
        val title = song.title
        return if (song.id.isBlank() || title.isNullOrBlank()) null
        else SearchSuggestion(SuggestionType.SONG, song.id, title, song.artist, 0, song.coverArtId, song)
    }
}
