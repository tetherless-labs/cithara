package com.gesaracino.cithara.subsonic.models

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Date

/**
 * TEST-009: the models of the browsing and list operations, parsed through [ApiResponse] with the
 * Gson setup of `RetrofitClient` (its `init` block needs an `App`, so the same adapters and
 * leniency are built here, as `IndexesParsingTest` does).
 *
 * Every model has the same cases: the example of the OpenSubsonic specification (commit dfbfccf,
 * the fixtures under `spec-dfbfccf/<operation>/example.json`, copied verbatim), a minimal answer
 * (only the fields the specification marks required), missing optional fields, explicit nulls,
 * empty lists, missing lists, unknown fields and numbers sent as strings. Expected values come from
 * the specification's examples and field tables, not from the model.
 */
@SpecRequirement("SUB-RESP-001")
class BrowsingModelsParsingTest {

    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
        .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .setLenient()
        .create()

    private fun parse(json: String): SubsonicResponse =
        gson.fromJson(json, ApiResponse::class.java).subsonicResponse

    /** An `ok` answer whose only member besides the envelope is [member] with the JSON [value]. */
    private fun answer(member: String, value: String): SubsonicResponse =
        parse("""{"subsonic-response":{"status":"ok","version":"1.16.1","$member":$value}}""")

    private fun specExample(operation: String): SubsonicResponse {
        val fixture = FixtureLoader.load("spec-dfbfccf/$operation/example.json")
        return parse(fixture.response.body.utf8())
    }

    private fun at(iso: String): Date = Date(Instant.parse(iso).toEpochMilli())

    private fun atWithoutZone(local: String): Date =
        Date(LocalDateTime.parse(local).toInstant(ZoneOffset.UTC).toEpochMilli())

    private fun assertAllNull(vararg fields: Pair<String, Any?>) {
        val present = fields.filter { it.second != null }.map { it.first }
        assertTrue("fields that are not null: $present", present.isEmpty())
    }

    private fun assertNoEntries(entries: List<*>?) =
        assertTrue("expected no entries, found $entries", entries.isNullOrEmpty())

    private fun assertEmptyList(entries: List<*>?) {
        assertNotNull("the empty array was read as null", entries)
        assertTrue(entries!!.isEmpty())
    }

    /** The three fields the specification requires of a song: `id`, `isDir`, `title`. */
    private val requiredSong = """{"id":"s1","isDir":false,"title":"Song"}"""

    /** The fields the specification requires of an album. */
    private val requiredAlbum = """{"id":"al1","name":"Album","songCount":9,"duration":1879,"created":"2021-02-24T01:44:21+00:00"}"""

    // ------------------------------------------------------------------ Child

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun child_specificationExample_readsEveryModelledField() {
        val song = specExample("getSong").song!!

        assertEquals("082f435a363c32c57d5edb6a678a28d4", song.id)
        assertEquals("e8a0685e3f3ec6f251649af2b58b8617", song.parentId)
        assertFalse(song.isDir)
        assertEquals("\"polar expedition\"", song.title)
        assertEquals("Live at The Casbah - 2005-04-29", song.album)
        assertEquals("The New Deal", song.artist)
        assertEquals(4, song.track)
        assertEquals(2005, song.year)
        assertEquals("mf-082f435a363c32c57d5edb6a678a28d4_6410b3ce", song.coverArtId)
        assertEquals(19866778L, song.size)
        assertEquals("audio/flac", song.contentType)
        assertEquals("flac", song.suffix)
        assertEquals(at("2023-03-27T09:45:27Z"), song.starred)
        assertEquals(178, song.duration)
        assertEquals(880, song.bitrate)
        assertEquals(16, song.bitDepth)
        assertEquals(44100, song.samplingRate)
        assertEquals("The New Deal/Live at The Casbah - 2005-04-29/04 - \"polar expedition\".flac", song.path)
        assertEquals(8L, song.playCount)
        assertEquals(1, song.discNumber)
        // Nine fraction digits are sent (Navidrome style); the date is kept to the millisecond.
        assertEquals(at("2023-03-14T17:51:22.112Z"), song.created)
        assertEquals("e8a0685e3f3ec6f251649af2b58b8617", song.albumId)
        assertEquals("97e0398acf63f9fb930d7d4ce209a52b", song.artistId)
        assertEquals("music", song.type)
        assertFalse(song.isVideo)
        assertEquals("Artist 6 & Artist 7", song.albumArtist)
        assertEquals(0.1f, song.replayGain!!.trackGain)
        assertEquals(1.1f, song.replayGain!!.albumGain)
        assertEquals(9.2f, song.replayGain!!.trackPeak)
        assertEquals(9f, song.replayGain!!.albumPeak)
        assertEquals(0f, song.replayGain!!.baseGain)
    }

    @Test
    fun child_minimalAnswer_readsTheThreeRequiredFields() {
        val song = answer("song", requiredSong).song!!

        assertEquals("s1", song.id)
        assertFalse(song.isDir)
        assertEquals("Song", song.title)
        assertAllNull(
            "parentId" to song.parentId, "album" to song.album, "artist" to song.artist,
            "track" to song.track, "year" to song.year, "coverArtId" to song.coverArtId,
            "duration" to song.duration, "path" to song.path, "replayGain" to song.replayGain,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun child_missingOptionalFields_areNullAndTheOthersAreKept() {
        val song = answer(
            "song",
            """{"id":"s1","isDir":false,"title":"Song","path":"a/b.mp3","duration":100,"album":"Album"}"""
        ).song!!

        assertEquals("a/b.mp3", song.path)
        assertEquals(100, song.duration)
        assertEquals("Album", song.album)
        assertAllNull(
            "coverArtId" to song.coverArtId, "track" to song.track, "year" to song.year,
            "size" to song.size, "bitrate" to song.bitrate, "created" to song.created,
            "starred" to song.starred, "albumId" to song.albumId, "artistId" to song.artistId,
            "userRating" to song.userRating, "playCount" to song.playCount,
            "replayGain" to song.replayGain, "albumArtist" to song.albumArtist,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun child_explicitNulls_areReadAsNoValue() {
        val song = answer(
            "song",
            """{"id":"s1","isDir":false,"title":"Song","parent":null,"album":null,"artist":null,"track":null,
               "year":null,"genre":null,"coverArt":null,"size":null,"contentType":null,"suffix":null,
               "duration":null,"bitRate":null,"samplingRate":null,"bitDepth":null,"path":null,
               "userRating":null,"averageRating":null,"playCount":null,"discNumber":null,"created":null,
               "starred":null,"albumId":null,"artistId":null,"type":null,"replayGain":null,
               "displayAlbumArtist":null}"""
        ).song!!

        assertEquals("s1", song.id)
        assertAllNull(
            "parentId" to song.parentId, "album" to song.album, "artist" to song.artist,
            "track" to song.track, "year" to song.year, "genre" to song.genre,
            "coverArtId" to song.coverArtId, "size" to song.size, "contentType" to song.contentType,
            "suffix" to song.suffix, "duration" to song.duration, "bitrate" to song.bitrate,
            "samplingRate" to song.samplingRate, "bitDepth" to song.bitDepth, "path" to song.path,
            "userRating" to song.userRating, "averageRating" to song.averageRating,
            "playCount" to song.playCount, "discNumber" to song.discNumber, "created" to song.created,
            "starred" to song.starred, "albumId" to song.albumId, "artistId" to song.artistId,
            "type" to song.type, "replayGain" to song.replayGain, "albumArtist" to song.albumArtist,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun child_emptyListFields_theSongStillParses() {
        // The list fields of the OpenSubsonic Child (genres, artists, albumArtists, contributors,
        // moods) are not modelled; an empty one must not disturb the fields that are.
        val song = answer(
            "song",
            """{"id":"s1","isDir":false,"title":"Song","genres":[],"artists":[],"albumArtists":[],
               "contributors":[],"moods":[],"track":3}"""
        ).song!!

        assertEquals("s1", song.id)
        assertEquals(3, song.track)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun child_missingChildList_ofADirectoryGivesNoEntries() {
        val directory = answer("directory", """{"id":"1","name":"music"}""").directory!!

        assertNoEntries(directory.children)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun child_unknownFields_areIgnored() {
        val song = answer(
            "song",
            """{"id":"s1","isDir":false,"title":"Song","bpm":134,"comment":"c","sortName":"S",
               "futureField":{"nested":[1,2,{"x":null}]},"anotherOne":[true,false],"x-vendor":"v"}"""
        ).song!!

        assertEquals("s1", song.id)
        assertEquals("Song", song.title)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun child_numbersAndBooleansSentAsStrings_areRead() {
        // The getIndexes example of the specification writes track, year, size, duration, bitRate
        // and isDir as strings.
        val song = answer(
            "song",
            """{"id":42,"parent":7,"title":"Song","isDir":"false","isVideo":"false","track":"7","year":"1978",
               "size":"8421341","duration":"146","bitRate":"128","samplingRate":"44100","bitDepth":"16",
               "userRating":"4","averageRating":"4.5","playCount":"12","discNumber":"2"}"""
        ).song!!

        assertEquals("42", song.id)
        assertEquals("7", song.parentId)
        assertFalse(song.isDir)
        assertFalse(song.isVideo)
        assertEquals(7, song.track)
        assertEquals(1978, song.year)
        assertEquals(8421341L, song.size)
        assertEquals(146, song.duration)
        assertEquals(128, song.bitrate)
        assertEquals(44100, song.samplingRate)
        assertEquals(16, song.bitDepth)
        assertEquals(4, song.userRating)
        assertEquals(4.5, song.averageRating)
        assertEquals(12L, song.playCount)
        assertEquals(2, song.discNumber)
    }

    @Test
    @SpecRequirement("SUB-RESP-007")
    fun child_emptyDateStrings_areReadAsNoDate() {
        val song = answer(
            "song",
            """{"id":"s1","isDir":false,"title":"Song","starred":"","created":"","played":""}"""
        ).song!!

        assertNull(song.starred)
        assertNull(song.created)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun child_isoDates_withOffsetFractionOrNoZone_areRead() {
        val song = answer(
            "song",
            """{"id":"s1","isDir":false,"title":"Song","created":"2021-07-22T02:09:31+02:00",
               "starred":"2013-11-02T12:30:00"}"""
        ).song!!

        assertEquals(at("2021-07-22T00:09:31Z"), song.created)
        // The getIndexes example writes a star date without a zone: read as UTC.
        assertEquals(atWithoutZone("2013-11-02T12:30:00"), song.starred)
    }

    // --------------------------------------------------------------- AlbumID3

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun albumID3_specificationExample_readsBothAlbums() {
        val albums = specExample("getAlbumList2").albumList2!!.albums!!

        assertEquals(listOf("200000021", "200000012"), albums.map { it.id })
        val first = albums[0]
        assertEquals("Forget and Remember", first.name)
        assertEquals("Comfort Fit", first.artist)
        assertEquals("100000036", first.artistId)
        assertEquals("al-200000021", first.coverArtId)
        assertEquals(20, first.songCount)
        assertEquals(4248, first.duration)
        assertEquals(0L, first.playCount)
        assertEquals(2005, first.year)
        assertEquals("Hip-Hop", first.genre)
        assertEquals(at("2021-07-22T02:09:31Z"), first.created)
        assertEquals("Various Artists", albums[1].artist)
        assertEquals(2012, albums[1].year)
    }

    @Test
    fun albumID3_minimalAnswer_readsTheRequiredFields() {
        val album = answer("albumList2", """{"album":[$requiredAlbum]}""").albumList2!!.albums!![0]

        assertEquals("al1", album.id)
        assertEquals("Album", album.name)
        assertEquals(9, album.songCount)
        assertEquals(1879, album.duration)
        assertEquals(at("2021-02-24T01:44:21Z"), album.created)
        assertAllNull(
            "artist" to album.artist, "artistId" to album.artistId, "coverArtId" to album.coverArtId,
            "genre" to album.genre, "starred" to album.starred,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun albumID3_missingOptionalFields_areNullOrZero() {
        val album = answer(
            "albumList2",
            """{"album":[{"id":"al1","name":"Album","artist":"Someone"}]}"""
        ).albumList2!!.albums!![0]

        assertEquals("Someone", album.artist)
        assertAllNull(
            "artistId" to album.artistId, "coverArtId" to album.coverArtId, "genre" to album.genre,
            "starred" to album.starred, "created" to album.created, "musicBrainzId" to album.musicBrainzId,
            "displayArtist" to album.displayArtist, "sortName" to album.sortName,
            "releaseDate" to album.releaseDate, "isCompilation" to album.isCompilation,
        )
        assertEquals(0, album.year)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun albumID3_explicitNulls_areReadAsNoValue() {
        val album = answer(
            "albumList2",
            """{"album":[{"id":"al1","name":"Album","artist":null,"artistId":null,"coverArt":null,
               "songCount":null,"duration":null,"playCount":null,"created":null,"starred":null,
               "year":null,"genre":null,"played":null,"userRating":null,"recordLabels":null,
               "musicBrainzId":null,"genres":null,"artists":null,"displayArtist":null,
               "releaseTypes":null,"moods":null,"sortName":null,"originalReleaseDate":null,
               "releaseDate":null,"isCompilation":null,"discTitles":null}]}"""
        ).albumList2!!.albums!![0]

        assertEquals("al1", album.id)
        assertAllNull(
            "artist" to album.artist, "artistId" to album.artistId, "coverArtId" to album.coverArtId,
            "songCount" to album.songCount, "duration" to album.duration, "playCount" to album.playCount,
            "created" to album.created, "starred" to album.starred, "genre" to album.genre,
            "played" to album.played, "userRating" to album.userRating,
            "recordLabels" to album.recordLabels, "musicBrainzId" to album.musicBrainzId,
            "genres" to album.genres, "artists" to album.artists, "displayArtist" to album.displayArtist,
            "releaseTypes" to album.releaseTypes, "moods" to album.moods, "sortName" to album.sortName,
            "originalReleaseDate" to album.originalReleaseDate, "releaseDate" to album.releaseDate,
            "isCompilation" to album.isCompilation, "discTitles" to album.discTitles,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun albumID3_emptyLists_areReadAsEmpty() {
        val album = answer(
            "albumList2",
            """{"album":[{"id":"al1","name":"Album","recordLabels":[],"genres":[],"artists":[],
               "releaseTypes":[],"moods":[],"discTitles":[]}]}"""
        ).albumList2!!.albums!![0]

        assertEmptyList(album.recordLabels)
        assertEmptyList(album.genres)
        assertEmptyList(album.artists)
        assertEmptyList(album.releaseTypes)
        assertEmptyList(album.moods)
        assertEmptyList(album.discTitles)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun albumID3_missingLists_giveNoEntries() {
        val album = answer("albumList2", """{"album":[$requiredAlbum]}""").albumList2!!.albums!![0]

        assertNoEntries(album.recordLabels)
        assertNoEntries(album.genres)
        assertNoEntries(album.artists)
        assertNoEntries(album.releaseTypes)
        assertNoEntries(album.moods)
        assertNoEntries(album.discTitles)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun albumID3_unknownFields_areIgnoredAndTheOpenSubsonicOnesAreRead() {
        // Built from the field table of Responses/AlbumID3.md (the page's JSON example is not valid JSON).
        val album = answer(
            "albumList2",
            """{"album":[{"id":"al1","name":"Album","title":"Album","isDir":true,"futureField":{"a":[1]},
               "displayArtist":"A feat. B","sortName":"album","isCompilation":true,
               "releaseTypes":["Album","Live"],"moods":["slow"],
               "genres":[{"name":"Hip-Hop"}],"artists":[{"id":"ar-1","name":"A"}],
               "recordLabels":[{"name":"Label"}],
               "releaseDate":{"year":2005,"month":7,"day":22},
               "originalReleaseDate":{"year":2004},
               "discTitles":[{"disc":1,"title":"One"},{"disc":2,"title":"Two"}]}]}"""
        ).albumList2!!.albums!![0]

        assertEquals("A feat. B", album.displayArtist)
        assertEquals("album", album.sortName)
        assertEquals(true, album.isCompilation)
        assertEquals(listOf("Album", "Live"), album.releaseTypes)
        assertEquals(listOf("slow"), album.moods)
        assertEquals(listOf("Hip-Hop"), album.genres!!.map { it.name })
        assertEquals(listOf("ar-1"), album.artists!!.map { it.id })
        assertEquals(listOf("Label"), album.recordLabels!!.map { it.name })
        assertEquals(2005, album.releaseDate!!.year)
        assertEquals(7, album.releaseDate!!.month)
        assertEquals(22, album.releaseDate!!.day)
        assertEquals(2004, album.originalReleaseDate!!.year)
        assertEquals(listOf("One", "Two"), album.discTitles!!.map { it.title })
        assertEquals(listOf(1, 2), album.discTitles!!.map { it.disc })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun albumID3_numbersSentAsStrings_areRead() {
        val album = answer(
            "albumList2",
            """{"album":[{"id":7,"name":"Album","artistId":9,"songCount":"9","duration":"1879",
               "playCount":"3","year":"2012","userRating":"4","isCompilation":"true"}]}"""
        ).albumList2!!.albums!![0]

        assertEquals("7", album.id)
        assertEquals("9", album.artistId)
        assertEquals(9, album.songCount)
        assertEquals(1879, album.duration)
        assertEquals(3L, album.playCount)
        assertEquals(2012, album.year)
        assertEquals(4, album.userRating)
        assertEquals(true, album.isCompilation)
    }

    @Test
    @SpecRequirement("SUB-RESP-007")
    fun albumID3_emptyDateStrings_areReadAsNoDate() {
        val album = answer(
            "albumList2",
            """{"album":[{"id":"al1","name":"Album","created":"","starred":"","played":""}]}"""
        ).albumList2!!.albums!![0]

        assertNull(album.created)
        assertNull(album.starred)
        assertNull(album.played)
    }

    // --------------------------------------------------------------- ArtistID3

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun artistID3_specificationExample_readsTheStarredArtist() {
        val artist = specExample("getStarred2").starred2!!.artists!!.single()

        assertEquals("37ec820ca7193e17040c98f7da7c4b51", artist.id)
        assertEquals("2 Mello", artist.name)
        assertEquals("ar-37ec820ca7193e17040c98f7da7c4b51_0", artist.coverArtId)
        assertEquals(1, artist.albumCount)
        assertEquals(at("2017-04-11T10:42:50.842Z"), artist.starred)
    }

    @Test
    fun artistID3_minimalAnswer_readsIdAndName() {
        val artist = answer("starred2", """{"artist":[{"id":"ar1","name":"Artist"}]}""")
            .starred2!!.artists!!.single()

        assertEquals("ar1", artist.id)
        assertEquals("Artist", artist.name)
        assertEquals(0, artist.albumCount)
        assertAllNull("coverArtId" to artist.coverArtId, "starred" to artist.starred)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun artistID3_missingOptionalFields_areNullOrZero() {
        val artist = answer("starred2", """{"artist":[{"id":"ar1","name":"Artist","coverArt":"ar-1"}]}""")
            .starred2!!.artists!!.single()

        assertEquals("ar-1", artist.coverArtId)
        assertEquals(0, artist.albumCount)
        assertNull(artist.starred)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun artistID3_explicitNulls_areReadAsNoValue() {
        val artist = answer(
            "starred2",
            """{"artist":[{"id":"ar1","name":null,"coverArt":null,"albumCount":null,"starred":null}]}"""
        ).starred2!!.artists!!.single()

        assertEquals("ar1", artist.id)
        assertAllNull("name" to artist.name, "coverArtId" to artist.coverArtId, "starred" to artist.starred)
        assertEquals(0, artist.albumCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun artistID3_emptyArtistList_givesNoArtists() {
        assertEmptyList(answer("starred2", """{"artist":[]}""").starred2!!.artists)
        assertEmptyList(answer("searchResult3", """{"artist":[]}""").searchResult3!!.artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun artistID3_missingArtistList_givesNoArtists() {
        assertNoEntries(answer("starred2", "{}").starred2!!.artists)
        assertNoEntries(answer("searchResult3", "{}").searchResult3!!.artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun artistID3_unknownFields_areIgnored() {
        // artistImageUrl, userRating, musicBrainzId, sortName and roles are OpenSubsonic fields the model does not read.
        val artist = answer(
            "starred2",
            """{"artist":[{"id":"ar1","name":"Artist","artistImageUrl":"https://demo.org/image.jpg",
               "userRating":5,"musicBrainzId":"x","sortName":"artist","roles":["main","composer"],
               "futureField":{"a":null}}]}"""
        ).starred2!!.artists!!.single()

        assertEquals("ar1", artist.id)
        assertEquals("Artist", artist.name)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun artistID3_numbersSentAsStrings_areRead() {
        val artist = answer("starred2", """{"artist":[{"id":12,"name":"Artist","albumCount":"3"}]}""")
            .starred2!!.artists!!.single()

        assertEquals("12", artist.id)
        assertEquals(3, artist.albumCount)
    }

    // -------------------------------------------------------------- ArtistsID3

    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun artistsID3_specificationExample_readsTwoGroupsAndTheArticles() {
        val artists = specExample("getArtists").artists!!

        assertEquals("The An A Die Das Ein Eine Les Le La", artists.ignoredArticles)
        assertEquals(listOf("C", "I"), artists.indices!!.map { it.name })
        assertEquals(listOf("CARNÚN", "Chi.Otic"), artists.indices!![0].artists!!.map { it.name })
        assertEquals(listOf("100000016", "100000027"), artists.indices!![0].artists!!.map { it.id })
        assertEquals(listOf(1, 0), artists.indices!![0].artists!!.map { it.albumCount })
        assertEquals("ar-100000016", artists.indices!![0].artists!![0].coverArtId)
        assertEquals(listOf("IOK-1"), artists.indices!![1].artists!!.map { it.name })
    }

    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun artistsID3_minimalAnswer_isAnEmptyLibrary() {
        val artists = answer("artists", """{"ignoredArticles":""}""").artists!!

        assertEquals("", artists.ignoredArticles)
        assertNoEntries(artists.indices)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun artistsID3_missingOptionalFields_areNull() {
        val artists = answer("artists", """{"index":[{"name":"A","artist":[{"id":"1","name":"ABBA"}]}]}""").artists!!

        assertNull(artists.ignoredArticles)
        assertNull(artists.lastModified)
        assertEquals(1, artists.indices!!.size)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun artistsID3_explicitNulls_areReadAsNoValue() {
        val artists = answer("artists", """{"ignoredArticles":null,"lastModified":null,"index":null}""").artists!!

        assertAllNull(
            "ignoredArticles" to artists.ignoredArticles, "lastModified" to artists.lastModified,
            "indices" to artists.indices,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun artistsID3_emptyLists_areReadAsEmpty() {
        assertEmptyList(answer("artists", """{"ignoredArticles":"","index":[]}""").artists!!.indices)

        val group = answer("artists", """{"index":[{"name":"A","artist":[]}]}""").artists!!.indices!!.single()
        assertEquals("A", group.name)
        assertEmptyList(group.artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun artistsID3_missingLists_giveNoEntries() {
        assertNoEntries(answer("artists", "{}").artists!!.indices)

        val group = answer("artists", """{"index":[{"name":"A"}]}""").artists!!.indices!!.single()
        assertNoEntries(group.artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun artistsID3_unknownFields_areIgnored() {
        val artists = answer(
            "artists",
            """{"ignoredArticles":"The","lastModified":1,"musicFolderId":"4","futureField":[{"a":1}],
               "index":[{"name":"A","artist":[{"id":"1","name":"ABBA","sortName":"abba"}],"extra":true}]}"""
        ).artists!!

        assertEquals("The", artists.ignoredArticles)
        assertEquals("ABBA", artists.indices!!.single().artists!!.single().name)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun artistsID3_numbersSentAsStrings_areRead() {
        val artists = answer(
            "artists",
            """{"lastModified":"237462836472342","index":[{"name":"A","artist":[{"id":1,"name":"ABBA","albumCount":"2"}]}]}"""
        ).artists!!

        assertEquals(237462836472342L, artists.lastModified)
        val artist = artists.indices!!.single().artists!!.single()
        assertEquals("1", artist.id)
        assertEquals(2, artist.albumCount)
    }

    // ------------------------------------------------------------------- Index

    /**
     * The getIndexes example of the specification (commit dfbfccf) sends the single artist of its
     * second group as an object (`"artist": {...}`), not as a one-element array: the shape the
     * original Subsonic JSON writer gave a list of one. The model reads `artist` as a list, so
     * this verbatim example does not parse. No assessment finding covers it (the evidence note
     * `evidence/cithara-browsing-search.md:454` lists it as an untested risk); it is follow-up
     * FU-35 (tolerant list reading), not scheduled.
     */
    private fun getIndexesExampleWithTheSingleArtistInAnArray(): SubsonicResponse {
        val fixture = FixtureLoader.load("spec-dfbfccf/getIndexes/example.json")
        val root = JsonParser.parseString(fixture.response.body.utf8()).asJsonObject
        val group = root.getAsJsonObject("subsonic-response").getAsJsonObject("indexes")
            .getAsJsonArray("index")[1].asJsonObject
        group.add("artist", JsonArray().apply { add(group.get("artist")) })
        return parse(root.toString())
    }

    @Test
    @Ignore("FU-35: the specification example sends a single artist as an object; no supported server does (evidence/cithara-browsing-search.md:454); tolerant list reading not scheduled")
    @SpecRequirement("SUB-BROWSE-002")
    fun index_specificationExampleVerbatim_readsASingleArtistSentAsAnObject() {
        val groups = specExample("getIndexes").indexes!!.indices!!

        assertEquals(listOf("A", "B"), groups.map { it.name })
        assertEquals(listOf("Bob Dylan"), groups[1].artists!!.map { it.name })
        assertEquals(listOf("4"), groups[1].artists!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun index_specificationExample_readsBothGroupsWithTheirArtists() {
        val groups = getIndexesExampleWithTheSingleArtistInAnArray().indexes!!.indices!!

        assertEquals(listOf("A", "B"), groups.map { it.name })
        assertEquals(listOf("ABBA", "Alanis Morisette", "Alphaville"), groups[0].artists!!.map { it.name })
        assertEquals(listOf("1", "2", "3"), groups[0].artists!!.map { it.id })
        assertEquals(atWithoutZone("2013-11-02T12:30:00"), groups[0].artists!![2].starred)
        assertEquals(listOf("Bob Dylan"), groups[1].artists!!.map { it.name })
        assertEquals(listOf("4"), groups[1].artists!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun index_minimalAnswer_readsANameAndOneArtist() {
        val group = answer("indexes", """{"index":[{"name":"A","artist":[{"id":"1","name":"ABBA"}]}]}""")
            .indexes!!.indices!!.single()

        assertEquals("A", group.name)
        assertEquals(listOf("ABBA"), group.artists!!.map { it.name })
        assertAllNull("starred" to group.artists!![0].starred, "userRating" to group.artists!![0].userRating)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun index_missingOptionalFields_areNull() {
        val group = answer("indexes", """{"index":[{"artist":[{"id":"1","name":"ABBA"}]}]}""")
            .indexes!!.indices!!.single()

        assertNull(group.name)
        val artist = group.artists!!.single()
        assertAllNull(
            "starred" to artist.starred, "userRating" to artist.userRating,
            "averageRating" to artist.averageRating,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun index_explicitNulls_areReadAsNoValue() {
        val group = answer(
            "indexes",
            """{"index":[{"name":null,"artist":[{"id":"1","name":null,"starred":null,"userRating":null,"averageRating":null}]},
               {"name":"B","artist":null}]}"""
        ).indexes!!.indices!!

        assertNull(group[0].name)
        val artist = group[0].artists!!.single()
        assertAllNull(
            "name" to artist.name, "starred" to artist.starred, "userRating" to artist.userRating,
            "averageRating" to artist.averageRating,
        )
        assertEquals("B", group[1].name)
        assertNull(group[1].artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun index_emptyArtistList_isReadAsEmpty() {
        val group = answer("indexes", """{"index":[{"name":"A","artist":[]}]}""").indexes!!.indices!!.single()

        assertEquals("A", group.name)
        assertEmptyList(group.artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun index_missingArtistList_givesNoEntries() {
        val group = answer("indexes", """{"index":[{"name":"A"}]}""").indexes!!.indices!!.single()

        assertNoEntries(group.artists)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun index_unknownFields_areIgnored() {
        val group = answer(
            "indexes",
            """{"index":[{"name":"A","futureField":[1,2],"artist":[{"id":"1","name":"ABBA","musicBrainzId":"x","roles":["main"]}]}]}"""
        ).indexes!!.indices!!.single()

        assertEquals("A", group.name)
        assertEquals("ABBA", group.artists!!.single().name)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun index_numbersSentAsStrings_areRead() {
        val artist = answer(
            "indexes",
            """{"index":[{"name":"A","artist":[{"id":1,"name":"ABBA","userRating":"4","averageRating":"4.5"}]}]}"""
        ).indexes!!.indices!!.single().artists!!.single()

        assertEquals("1", artist.id)
        assertEquals(4, artist.userRating)
        assertEquals(4.5, artist.averageRating)
    }

    // ----------------------------------------------------------------- Indexes

    @Test
    @Ignore("FU-35: the specification example sends a single artist as an object; no supported server does (evidence/cithara-browsing-search.md:454); tolerant list reading not scheduled")
    @SpecRequirement("SUB-RESP-004", "SUB-BROWSE-002")
    fun indexes_specificationExampleVerbatim_parsesAsAWhole() {
        val indexes = specExample("getIndexes").indexes!!

        assertEquals(2, indexes.shortcuts!!.size)
        assertEquals(2, indexes.indices!!.size)
        assertEquals(2, indexes.children!!.size)
    }

    @Test
    @SpecRequirement("SUB-RESP-004", "SUB-BROWSE-002", "SUB-RESP-005")
    fun indexes_specificationExample_readsShortcutsGroupsAndRootSongs() {
        val indexes = getIndexesExampleWithTheSingleArtistInAnArray().indexes!!

        assertEquals(listOf("11", "10"), indexes.shortcuts!!.map { it.id })
        assertEquals(listOf("Audio books", "Podcasts"), indexes.shortcuts!!.map { it.name })
        assertEquals(2, indexes.indices!!.size)
        assertEquals(237462836472342L, indexes.lastModified)
        assertEquals("The El La Los Las Le Les", indexes.ignoredArticles)

        val songs = indexes.children!!
        assertEquals(listOf("111", "112"), songs.map { it.id })
        assertEquals(listOf("Dancing Queen", "Money, Money, Money"), songs.map { it.title })
        assertEquals(listOf("11", "11"), songs.map { it.parentId })
        assertTrue(songs.none { it.isDir })
        assertEquals(7, songs[0].track)
        assertEquals(1978, songs[0].year)
        assertEquals(8421341L, songs[0].size)
        assertEquals(146, songs[0].duration)
        assertEquals(128, songs[0].bitrate)
        assertEquals("audio/flac", songs[1].contentType)
        assertEquals("audio/mpeg", songs[1].transcodedContentType)
        assertEquals("mp3", songs[1].transcodedSuffix)
        assertEquals("ABBA/Arrival/Money, Money, Money.mp3", songs[1].path)
    }

    @Test
    @SpecRequirement("SUB-RESP-004", "SUB-BROWSE-002")
    fun indexes_minimalAnswer_readsTheRequiredFields() {
        val indexes = answer("indexes", """{"lastModified":0,"ignoredArticles":""}""").indexes!!

        assertEquals(0L, indexes.lastModified)
        assertEquals("", indexes.ignoredArticles)
        assertNoEntries(indexes.shortcuts)
        assertNoEntries(indexes.indices)
        assertNoEntries(indexes.children)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun indexes_missingOptionalFields_areNullOrZero() {
        val indexes = answer("indexes", """{"index":[{"name":"A","artist":[{"id":"1","name":"ABBA"}]}]}""").indexes!!

        assertNull(indexes.ignoredArticles)
        assertEquals(0L, indexes.lastModified)
        assertEquals(1, indexes.indices!!.size)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun indexes_explicitNulls_areReadAsNoValue() {
        val indexes = answer(
            "indexes",
            """{"shortcut":null,"index":null,"child":null,"lastModified":null,"ignoredArticles":null}"""
        ).indexes!!

        assertAllNull(
            "shortcuts" to indexes.shortcuts, "indices" to indexes.indices, "children" to indexes.children,
            "ignoredArticles" to indexes.ignoredArticles,
        )
        assertEquals(0L, indexes.lastModified)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun indexes_emptyLists_areReadAsEmpty() {
        val indexes = answer("indexes", """{"shortcut":[],"index":[],"child":[]}""").indexes!!

        assertEmptyList(indexes.shortcuts)
        assertEmptyList(indexes.indices)
        assertEmptyList(indexes.children)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-004")
    fun indexes_missingLists_giveNoEntriesAndTheRootSongsKeyIsChild() {
        val onlyIndex = answer("indexes", """{"index":[{"name":"A"}]}""").indexes!!
        assertNoEntries(onlyIndex.shortcuts)
        assertNoEntries(onlyIndex.children)

        // The songs stored at the root of a folder (LMS, Nextcloud Music) come under `child`.
        val onlySongs = answer("indexes", """{"child":[$requiredSong]}""").indexes!!
        assertNoEntries(onlySongs.indices)
        assertEquals(listOf("s1"), onlySongs.children!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun indexes_unknownFields_areIgnored() {
        val indexes = answer(
            "indexes",
            """{"shortcut":[{"id":"11","name":"Audio books"}],"futureField":{"a":[1]},"musicFolderId":"4",
               "lastModified":5,"ignoredArticles":"The"}"""
        ).indexes!!

        assertEquals(listOf("11"), indexes.shortcuts!!.map { it.id })
        assertEquals(5L, indexes.lastModified)
        assertEquals("The", indexes.ignoredArticles)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun indexes_numbersSentAsStrings_areRead() {
        val indexes = answer(
            "indexes",
            """{"lastModified":"237462836472342","shortcut":[{"id":11,"name":"Audio books"}],
               "child":[{"id":111,"parent":11,"title":"Dancing Queen","isDir":"false","track":"7","year":"1978",
               "size":"8421341","duration":"146","bitRate":"128"}]}"""
        ).indexes!!

        assertEquals(237462836472342L, indexes.lastModified)
        assertEquals("11", indexes.shortcuts!!.single().id)
        val song = indexes.children!!.single()
        assertEquals("111", song.id)
        assertFalse(song.isDir)
        assertEquals(7, song.track)
        assertEquals(1978, song.year)
        assertEquals(8421341L, song.size)
        assertEquals(146, song.duration)
        assertEquals(128, song.bitrate)
    }

    // --------------------------------------------------------------- Directory

    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun directory_specificationExample_readsTheFolderAndItsTwoChildren() {
        val directory = specExample("getMusicDirectory").directory!!

        assertEquals("1", directory.id)
        assertEquals("music", directory.name)
        val children = directory.children!!
        assertEquals(listOf("100000016", "100000027"), children.map { it.id })
        assertEquals(listOf("CARNÚN", "Chi.Otic"), children.map { it.title })
        assertEquals(listOf("1", "1"), children.map { it.parentId })
        assertTrue(children.all { it.isDir })
        assertEquals("ar-100000016", children[0].coverArtId)
        assertEquals("CARNÚN", children[0].artist)
    }

    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun directory_minimalAnswer_readsIdAndName() {
        val directory = answer("directory", """{"id":"1","name":"music"}""").directory!!

        assertEquals("1", directory.id)
        assertEquals("music", directory.name)
        assertNoEntries(directory.children)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun directory_missingOptionalFields_areNull() {
        val directory = answer("directory", """{"id":"1","name":"music","child":[$requiredSong]}""").directory!!

        assertAllNull(
            "parentId" to directory.parentId, "starred" to directory.starred,
            "userRating" to directory.userRating, "averageRating" to directory.averageRating,
            "playCount" to directory.playCount,
        )
        assertEquals(1, directory.children!!.size)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun directory_explicitNulls_areReadAsNoValue() {
        val directory = answer(
            "directory",
            """{"id":"1","name":null,"parent":null,"starred":null,"userRating":null,"averageRating":null,
               "playCount":null,"child":null}"""
        ).directory!!

        assertEquals("1", directory.id)
        assertAllNull(
            "name" to directory.name, "parentId" to directory.parentId, "starred" to directory.starred,
            "userRating" to directory.userRating, "averageRating" to directory.averageRating,
            "playCount" to directory.playCount, "children" to directory.children,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun directory_emptyChildList_isReadAsEmpty() {
        assertEmptyList(answer("directory", """{"id":"1","name":"music","child":[]}""").directory!!.children)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun directory_missingChildList_givesNoEntries() {
        assertNoEntries(answer("directory", """{"id":"1","name":"music","parent":"0"}""").directory!!.children)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun directory_unknownFields_areIgnored() {
        val directory = answer(
            "directory",
            """{"id":"1","name":"music","parent":"0","futureField":{"a":[1]},"songCount":3,"child":[$requiredSong]}"""
        ).directory!!

        assertEquals("0", directory.parentId)
        assertEquals(1, directory.children!!.size)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun directory_numbersSentAsStrings_areRead() {
        val directory = answer(
            "directory",
            """{"id":1,"name":"music","parent":0,"userRating":"3","averageRating":"3.5","playCount":"9",
               "child":[{"id":5,"title":"T","isDir":"true","track":"2"}]}"""
        ).directory!!

        assertEquals("1", directory.id)
        assertEquals("0", directory.parentId)
        assertEquals(3, directory.userRating)
        assertEquals(3.5, directory.averageRating)
        assertEquals(9L, directory.playCount)
        val child = directory.children!!.single()
        assertEquals("5", child.id)
        assertTrue(child.isDir)
        assertEquals(2, child.track)
    }

    // ------------------------------------------------------------- MusicFolder

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun musicFolder_specificationExample_readsNumericIdsAsText() {
        val folders = specExample("getMusicFolders").musicFolders!!.musicFolders!!

        assertEquals(listOf("1", "4"), folders.map { it.id })
        assertEquals(listOf("music", "upload"), folders.map { it.name })
    }

    @Test
    fun musicFolder_minimalAnswer_readsTheId() {
        val folder = answer("musicFolders", """{"musicFolder":[{"id":1}]}""").musicFolders!!.musicFolders!!.single()

        assertEquals("1", folder.id)
        assertNull(folder.name)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun musicFolder_missingOptionalName_isNull() {
        val folders = answer("musicFolders", """{"musicFolder":[{"id":1,"name":"music"},{"id":2}]}""")
            .musicFolders!!.musicFolders!!

        assertEquals("music", folders[0].name)
        assertNull(folders[1].name)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun musicFolder_explicitNulls_areReadAsNoValue() {
        val folder = answer("musicFolders", """{"musicFolder":[{"id":null,"name":null}]}""")
            .musicFolders!!.musicFolders!!.single()

        assertAllNull("id" to folder.id, "name" to folder.name)
        assertNull(answer("musicFolders", """{"musicFolder":null}""").musicFolders!!.musicFolders)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun musicFolder_emptyList_isReadAsEmpty() {
        assertEmptyList(answer("musicFolders", """{"musicFolder":[]}""").musicFolders!!.musicFolders)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun musicFolder_missingList_givesNoEntries() {
        assertNoEntries(answer("musicFolders", "{}").musicFolders!!.musicFolders)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun musicFolder_unknownFields_areIgnored() {
        val folder = answer(
            "musicFolders",
            """{"futureField":[1],"musicFolder":[{"id":1,"name":"music","path":"/srv","extra":{"a":1}}]}"""
        ).musicFolders!!.musicFolders!!.single()

        assertEquals("1", folder.id)
        assertEquals("music", folder.name)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun musicFolder_idSentAsStringOrNumber_isAlwaysText() {
        val folders = answer("musicFolders", """{"musicFolder":[{"id":"1","name":"a"},{"id":4,"name":"b"}]}""")
            .musicFolders!!.musicFolders!!

        assertEquals(listOf("1", "4"), folders.map { it.id })
    }

    // ------------------------------------------------------------------- Genre

    @Test
    fun genre_specificationExample_readsSevenGenres() {
        val genres = specExample("getGenres").genres!!.genres!!

        assertEquals(
            listOf("Punk", "Dark Ambient", "Noise", "Electronica", "Dance", "Electronic", "Hip-Hop"),
            genres.map { it.genre },
        )
        assertEquals(listOf(1, 4, 6, 11, 11, 12, 20), genres.map { it.songCount })
        assertTrue(genres.all { it.albumCount == 1 })
    }

    @Test
    fun genre_minimalAnswer_readsTheRequiredFields() {
        val genre = answer("genres", """{"genre":[{"songCount":1,"albumCount":2,"value":"Rock"}]}""")
            .genres!!.genres!!.single()

        assertEquals("Rock", genre.genre)
        assertEquals(1, genre.songCount)
        assertEquals(2, genre.albumCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun genre_missingCounts_areZero() {
        val genre = answer("genres", """{"genre":[{"value":"Rock"}]}""").genres!!.genres!!.single()

        assertEquals("Rock", genre.genre)
        assertEquals(0, genre.songCount)
        assertEquals(0, genre.albumCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun genre_explicitNulls_areReadAsNoValue() {
        val genre = answer("genres", """{"genre":[{"songCount":null,"albumCount":null,"value":null}]}""")
            .genres!!.genres!!.single()

        assertNull(genre.genre)
        assertEquals(0, genre.songCount)
        assertEquals(0, genre.albumCount)
        assertNull(answer("genres", """{"genre":null}""").genres!!.genres)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun genre_emptyList_isReadAsEmpty() {
        assertEmptyList(answer("genres", """{"genre":[]}""").genres!!.genres)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun genre_missingList_givesNoEntries() {
        assertNoEntries(answer("genres", "{}").genres!!.genres)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun genre_unknownFields_areIgnored() {
        val genre = answer(
            "genres",
            """{"futureField":1,"genre":[{"songCount":1,"albumCount":1,"value":"Rock","name":"Rock","extra":[1]}]}"""
        ).genres!!.genres!!.single()

        assertEquals("Rock", genre.genre)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun genre_numbersSentAsStrings_areRead() {
        val genre = answer("genres", """{"genre":[{"songCount":"5","albumCount":"2","value":"Rock"}]}""")
            .genres!!.genres!!.single()

        assertEquals(5, genre.songCount)
        assertEquals(2, genre.albumCount)
    }

    // -------------------------------------------------------------- AlbumList2

    @Test
    @SpecRequirement("SUB-LIST-001")
    fun albumList2_specificationExample_readsTwoAlbums() {
        val list = specExample("getAlbumList2").albumList2!!

        assertEquals(2, list.albums!!.size)
        assertEquals(listOf("Forget and Remember", "Buried in Nausea"), list.albums!!.map { it.name })
    }

    @Test
    @SpecRequirement("SUB-LIST-001")
    fun albumList2_minimalAnswer_readsOneAlbum() {
        val list = answer("albumList2", """{"album":[$requiredAlbum]}""").albumList2!!

        assertEquals(listOf("al1"), list.albums!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun albumList2_missingOptionalFieldsOfAnAlbum_doNotFailTheList() {
        val list = answer("albumList2", """{"album":[{"id":"a"},{"id":"b","name":"B"}]}""").albumList2!!

        assertEquals(listOf("a", "b"), list.albums!!.map { it.id })
        assertNull(list.albums!![0].name)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun albumList2_explicitNulls_areReadAsNoValue() {
        assertNull(answer("albumList2", """{"album":null}""").albumList2!!.albums)
        assertNull(parse("""{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":null}}""").albumList2)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun albumList2_emptyList_isReadAsEmpty() {
        assertEmptyList(answer("albumList2", """{"album":[]}""").albumList2!!.albums)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun albumList2_missingListAndMissingMember_giveNoAlbums() {
        // Servers answer an empty page as `albumList2: {}` or leave the member out.
        assertNoEntries(answer("albumList2", "{}").albumList2!!.albums)
        val withoutMember = parse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
        assertNull(withoutMember.albumList2)
        assertEquals("ok", withoutMember.status)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun albumList2_unknownFields_areIgnored() {
        val list = answer(
            "albumList2",
            """{"total":100,"futureField":{"a":[1]},"album":[{"id":"a","name":"A","extra":[true]}]}"""
        ).albumList2!!

        assertEquals(listOf("a"), list.albums!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun albumList2_numbersSentAsStrings_areRead() {
        val list = answer(
            "albumList2",
            """{"album":[{"id":1,"name":"A","songCount":"9","duration":"1879","year":"2012","playCount":"3"}]}"""
        ).albumList2!!

        val album = list.albums!!.single()
        assertEquals("1", album.id)
        assertEquals(9, album.songCount)
        assertEquals(1879, album.duration)
        assertEquals(2012, album.year)
        assertEquals(3L, album.playCount)
    }

    // ----------------------------------------------------------------- Starred2

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun starred2_specificationExample_readsOneArtistOneAlbumOneSong() {
        val starred = specExample("getStarred2").starred2!!

        assertEquals(listOf("2 Mello"), starred.artists!!.map { it.name })
        assertEquals(listOf("8-bit lagerfeuer"), starred.albums!!.map { it.name })
        assertEquals(at("2023-03-22T01:51:06Z"), starred.albums!![0].starred)
        assertEquals(97L, starred.albums!![0].playCount)
        assertEquals(listOf("\"polar expedition\""), starred.songs!!.map { it.title })
        assertEquals(at("2023-03-27T09:45:27Z"), starred.songs!![0].starred)
        assertEquals("audio/flac", starred.songs!![0].contentType)
    }

    @Test
    fun starred2_minimalAnswer_readsOnlyTheSongs() {
        val starred = answer("starred2", """{"song":[$requiredSong]}""").starred2!!

        assertEquals(listOf("s1"), starred.songs!!.map { it.id })
        assertNoEntries(starred.artists)
        assertNoEntries(starred.albums)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun starred2_missingOptionalFields_ofItsEntries_doNotFailTheAnswer() {
        val starred = answer(
            "starred2",
            """{"artist":[{"id":"ar1"}],"album":[{"id":"al1"}],"song":[{"id":"s1"}]}"""
        ).starred2!!

        assertEquals(listOf("ar1"), starred.artists!!.map { it.id })
        assertEquals(listOf("al1"), starred.albums!!.map { it.id })
        assertEquals(listOf("s1"), starred.songs!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun starred2_explicitNulls_areReadAsNoValue() {
        val starred = answer("starred2", """{"artist":null,"album":null,"song":null}""").starred2!!

        assertAllNull("artists" to starred.artists, "albums" to starred.albums, "songs" to starred.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun starred2_emptyLists_areReadAsEmpty() {
        val starred = answer("starred2", """{"artist":[],"album":[],"song":[]}""").starred2!!

        assertEmptyList(starred.artists)
        assertEmptyList(starred.albums)
        assertEmptyList(starred.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun starred2_missingLists_giveNoEntries() {
        val starred = answer("starred2", "{}").starred2!!

        assertNoEntries(starred.artists)
        assertNoEntries(starred.albums)
        assertNoEntries(starred.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun starred2_unknownFields_areIgnored() {
        val starred = answer(
            "starred2",
            """{"futureField":[{"a":1}],"video":[{"id":"v1"}],"song":[$requiredSong]}"""
        ).starred2!!

        assertEquals(listOf("s1"), starred.songs!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun starred2_numbersSentAsStrings_areRead() {
        val starred = answer(
            "starred2",
            """{"artist":[{"id":1,"name":"A","albumCount":"2"}],"album":[{"id":2,"name":"B","songCount":"9"}],
               "song":[{"id":3,"title":"T","isDir":"false","track":"4","duration":"100"}]}"""
        ).starred2!!

        assertEquals("1", starred.artists!!.single().id)
        assertEquals(2, starred.artists!!.single().albumCount)
        assertEquals(9, starred.albums!!.single().songCount)
        assertEquals("3", starred.songs!!.single().id)
        assertEquals(4, starred.songs!!.single().track)
        assertEquals(100, starred.songs!!.single().duration)
    }

    // ------------------------------------------------------------ SearchResult3

    @Test
    @SpecRequirement("SUB-SEARCH-001", "SUB-RESP-005")
    fun searchResult3_specificationExample_readsOneOfEach() {
        val result = specExample("search3").searchResult3!!

        assertEquals(listOf("2 Mello"), result.artists!!.map { it.name })
        assertEquals(listOf("8-bit lagerfeuer"), result.albums!!.map { it.name })
        assertEquals(at("2023-03-28T00:45:13Z"), result.albums!![0].played)
        assertEquals(4, result.albums!![0].userRating)
        assertEquals(listOf("082f435a363c32c57d5edb6a678a28d4"), result.songs!!.map { it.id })
        assertEquals(8L, result.songs!![0].playCount)
    }

    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun searchResult3_minimalAnswer_isAnEmptyObjectForNoMatch() {
        val result = answer("searchResult3", "{}").searchResult3!!

        assertNoEntries(result.artists)
        assertNoEntries(result.albums)
        assertNoEntries(result.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun searchResult3_missingOptionalFields_ofItsEntries_doNotFailTheAnswer() {
        val result = answer(
            "searchResult3",
            """{"album":[{"id":"al1"}],"song":[{"id":"s1"}]}"""
        ).searchResult3!!

        assertNoEntries(result.artists)
        assertEquals(listOf("al1"), result.albums!!.map { it.id })
        assertEquals(listOf("s1"), result.songs!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun searchResult3_explicitNulls_areReadAsNoValue() {
        val result = answer("searchResult3", """{"artist":null,"album":null,"song":null}""").searchResult3!!

        assertAllNull("artists" to result.artists, "albums" to result.albums, "songs" to result.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun searchResult3_emptyLists_areReadAsEmpty() {
        val result = answer("searchResult3", """{"artist":[],"album":[],"song":[]}""").searchResult3!!

        assertEmptyList(result.artists)
        assertEmptyList(result.albums)
        assertEmptyList(result.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun searchResult3_missingLists_giveNoEntries() {
        val result = answer("searchResult3", """{"song":[$requiredSong]}""").searchResult3!!

        assertNoEntries(result.artists)
        assertNoEntries(result.albums)
        assertEquals(1, result.songs!!.size)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun searchResult3_unknownFields_areIgnored() {
        val result = answer(
            "searchResult3",
            """{"futureField":{"a":[1]},"playlist":[{"id":"p1"}],"song":[$requiredSong]}"""
        ).searchResult3!!

        assertEquals(listOf("s1"), result.songs!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun searchResult3_numbersSentAsStrings_areRead() {
        val result = answer(
            "searchResult3",
            """{"artist":[{"id":1,"name":"A","albumCount":"2"}],"album":[{"id":2,"name":"B","year":"2007"}],
               "song":[{"id":3,"title":"T","isDir":"false","track":"4"}]}"""
        ).searchResult3!!

        assertEquals("1", result.artists!!.single().id)
        assertEquals(2, result.artists!!.single().albumCount)
        assertEquals(2007, result.albums!!.single().year)
        assertEquals("3", result.songs!!.single().id)
        assertEquals(4, result.songs!!.single().track)
    }

    // -------------------------------------------------------------- ArtistInfo2

    @Test
    fun artistInfo2_specificationExample_readsBiographyAndImages() {
        val info = specExample("getArtistInfo2").artistInfo2!!

        assertEquals("Empty biography", info.biography)
        assertEquals("1", info.musicBrainzId)
        assertEquals(
            "http://localhost:8989/play/art/f20070e8e11611cc53542a38801d60fa/artist/2/thumb34.jpg",
            info.smallImageUrl,
        )
        assertEquals(
            "http://localhost:8989/play/art/2b9b6c057cd4bf21089ce7572e7792b6/artist/2/thumb64.jpg",
            info.mediumImageUrl,
        )
        assertEquals(
            "http://localhost:8989/play/art/e18287c23a75e263b64c31b3d64c1944/artist/2/thumb174.jpg",
            info.largeImageUrl,
        )
        assertNull(info.lastFmUrl)
        assertNoEntries(info.similarArtists)
    }

    @Test
    fun artistInfo2_minimalAnswer_isAnEmptyObject() {
        val info = answer("artistInfo2", "{}").artistInfo2!!

        assertAllNull(
            "biography" to info.biography, "musicBrainzId" to info.musicBrainzId,
            "lastFmUrl" to info.lastFmUrl, "smallImageUrl" to info.smallImageUrl,
            "mediumImageUrl" to info.mediumImageUrl, "largeImageUrl" to info.largeImageUrl,
        )
        assertNoEntries(info.similarArtists)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun artistInfo2_missingOptionalFields_areNull() {
        val info = answer("artistInfo2", """{"biography":"Bio","largeImageUrl":"http://host/l.jpg"}""").artistInfo2!!

        assertEquals("Bio", info.biography)
        assertEquals("http://host/l.jpg", info.largeImageUrl)
        assertAllNull("musicBrainzId" to info.musicBrainzId, "smallImageUrl" to info.smallImageUrl)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun artistInfo2_explicitNulls_areReadAsNoValue() {
        val info = answer(
            "artistInfo2",
            """{"biography":null,"musicBrainzId":null,"lastFmUrl":null,"smallImageUrl":null,
               "mediumImageUrl":null,"largeImageUrl":null,"similarArtist":null}"""
        ).artistInfo2!!

        assertAllNull(
            "biography" to info.biography, "musicBrainzId" to info.musicBrainzId,
            "lastFmUrl" to info.lastFmUrl, "smallImageUrl" to info.smallImageUrl,
            "mediumImageUrl" to info.mediumImageUrl, "largeImageUrl" to info.largeImageUrl,
        )
        assertNoEntries(info.similarArtists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun artistInfo2_emptySimilarArtistList_isReadAsEmpty() {
        assertEmptyList(answer("artistInfo2", """{"similarArtist":[]}""").artistInfo2!!.similarArtists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun artistInfo2_missingSimilarArtistList_givesNoEntries() {
        assertNoEntries(answer("artistInfo2", """{"biography":"Bio"}""").artistInfo2!!.similarArtists)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun artistInfo2_unknownFields_areIgnoredAndSimilarArtistsAreRead() {
        val info = answer(
            "artistInfo2",
            """{"biography":"Bio","futureField":{"a":[1]},
               "similarArtist":[{"id":"ar-2","name":"Other","coverArt":"ar-2","albumCount":3,"artistImageUrl":"x"}]}"""
        ).artistInfo2!!

        val similar = info.similarArtists!!.single()
        assertEquals("ar-2", similar.id)
        assertEquals("Other", similar.name)
        assertEquals(3, similar.albumCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun artistInfo2_numbersSentAsStrings_areRead() {
        val info = answer(
            "artistInfo2",
            """{"musicBrainzId":12345,"similarArtist":[{"id":9,"name":"Other","albumCount":"3"}]}"""
        ).artistInfo2!!

        assertEquals("12345", info.musicBrainzId)
        assertEquals("9", info.similarArtists!!.single().id)
        assertEquals(3, info.similarArtists!!.single().albumCount)
    }

    // ---------------------------------------------------------------- AlbumInfo

    @Test
    fun albumInfo_specificationExample_readsNotesAndImages() {
        val info = specExample("getAlbumInfo").albumInfo!!

        assertTrue(info.notes!!.startsWith("Download the full release here (creative commons)."))
        assertTrue(info.notes!!.contains("Comfort Fit’s needs"))
        assertTrue(info.notes!!.contains("\"Really love this music.\""))
        assertEquals("6e1d48f7-717c-416e-af35-5d2454a13af2", info.musicBrainzId)
        assertEquals(
            "http://localhost:8989/play/art/0f8c3cbd6b0b22c3b5402141351ac812/album/21/thumb34.jpg",
            info.smallImageUrl,
        )
        assertEquals(
            "http://localhost:8989/play/art/41b16680dc1b3aaf5dfba24ddb6a1712/album/21/thumb64.jpg",
            info.mediumImageUrl,
        )
        assertEquals(
            "http://localhost:8989/play/art/e6fd8d4e0d35c4436e56991892bfb27b/album/21/thumb174.jpg",
            info.largeImageUrl,
        )
        assertNull(info.lastFmUrl)
    }

    @Test
    fun albumInfo_minimalAnswer_isAnEmptyObject() {
        val info = answer("albumInfo", "{}").albumInfo!!

        assertAllNull(
            "notes" to info.notes, "musicBrainzId" to info.musicBrainzId, "lastFmUrl" to info.lastFmUrl,
            "smallImageUrl" to info.smallImageUrl, "mediumImageUrl" to info.mediumImageUrl,
            "largeImageUrl" to info.largeImageUrl,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun albumInfo_missingOptionalFields_areNull() {
        val info = answer("albumInfo", """{"notes":"Some notes"}""").albumInfo!!

        assertEquals("Some notes", info.notes)
        assertAllNull("musicBrainzId" to info.musicBrainzId, "largeImageUrl" to info.largeImageUrl)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun albumInfo_explicitNulls_areReadAsNoValue() {
        val info = answer(
            "albumInfo",
            """{"notes":null,"musicBrainzId":null,"lastFmUrl":null,"smallImageUrl":null,
               "mediumImageUrl":null,"largeImageUrl":null}"""
        ).albumInfo!!

        assertAllNull(
            "notes" to info.notes, "musicBrainzId" to info.musicBrainzId, "lastFmUrl" to info.lastFmUrl,
            "smallImageUrl" to info.smallImageUrl, "mediumImageUrl" to info.mediumImageUrl,
            "largeImageUrl" to info.largeImageUrl,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun albumInfo_emptyListFields_theAnswerStillParses() {
        // The model has no list field; a list a server adds, empty, must not disturb the others.
        val info = answer("albumInfo", """{"notes":"N","links":[],"similarAlbum":[]}""").albumInfo!!

        assertEquals("N", info.notes)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun albumInfo_missingMember_givesNoInfo() {
        val response = parse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")

        assertNull(response.albumInfo)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun albumInfo_unknownFields_areIgnored() {
        val info = answer(
            "albumInfo",
            """{"notes":"N","futureField":{"a":[1,2]},"lastFmUrl":"http://last.fm/x","extra":null}"""
        ).albumInfo!!

        assertEquals("N", info.notes)
        assertEquals("http://last.fm/x", info.lastFmUrl)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun albumInfo_numbersWhereTextIsExpected_areReadAsText() {
        val info = answer("albumInfo", """{"notes":123,"musicBrainzId":456}""").albumInfo!!

        assertEquals("123", info.notes)
        assertEquals("456", info.musicBrainzId)
    }

    // -------------------------------------------------------------- SimilarSongs

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun similarSongs_specificationExample_readsTwoSongs() {
        val songs = specExample("getSimilarSongs").similarSongs!!.songs!!

        assertEquals(listOf("300000060", "300000055"), songs.map { it.id })
        assertEquals(listOf("BrownSmoke", "Red&GreenSmoke"), songs.map { it.title })
        assertEquals(listOf("200000002", "200000002"), songs.map { it.albumId })
        assertEquals(listOf(304, 400), songs.map { it.duration })
        assertEquals(listOf("wma", "mp3"), songs.map { it.suffix })
        assertEquals(5, songs[0].userRating)
        assertEquals(5.0, songs[0].averageRating)
        assertNull(songs[1].userRating)
        assertNull(songs[1].averageRating)
    }

    @Test
    fun similarSongs_minimalAnswer_readsOneSong() {
        val songs = answer("similarSongs", """{"song":[$requiredSong]}""").similarSongs!!.songs!!

        assertEquals(listOf("s1"), songs.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun similarSongs_missingOptionalFields_ofASong_doNotFailTheAnswer() {
        val songs = answer("similarSongs", """{"song":[{"id":"s1"},{"id":"s2","title":"T"}]}""")
            .similarSongs!!.songs!!

        assertEquals(listOf("s1", "s2"), songs.map { it.id })
        assertNull(songs[0].title)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun similarSongs_explicitNulls_areReadAsNoValue() {
        assertNull(answer("similarSongs", """{"song":null}""").similarSongs!!.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun similarSongs_emptyList_isReadAsEmpty() {
        assertEmptyList(answer("similarSongs", """{"song":[]}""").similarSongs!!.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun similarSongs_missingListAndMissingMember_giveNoSongs() {
        assertNoEntries(answer("similarSongs", "{}").similarSongs!!.songs)
        assertNull(parse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").similarSongs)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun similarSongs_unknownFields_areIgnored() {
        val songs = answer(
            "similarSongs",
            """{"futureField":[1],"song":[{"id":"s1","isDir":false,"title":"T","channelCount":2,"extra":{"a":1}}]}"""
        ).similarSongs!!.songs!!

        assertEquals(listOf("s1"), songs.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun similarSongs_numbersSentAsStrings_areRead() {
        val song = answer(
            "similarSongs",
            """{"song":[{"id":1,"title":"T","isDir":"false","track":"4","duration":"304","bitRate":"20","size":"792375"}]}"""
        ).similarSongs!!.songs!!.single()

        assertEquals("1", song.id)
        assertEquals(4, song.track)
        assertEquals(304, song.duration)
        assertEquals(20, song.bitrate)
        assertEquals(792375L, song.size)
    }

    // ----------------------------------------------------------------- TopSongs

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun topSongs_specificationExample_readsTwoSongs() {
        val songs = specExample("getTopSongs").topSongs!!.songs!!

        assertEquals(listOf("300000060", "300000055"), songs.map { it.id })
        assertEquals(listOf("Synthetic", "Synthetic"), songs.map { it.artist })
        assertEquals(listOf("100000002", "100000002"), songs.map { it.artistId })
        assertEquals(listOf(4, 5), songs.map { it.track })
        assertEquals(listOf(792375L, 3209886L), songs.map { it.size })
        assertEquals(5, songs[0].userRating)
        assertNull(songs[1].userRating)
    }

    @Test
    fun topSongs_minimalAnswer_readsOneSong() {
        val songs = answer("topSongs", """{"song":[$requiredSong]}""").topSongs!!.songs!!

        assertEquals(listOf("s1"), songs.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun topSongs_missingOptionalFields_ofASong_doNotFailTheAnswer() {
        val songs = answer("topSongs", """{"song":[{"id":"s1"},{"id":"s2","artist":"A"}]}""").topSongs!!.songs!!

        assertEquals(listOf("s1", "s2"), songs.map { it.id })
        assertNull(songs[0].artist)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun topSongs_explicitNulls_areReadAsNoValue() {
        assertNull(answer("topSongs", """{"song":null}""").topSongs!!.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun topSongs_emptyList_isReadAsEmpty() {
        assertEmptyList(answer("topSongs", """{"song":[]}""").topSongs!!.songs)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun topSongs_missingListAndMissingMember_giveNoSongs() {
        assertNoEntries(answer("topSongs", "{}").topSongs!!.songs)
        assertNull(parse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").topSongs)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun topSongs_unknownFields_areIgnored() {
        val songs = answer(
            "topSongs",
            """{"futureField":[1],"song":[{"id":"s1","isDir":false,"title":"T","channelCount":2,"extra":{"a":1}}]}"""
        ).topSongs!!.songs!!

        assertEquals(listOf("s1"), songs.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun topSongs_numbersSentAsStrings_areRead() {
        val song = answer(
            "topSongs",
            """{"song":[{"id":1,"title":"T","isDir":"false","track":"4","duration":"304","playCount":"12"}]}"""
        ).topSongs!!.songs!!.single()

        assertEquals("1", song.id)
        assertEquals(4, song.track)
        assertEquals(304, song.duration)
        assertEquals(12L, song.playCount)
    }

    // --------------------------------------------------------------- ScanStatus

    @Test
    @SpecRequirement("SUB-BROWSE-003")
    fun scanStatus_specificationExample_readsAScanInProgress() {
        val status = specExample("getScanStatus").scanStatus!!

        assertTrue(status.isScanning)
        assertEquals(1L, status.count)
    }

    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-002")
    fun scanStatus_minimalAnswer_scanningOnlyHasNoCount() {
        // F-05, fixed by LIB-001: `count` is optional (LMS and an empty Gonic library omit it).
        val status = answer("scanStatus", """{"scanning":false}""").scanStatus!!

        assertFalse(status.isScanning)
        assertNull(status.count)
    }

    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-002")
    fun scanStatus_missingOptionalFields_areNull() {
        val status = answer("scanStatus", """{"scanning":true,"count":7}""").scanStatus!!

        assertEquals(7L, status.count)
        assertAllNull("lastScan" to status.lastScan, "folderCount" to status.folderCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun scanStatus_explicitNulls_areReadAsNoValue() {
        val status = answer(
            "scanStatus",
            """{"scanning":null,"count":null,"lastScan":null,"folderCount":null}"""
        ).scanStatus!!

        assertFalse(status.isScanning)
        assertAllNull("count" to status.count, "lastScan" to status.lastScan, "folderCount" to status.folderCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun scanStatus_emptyListFields_theAnswerStillParses() {
        // The model has no list field; a list a server adds, empty, must not disturb the others.
        val status = answer("scanStatus", """{"scanning":true,"count":3,"errors":[]}""").scanStatus!!

        assertTrue(status.isScanning)
        assertEquals(3L, status.count)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun scanStatus_missingMember_givesNoStatus() {
        assertNull(parse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").scanStatus)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun scanStatus_unknownFields_areIgnored() {
        val status = answer(
            "scanStatus",
            """{"scanning":false,"count":2659,"scanType":"full","elapsedTime":12,"futureField":{"a":[1]}}"""
        ).scanStatus!!

        assertFalse(status.isScanning)
        assertEquals(2659L, status.count)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun scanStatus_numbersAndBooleansSentAsStrings_areRead() {
        val status = answer(
            "scanStatus",
            """{"scanning":"true","count":"2659","folderCount":"3","lastScan":"2026-11-25T10:00:00Z"}"""
        ).scanStatus!!

        assertTrue(status.isScanning)
        assertEquals(2659L, status.count)
        assertEquals(3L, status.folderCount)
        assertEquals("2026-11-25T10:00:00Z", status.lastScan)
    }
}
