package com.gesaracino.cithara.service

import android.provider.MediaStore
import androidx.media3.common.MediaItem
import com.gesaracino.cithara.core.search.PlaylistMatcher
import com.gesaracino.cithara.util.ConstantsAA

sealed interface VoiceRoute {
    data class Artist(val artistId: String) : VoiceRoute
    data class Album(val albumId: String) : VoiceRoute
    data class Playlist(val playlistId: String) : VoiceRoute
    data class Genre(val genre: String) : VoiceRoute
    data class Songs(val songs: List<MediaItem>) : VoiceRoute
}

/**
 * What the platform says the spoken name is ("play the playlist X"): [PLAYLIST] and [GENRE] are
 * looked up by name only; everything else, a missing focus included, goes by the search results.
 */
enum class VoiceFocus {
    PLAYLIST,
    GENRE,
    SONG,
    ARTIST,
    ALBUM,
    OTHER;

    companion object {
        /** From the value of [MediaStore.EXTRA_MEDIA_FOCUS]. */
        @JvmStatic
        fun of(mediaFocus: String?): VoiceFocus = when (mediaFocus) {
            MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE -> PLAYLIST
            MediaStore.Audio.Genres.ENTRY_CONTENT_TYPE -> GENRE
            MediaStore.Audio.Media.ENTRY_CONTENT_TYPE -> SONG
            MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE -> ARTIST
            MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE -> ALBUM
            else -> OTHER
        }
    }
}

/**
 * What the platform's structured fields ask for, as opposed to the spoken phrase: a song by title
 * (and maybe artist), an album by name (and maybe artist), or an artist by name.
 */
sealed interface StructuredVoiceRequest {
    /** The name to search for. */
    val searchTerm: String

    data class Song(val title: String, val artist: String? = null) : StructuredVoiceRequest {
        override val searchTerm get() = title
    }

    data class Album(val album: String, val artist: String? = null) : StructuredVoiceRequest {
        override val searchTerm get() = album
    }

    data class Artist(val artist: String) : StructuredVoiceRequest {
        override val searchTerm get() = artist
    }
}

object VoiceQueryRouter {

    /**
     * Picks what to play for a voice query from its search results: an exact artist match, an
     * exact album match, an exact playlist name, an exact genre name, then the playable songs.
     * With none of those and no playable songs the query is assumed to be a near miss (misheard
     * name) and the closest artist or album result is used, otherwise the Assistant announces
     * playback but nothing plays.
     *
     * [playlists] and [genres] are the browse items of those lists (id after [ConstantsAA.PLAYLIST_ID]
     * and [ConstantsAA.GENRES_ID], name as title); they are only needed when [needsLists] says so.
     * Playlist and genre names are compared ignoring case and accents.
     */
    @JvmStatic
    fun route(
        query: String,
        matches: List<MediaItem>,
        playlists: List<MediaItem> = emptyList(),
        genres: List<MediaItem> = emptyList()
    ): VoiceRoute {
        firstId(matches, ConstantsAA.ARTIST_ID, query)?.let { return VoiceRoute.Artist(it) }
        firstId(matches, ConstantsAA.ALBUM_ID, query)?.let { return VoiceRoute.Album(it) }

        val wanted = PlaylistMatcher.normalize(query)
        if (wanted.isNotEmpty()) {
            playlists.firstOrNull { nameOf(it) == wanted }
                ?.let { return VoiceRoute.Playlist(it.mediaId.removePrefix(ConstantsAA.PLAYLIST_ID)) }
            genres.firstOrNull { nameOf(it) == wanted }
                ?.let { return VoiceRoute.Genre(it.mediaId.removePrefix(ConstantsAA.GENRES_ID)) }
        }

        val playableSongs = matches.filter { it.mediaMetadata.isPlayable == true }
        if (playableSongs.isNotEmpty()) return VoiceRoute.Songs(playableSongs)

        firstId(matches, ConstantsAA.ARTIST_ID, null)?.let { return VoiceRoute.Artist(it) }
        firstId(matches, ConstantsAA.ALBUM_ID, null)?.let { return VoiceRoute.Album(it) }
        return VoiceRoute.Songs(emptyList())
    }

    /**
     * Whether [route] needs the playlists and the genres: only when no artist or album matches the
     * query exactly, which is the common case of a spoken artist or album name that is not asked for.
     */
    @JvmStatic
    fun needsLists(query: String, matches: List<MediaItem>): Boolean =
        firstId(matches, ConstantsAA.ARTIST_ID, query) == null &&
                firstId(matches, ConstantsAA.ALBUM_ID, query) == null

    /**
     * What to play when the platform said the name is a [VoiceFocus.PLAYLIST] or a
     * [VoiceFocus.GENRE], from that list's browse [items]: the item named [name] (ignoring case and
     * accents), otherwise the first whose name contains it or is contained in it. Empty songs when
     * none does, and for any other focus.
     */
    @JvmStatic
    fun routeFocused(focus: VoiceFocus, name: String, items: List<MediaItem>): VoiceRoute {
        val item = when (focus) {
            VoiceFocus.PLAYLIST, VoiceFocus.GENRE -> bestNamed(name, items)
            else -> null
        } ?: return VoiceRoute.Songs(emptyList())
        return when (focus) {
            VoiceFocus.PLAYLIST -> VoiceRoute.Playlist(item.mediaId.removePrefix(ConstantsAA.PLAYLIST_ID))
            else -> VoiceRoute.Genre(item.mediaId.removePrefix(ConstantsAA.GENRES_ID))
        }
    }

    /**
     * What the structured fields of a voice request ask for, or null when they ask for nothing
     * (the spoken phrase alone then decides). The [focus] says which of title, album and artist
     * counts when it names one of those and its field is present; otherwise it is inferred from the
     * fields: a title is a song, an album without a title is an album, an artist alone is an artist.
     * [PLAYLIST] and [GENRE] are looked up by name elsewhere, they are not structured here.
     */
    @JvmStatic
    fun structuredRequest(focus: VoiceFocus, title: String?, artist: String?, album: String?): StructuredVoiceRequest? {
        val song = title.clean()
        val albumName = album.clean()
        val artistName = artist.clean()
        if (focus == VoiceFocus.PLAYLIST || focus == VoiceFocus.GENRE) return null
        return when {
            focus == VoiceFocus.SONG && song != null -> StructuredVoiceRequest.Song(song, artistName)
            focus == VoiceFocus.ALBUM && albumName != null -> StructuredVoiceRequest.Album(albumName, artistName)
            focus == VoiceFocus.ARTIST && artistName != null -> StructuredVoiceRequest.Artist(artistName)
            song != null -> StructuredVoiceRequest.Song(song, artistName)
            albumName != null -> StructuredVoiceRequest.Album(albumName, artistName)
            artistName != null -> StructuredVoiceRequest.Artist(artistName)
            else -> null
        }
    }

    /**
     * What to play for a [request] from the search results of its name, or null when the results
     * don't have it exactly (case and accents ignored), so the whole spoken phrase is tried instead.
     *
     * A song is a playable result with that title; with an artist, the ones by that artist (the
     * artist equals, contains or is contained in the result's). An album is a result with that
     * title, the one by the given artist when there is one, else the first. An artist is the result
     * with that name.
     */
    @JvmStatic
    fun routeStructured(request: StructuredVoiceRequest, matches: List<MediaItem>): VoiceRoute? =
        when (request) {
            is StructuredVoiceRequest.Song -> {
                val wanted = PlaylistMatcher.normalize(request.title)
                val titled = matches.filter { it.mediaMetadata.isPlayable == true && nameOf(it) == wanted }
                val byArtist = request.artist?.let { artist -> titled.filter { sameArtist(artist, it) } } ?: titled
                byArtist.takeIf { it.isNotEmpty() }?.let { VoiceRoute.Songs(it) }
            }

            is StructuredVoiceRequest.Album -> {
                val wanted = PlaylistMatcher.normalize(request.album)
                val titled = matches.filter { it.mediaId.startsWith(ConstantsAA.ALBUM_ID) && nameOf(it) == wanted }
                val chosen = request.artist?.let { artist -> titled.firstOrNull { sameArtist(artist, it) } }
                    ?: titled.firstOrNull()
                chosen?.let { VoiceRoute.Album(it.mediaId.removePrefix(ConstantsAA.ALBUM_ID)) }
            }

            is StructuredVoiceRequest.Artist -> {
                val wanted = PlaylistMatcher.normalize(request.artist)
                matches.firstOrNull { it.mediaId.startsWith(ConstantsAA.ARTIST_ID) && nameOf(it) == wanted }
                    ?.let { VoiceRoute.Artist(it.mediaId.removePrefix(ConstantsAA.ARTIST_ID)) }
            }
        }

    /** How the app's name comes out of the speech recognizer, as [PlaylistMatcher.normalize] gives it. */
    private val APP_NAMES = setOf("cithara", "citara", "cetra", "kithara", "chitara")

    /** The words that introduce the app name ("play X on Cithara"), in the languages of the app. */
    private val APP_NAME_PREPOSITIONS = setOf("su", "on", "in", "con", "with", "from", "da", "sur", "auf", "en")

    /**
     * The [query] without the app name at its end, or null when there is none to remove or nothing
     * would be left. The recognizer may keep the app name in the phrase ("bossa nova citara"): the
     * final word is removed when it is one of the ways the name is heard, with the word before it
     * when that introduces it ("su", "on", ...). Case and accents are ignored; the remaining words
     * are returned as they were said.
     */
    @JvmStatic
    fun withoutAppName(query: String): String? {
        val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
        if (words.isEmpty() || PlaylistMatcher.normalize(words.last()) !in APP_NAMES) return null
        words.removeAt(words.lastIndex)
        if (words.isNotEmpty() && PlaylistMatcher.normalize(words.last()) in APP_NAME_PREPOSITIONS) {
            words.removeAt(words.lastIndex)
        }
        return words.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    /** Whether the artist of [item] is [wanted], or contains it, or is contained in it. */
    private fun sameArtist(wanted: String, item: MediaItem): Boolean {
        val asked = PlaylistMatcher.normalize(wanted)
        val actual = item.mediaMetadata.artist?.toString()?.let { PlaylistMatcher.normalize(it) }
        if (asked.isEmpty() || actual.isNullOrEmpty()) return false
        return actual == asked || actual.contains(asked) || asked.contains(actual)
    }

    /**
     * Index of the song whose title equals the query (ignoring case), or 0 when none does.
     * The server may rank a longer title containing the query above the exact match.
     */
    @JvmStatic
    fun songStartIndex(query: String, songs: List<MediaItem>): Int =
        songs.indexOfFirst { it.mediaMetadata.title?.toString().equals(query, ignoreCase = true) }
            .coerceAtLeast(0)

    private fun bestNamed(name: String, items: List<MediaItem>): MediaItem? {
        val wanted = PlaylistMatcher.normalize(name)
        if (wanted.isEmpty()) return null
        val named = items.mapNotNull { item -> nameOf(item)?.takeIf { it.isNotEmpty() }?.let { item to it } }
        return named.firstOrNull { it.second == wanted }?.first
            ?: named.firstOrNull { it.second.contains(wanted) || wanted.contains(it.second) }?.first
    }

    private fun nameOf(item: MediaItem): String? =
        item.mediaMetadata.title?.toString()?.let { PlaylistMatcher.normalize(it) }

    private fun firstId(matches: List<MediaItem>, prefix: String, exactTitle: String?): String? =
        matches.firstOrNull {
            it.mediaId.startsWith(prefix) &&
                    (exactTitle == null || it.mediaMetadata.title?.toString().equals(exactTitle, ignoreCase = true))
        }?.mediaId?.removePrefix(prefix)
}
