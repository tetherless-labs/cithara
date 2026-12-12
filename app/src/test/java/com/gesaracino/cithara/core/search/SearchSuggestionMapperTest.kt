package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.SearchResult3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The typed rows of the search suggestions: the types, their order, their words and their caps. */
class SearchSuggestionMapperTest {
    private val labels = object : SuggestionLabels {
        override fun artist() = "Artist"
        override fun album(artist: String?) = if (artist == null) "Album" else "Album · $artist"
        override fun song(artist: String?) = if (artist == null) "Song" else "Song · $artist"
        override fun playlist(songCount: Int) = "Playlist · $songCount songs"
    }

    private fun artist(n: Int) = ArtistID3(id = "ar$n", name = "Artist $n", coverArtId = "car$n")
    private fun album(n: Int) = AlbumID3(id = "al$n", name = "Album $n", artist = "Band $n", coverArtId = "cal$n")
    private fun song(n: Int) = Child(id = "s$n", title = "Song $n", artist = "Singer $n").also { it.coverArtId = "cs$n" }
    private fun playlist(n: Int, name: String = "Mix $n", songs: Int = n) =
        Playlist("p$n", name, 0, "cp$n").also { it.songCount = songs }

    private fun result(artists: Int, albums: Int, songs: Int) = SearchResult3().also { r ->
        r.artists = (1..artists).map(::artist)
        r.albums = (1..albums).map(::album)
        r.songs = (1..songs).map(::song)
    }

    @Test
    fun everyTypeCarriesItsIdTitleCoverAndSubtitle() {
        val rows = SearchSuggestionMapper.map(
            result(1, 1, 1), listOf(playlist(1, "Mix 1", songs = 14)), "mix",
        )

        assertEquals(
            listOf(SuggestionType.ARTIST, SuggestionType.ALBUM, SuggestionType.SONG, SuggestionType.PLAYLIST),
            rows.map { it.type },
        )
        assertEquals(listOf("ar1", "al1", "s1", "p1"), rows.map { it.id })
        assertEquals(listOf("Artist 1", "Album 1", "Song 1", "Mix 1"), rows.map { it.title })
        assertEquals(listOf("car1", "cal1", "cs1", "cp1"), rows.map { it.coverArtId })
        assertEquals(
            listOf("Artist", "Album · Band 1", "Song · Singer 1", "Playlist · 14 songs"),
            rows.map { it.subtitle(labels) },
        )
    }

    @Test
    fun theRowStandsForItsModel() {
        val found = result(1, 1, 1)
        val rows = SearchSuggestionMapper.map(found, emptyList(), "x")

        assertSame(found.artists!![0], rows[0].payload)
        assertSame(found.albums!![0], rows[1].payload)
        assertSame(found.songs!![0], rows[2].payload)
    }

    @Test
    fun anAlbumOrSongWithoutAnArtistSaysOnlyItsType() {
        val found = SearchResult3().also {
            it.albums = listOf(AlbumID3(id = "a", name = "Solo"))
            it.songs = listOf(Child(id = "s", title = "Lone"))
        }
        val rows = SearchSuggestionMapper.map(found, emptyList(), "x")

        assertNull(rows[0].detail)
        assertEquals(listOf("Album", "Song"), rows.map { it.subtitle(labels) })
    }

    @Test
    fun rowsWithoutAnIdOrANameAreLeftOut() {
        val found = SearchResult3().also {
            it.artists = listOf(ArtistID3(id = null, name = "No id"), ArtistID3(id = "a", name = " "), artist(1))
            it.albums = listOf(AlbumID3(id = "x", name = null))
            it.songs = listOf(Child(id = "s", title = null))
        }

        assertEquals(listOf("ar1"), SearchSuggestionMapper.map(found, emptyList(), "x").map { it.id })
    }

    @Test
    fun noAnswerAndNoPlaylistsGiveNoRows() {
        assertTrue(SearchSuggestionMapper.map(null, emptyList(), "x").isEmpty())
        assertTrue(SearchSuggestionMapper.map(SearchResult3(), listOf(playlist(1)), "zzz").isEmpty())
    }

    @Test
    fun aFewOfEachTypeStayUnderTheCaps() {
        val rows = SearchSuggestionMapper.map(result(3, 2, 4), listOf(playlist(1), playlist(2)), "mix")

        assertEquals(3 + 2 + 4 + 2, rows.size)
        assertEquals(
            listOf(3, 2, 4, 2),
            SuggestionType.values().map { type -> rows.count { it.type == type } },
        )
    }

    @Test
    fun theListNeverHasMoreThanTwelveRowsAndEveryTypeKeepsSome() {
        val playlists = (1..6).map { playlist(it) }
        val rows = SearchSuggestionMapper.map(result(9, 9, 9), playlists, "mix")

        assertEquals(SearchSuggestionMapper.MAX_TOTAL, rows.size)
        assertEquals(
            listOf(3, 3, 3, 3),
            SuggestionType.values().map { type -> rows.count { it.type == type } },
        )
        // Still artists, albums, songs, playlists, in the order the server gave.
        assertEquals(listOf("ar1", "ar2", "ar3", "al1", "al2", "al3", "s1", "s2", "s3"), rows.take(9).map { it.id })
    }

    @Test
    fun aTypeWithFewRowsDoesNotTakeSpaceFromTheOthers() {
        // 5 + 5 + 5 + 1 is 16 rows: the big groups give up rows, the single playlist stays.
        val rows = SearchSuggestionMapper.map(result(9, 9, 9), listOf(playlist(1)), "mix")

        assertEquals(SearchSuggestionMapper.MAX_TOTAL, rows.size)
        assertEquals(1, rows.count { it.type == SuggestionType.PLAYLIST })
        assertEquals(listOf(4, 4, 3), listOf(SuggestionType.ARTIST, SuggestionType.ALBUM, SuggestionType.SONG).map { t -> rows.count { it.type == t } })
    }

    @Test
    fun atMostFivePerTypeAndThreePlaylists() {
        val rows = SearchSuggestionMapper.map(result(20, 0, 0), (1..9).map { playlist(it) }, "mix")

        assertEquals(5, rows.count { it.type == SuggestionType.ARTIST })
        assertEquals(3, rows.count { it.type == SuggestionType.PLAYLIST })
    }
}

class PlaylistMatcherTest {
    private fun playlist(id: String, name: String?) = Playlist(id, name, 0, null)

    private fun match(query: String, vararg names: String, max: Int = 3) =
        PlaylistMatcher.match(names.mapIndexed { i, n -> playlist("p$i", n) }, query, max).map { it.name }

    @Test
    fun caseIsIgnored() {
        assertEquals(listOf("Road Trip"), match("ROAD", "Road Trip", "Gym"))
        assertEquals(listOf("ROAD TRIP"), match("road trip", "ROAD TRIP"))
    }

    @Test
    fun accentsAreIgnoredOnBothSides() {
        assertEquals(listOf("Caffè del mattino"), match("caffe", "Caffè del mattino", "Cena"))
        assertEquals(listOf("Cafe noir"), match("CAFÈ", "Cafe noir"))
        assertEquals(listOf("Più forte"), match("piu", "Più forte"))
    }

    @Test
    fun theNameOnlyHasToContainTheQuery() {
        assertEquals(listOf("Sunday Morning Jazz"), match("morning", "Sunday Morning Jazz", "Evening"))
    }

    @Test
    fun namesThatStartWithTheQueryComeFirst() {
        assertEquals(
            listOf("Jazz", "Jazz classics", "Late night jazz"),
            match("jazz", "Late night jazz", "Jazz classics", "Jazz"),
        )
    }

    @Test
    fun surroundingSpacesOfTheQueryAreIgnoredAndABlankQueryMatchesNothing() {
        assertEquals(listOf("Gym"), match("  gym ", "Gym"))
        assertTrue(match("   ", "Gym").isEmpty())
    }

    @Test
    fun playlistsWithoutANameAreSkippedAndTheResultIsCapped() {
        val list = listOf(playlist("a", null), playlist("b", "Mix 1"), playlist("c", "Mix 2"), playlist("d", "Mix 3"), playlist("e", "Mix 4"))

        assertEquals(listOf("b", "c", "d"), PlaylistMatcher.match(list, "mix", 3).map { it.id })
    }
}
