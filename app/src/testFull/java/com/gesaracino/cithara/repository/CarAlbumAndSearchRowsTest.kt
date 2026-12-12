package com.gesaracino.cithara.repository

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.CarTrackSubtitle
import com.gesaracino.cithara.util.ConstantsAA
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

/** What the car shows on an album's track rows, and the headings over the search results. */
@RunWith(AndroidJUnit4::class)
class CarAlbumAndSearchRowsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // ---- the line under a track ------------------------------------------------------------------

    @Test
    fun theLineIsTheNumberAndTheLength() {
        assertEquals("3 · 4:05", CarTrackSubtitle.of(3, 245, "Daft Punk", "Daft Punk"))
    }

    @Test
    fun theAlbumArtistIsNotRepeatedOnTheRows() {
        assertEquals("1 · 0:59", CarTrackSubtitle.of(1, 59, "daft punk", " Daft Punk "))
    }

    @Test
    fun aDifferentArtistStaysOnTheRow() {
        assertEquals("7 · 3:00 · Pharrell Williams", CarTrackSubtitle.of(7, 180, "Pharrell Williams", "Daft Punk"))
    }

    @Test
    fun whatIsMissingIsLeftOut() {
        assertEquals("4", CarTrackSubtitle.of(4, null, "A", "A"))
        assertEquals("4", CarTrackSubtitle.of(4, 0, "A", "A"))
        assertEquals("2:30", CarTrackSubtitle.of(null, 150, "A", "A"))
        assertEquals("2:30", CarTrackSubtitle.of(0, 150, null, "A"))
        assertEquals("Someone", CarTrackSubtitle.of(null, null, "Someone", "Other"))
        assertNull(CarTrackSubtitle.of(null, null, "A", "A"))
        assertNull(CarTrackSubtitle.of(0, 0, null, null))
    }

    @Test
    fun anUnknownAlbumArtistKeepsTheTrackArtist() {
        assertEquals("1 · 1:00 · A", CarTrackSubtitle.of(1, 60, "A", null))
    }

    @Test
    fun longTracksShowHours() {
        assertEquals("1:01:01", CarTrackSubtitle.length(3661))
        assertEquals("0:05", CarTrackSubtitle.length(5))
        assertEquals("10:00", CarTrackSubtitle.length(600))
    }

    private fun track(id: String, number: Int?, seconds: Int?, artist: String?): Child =
        Child(id).apply {
            track = number
            duration = seconds
            this.artist = artist
        }

    private fun itemFor(child: Child): MediaItem {
        val extras = Bundle().apply { putString("artist", child.artist) }
        return MediaItem.Builder()
            .setMediaId(child.id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle("t-" + child.id).setArtist(child.artist).setExtras(extras).build()
            )
            .build()
    }

    @Test
    fun theAlbumRowsGetTheSubtitleAndKeepTheirIdsArtistAndExtras() {
        val tracks = listOf(
            track("a", 1, 200, "Daft Punk"),
            track("b", 2, 61, "Pharrell Williams"),
            track("c", null, null, "Daft Punk"),
        )
        val items = tracks.map { itemFor(it) }.toMutableList()
        val before = items.map { it }

        AutomotiveRepository.setAlbumTrackSubtitles(tracks, "Daft Punk", items)

        assertEquals("1 · 3:20", items[0].mediaMetadata.subtitle.toString())
        assertEquals("2 · 1:01 · Pharrell Williams", items[1].mediaMetadata.subtitle.toString())
        // nothing to say: the item is left as it was
        assertSame(before[2], items[2])
        for (i in items.indices) {
            assertEquals(before[i].mediaId, items[i].mediaId)
            assertEquals(before[i].mediaMetadata.artist, items[i].mediaMetadata.artist)
            assertEquals(before[i].mediaMetadata.title, items[i].mediaMetadata.title)
            assertEquals(tracks[i].artist, items[i].mediaMetadata.extras?.getString("artist"))
        }
    }

    // ---- search headings ------------------------------------------------------------------------

    private fun result(id: String, extras: Bundle? = null) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setExtras(extras).build())
        .build()

    private fun groupTitle(item: MediaItem) =
        item.mediaMetadata.extras?.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE)

    @Test
    fun searchResultsAreOrderedArtistsAlbumsSongsWithAHeadingEach() {
        val artists = listOf(result(ConstantsAA.ARTIST_ID + "1"), result(ConstantsAA.ARTIST_ID + "2"))
        val albums = listOf(result(ConstantsAA.ALBUM_ID + "1"))
        val songs = listOf(result("s1"), result("s2"))

        val grouped = AutomotiveRepository.groupSearchResults(context, artists, albums, songs)

        assertEquals(
            listOf(ConstantsAA.ARTIST_ID + "1", ConstantsAA.ARTIST_ID + "2", ConstantsAA.ALBUM_ID + "1", "s1", "s2"),
            grouped.map { it.mediaId },
        )
        assertEquals(listOf("Artists", "Artists", "Albums", "Songs", "Songs"), grouped.map { groupTitle(it) })
    }

    @Test
    fun aKindWithNoResultsHasNoHeading() {
        val grouped = AutomotiveRepository.groupSearchResults(context, emptyList(), emptyList(), listOf(result("s1")))

        assertEquals(listOf("s1"), grouped.map { it.mediaId })
        assertEquals(listOf("Songs"), grouped.map { groupTitle(it) })
        assertEquals(0, AutomotiveRepository.groupSearchResults(context, emptyList(), emptyList(), emptyList()).size)
    }

    @Test
    fun theHeadingKeepsEverythingElseOnTheItem() {
        val extras = Bundle().apply {
            putString("id", "s1")
            putString("parent_id", "p")
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        }
        val song = MediaItem.Builder()
            .setMediaId("s1")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song").setArtist("An Artist").setExtras(extras).build())
            .build()

        val out = AutomotiveRepository.groupSearchResults(context, emptyList(), emptyList(), listOf(song)).single()

        assertEquals("s1", out.mediaId)
        assertEquals("An Artist", out.mediaMetadata.artist.toString())
        assertEquals("Song", out.mediaMetadata.title.toString())
        assertEquals("s1", out.mediaMetadata.extras?.getString("id"))
        assertEquals("p", out.mediaMetadata.extras?.getString("parent_id"))
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            out.mediaMetadata.extras?.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE),
        )
        // the item it came from is untouched
        assertNull(song.mediaMetadata.extras?.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE))
    }

    @Test
    fun theHeadingsAreTranslatedWithTheAppsOwnStrings() {
        // Reusing the search screen's titles keeps the car and the phone saying the same words.
        assertEquals("Artists", context.getString(com.gesaracino.cithara.R.string.search_title_artist))
        assertEquals("Albums", context.getString(com.gesaracino.cithara.R.string.search_title_album))
        assertEquals("Songs", context.getString(com.gesaracino.cithara.R.string.search_title_song))
    }
}
