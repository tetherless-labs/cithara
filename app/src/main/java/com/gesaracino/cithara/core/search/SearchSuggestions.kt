package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.SearchResult3
import java.text.Normalizer
import java.util.Locale

/** What a search suggestion opens. The declaration order is the order of the list. */
enum class SuggestionType { ARTIST, ALBUM, SONG, PLAYLIST }

/** The words of the subtitle of a suggestion, from resources in the app and from a fake in tests. */
interface SuggestionLabels {
    fun artist(): String
    fun album(artist: String?): String
    fun song(artist: String?): String
    fun playlist(songCount: Int): String
}

/**
 * One typed row of the search suggestions.
 *
 * @property detail the artist of an album or a song, null for the other types
 * @property songCount the number of songs of a playlist, 0 for the other types
 * @property payload the model the row stands for: [ArtistID3], [AlbumID3], [Child] or [Playlist]
 */
data class SearchSuggestion(
    val type: SuggestionType,
    val id: String,
    val title: String,
    val detail: String?,
    val songCount: Int,
    val coverArtId: String?,
    val payload: Any,
) {
    fun subtitle(labels: SuggestionLabels): String = when (type) {
        SuggestionType.ARTIST -> labels.artist()
        SuggestionType.ALBUM -> labels.album(detail)
        SuggestionType.SONG -> labels.song(detail)
        SuggestionType.PLAYLIST -> labels.playlist(songCount)
    }
}

/** What the suggestion list of the search view shows. */
sealed class SuggestionState {
    /** The field is empty: the recent searches. */
    object Recent : SuggestionState()

    /** One character typed. */
    object TooShort : SuggestionState()

    /** A request is waiting for the pause in typing or for the server. */
    data class Searching(val query: String) : SuggestionState()

    data class Results(val query: String, val items: List<SearchSuggestion>) : SuggestionState()

    data class NoResults(val query: String) : SuggestionState()

    /** The request failed. */
    object Error : SuggestionState()

    /** Offline: no request; [items] are the saved playlists that match, which are local. */
    data class Offline(val items: List<SearchSuggestion>) : SuggestionState()
}

/** Builds the typed suggestions from a `search3` answer and the playlists of the user. */
object SearchSuggestionMapper {
    const val MAX_PER_TYPE = 5
    const val MAX_PLAYLISTS = 3
    const val MAX_TOTAL = 12

    /** The saved playlists whose name matches [query], at most [MAX_PLAYLISTS]: what offline can answer. */
    @JvmStatic
    fun playlistRows(playlists: List<Playlist>, query: String): List<SearchSuggestion> =
        PlaylistMatcher.match(playlists, query, MAX_PLAYLISTS).map { playlist ->
            SearchSuggestion(
                SuggestionType.PLAYLIST, playlist.id, playlist.name.orEmpty(), null,
                playlist.songCount, playlist.coverArtId, playlist,
            )
        }

    /**
     * Artists, albums, songs, then playlists. Each type has its cap ([MAX_PER_TYPE], [MAX_PLAYLISTS])
     * and the whole list has [MAX_TOTAL]: when the caps add up to more, the biggest group gives up a
     * row at a time (the later type first on a tie), so no type is left without rows.
     */
    @JvmStatic
    fun map(result: SearchResult3?, playlists: List<Playlist>, query: String): List<SearchSuggestion> {
        val artists = result?.artists.orEmpty().mapNotNull { artist ->
            val id = artist.id
            val name = artist.name
            if (id.isNullOrBlank() || name.isNullOrBlank()) null
            else SearchSuggestion(SuggestionType.ARTIST, id, name, null, 0, artist.coverArtId, artist)
        }
        val albums = result?.albums.orEmpty().mapNotNull { album ->
            val id = album.id
            val name = album.name
            if (id.isNullOrBlank() || name.isNullOrBlank()) null
            else SearchSuggestion(SuggestionType.ALBUM, id, name, album.artist, 0, album.coverArtId, album)
        }
        val songs = result?.songs.orEmpty().mapNotNull { song ->
            val title = song.title
            if (song.id.isBlank() || title.isNullOrBlank()) null
            else SearchSuggestion(SuggestionType.SONG, song.id, title, song.artist, 0, song.coverArtId, song)
        }
        val playlistRows = playlistRows(playlists, query)

        val groups = listOf(artists, albums, songs, playlistRows)
        val quotas = intArrayOf(
            minOf(artists.size, MAX_PER_TYPE),
            minOf(albums.size, MAX_PER_TYPE),
            minOf(songs.size, MAX_PER_TYPE),
            minOf(playlistRows.size, MAX_PLAYLISTS),
        )
        while (quotas.sum() > MAX_TOTAL) {
            var biggest = 0
            for (i in quotas.indices) if (quotas[i] >= quotas[biggest]) biggest = i
            quotas[biggest]--
        }
        return groups.flatMapIndexed { index, group -> group.take(quotas[index]) }
    }
}

/** Matches the playlists of the user by name: case and accents are ignored, "contains". */
object PlaylistMatcher {
    private val marks = Regex("\\p{Mn}+")

    /** The text a name or a query is compared as: no accents, lower case, no outer spaces. */
    @JvmStatic
    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase(Locale.ROOT).trim()

    /** At most [max] playlists whose name contains [query]; the names that start with it come first. */
    @JvmStatic
    fun match(playlists: List<Playlist>, query: String, max: Int): List<Playlist> {
        val wanted = normalize(query)
        if (wanted.isEmpty()) return emptyList()
        val named = playlists.mapNotNull { playlist ->
            val name = playlist.name
            if (name.isNullOrBlank()) null else playlist to normalize(name)
        }.filter { (_, name) -> name.contains(wanted) }
        return named
            .sortedWith(compareBy({ !it.second.startsWith(wanted) }, { it.second }))
            .map { it.first }
            .take(max)
    }
}
