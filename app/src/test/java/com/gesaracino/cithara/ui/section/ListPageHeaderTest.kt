package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The count line ("124 albums") and the label of the sort button of the list pages. Runs on the
 * JVM with Robolectric, for the plurals and the strings in English and Italian.
 */
@RunWith(AndroidJUnit4::class)
class ListPageHeaderTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun count(kind: ListPageHeader.Kind, n: Int) = ListPageHeader.countText(context.resources, kind, n)

    private fun label(id: Int) = if (id == 0) null else context.getString(id)

    @Test
    fun theCountIsAPluralOfWhatTheListHolds() {
        assertEquals("124 albums", count(ListPageHeader.Kind.ALBUMS, 124))
        assertEquals("1 album", count(ListPageHeader.Kind.ALBUMS, 1))
        assertEquals("87 artists", count(ListPageHeader.Kind.ARTISTS, 87))
        assertEquals("1 artist", count(ListPageHeader.Kind.ARTISTS, 1))
        assertEquals("2 playlists", count(ListPageHeader.Kind.PLAYLISTS, 2))
        assertEquals("1 playlist", count(ListPageHeader.Kind.PLAYLISTS, 1))
        assertEquals("31 genres", count(ListPageHeader.Kind.GENRES, 31))
        assertEquals("1 genre", count(ListPageHeader.Kind.GENRES, 1))
        assertEquals("50 songs", count(ListPageHeader.Kind.SONGS, 50))
        assertEquals("1 song", count(ListPageHeader.Kind.SONGS, 1))
        assertEquals("12 podcasts", count(ListPageHeader.Kind.PODCASTS, 12))
        assertEquals("1 podcast", count(ListPageHeader.Kind.PODCASTS, 1))
    }

    @Test @Config(qualifiers = "it")
    fun theCountIsInItalian() {
        assertEquals("124 album", count(ListPageHeader.Kind.ALBUMS, 124))
        assertEquals("1 album", count(ListPageHeader.Kind.ALBUMS, 1))
        assertEquals("87 artisti", count(ListPageHeader.Kind.ARTISTS, 87))
        assertEquals("1 artista", count(ListPageHeader.Kind.ARTISTS, 1))
        assertEquals("2 playlist", count(ListPageHeader.Kind.PLAYLISTS, 2))
        assertEquals("31 generi", count(ListPageHeader.Kind.GENRES, 31))
        assertEquals("1 genere", count(ListPageHeader.Kind.GENRES, 1))
        assertEquals("50 brani", count(ListPageHeader.Kind.SONGS, 50))
        assertEquals("1 brano", count(ListPageHeader.Kind.SONGS, 1))
        assertEquals("12 podcast", count(ListPageHeader.Kind.PODCASTS, 12))
    }

    @Test
    fun anEmptyListHasNoCount() {
        assertNull(count(ListPageHeader.Kind.ALBUMS, 0))
        assertNull(count(ListPageHeader.Kind.SONGS, -1))
    }

    @Test
    fun aFullPageIsNotTheWholeList() {
        assertTrue(ListPageHeader.isWholeList(499, 500))
        assertFalse(ListPageHeader.isWholeList(500, 500))
        assertFalse(ListPageHeader.isWholeList(1000, 500))
        assertTrue(ListPageHeader.isWholeList(0, 500))
    }

    @Test
    fun theAlbumSortLabelsAreTheMenuLabels() {
        assertEquals("Name", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_NAME)))
        assertEquals("Artist", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_ARTIST)))
        assertEquals("Year", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_YEAR)))
        assertEquals("Random", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_RANDOM)))
        assertEquals("Recently added", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_RECENTLY_ADDED)))
        assertEquals("Recently played", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_RECENTLY_PLAYED)))
        assertEquals("Most played", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_MOST_PLAYED)))
        assertEquals("Most recently starred", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED)))
        assertEquals("Least recently starred", label(ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED)))
    }

    @Test
    fun theOtherSortLabelsAreTheMenuLabelsToo() {
        assertEquals("Name", label(ListPageHeader.artistSortLabel(Constants.ARTIST_ORDER_BY_NAME)))
        assertEquals("Random", label(ListPageHeader.artistSortLabel(Constants.ARTIST_ORDER_BY_RANDOM)))
        assertEquals("Album Count", label(ListPageHeader.artistSortLabel(Constants.ARTIST_ORDER_BY_ALBUM_COUNT)))
        assertEquals("Most recently starred", label(ListPageHeader.artistSortLabel(Constants.ARTIST_ORDER_BY_MOST_RECENTLY_STARRED)))
        assertEquals("Name", label(ListPageHeader.genreSortLabel(Constants.GENRE_ORDER_BY_NAME)))
        assertEquals("Random", label(ListPageHeader.genreSortLabel(Constants.GENRE_ORDER_BY_RANDOM)))
        assertEquals("Name", label(ListPageHeader.songSortLabel(Constants.MEDIA_BY_TITLE)))
        assertEquals("Least recently starred", label(ListPageHeader.songSortLabel(Constants.MEDIA_LEAST_RECENTLY_STARRED)))
        assertEquals("Pinned", label(ListPageHeader.playlistSortLabel(Constants.PLAYLIST_ORDER_BY_PINNED)))
        assertEquals("Date Created", label(ListPageHeader.playlistSortLabel(Constants.PLAYLIST_ORDER_BY_DATE)))
        assertEquals("Song Count", label(ListPageHeader.playlistSortLabel(Constants.PLAYLIST_ORDER_BY_SONGS)))
        assertEquals("Recently active", label(ListPageHeader.playlistSortLabel(Constants.PLAYLIST_ORDER_BY_BOTH)))
    }

    @Test
    fun everyChoiceOfEverySortMenuHasALabel() {
        val albums = listOf(
            Constants.ALBUM_ORDER_BY_NAME, Constants.ALBUM_ORDER_BY_ARTIST, Constants.ALBUM_ORDER_BY_YEAR,
            Constants.ALBUM_ORDER_BY_RANDOM, Constants.ALBUM_ORDER_BY_RECENTLY_ADDED,
            Constants.ALBUM_ORDER_BY_RECENTLY_PLAYED, Constants.ALBUM_ORDER_BY_MOST_PLAYED,
            Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED, Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED,
        )
        val artists = listOf(
            Constants.ARTIST_ORDER_BY_NAME, Constants.ARTIST_ORDER_BY_RANDOM, Constants.ARTIST_ORDER_BY_ALBUM_COUNT,
            Constants.ARTIST_ORDER_BY_MOST_RECENTLY_STARRED, Constants.ARTIST_ORDER_BY_LEAST_RECENTLY_STARRED,
        )
        val genres = listOf(Constants.GENRE_ORDER_BY_NAME, Constants.GENRE_ORDER_BY_RANDOM)
        val playlists = listOf(
            Constants.PLAYLIST_ORDER_BY_NAME, Constants.PLAYLIST_ORDER_BY_RANDOM, Constants.PLAYLIST_ORDER_BY_PINNED,
            Constants.PLAYLIST_ORDER_BY_DATE, Constants.PLAYLIST_ORDER_BY_SONGS, Constants.PLAYLIST_ORDER_BY_LAST_PLAYED,
            Constants.PLAYLIST_ORDER_BY_LAST_UPDATED, Constants.PLAYLIST_ORDER_BY_BOTH,
        )
        val songs = listOf(
            Constants.MEDIA_BY_TITLE, Constants.MEDIA_MOST_RECENTLY_STARRED, Constants.MEDIA_LEAST_RECENTLY_STARRED,
        )

        albums.forEach { assertTrue("album $it", ListPageHeader.albumSortLabel(it) != 0) }
        artists.forEach { assertTrue("artist $it", ListPageHeader.artistSortLabel(it) != 0) }
        genres.forEach { assertTrue("genre $it", ListPageHeader.genreSortLabel(it) != 0) }
        playlists.forEach { assertTrue("playlist $it", ListPageHeader.playlistSortLabel(it) != 0) }
        songs.forEach { assertTrue("song $it", ListPageHeader.songSortLabel(it) != 0) }
    }

    @Test
    fun anOrderThatIsNotAChoiceHasNoLabel() {
        assertEquals(0, ListPageHeader.albumSortLabel(null))
        assertEquals(0, ListPageHeader.albumSortLabel("no such order"))
        assertEquals(0, ListPageHeader.artistSortLabel(null))
        assertEquals(0, ListPageHeader.genreSortLabel(null))
        assertEquals(0, ListPageHeader.playlistSortLabel(null))
        assertEquals(0, ListPageHeader.songSortLabel(null))
    }

    @Test
    fun theSortButtonShowsTheOrderOrSortUntilOneIsChosen() {
        val button = Button(context)

        ListPageHeader.showSort(button, ListPageHeader.albumSortLabel(Constants.ALBUM_ORDER_BY_RECENTLY_ADDED))
        assertEquals("Recently added", button.text.toString())
        assertEquals("Sort: Recently added", button.contentDescription.toString())

        ListPageHeader.showSort(button, 0)
        assertEquals("Sort", button.text.toString())
        assertNull(button.contentDescription)
    }

    @Test @Config(qualifiers = "it")
    fun theSortButtonSpeaksItalian() {
        val button = Button(context)

        ListPageHeader.showSort(button, ListPageHeader.genreSortLabel(Constants.GENRE_ORDER_BY_NAME))

        assertEquals("Nome", button.text.toString())
        assertEquals("Ordina: Nome", button.contentDescription.toString())
    }

    @Test
    fun theCountKeepsItsPlaceWhenThereIsNone() {
        val view = TextView(context)

        ListPageHeader.showCount(view, "3 albums")
        assertEquals(View.VISIBLE, view.visibility)
        assertEquals("3 albums", view.text.toString())

        ListPageHeader.showCount(view, null)
        assertEquals(View.INVISIBLE, view.visibility)
    }

    @Test
    fun theRowIsThereOnlyWithACountOrAButton() {
        val row = View(context)
        val count = TextView(context).apply { visibility = View.INVISIBLE }
        val sort = Button(context).apply { visibility = View.GONE }

        ListPageHeader.showRow(row, count, sort)
        assertEquals(View.GONE, row.visibility)

        count.visibility = View.VISIBLE
        ListPageHeader.showRow(row, count, sort)
        assertEquals(View.VISIBLE, row.visibility)

        count.visibility = View.INVISIBLE
        sort.visibility = View.VISIBLE
        ListPageHeader.showRow(row, count, sort)
        assertEquals(View.VISIBLE, row.visibility)
    }
}
