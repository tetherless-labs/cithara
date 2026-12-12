package com.gesaracino.cithara.ui.section

import android.content.res.Resources
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants

/**
 * The line under the top bar of a list page (Albums, Artists, Genres, Playlists, Podcasts, the
 * starred songs...): the count at the start ("124 albums") and one sort button at the end that
 * shows the current order ("Name", "Recently added"...) and opens the same sort choices as before.
 *
 * Java callers use `ListPageHeader.countText(...)` and the rest as statics.
 */
object ListPageHeader {
    /** What a list holds; each has the plural of its count. Songs reuse the album page's. */
    enum class Kind(@PluralsRes val plural: Int) {
        ALBUMS(R.plurals.list_page_count_albums),
        ARTISTS(R.plurals.list_page_count_artists),
        GENRES(R.plurals.list_page_count_genres),
        PLAYLISTS(R.plurals.list_page_count_playlists),
        SONGS(R.plurals.album_page_song_count),
        PODCASTS(R.plurals.list_page_count_podcasts),
    }

    /** "124 albums", "1 album"; null for an empty list, where there is nothing to count (yet). */
    @JvmStatic
    fun countText(resources: Resources, kind: Kind, count: Int): String? =
        if (count <= 0) null else resources.getQuantityString(kind.plural, count, count)

    /**
     * Whether a page of [size] items holds the whole list, when the server was asked for at most
     * [limit]: a full page may be only the first one, so it gets no count.
     */
    @JvmStatic
    fun isWholeList(size: Int, limit: Int): Boolean = size < limit

    // The labels are the ones of the sort menus (res/menu/sort_*_popup_menu.xml). 0 is "no known order".

    @JvmStatic
    @StringRes
    fun albumSortLabel(order: String?): Int = when (order) {
        Constants.ALBUM_ORDER_BY_NAME -> R.string.menu_sort_name
        Constants.ALBUM_ORDER_BY_ARTIST -> R.string.menu_sort_artist
        Constants.ALBUM_ORDER_BY_YEAR -> R.string.menu_sort_year
        Constants.ALBUM_ORDER_BY_RANDOM -> R.string.menu_sort_random
        Constants.ALBUM_ORDER_BY_RECENTLY_ADDED -> R.string.menu_sort_recently_added
        Constants.ALBUM_ORDER_BY_RECENTLY_PLAYED -> R.string.menu_sort_recently_played
        Constants.ALBUM_ORDER_BY_MOST_PLAYED -> R.string.menu_sort_most_played
        Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED -> R.string.menu_sort_most_recently_starred
        Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED -> R.string.menu_sort_least_recently_starred
        else -> 0
    }

    @JvmStatic
    @StringRes
    fun artistSortLabel(order: String?): Int = when (order) {
        Constants.ARTIST_ORDER_BY_NAME -> R.string.menu_sort_name
        Constants.ARTIST_ORDER_BY_RANDOM -> R.string.menu_sort_random
        Constants.ARTIST_ORDER_BY_ALBUM_COUNT -> R.string.menu_sort_album_count
        Constants.ARTIST_ORDER_BY_MOST_RECENTLY_STARRED -> R.string.menu_sort_most_recently_starred
        Constants.ARTIST_ORDER_BY_LEAST_RECENTLY_STARRED -> R.string.menu_sort_least_recently_starred
        else -> 0
    }

    @JvmStatic
    @StringRes
    fun genreSortLabel(order: String?): Int = when (order) {
        Constants.GENRE_ORDER_BY_NAME -> R.string.menu_sort_name
        Constants.GENRE_ORDER_BY_RANDOM -> R.string.menu_sort_random
        else -> 0
    }

    @JvmStatic
    @StringRes
    fun playlistSortLabel(order: String?): Int = when (order) {
        Constants.PLAYLIST_ORDER_BY_NAME -> R.string.menu_sort_name
        Constants.PLAYLIST_ORDER_BY_RANDOM -> R.string.menu_sort_random
        Constants.PLAYLIST_ORDER_BY_PINNED -> R.string.playlist_sort_pinned
        Constants.PLAYLIST_ORDER_BY_DATE -> R.string.menu_sort_date_created
        Constants.PLAYLIST_ORDER_BY_SONGS -> R.string.menu_sort_song_count
        Constants.PLAYLIST_ORDER_BY_LAST_PLAYED -> R.string.playlist_sort_last_played
        Constants.PLAYLIST_ORDER_BY_LAST_UPDATED -> R.string.playlist_sort_last_updated
        Constants.PLAYLIST_ORDER_BY_BOTH -> R.string.playlist_sort_both
        else -> 0
    }

    @JvmStatic
    @StringRes
    fun songSortLabel(order: String?): Int = when (order) {
        Constants.MEDIA_BY_TITLE -> R.string.menu_sort_name
        Constants.MEDIA_MOST_RECENTLY_STARRED -> R.string.menu_sort_most_recently_starred
        Constants.MEDIA_LEAST_RECENTLY_STARRED -> R.string.menu_sort_least_recently_starred
        else -> 0
    }

    /** Shows [text] in [countView], or keeps its place empty (the sort button stays at the end). */
    @JvmStatic
    fun showCount(countView: TextView, text: String?) {
        if (text == null) {
            countView.visibility = View.INVISIBLE
        } else {
            countView.text = text
            countView.visibility = View.VISIBLE
        }
    }

    /**
     * Puts the current order on the sort button: its label ([label] is one of the functions above,
     * 0 when the order is not one of the choices: the button then says "Sort"), and for a screen
     * reader "Sort: Name".
     */
    @JvmStatic
    fun showSort(button: Button, @StringRes label: Int) {
        if (label == 0) {
            button.setText(R.string.content_description_sort)
            button.contentDescription = null
        } else {
            button.setText(label)
            button.contentDescription = button.context.getString(R.string.list_page_sort_description, button.context.getString(label))
        }
    }

    /** The line is there when it has a count or a button to show; a row with neither is not left as a blank 48 dp. */
    @JvmStatic
    fun showRow(row: View, vararg parts: View) {
        row.isVisible = parts.any { it.isVisible }
    }
}
