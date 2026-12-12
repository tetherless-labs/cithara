package com.gesaracino.cithara.ui.section

import android.view.Menu
import android.widget.PopupMenu
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.core.view.MenuCompat
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants

/**
 * The pop-up menus where the user picks one way to sort, group or filter a list. The menu files
 * (res/menu/sort_*, filter_* and download_popup_menu) put the choices in a group that allows one
 * checked item; [show] ticks the active one before the menu opens, so the user sees what is in
 * force without having to remember it. Each `...Item` function names the item of an active value:
 * 0 when the value is not one of the choices (the server's own order of a list nobody sorted yet),
 * and then nothing is ticked, as the sort button then says "Sort".
 *
 * Java callers use these as statics.
 */
object ChoiceMenu {
    /** Ticks [activeItemId] and unticks the others of its group; 0, or an id not in [menu], ticks nothing. */
    @JvmStatic
    fun markActive(menu: Menu, @IdRes activeItemId: Int) {
        if (activeItemId == 0) return
        menu.findItem(activeItemId)?.isChecked = true
    }

    /**
     * Ticks [activeItemId], draws a divider between the groups of the menu (an action that does not
     * choose anything sits in a group of its own, after the choices; before Android 9 there is no
     * divider) and opens [popup].
     */
    @JvmStatic
    fun show(popup: PopupMenu, @IdRes activeItemId: Int) {
        markActive(popup.menu, activeItemId)
        MenuCompat.setGroupDividerEnabled(popup.menu, true)
        popup.show()
    }

    @JvmStatic
    @IdRes
    fun downloadViewItem(viewType: String?): Int = when (viewType) {
        Constants.DOWNLOAD_TYPE_TRACK -> R.id.menu_download_group_by_track
        Constants.DOWNLOAD_TYPE_ALBUM -> R.id.menu_download_group_by_album
        Constants.DOWNLOAD_TYPE_ARTIST -> R.id.menu_download_group_by_artist
        Constants.DOWNLOAD_TYPE_GENRE -> R.id.menu_download_group_by_genre
        Constants.DOWNLOAD_TYPE_PLAYLIST -> R.id.menu_download_group_by_playlist
        Constants.DOWNLOAD_TYPE_YEAR -> R.id.menu_download_group_by_year
        else -> 0
    }

    /** The albums page (sort_album_popup_menu). */
    @JvmStatic
    @IdRes
    fun albumSortItem(order: String?): Int = when (order) {
        Constants.ALBUM_ORDER_BY_NAME -> R.id.menu_album_sort_name
        Constants.ALBUM_ORDER_BY_ARTIST -> R.id.menu_album_sort_artist
        Constants.ALBUM_ORDER_BY_YEAR -> R.id.menu_album_sort_year
        Constants.ALBUM_ORDER_BY_RANDOM -> R.id.menu_album_sort_random
        Constants.ALBUM_ORDER_BY_RECENTLY_ADDED -> R.id.menu_album_sort_recently_added
        Constants.ALBUM_ORDER_BY_RECENTLY_PLAYED -> R.id.menu_album_sort_recently_played
        Constants.ALBUM_ORDER_BY_MOST_PLAYED -> R.id.menu_album_sort_most_played
        else -> 0
    }

    /** A list of albums with the starred orders (sort_horizontal_album_popup_menu). */
    @JvmStatic
    @IdRes
    fun starredAlbumSortItem(order: String?): Int = when (order) {
        Constants.ALBUM_ORDER_BY_NAME -> R.id.menu_horizontal_album_sort_name
        Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED -> R.id.menu_horizontal_album_sort_most_recently_starred
        Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED -> R.id.menu_horizontal_album_sort_least_recently_starred
        else -> 0
    }

    /** The artists page (sort_artist_popup_menu). */
    @JvmStatic
    @IdRes
    fun artistSortItem(order: String?): Int = when (order) {
        Constants.ARTIST_ORDER_BY_NAME -> R.id.menu_artist_sort_name
        Constants.ARTIST_ORDER_BY_RANDOM -> R.id.menu_artist_sort_random
        Constants.ARTIST_ORDER_BY_ALBUM_COUNT -> R.id.menu_artist_sort_album_count
        else -> 0
    }

    /** A list of artists with the starred orders (sort_horizontal_artist_popup_menu). */
    @JvmStatic
    @IdRes
    fun starredArtistSortItem(order: String?): Int = when (order) {
        Constants.ARTIST_ORDER_BY_NAME -> R.id.menu_horizontal_artist_sort_name
        Constants.ARTIST_ORDER_BY_MOST_RECENTLY_STARRED -> R.id.menu_horizontal_artist_sort_most_recently_starred
        Constants.ARTIST_ORDER_BY_LEAST_RECENTLY_STARRED -> R.id.menu_horizontal_artist_sort_least_recently_starred
        else -> 0
    }

    @JvmStatic
    @IdRes
    fun genreSortItem(order: String?): Int = when (order) {
        Constants.GENRE_ORDER_BY_NAME -> R.id.menu_genre_sort_name
        Constants.GENRE_ORDER_BY_RANDOM -> R.id.menu_genre_sort_random
        else -> 0
    }

    @JvmStatic
    @IdRes
    fun playlistSortItem(order: String?): Int = when (order) {
        Constants.PLAYLIST_ORDER_BY_NAME -> R.id.menu_playlist_sort_name
        Constants.PLAYLIST_ORDER_BY_RANDOM -> R.id.menu_playlist_sort_random
        Constants.PLAYLIST_ORDER_BY_PINNED -> R.id.menu_playlist_sort_pinned
        Constants.PLAYLIST_ORDER_BY_DATE -> R.id.menu_playlist_sort_date
        Constants.PLAYLIST_ORDER_BY_SONGS -> R.id.menu_playlist_sort_songs
        Constants.PLAYLIST_ORDER_BY_LAST_PLAYED -> R.id.menu_playlist_sort_last_played
        Constants.PLAYLIST_ORDER_BY_LAST_UPDATED -> R.id.menu_playlist_sort_last_updated
        Constants.PLAYLIST_ORDER_BY_BOTH -> R.id.menu_playlist_sort_both
        else -> 0
    }

    @JvmStatic
    @IdRes
    fun songSortItem(order: String?): Int = when (order) {
        Constants.MEDIA_BY_TITLE -> R.id.menu_song_sort_name
        Constants.MEDIA_MOST_RECENTLY_STARRED -> R.id.menu_song_sort_most_recently_starred
        Constants.MEDIA_LEAST_RECENTLY_STARRED -> R.id.menu_song_sort_least_recently_starred
        else -> 0
    }

    @JvmStatic
    @IdRes
    fun podcastFilterItem(filter: String?): Int = when (filter) {
        Constants.PODCAST_FILTER_BY_DOWNLOAD -> R.id.menu_podcast_filter_download
        Constants.PODCAST_FILTER_BY_ALL -> R.id.menu_podcast_filter_all
        else -> 0
    }

    /** [period] is the label the "Your top songs" button shows (home_top_songs_period_*). */
    @JvmStatic
    @IdRes
    fun topSongsPeriodItem(@StringRes period: Int): Int = when (period) {
        R.string.home_top_songs_period_week -> R.id.menu_last_week_name
        R.string.home_top_songs_period_month -> R.id.menu_last_month_name
        R.string.home_top_songs_period_year -> R.id.menu_last_year_name
        else -> 0
    }
}
