package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.View
import android.widget.PopupMenu
import androidx.annotation.MenuRes
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The pop-up menus that choose how a list is sorted, grouped or filtered tick the active choice
 * when they open. Runs on the JVM with Robolectric, on the real menu files.
 */
@RunWith(AndroidJUnit4::class)
class ChoiceMenuTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun menu(@MenuRes resource: Int): Menu {
        val popup = PopupMenu(context, View(context))
        popup.menuInflater.inflate(resource, popup.menu)
        return popup.menu
    }

    private fun Menu.checkedIds(): List<Int> =
        (0 until size()).map { getItem(it) }.filter { it.isChecked }.map { it.itemId }

    private fun Menu.ids(): List<Int> = (0 until size()).map { getItem(it).itemId }

    @Test
    fun theActiveItemIsTickedAndNoOtherOne() {
        val menu = menu(R.menu.sort_album_popup_menu)

        ChoiceMenu.markActive(menu, R.id.menu_album_sort_year)

        assertEquals(listOf(R.id.menu_album_sort_year), menu.checkedIds())
    }

    @Test
    fun anOtherActiveItemMovesTheTick() {
        val menu = menu(R.menu.sort_playlist_popup_menu)

        ChoiceMenu.markActive(menu, R.id.menu_playlist_sort_name)
        ChoiceMenu.markActive(menu, R.id.menu_playlist_sort_both)

        assertEquals(listOf(R.id.menu_playlist_sort_both), menu.checkedIds())
    }

    @Test
    fun anOrderThatIsNotAChoiceTicksNothing() {
        val menu = menu(R.menu.sort_song_popup_menu)

        ChoiceMenu.markActive(menu, ChoiceMenu.songSortItem(null))
        ChoiceMenu.markActive(menu, ChoiceMenu.songSortItem("no such order"))
        ChoiceMenu.markActive(menu, R.id.menu_album_sort_name) // an item of an other menu

        assertTrue(menu.checkedIds().isEmpty())
    }

    @Test
    fun randomIsTickedWhileItIsTheActiveOrder() {
        val menu = menu(R.menu.sort_artist_popup_menu)

        ChoiceMenu.markActive(menu, ChoiceMenu.artistSortItem(Constants.ARTIST_ORDER_BY_RANDOM))

        assertEquals(listOf(R.id.menu_artist_sort_random), menu.checkedIds())
    }

    @Test
    fun theGroupingIsTickedAndTheDownloadFolderActionNever() {
        val menu = menu(R.menu.download_popup_menu)

        ChoiceMenu.markActive(menu, ChoiceMenu.downloadViewItem(Constants.DOWNLOAD_TYPE_GENRE))

        assertEquals(listOf(R.id.menu_download_group_by_genre), menu.checkedIds())
        val action = menu.findItem(R.id.menu_download_set_directory)
        assertFalse(action.isCheckable)
        assertFalse(action.isChecked)
    }

    @Test
    fun theDownloadFolderActionSitsInAGroupOfItsOwnAfterTheGroupings() {
        val menu = menu(R.menu.download_popup_menu)

        val action = menu.findItem(R.id.menu_download_set_directory)
        val groupings = menu.ids().filter { it != R.id.menu_download_set_directory }

        assertEquals(R.id.menu_download_actions_group, action.groupId)
        assertTrue(groupings.isNotEmpty())
        assertTrue(groupings.all { menu.findItem(it).groupId != action.groupId })
        assertEquals(menu.ids().last(), R.id.menu_download_set_directory)
    }

    @Test
    fun theDefaultGroupingIsTrackAndItIsTheOneTicked() {
        val menu = menu(R.menu.download_popup_menu)

        ChoiceMenu.markActive(menu, ChoiceMenu.downloadViewItem(Constants.DOWNLOAD_TYPE_TRACK))

        assertEquals(listOf(R.id.menu_download_group_by_track), menu.checkedIds())
    }

    @Test
    fun everyValueOfAChoiceHasItsItemAndEveryItemHasAValue() {
        fun check(@MenuRes resource: Int, values: List<String>, itemOf: (String) -> Int, actions: Set<Int> = emptySet()) {
            val menu = menu(resource)
            val items = values.map(itemOf)
            assertTrue("every value has an item", items.all { it != 0 })
            assertEquals("each value has its own item", items.size, items.toSet().size)
            assertEquals(
                "every choice of the menu is for a value",
                menu.ids().filter { it !in actions }.toSet(),
                items.toSet()
            )
        }

        check(
            R.menu.sort_album_popup_menu,
            listOf(
                Constants.ALBUM_ORDER_BY_NAME, Constants.ALBUM_ORDER_BY_ARTIST, Constants.ALBUM_ORDER_BY_YEAR,
                Constants.ALBUM_ORDER_BY_RANDOM, Constants.ALBUM_ORDER_BY_RECENTLY_ADDED,
                Constants.ALBUM_ORDER_BY_RECENTLY_PLAYED, Constants.ALBUM_ORDER_BY_MOST_PLAYED,
            ),
            ChoiceMenu::albumSortItem
        )
        check(
            R.menu.sort_horizontal_album_popup_menu,
            listOf(
                Constants.ALBUM_ORDER_BY_NAME, Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED,
                Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED,
            ),
            ChoiceMenu::starredAlbumSortItem
        )
        check(
            R.menu.sort_artist_popup_menu,
            listOf(Constants.ARTIST_ORDER_BY_NAME, Constants.ARTIST_ORDER_BY_RANDOM, Constants.ARTIST_ORDER_BY_ALBUM_COUNT),
            ChoiceMenu::artistSortItem
        )
        check(
            R.menu.sort_horizontal_artist_popup_menu,
            listOf(
                Constants.ARTIST_ORDER_BY_NAME, Constants.ARTIST_ORDER_BY_MOST_RECENTLY_STARRED,
                Constants.ARTIST_ORDER_BY_LEAST_RECENTLY_STARRED,
            ),
            ChoiceMenu::starredArtistSortItem
        )
        check(
            R.menu.sort_genre_popup_menu,
            listOf(Constants.GENRE_ORDER_BY_NAME, Constants.GENRE_ORDER_BY_RANDOM),
            ChoiceMenu::genreSortItem
        )
        check(
            R.menu.sort_playlist_popup_menu,
            listOf(
                Constants.PLAYLIST_ORDER_BY_NAME, Constants.PLAYLIST_ORDER_BY_RANDOM, Constants.PLAYLIST_ORDER_BY_PINNED,
                Constants.PLAYLIST_ORDER_BY_DATE, Constants.PLAYLIST_ORDER_BY_SONGS, Constants.PLAYLIST_ORDER_BY_LAST_PLAYED,
                Constants.PLAYLIST_ORDER_BY_LAST_UPDATED, Constants.PLAYLIST_ORDER_BY_BOTH,
            ),
            ChoiceMenu::playlistSortItem
        )
        check(
            R.menu.sort_song_popup_menu,
            listOf(Constants.MEDIA_BY_TITLE, Constants.MEDIA_MOST_RECENTLY_STARRED, Constants.MEDIA_LEAST_RECENTLY_STARRED),
            ChoiceMenu::songSortItem
        )
        check(
            R.menu.filter_podcast_episode_popup_menu,
            listOf(Constants.PODCAST_FILTER_BY_DOWNLOAD, Constants.PODCAST_FILTER_BY_ALL),
            ChoiceMenu::podcastFilterItem
        )
        check(
            R.menu.download_popup_menu,
            listOf(
                Constants.DOWNLOAD_TYPE_TRACK, Constants.DOWNLOAD_TYPE_ALBUM, Constants.DOWNLOAD_TYPE_ARTIST,
                Constants.DOWNLOAD_TYPE_GENRE, Constants.DOWNLOAD_TYPE_PLAYLIST, Constants.DOWNLOAD_TYPE_YEAR,
            ),
            ChoiceMenu::downloadViewItem,
            actions = setOf(R.id.menu_download_set_directory)
        )
    }

    @Test
    fun theTopSongsPeriodsAreTheThreeItemsOfItsMenu() {
        val menu = menu(R.menu.filter_top_songs_popup_menu)
        val periods = listOf(
            R.string.home_top_songs_period_week,
            R.string.home_top_songs_period_month,
            R.string.home_top_songs_period_year,
        )

        assertEquals(menu.ids().toSet(), periods.map(ChoiceMenu::topSongsPeriodItem).toSet())
        assertEquals(0, ChoiceMenu.topSongsPeriodItem(0))

        ChoiceMenu.markActive(menu, ChoiceMenu.topSongsPeriodItem(R.string.home_top_songs_period_month))
        assertEquals(listOf(R.id.menu_last_month_name), menu.checkedIds())
    }
}
