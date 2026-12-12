package com.gesaracino.cithara.service

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.gesaracino.cithara.util.ConstantsAA
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceQueryRouterTest {

    private fun item(id: String, title: String, playable: Boolean = false) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsPlayable(playable).build())
        .build()

    private fun artist(id: String, name: String) = item(ConstantsAA.ARTIST_ID + id, name)
    private fun album(id: String, name: String) = item(ConstantsAA.ALBUM_ID + id, name)
    private fun song(id: String, title: String) = item(id, title, playable = true)

    @Test fun exactArtistMatchWinsOverAlbumsAndSongs() {
        val matches = listOf(album("al1", "Adele"), song("s1", "Adele Song"), artist("ar1", "adele"))
        assertEquals(VoiceRoute.Artist("ar1"), VoiceQueryRouter.route("Adele", matches))
    }

    @Test fun exactAlbumMatchWhenNoExactArtist() {
        val matches = listOf(artist("ar1", "Pink Floyd"), album("al1", "The Wall"), song("s1", "Another Brick"))
        assertEquals(VoiceRoute.Album("al1"), VoiceQueryRouter.route("the wall", matches))
    }

    @Test fun playableSongsWhenNothingMatchesExactly() {
        val s1 = song("s1", "Hey Jude")
        val matches = listOf(artist("ar1", "The Beatles"), album("al1", "1"), s1)
        assertEquals(VoiceRoute.Songs(listOf(s1)), VoiceQueryRouter.route("hey jude live", matches))
    }

    @Test fun nearMissFallsBackToClosestArtist() {
        val matches = listOf(album("al1", "Whiskey on You"), artist("ar1", "Ella Langley"))
        assertEquals(VoiceRoute.Artist("ar1"), VoiceQueryRouter.route("emma langley", matches))
    }

    @Test fun nearMissFallsBackToClosestAlbumWhenNoArtistResult() {
        val matches = listOf(album("al1", "Rumours"))
        assertEquals(VoiceRoute.Album("al1"), VoiceQueryRouter.route("rumors", matches))
    }

    @Test fun noResultsGivesEmptySongs() {
        assertEquals(VoiceRoute.Songs(emptyList()), VoiceQueryRouter.route("nothing here", emptyList()))
    }

    private fun playlist(id: String, name: String) = item(ConstantsAA.PLAYLIST_ID + id, name)
    private fun genre(name: String) = item(ConstantsAA.GENRES_ID + name, name)

    @Test fun exactPlaylistNameWinsOverSongsWhenNoArtistOrAlbumMatches() {
        val matches = listOf(song("s1", "Road Trip Blues"))
        val playlists = listOf(playlist("p1", "Road trip"), playlist("p2", "road trip"))
        assertEquals(VoiceRoute.Playlist("p1"), VoiceQueryRouter.route("road trip", matches, playlists))
    }

    @Test fun exactPlaylistNameIgnoresCaseAndAccents() {
        val playlists = listOf(playlist("p1", "Música para correr"))
        assertEquals(VoiceRoute.Playlist("p1"), VoiceQueryRouter.route("MUSICA PARA CORRER", emptyList(), playlists))
    }

    @Test fun exactArtistAndAlbumWinOverAPlaylistWithTheSameName() {
        val playlists = listOf(playlist("p1", "Adele"), playlist("p2", "The Wall"))
        assertEquals(
            VoiceRoute.Artist("ar1"),
            VoiceQueryRouter.route("adele", listOf(artist("ar1", "Adele")), playlists)
        )
        assertEquals(
            VoiceRoute.Album("al1"),
            VoiceQueryRouter.route("the wall", listOf(album("al1", "The Wall")), playlists)
        )
    }

    @Test fun exactPlaylistWinsOverExactGenre() {
        val playlists = listOf(playlist("p1", "Jazz"))
        assertEquals(VoiceRoute.Playlist("p1"), VoiceQueryRouter.route("jazz", emptyList(), playlists, listOf(genre("Jazz"))))
    }

    @Test fun exactGenreNameWinsOverSongs() {
        val matches = listOf(song("s1", "Jazz Hands"))
        assertEquals(VoiceRoute.Genre("Jazz"), VoiceQueryRouter.route("jazz", matches, emptyList(), listOf(genre("Jazz"))))
    }

    @Test fun exactGenreNameIgnoresCaseAndAccents() {
        assertEquals(
            VoiceRoute.Genre("Électro"),
            VoiceQueryRouter.route("electro", emptyList(), emptyList(), listOf(genre("Électro")))
        )
    }

    @Test fun aPlaylistNameThatOnlyContainsTheQueryIsNotExact() {
        val s1 = song("s1", "Road")
        val route = VoiceQueryRouter.route("road", listOf(s1), listOf(playlist("p1", "Road trip")), listOf(genre("Roadhouse")))
        assertEquals(VoiceRoute.Songs(listOf(s1)), route)
    }

    @Test fun anExactPlaylistWinsOverANearMissArtist() {
        val matches = listOf(artist("ar1", "Ella Langley"))
        assertEquals(
            VoiceRoute.Playlist("p1"),
            VoiceQueryRouter.route("emma langley", matches, listOf(playlist("p1", "Emma Langley")))
        )
    }

    @Test fun listsAreNeededOnlyWithoutAnExactArtistOrAlbum() {
        assertEquals(false, VoiceQueryRouter.needsLists("adele", listOf(artist("ar1", "Adele"))))
        assertEquals(false, VoiceQueryRouter.needsLists("the wall", listOf(album("al1", "The Wall"))))
        assertEquals(true, VoiceQueryRouter.needsLists("jazz", listOf(artist("ar1", "Jazzmatazz"), song("s1", "Jazz"))))
        assertEquals(true, VoiceQueryRouter.needsLists("jazz", emptyList()))
    }

    @Test fun playlistFocusPicksTheExactNameOverAnEarlierContainingOne() {
        val playlists = listOf(playlist("p1", "Road trip mix"), playlist("p2", "Road trip"))
        assertEquals(VoiceRoute.Playlist("p2"), VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "road trip", playlists))
    }

    @Test fun playlistFocusPicksTheFirstNameContainingTheQuery() {
        val playlists = listOf(playlist("p1", "Workout"), playlist("p2", "Road trip mix"), playlist("p3", "Road trip 2"))
        assertEquals(VoiceRoute.Playlist("p2"), VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "Road Trip", playlists))
    }

    @Test fun playlistFocusPicksANameContainedInTheQuery() {
        val playlists = listOf(playlist("p1", "Workout"), playlist("p2", "Chill"))
        assertEquals(
            VoiceRoute.Playlist("p2"),
            VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "my chill playlist", playlists)
        )
    }

    @Test fun playlistFocusIgnoresAccentsAndCase() {
        val playlists = listOf(playlist("p1", "Cañón Ñandú"))
        assertEquals(VoiceRoute.Playlist("p1"), VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "CANON NANDU", playlists))
    }

    @Test fun playlistFocusWithoutAMatchFindsNothing() {
        val playlists = listOf(playlist("p1", "Workout"))
        assertEquals(VoiceRoute.Songs(emptyList()), VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "chill", playlists))
        assertEquals(VoiceRoute.Songs(emptyList()), VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "chill", emptyList()))
    }

    @Test fun aBlankNameMatchesNothing() {
        val playlists = listOf(playlist("p1", "Workout"))
        assertEquals(VoiceRoute.Songs(emptyList()), VoiceQueryRouter.routeFocused(VoiceFocus.PLAYLIST, "  ", playlists))
    }

    @Test fun genreFocusMatchesTheGenreName() {
        val genres = listOf(genre("Rock"), genre("Hard Rock"), genre("Jazz"))
        assertEquals(VoiceRoute.Genre("Jazz"), VoiceQueryRouter.routeFocused(VoiceFocus.GENRE, "JAZZ", genres))
        assertEquals(VoiceRoute.Genre("Rock"), VoiceQueryRouter.routeFocused(VoiceFocus.GENRE, "rock", genres))
        assertEquals(VoiceRoute.Genre("Hard Rock"), VoiceQueryRouter.routeFocused(VoiceFocus.GENRE, "hard", genres))
        assertEquals(VoiceRoute.Songs(emptyList()), VoiceQueryRouter.routeFocused(VoiceFocus.GENRE, "polka", genres))
    }

    @Test fun otherFocusFindsNothingByName() {
        assertEquals(
            VoiceRoute.Songs(emptyList()),
            VoiceQueryRouter.routeFocused(VoiceFocus.OTHER, "jazz", listOf(genre("Jazz")))
        )
    }

    @Test fun focusComesFromThePlatformContentType() {
        assertEquals(VoiceFocus.PLAYLIST, VoiceFocus.of("vnd.android.cursor.item/playlist"))
        assertEquals(VoiceFocus.GENRE, VoiceFocus.of("vnd.android.cursor.item/genre"))
        assertEquals(VoiceFocus.ARTIST, VoiceFocus.of("vnd.android.cursor.item/artist"))
        assertEquals(VoiceFocus.ALBUM, VoiceFocus.of("vnd.android.cursor.item/album"))
        assertEquals(VoiceFocus.SONG, VoiceFocus.of("vnd.android.cursor.item/audio"))
        assertEquals(VoiceFocus.OTHER, VoiceFocus.of("any"))
        assertEquals(VoiceFocus.OTHER, VoiceFocus.of(null))
    }

    // ── structured fields ──

    private fun songBy(id: String, title: String, artist: String?) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setIsPlayable(true).build())
        .build()

    private fun albumBy(id: String, name: String, artist: String?) = MediaItem.Builder()
        .setMediaId(ConstantsAA.ALBUM_ID + id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(name).setArtist(artist).setIsPlayable(false).build())
        .build()

    @Test fun aSongRequestPlaysTheExactTitleNotTheLongerOnes() {
        val exact = songBy("s2", "Yesterday", "Someone")
        val matches = listOf(songBy("s1", "Yesterday Once More", "The Carpenters"), exact)
        assertEquals(
            VoiceRoute.Songs(listOf(exact)),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("yesterday"), matches)
        )
    }

    @Test fun aSongRequestWithAnArtistKeepsTheCoversOut() {
        val beatles = songBy("s2", "Yesterday", "The Beatles")
        val matches = listOf(songBy("s1", "Yesterday", "Boyz II Men"), beatles, songBy("s3", "Yesterday", "Ray Charles"))
        assertEquals(
            VoiceRoute.Songs(listOf(beatles)),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Yesterday", "The Beatles"), matches)
        )
    }

    @Test fun aSongRequestWithoutAnArtistKeepsEveryExactTitleInServerOrder() {
        val a = songBy("s1", "Yesterday", "Boyz II Men")
        val b = songBy("s2", "Yesterday", "The Beatles")
        assertEquals(
            VoiceRoute.Songs(listOf(a, b)),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Yesterday"), listOf(a, b))
        )
    }

    @Test fun anArtistThatContainsOrIsContainedInTheSongArtistMatches() {
        val featuring = songBy("s1", "Stay", "Rihanna feat. Mikky Ekko")
        val short = songBy("s2", "Stay", "Zedd")
        val matches = listOf(featuring, short)
        assertEquals(
            VoiceRoute.Songs(listOf(featuring)),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Stay", "Rihanna"), matches)
        )
        assertEquals(
            VoiceRoute.Songs(listOf(short)),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Stay", "Zedd and Alessia Cara"), matches)
        )
    }

    @Test fun aSongRequestIgnoresCaseAndAccents() {
        val s = songBy("s1", "Déjà Vu", "Beyoncé")
        assertEquals(
            VoiceRoute.Songs(listOf(s)),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("DEJA VU", "beyonce"), listOf(s))
        )
    }

    @Test fun aSongRequestOnlyTakesPlayableSongs() {
        val matches = listOf(album("al1", "Yesterday"), artist("ar1", "Yesterday"))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Yesterday"), matches))
    }

    @Test fun aSongRequestWithoutAnExactTitleIsNull() {
        val matches = listOf(songBy("s1", "Yesterday Once More", "The Carpenters"))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Yesterday"), matches))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Yesterday"), emptyList()))
    }

    @Test fun aSongRequestWhoseArtistMatchesNoExactTitleIsNull() {
        val matches = listOf(songBy("s1", "Yesterday", "Boyz II Men"), songBy("s2", "Yesterday", null))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Song("Yesterday", "The Beatles"), matches))
    }

    @Test fun anAlbumRequestPicksTheAlbumOfTheGivenArtist() {
        val matches = listOf(albumBy("al1", "Greatest Hits", "Queen"), albumBy("al2", "Greatest Hits", "ABBA"))
        assertEquals(
            VoiceRoute.Album("al2"),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Album("greatest hits", "Abba"), matches)
        )
    }

    @Test fun anAlbumRequestWithoutAnArtistTakesTheFirstExactTitle() {
        val matches = listOf(
            albumBy("al0", "Greatest Hits Vol. 2", "Queen"),
            albumBy("al1", "Greatest Hits", "Queen"),
            albumBy("al2", "Greatest Hits", "ABBA")
        )
        assertEquals(VoiceRoute.Album("al1"), VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Album("Greatest Hits"), matches))
    }

    @Test fun anAlbumRequestWhoseArtistMatchesNoneTakesTheFirstExactTitle() {
        val matches = listOf(albumBy("al1", "Greatest Hits", "Queen"), albumBy("al2", "Greatest Hits", "ABBA"))
        assertEquals(
            VoiceRoute.Album("al1"),
            VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Album("Greatest Hits", "Madonna"), matches)
        )
    }

    @Test fun anAlbumRequestIgnoresCaseAndAccents() {
        val matches = listOf(albumBy("al1", "Éxitos", "Shakira"))
        assertEquals(VoiceRoute.Album("al1"), VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Album("EXITOS"), matches))
    }

    @Test fun anAlbumRequestWithoutAnExactTitleIsNull() {
        val matches = listOf(albumBy("al1", "Greatest Hits II", "Queen"), artist("ar1", "Greatest Hits"), song("s1", "Greatest Hits"))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Album("Greatest Hits"), matches))
    }

    @Test fun anArtistRequestPlaysTheExactArtist() {
        val matches = listOf(artist("ar2", "Beatles Tribute"), artist("ar1", "The Beatles"), album("al1", "The Beatles"))
        assertEquals(VoiceRoute.Artist("ar1"), VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Artist("the beatles"), matches))
    }

    @Test fun anArtistRequestIgnoresCaseAndAccents() {
        val matches = listOf(artist("ar1", "Beyoncé"))
        assertEquals(VoiceRoute.Artist("ar1"), VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Artist("BEYONCE"), matches))
    }

    @Test fun anArtistRequestWithoutAnExactArtistIsNull() {
        val matches = listOf(artist("ar2", "Beatles Tribute"), album("al1", "The Beatles"), song("s1", "The Beatles"))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Artist("The Beatles"), matches))
        assertNull(VoiceQueryRouter.routeStructured(StructuredVoiceRequest.Artist("The Beatles"), emptyList()))
    }

    @Test fun theFocusDecidesWhatWasAskedFor() {
        assertEquals(
            StructuredVoiceRequest.Song("Yesterday", "The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.SONG, "Yesterday", "The Beatles", "Help!")
        )
        assertEquals(
            StructuredVoiceRequest.Album("Help!", "The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.ALBUM, "Yesterday", "The Beatles", "Help!")
        )
        assertEquals(
            StructuredVoiceRequest.Artist("The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.ARTIST, "Yesterday", "The Beatles", "Help!")
        )
    }

    @Test fun withoutAFocusTheFieldsDecide() {
        assertEquals(
            StructuredVoiceRequest.Song("Yesterday", "The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, "Yesterday", "The Beatles", "Help!")
        )
        assertEquals(
            StructuredVoiceRequest.Song("Yesterday", null),
            VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, "Yesterday", null, null)
        )
        assertEquals(
            StructuredVoiceRequest.Album("Help!", "The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, null, "The Beatles", "Help!")
        )
        assertEquals(
            StructuredVoiceRequest.Album("Help!", null),
            VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, null, null, "Help!")
        )
        assertEquals(
            StructuredVoiceRequest.Artist("The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, null, "The Beatles", null)
        )
    }

    @Test fun aFocusWhoseFieldIsMissingFallsBackToTheFields() {
        assertEquals(
            StructuredVoiceRequest.Artist("The Beatles"),
            VoiceQueryRouter.structuredRequest(VoiceFocus.SONG, null, "The Beatles", null)
        )
        assertEquals(
            StructuredVoiceRequest.Song("Yesterday", null),
            VoiceQueryRouter.structuredRequest(VoiceFocus.ARTIST, "Yesterday", null, null)
        )
    }

    @Test fun noFieldsOrBlankOnesAskForNothingStructured() {
        assertNull(VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, null, null, null))
        assertNull(VoiceQueryRouter.structuredRequest(VoiceFocus.SONG, " ", "", "  "))
        assertEquals(
            StructuredVoiceRequest.Song("Yesterday", null),
            VoiceQueryRouter.structuredRequest(VoiceFocus.OTHER, " Yesterday ", " ", null)
        )
    }

    @Test fun playlistAndGenreFocusAreNotStructured() {
        assertNull(VoiceQueryRouter.structuredRequest(VoiceFocus.PLAYLIST, "Yesterday", "The Beatles", null))
        assertNull(VoiceQueryRouter.structuredRequest(VoiceFocus.GENRE, null, "The Beatles", null))
    }

    @Test fun songStartIndexPicksExactTitleOverServerOrder() {
        val songs = listOf(song("s1", "Yesterday Once More"), song("s2", "Yesterday"))
        assertEquals(1, VoiceQueryRouter.songStartIndex("yesterday", songs))
    }

    @Test fun songStartIndexIsZeroWithoutExactTitle() {
        val songs = listOf(song("s1", "Hey Jude"), song("s2", "Hey Jude (Live)"))
        assertEquals(0, VoiceQueryRouter.songStartIndex("hey jude live", songs))
    }

    @Test fun songStartIndexIsZeroForNoSongs() {
        assertEquals(0, VoiceQueryRouter.songStartIndex("anything", emptyList()))
    }

    // ── the app name left in the phrase ──

    @Test fun withoutAppNameRemovesAMisheardNameAtTheEnd() {
        assertEquals("bossa nova", VoiceQueryRouter.withoutAppName("bossa nova citara"))
        assertEquals("Prince", VoiceQueryRouter.withoutAppName("Prince Cithara"))
        assertEquals("Prince", VoiceQueryRouter.withoutAppName("Prince cetra"))
        assertEquals("Prince", VoiceQueryRouter.withoutAppName("Prince kithara"))
        assertEquals("Prince", VoiceQueryRouter.withoutAppName("Prince chitara"))
    }

    @Test fun withoutAppNameRemovesTheWordThatIntroducesIt() {
        assertEquals("Prince", VoiceQueryRouter.withoutAppName("Prince su Cithara"))
        assertEquals("The Doors", VoiceQueryRouter.withoutAppName("The Doors on Cithara"))
        assertEquals("Queen", VoiceQueryRouter.withoutAppName("Queen with citara"))
        assertEquals("Queen", VoiceQueryRouter.withoutAppName("Queen auf Citara"))
    }

    @Test fun withoutAppNameIgnoresCaseAndAccentsAndKeepsTheOriginalWords() {
        assertEquals("Éric Clàpton", VoiceQueryRouter.withoutAppName("Éric Clàpton SU CITHARA"))
        assertEquals("Prince", VoiceQueryRouter.withoutAppName("  Prince   Cítara  "))
    }

    @Test fun withoutAppNameOnlyLooksAtTheLastWords() {
        assertNull(VoiceQueryRouter.withoutAppName("La cetra d'oro"))
        assertNull(VoiceQueryRouter.withoutAppName("citara bossa nova"))
        assertNull(VoiceQueryRouter.withoutAppName("bossa nova"))
    }

    @Test fun withoutAppNameIsNullWhenNothingWouldRemain() {
        assertNull(VoiceQueryRouter.withoutAppName("Cithara"))
        assertNull(VoiceQueryRouter.withoutAppName("citara"))
        assertNull(VoiceQueryRouter.withoutAppName("su Cithara"))
        assertNull(VoiceQueryRouter.withoutAppName(""))
        assertNull(VoiceQueryRouter.withoutAppName("   "))
    }

    @Test fun withoutAppNameRemovesOnlyOneIntroducingWord() {
        assertEquals("Prince su", VoiceQueryRouter.withoutAppName("Prince su su Cithara"))
    }
}
