package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryReplayGain
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ReplayGainInfo
import com.google.gson.JsonParseException
import java.util.Date

/*
 * Mappers between the Subsonic models and the library cache entities.
 *
 * Rules shared by all four functions:
 * - `Date` fields are stored as epoch milliseconds; `null` stays `null`; `Date(0)` is `0L`.
 * - Nothing here persists URLs or credentials (NFR-5): only plain metadata and ids.
 * - Every entity column is mapped explicitly (no reflection, no copy-by-name).
 *
 * Replay gain: a [ReplayGainInfo] maps to a [LibraryReplayGain] one to one, including an
 * all-null instance (servers send `{}`), which becomes a [LibraryReplayGain] with all-null
 * columns. A `null` replay gain stays `null`. So the in-memory round trip is exactly equal.
 * Room reads an embedded object whose columns are all null back as `null`; callers must treat
 * `null` and an all-null value alike (see [ReplayGainInfo.hasAnyValue]).
 */

/**
 * Maps this album to a cache row for [serverId], stamping `updated_at` with [now].
 *
 * Contract: the album must have an id, because the id is part of the primary key. Callers drop
 * albums without an id before mapping.
 *
 * `extras_json` holds the nested lists and dates (record labels, genres, artists, release types,
 * moods, both release dates, disc titles). It is `null` when every nested list is null or empty
 * and both release dates are null; an `ItemDate` object that exists is always kept.
 *
 * @throws IllegalArgumentException if [AlbumID3.id] is null.
 */
fun AlbumID3.toEntity(serverId: String, now: Long): LibraryAlbumEntity {
    val albumId = requireNotNull(id) { "AlbumID3.id must not be null; callers drop albums without an id" }
    return LibraryAlbumEntity(
        serverId = serverId,
        id = albumId,
        name = name,
        sortName = sortName,
        artist = artist,
        artistId = artistId,
        displayArtist = displayArtist,
        coverArtId = coverArtId,
        songCount = songCount,
        duration = duration,
        playCount = playCount,
        year = year,
        genre = genre,
        created = created?.time,
        starred = starred?.time,
        played = played?.time,
        musicBrainzId = musicBrainzId,
        isCompilation = isCompilation,
        extrasJson = extrasJson(),
        updatedAt = now,
    )
}

private fun AlbumID3.extrasJson(): String? {
    val extras = AlbumExtras(
        recordLabels = recordLabels?.takeIf { it.isNotEmpty() },
        genres = genres?.takeIf { it.isNotEmpty() },
        artists = artists?.takeIf { it.isNotEmpty() },
        releaseTypes = releaseTypes?.takeIf { it.isNotEmpty() },
        moods = moods?.takeIf { it.isNotEmpty() },
        originalReleaseDate = originalReleaseDate,
        releaseDate = releaseDate,
        discTitles = discTitles?.takeIf { it.isNotEmpty() },
    )
    val isEmpty = extras.recordLabels == null && extras.genres == null && extras.artists == null &&
        extras.releaseTypes == null && extras.moods == null && extras.originalReleaseDate == null &&
        extras.releaseDate == null && extras.discTitles == null
    return if (isEmpty) null else LibraryJson.gson.toJson(extras)
}

/**
 * Maps a cache row back to an [AlbumID3].
 *
 * With [includeExtras] `true` the nested lists and dates are parsed from `extras_json`. With
 * `false` (catalogue lists, decision D-4) the JSON is not parsed and `recordLabels`, `genres`,
 * `artists`, `releaseTypes`, `moods`, `originalReleaseDate`, `releaseDate` and `discTitles` stay
 * `null`; all scalar fields are mapped either way. Unreadable extras JSON is treated as absent,
 * because the cache is derived data and the next refresh rewrites it.
 */
fun LibraryAlbumEntity.toAlbumID3(includeExtras: Boolean = true): AlbumID3 {
    val extras = if (includeExtras) parseExtras(extrasJson) else null
    return AlbumID3(
        id = id,
        name = name,
        artist = artist,
        artistId = artistId,
        coverArtId = coverArtId,
        songCount = songCount,
        duration = duration,
        playCount = playCount,
        created = created?.let(::Date),
        starred = starred?.let(::Date),
        year = year,
        genre = genre,
        played = played?.let(::Date),
        recordLabels = extras?.recordLabels,
        musicBrainzId = musicBrainzId,
        genres = extras?.genres,
        artists = extras?.artists,
        displayArtist = displayArtist,
        releaseTypes = extras?.releaseTypes,
        moods = extras?.moods,
        sortName = sortName,
        originalReleaseDate = extras?.originalReleaseDate,
        releaseDate = extras?.releaseDate,
        isCompilation = isCompilation,
        discTitles = extras?.discTitles,
    )
}

private fun parseExtras(json: String?): AlbumExtras? {
    if (json == null) return null
    return try {
        LibraryJson.gson.fromJson(json, AlbumExtras::class.java)
    } catch (_: JsonParseException) {
        null
    }
}

/**
 * Maps a song to a cache row for [serverId], stamping `updated_at` with [now].
 *
 * `album_id` is `child.albumId`, or [albumIdFallback] when the server omitted it (songs returned
 * by `getAlbum` always belong to that album).
 */
fun Child.toSongEntity(serverId: String, albumIdFallback: String?, now: Long): LibrarySongEntity =
    LibrarySongEntity(
        serverId = serverId,
        id = id,
        parentId = parentId,
        isDir = isDir,
        title = title,
        album = album,
        artist = artist,
        track = track,
        year = year,
        genre = genre,
        coverArtId = coverArtId,
        size = size,
        contentType = contentType,
        suffix = suffix,
        transcodedContentType = transcodedContentType,
        transcodedSuffix = transcodedSuffix,
        duration = duration,
        bitrate = bitrate,
        samplingRate = samplingRate,
        bitDepth = bitDepth,
        path = path,
        isVideo = isVideo,
        averageRating = averageRating,
        playCount = playCount,
        discNumber = discNumber,
        created = created?.time,
        starred = starred?.time,
        albumId = albumId ?: albumIdFallback,
        artistId = artistId,
        type = type,
        bookmarkPosition = bookmarkPosition,
        originalWidth = originalWidth,
        originalHeight = originalHeight,
        albumArtist = albumArtist,
        replayGain = replayGain?.let {
            LibraryReplayGain(
                trackGain = it.trackGain,
                albumGain = it.albumGain,
                trackPeak = it.trackPeak,
                albumPeak = it.albumPeak,
                baseGain = it.baseGain,
                fallbackGain = it.fallbackGain,
            )
        },
        updatedAt = now,
    )

/**
 * Maps a cached song row back to a [Child]. `serverId` and `updatedAt` are not part of a [Child].
 * The rating to show is not stored on the row: pass the one read from `effective_rating`.
 */
fun LibrarySongEntity.toChild(userRating: Int? = null): Child = Child(
    id = id,
    parentId = parentId,
    isDir = isDir,
    title = title,
    album = album,
    artist = artist,
    track = track,
    year = year,
    genre = genre,
    coverArtId = coverArtId,
    size = size,
    contentType = contentType,
    suffix = suffix,
    transcodedContentType = transcodedContentType,
    transcodedSuffix = transcodedSuffix,
    duration = duration,
    bitrate = bitrate,
    samplingRate = samplingRate,
    bitDepth = bitDepth,
    path = path,
    isVideo = isVideo,
    userRating = userRating,
    averageRating = averageRating,
    playCount = playCount,
    discNumber = discNumber,
    created = created?.let(::Date),
    starred = starred?.let(::Date),
    albumId = albumId,
    artistId = artistId,
    type = type,
    bookmarkPosition = bookmarkPosition,
    originalWidth = originalWidth,
    originalHeight = originalHeight,
    replayGain = replayGain?.let {
        ReplayGainInfo(
            trackGain = it.trackGain,
            albumGain = it.albumGain,
            trackPeak = it.trackPeak,
            albumPeak = it.albumPeak,
            baseGain = it.baseGain,
            fallbackGain = it.fallbackGain,
        )
    },
    albumArtist = albumArtist,
)
