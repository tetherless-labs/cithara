package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child

/**
 * The order of the artist page's Play button: album by album, the oldest album first, the tracks
 * of each album in disc and track order.
 *
 * An album without a year (the server reports 0) comes after the dated ones, and so do the songs
 * of an album that is not in the list. Albums of the same year, and songs without a disc or track
 * number, keep the order they came in. The input lists are not modified.
 */
object ArtistPlayOrder {
    @JvmStatic
    fun order(albums: List<AlbumID3>, songs: List<Child>): List<Child> {
        val albumRank = HashMap<String, Int>()
        albums
            .filter { it.id != null }
            .sortedBy { if (it.year > 0) it.year else Int.MAX_VALUE }
            .forEachIndexed { index, album -> albumRank.putIfAbsent(album.id!!, index) }

        return songs.sortedWith(
            compareBy<Child> { song -> song.albumId?.let { albumRank[it] } ?: Int.MAX_VALUE }
                // Songs of albums that are not in the list stay together, per album.
                .thenBy { song -> if (albumRank.containsKey(song.albumId)) "" else song.albumId.orEmpty() }
                .thenBy { it.discNumber ?: 0 }
                .thenBy { it.track ?: Int.MAX_VALUE }
        )
    }
}
