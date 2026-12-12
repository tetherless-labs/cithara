package com.gesaracino.cithara.library.album

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.DiscTitle
import com.gesaracino.cithara.subsonic.models.ItemDate
import com.gesaracino.cithara.subsonic.models.ItemGenre
import com.gesaracino.cithara.subsonic.models.RecordLabel

/**
 * The nested, rarely needed parts of an `AlbumID3`, persisted as JSON in
 * `library_album.extras_json` (serialized with [LibraryJson.gson]).
 *
 * `@Keep` because Gson reads and writes the fields by reflection and R8 must not rename them.
 * Absent fields are `null`.
 */
@Keep
data class AlbumExtras(
    val recordLabels: List<RecordLabel>?,
    val genres: List<ItemGenre>?,
    val artists: List<ArtistID3>?,
    val releaseTypes: List<String>?,
    val moods: List<String>?,
    val originalReleaseDate: ItemDate?,
    val releaseDate: ItemDate?,
    val discTitles: List<DiscTitle>?,
)
