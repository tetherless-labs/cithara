package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.subsonic.models.ArtistID3
import java.util.Date

/*
 * Mappers between [ArtistID3] and the artist cache row. `starred` is stored as epoch
 * milliseconds; `null` stays `null`. Nothing here persists URLs or credentials (NFR-5).
 */

/**
 * Maps this artist to a cache row for [serverId], stamping `updated_at` with [now].
 *
 * Contract: the artist must have an id, because the id is part of the primary key. Callers drop
 * artists without an id before mapping.
 *
 * @throws IllegalArgumentException if [ArtistID3.id] is null.
 */
fun ArtistID3.toEntity(serverId: String, now: Long): LibraryArtistEntity {
    val artistId = requireNotNull(id) { "ArtistID3.id must not be null; callers drop artists without an id" }
    return LibraryArtistEntity(
        serverId = serverId,
        id = artistId,
        name = name,
        coverArtId = coverArtId,
        albumCount = albumCount,
        starred = starred?.time,
        updatedAt = now,
    )
}

/** Maps a cache row back to a plain [ArtistID3]. `serverId` and `updatedAt` are not part of it. */
fun LibraryArtistEntity.toArtistID3(): ArtistID3 = ArtistID3(
    id = id,
    name = name,
    coverArtId = coverArtId,
    albumCount = albumCount,
    starred = starred?.let(::Date),
)
