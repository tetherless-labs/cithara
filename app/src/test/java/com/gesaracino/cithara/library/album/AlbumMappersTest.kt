package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.database.library.entity.LibraryReplayGain
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.DiscTitle
import com.gesaracino.cithara.subsonic.models.ItemDate
import com.gesaracino.cithara.subsonic.models.ItemGenre
import com.gesaracino.cithara.subsonic.models.RecordLabel
import com.gesaracino.cithara.subsonic.models.ReplayGainInfo
import java.util.Date
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AlbumMappersTest {
    private val originalLocale: Locale = Locale.getDefault()

    @After
    fun restoreLocale() {
        Locale.setDefault(originalLocale)
    }

    private fun fullAlbum() = AlbumID3(
        id = "al-1",
        name = "Kind of Blue",
        artist = "Miles Davis",
        artistId = "ar-1",
        coverArtId = "al-al-1",
        songCount = 5,
        duration = 2748,
        playCount = 42L,
        created = Date(1_700_000_000_123L),
        starred = Date(1_710_000_000_456L),
        year = 1959,
        genre = "Jazz",
        played = Date(1_720_000_000_789L),
        userRating = 5,
        recordLabels = listOf(RecordLabel("Columbia"), RecordLabel("Legacy")),
        musicBrainzId = "mbid-1",
        genres = listOf(ItemGenre("Jazz"), ItemGenre("Modal")),
        artists = listOf(
            ArtistID3("ar-1", "Miles Davis", "ar-ar-1", 12, Date(1_730_000_000_000L)),
            ArtistID3("ar-2", "John Coltrane", null, 0, null),
        ),
        displayArtist = "Miles Davis & John Coltrane",
        releaseTypes = listOf("album", "reissue"),
        moods = listOf("calm", "smooth"),
        sortName = "Kind of Blue",
        originalReleaseDate = ItemDate(1959, 8, 17),
        releaseDate = ItemDate(2009, null, null),
        isCompilation = false,
        discTitles = listOf(DiscTitle(1, "Side A"), DiscTitle(2, null)),
    )

    private fun assertScalarsEqual(expected: AlbumID3, actual: AlbumID3) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.name, actual.name)
        assertEquals(expected.artist, actual.artist)
        assertEquals(expected.artistId, actual.artistId)
        assertEquals(expected.coverArtId, actual.coverArtId)
        assertEquals(expected.songCount, actual.songCount)
        assertEquals(expected.duration, actual.duration)
        assertEquals(expected.playCount, actual.playCount)
        assertEquals(expected.created, actual.created)
        assertEquals(expected.starred, actual.starred)
        assertEquals(expected.year, actual.year)
        assertEquals(expected.genre, actual.genre)
        assertEquals(expected.played, actual.played)
        // The rating lives in user_item_state, not on the row: the mapper leaves the model's default.
        assertEquals(AlbumID3().userRating, actual.userRating)
        assertEquals(expected.musicBrainzId, actual.musicBrainzId)
        assertEquals(expected.displayArtist, actual.displayArtist)
        assertEquals(expected.sortName, actual.sortName)
        assertEquals(expected.isCompilation, actual.isCompilation)
    }

    private fun assertItemDate(expected: ItemDate?, actual: ItemDate?) {
        if (expected == null) {
            assertNull(actual)
            return
        }
        assertNotNull(actual)
        assertEquals(expected.year, actual!!.year)
        assertEquals(expected.month, actual.month)
        assertEquals(expected.day, actual.day)
    }

    private fun assertNestedEqual(expected: AlbumID3, actual: AlbumID3) {
        assertEquals(expected.recordLabels?.map { it.name }, actual.recordLabels?.map { it.name })
        assertEquals(expected.genres?.map { it.name }, actual.genres?.map { it.name })
        assertEquals(expected.releaseTypes, actual.releaseTypes)
        assertEquals(expected.moods, actual.moods)
        assertEquals(expected.discTitles?.map { it.disc to it.title }, actual.discTitles?.map { it.disc to it.title })
        val exArtists = expected.artists
        val acArtists = actual.artists
        assertEquals(exArtists?.size, acArtists?.size)
        exArtists?.forEachIndexed { i, e ->
            val a = acArtists!![i]
            assertEquals(e.id, a.id)
            assertEquals(e.name, a.name)
            assertEquals(e.coverArtId, a.coverArtId)
            assertEquals(e.albumCount, a.albumCount)
            assertEquals(e.starred, a.starred)
        }
        assertItemDate(expected.originalReleaseDate, actual.originalReleaseDate)
        assertItemDate(expected.releaseDate, actual.releaseDate)
    }

    @Test
    fun fullAlbumRoundTripsWithExtras() {
        val album = fullAlbum()
        val entity = album.toEntity("srv", now = 99L)
        assertEquals("srv", entity.serverId)
        assertEquals(99L, entity.updatedAt)
        assertEquals(1_700_000_000_123L, entity.created)
        assertNotNull(entity.extrasJson)

        val back = entity.toAlbumID3(includeExtras = true)
        assertScalarsEqual(album, back)
        assertNestedEqual(album, back)
        assertEquals(Date(1_730_000_000_000L), back.artists!![0].starred)
        assertEquals(2, back.discTitles!!.size)
    }

    @Test
    fun includeExtrasFalseDropsOnlyNestedFields() {
        val album = fullAlbum()
        val back = album.toEntity("srv", 1L).toAlbumID3(includeExtras = false)
        assertScalarsEqual(album, back)
        assertNull(back.recordLabels)
        assertNull(back.genres)
        assertNull(back.artists)
        assertNull(back.releaseTypes)
        assertNull(back.moods)
        assertNull(back.originalReleaseDate)
        assertNull(back.releaseDate)
        assertNull(back.discTitles)
    }

    @Test
    fun defaultsAndNullsAreHandled() {
        val album = AlbumID3(id = "x", isCompilation = null)
        // AlbumID3 defaults: played = Date(0), songCount = 0, nested fields null.
        assertEquals(Date(0), album.played)
        val entity = album.toEntity("srv", 5L)
        assertEquals(0L, entity.played)
        assertEquals(0, entity.songCount)
        assertNull(entity.isCompilation)
        assertNull(entity.created)
        assertNull(entity.starred)
        assertNull(entity.extrasJson)

        val back = entity.toAlbumID3()
        assertEquals(Date(0), back.played)
        assertEquals(0, back.songCount)
        assertNull(back.isCompilation)
        assertNull(back.created)
        assertNull(back.starred)
        assertNull(back.recordLabels)
        assertNull(back.discTitles)
        assertScalarsEqual(album, back)
    }

    @Test
    fun nullPlayedStaysNull() {
        val entity = AlbumID3(id = "x", played = null).toEntity("srv", 1L)
        assertNull(entity.played)
        assertNull(entity.toAlbumID3().played)
    }

    @Test
    fun emptyNestedListsProduceNoExtrasJson() {
        val album = AlbumID3(
            id = "x",
            recordLabels = emptyList(),
            genres = emptyList(),
            artists = emptyList(),
            releaseTypes = emptyList(),
            moods = emptyList(),
            discTitles = emptyList(),
        )
        assertNull(album.toEntity("srv", 1L).extrasJson)
    }

    @Test
    fun extrasJsonIsStoredWhenOnlyOneNestedFieldIsSet() {
        val album = AlbumID3(id = "x", moods = listOf("calm"))
        val entity = album.toEntity("srv", 1L)
        assertNotNull(entity.extrasJson)
        assertEquals(listOf("calm"), entity.toAlbumID3().moods)
    }

    @Test
    fun corruptExtrasJsonIsTreatedAsAbsent() {
        val entity = fullAlbum().toEntity("srv", 1L).copy(extrasJson = "{not json")
        val back = entity.toAlbumID3()
        assertNull(back.artists)
        assertEquals("Kind of Blue", back.name)
    }

    @Test
    fun extrasJsonDoesNotContainUrlsOrCredentials() {
        val json = fullAlbum().toEntity("srv", 1L).extrasJson!!
        assertTrue(!json.contains("http", ignoreCase = true))
        assertTrue(!json.contains("password", ignoreCase = true))
    }

    @Test
    fun extrasJsonIsIdenticalUnderDifferentLocales() {
        val jsons = listOf(Locale.US, Locale.GERMANY).map { locale ->
            Locale.setDefault(locale)
            val entity = fullAlbum().toEntity("srv", 1L)
            val back = entity.toAlbumID3()
            assertEquals(Date(1_730_000_000_000L), back.artists!![0].starred)
            assertNestedEqual(fullAlbum(), back)
            entity.extrasJson
        }
        assertEquals(jsons[0], jsons[1])
        // Dates are plain JSON numbers.
        assertTrue(jsons[0]!!.contains("\"starred\":1730000000000"))
    }

    @Test
    fun missingAlbumIdIsRejected() {
        try {
            AlbumID3(id = null, name = "No id").toEntity("srv", 1L)
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // documented contract: callers drop albums without an id
        }
    }

    // ---- songs ----

    private fun fullChild() = Child(
        id = "s-1",
        parentId = "al-1",
        isDir = true,
        title = "So What",
        album = "Kind of Blue",
        artist = "Miles Davis",
        track = 1,
        year = 1959,
        genre = "Jazz",
        coverArtId = "al-al-1",
        size = 12_345_678L,
        contentType = "audio/flac",
        suffix = "flac",
        transcodedContentType = "audio/mpeg",
        transcodedSuffix = "mp3",
        duration = 562,
        bitrate = 900,
        samplingRate = 44_100,
        bitDepth = 16,
        path = "Miles Davis/Kind of Blue/01 So What.flac",
        isVideo = true,
        userRating = 4,
        averageRating = 4.25,
        playCount = 7L,
        discNumber = 2,
        created = Date(1_700_000_000_111L),
        starred = Date(1_700_000_000_222L),
        albumId = "al-1",
        artistId = "ar-1",
        type = "music",
        bookmarkPosition = 33_000L,
        originalWidth = 640,
        originalHeight = 480,
        replayGain = ReplayGainInfo(-6.5f, -7.25f, 0.98f, 0.99f, 1.5f, -2.0f),
        albumArtist = "Miles Davis",
    )

    @Test
    fun fullChildRoundTrips() {
        val child = fullChild()
        val entity = child.toSongEntity("srv", albumIdFallback = "ignored", now = 77L)
        assertEquals("srv", entity.serverId)
        assertEquals(77L, entity.updatedAt)
        assertEquals("al-1", entity.albumId)
        assertEquals(LibraryReplayGain(-6.5f, -7.25f, 0.98f, 0.99f, 1.5f, -2.0f), entity.replayGain)
        assertEquals(1_700_000_000_111L, entity.created)

        assertNull(entity.toChild().userRating) // the rating is not stored on the row
        val back = entity.toChild(child.userRating)
        // Child.equals covers all 36 persisted fields including replay gain.
        assertEquals(child, back)
        assertEquals(4, back.userRating)
        assertEquals("audio/mpeg", back.transcodedContentType)
        assertEquals(33_000L, back.bookmarkPosition)
        assertEquals(640, back.originalWidth)
        assertEquals(480, back.originalHeight)
    }

    @Test
    fun childAlbumIdFallbackIsUsedOnlyWhenMissing() {
        val noAlbum = Child(id = "s-2")
        assertEquals("fb", noAlbum.toSongEntity("srv", "fb", 1L).albumId)
        assertNull(noAlbum.toSongEntity("srv", null, 1L).albumId)
        assertEquals("own", Child(id = "s-3", albumId = "own").toSongEntity("srv", "fb", 1L).albumId)
    }

    @Test
    fun minimalChildRoundTripsWithNullReplayGain() {
        val child = Child(id = "s-4")
        val entity = child.toSongEntity("srv", null, 1L)
        assertNull(entity.replayGain)
        assertEquals(child, entity.toChild())
    }

    @Test
    fun allNullReplayGainInfoRoundTripsEqual() {
        val child = Child(id = "s-5", replayGain = ReplayGainInfo())
        val entity = child.toSongEntity("srv", null, 1L)
        assertEquals(LibraryReplayGain(null, null, null, null, null, null), entity.replayGain)
        val back = entity.toChild()
        assertEquals(ReplayGainInfo(), back.replayGain)
        assertEquals(child, back)
    }

    @Test
    fun partialReplayGainRoundTrips() {
        val child = Child(id = "s-6", replayGain = ReplayGainInfo(trackGain = -3f, albumPeak = 0.5f))
        assertEquals(child, child.toSongEntity("srv", null, 1L).toChild())
    }
}
