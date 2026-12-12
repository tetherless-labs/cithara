package com.gesaracino.cithara.viewmodel

import com.gesaracino.cithara.subsonic.models.AlbumID3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The artist page's grouping, without the repository: [ArtistPageViewModel.categorize]. */
class ArtistPageCategorizeTest {

    private fun album(
        id: String,
        year: Int,
        artistId: String = "artist",
        songCount: Int = 10,
        releaseTypes: List<String>? = null,
    ) = AlbumID3(
        id = id,
        artistId = artistId,
        year = year,
        songCount = songCount,
        releaseTypes = releaseTypes,
    )

    private fun ids(albums: List<AlbumID3>?) = albums.orEmpty().map { it.id }

    @Test
    fun sectionsAreSortedByDescendingYear() {
        val result = ArtistPageViewModel.categorize(
            listOf(album("a2001", 2001), album("a2020", 2020), album("a2010", 2010)),
            "artist",
        )

        assertEquals(listOf("a2020", "a2010", "a2001"), ids(result.sections["album"]))
    }

    @Test
    fun albumsOfAnotherArtistGoToAppearsOnAlsoByDescendingYear() {
        val result = ArtistPageViewModel.categorize(
            listOf(
                album("own", 2015),
                album("old", 1999, artistId = "other"),
                album("new", 2022, artistId = "other"),
                album("none", 2005, artistId = ""),
            ),
            "artist",
        )

        assertEquals(listOf("own"), ids(result.sections.values.flatten()))
        assertEquals(listOf("new", "none", "old"), ids(result.appearsOn))
    }

    @Test
    fun releaseTypeWinsOverTheSongCountFallback() {
        val result = ArtistPageViewModel.categorize(
            listOf(
                album("live", 2020, songCount = 1, releaseTypes = listOf("Live")),
                album("big", 2019, songCount = 12),
                album("mid", 2018, songCount = 5),
                album("small", 2017, songCount = 2),
                album("blank", 2016, songCount = 9, releaseTypes = listOf("")),
            ),
            "artist",
        )

        assertEquals(setOf("live", "album", "ep", "single"), result.sections.keys)
        assertEquals(listOf("live"), ids(result.sections["live"]))
        assertEquals(listOf("big", "blank"), ids(result.sections["album"]))
        assertEquals(listOf("mid"), ids(result.sections["ep"]))
        assertEquals(listOf("small"), ids(result.sections["single"]))
    }

    @Test
    fun theInputListIsNotModified() {
        val first = album("a2001", 2001)
        val second = album("a2020", 2020)
        val third = album("b2010", 2010, artistId = "other")
        val input = listOf(first, second, third)

        ArtistPageViewModel.categorize(input, "artist")

        assertSame(first, input[0])
        assertSame(second, input[1])
        assertSame(third, input[2])
    }

    @Test
    fun anUnmodifiableInputIsAccepted() {
        val input = java.util.Collections.unmodifiableList(listOf(album("b", 2001), album("a", 2020)))

        val result = ArtistPageViewModel.categorize(input, "artist")

        assertEquals(listOf("a", "b"), ids(result.sections["album"]))
    }

    @Test
    fun noAlbumsGiveEmptyResults() {
        val empty = ArtistPageViewModel.categorize(emptyList(), "artist")
        val none = ArtistPageViewModel.categorize(null, "artist")

        assertTrue(empty.sections.isEmpty() && empty.appearsOn.isEmpty())
        assertTrue(none.sections.isEmpty() && none.appearsOn.isEmpty())
    }
}
