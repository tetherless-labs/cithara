package com.gesaracino.cithara.ui.itemmenu

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The six item menus (song, album, artist, playlist, playlist from a list, downloads) share one
 * template: a drag handle, a header, tonal quick actions, then icon rows in one order. The layouts are
 * inflated on the JVM with Robolectric and checked by ids and order, not by pixels.
 */
@RunWith(AndroidJUnit4::class)
class ItemMenuLayoutsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private class Menu(
        val name: String,
        val layout: Int,
        /** The quick actions, in order, in the ids the sheet's code looks them up by. */
        val tiles: List<Int>,
        /** How many of the tiles show before the sheet decides (a Download and its Remove download share a slot). */
        val visibleTiles: Int,
        /** The icon rows, in order. */
        val rows: List<Int>,
        val copyLink: Int?,
    )

    private val menus = listOf(
        Menu(
            "song", R.layout.bottom_sheet_song_dialog,
            tiles = listOf(R.id.play_next_text_view, R.id.add_to_queue_text_view, R.id.download_text_view, R.id.remove_text_view, R.id.add_to_playlist_text_view),
            visibleTiles = 4,
            rows = listOf(
                R.id.play_radio_text_view, R.id.rate_text_view, R.id.go_to_album_text_view, R.id.go_to_artist_text_view,
                R.id.copy_link_text_view, R.id.share_text_view, R.id.remove_from_playlist_text_view,
            ),
            copyLink = R.id.copy_link_text_view,
        ),
        Menu(
            "album", R.layout.bottom_sheet_album_dialog,
            tiles = listOf(R.id.play_next_text_view, R.id.add_to_queue_text_view, R.id.download_all_text_view, R.id.remove_all_text_view, R.id.add_to_playlist_text_view),
            visibleTiles = 4,
            rows = listOf(
                R.id.play_random_text_view, R.id.play_radio_text_view, R.id.rate_text_view, R.id.go_to_artist_text_view,
                R.id.copy_link_text_view, R.id.share_text_view,
            ),
            copyLink = R.id.copy_link_text_view,
        ),
        Menu(
            "artist", R.layout.bottom_sheet_artist_dialog,
            tiles = listOf(R.id.play_next_text_view, R.id.add_to_queue_text_view, R.id.download_all_text_view, R.id.add_to_playlist_text_view),
            visibleTiles = 4,
            rows = listOf(R.id.play_random_text_view, R.id.play_radio_text_view, R.id.copy_link_text_view),
            copyLink = R.id.copy_link_text_view,
        ),
        Menu(
            "playlist", R.layout.bottom_sheet_playlist_dialog,
            tiles = listOf(R.id.play_next_text_view, R.id.add_to_queue_text_view),
            visibleTiles = 2,
            rows = listOf(R.id.copy_link_text_view),
            copyLink = R.id.copy_link_text_view,
        ),
        Menu(
            "playlist row", R.layout.bottom_sheet_playlist_row_dialog,
            tiles = listOf(R.id.play_next_row, R.id.add_to_queue_row, R.id.download_all_row),
            visibleTiles = 3,
            rows = listOf(
                R.id.play_row, R.id.play_shuffle_row, R.id.keep_synced_row, R.id.pin_row, R.id.unpin_row,
                R.id.edit_playlist_row, R.id.edit_playlist_details_row, R.id.copy_link_row, R.id.delete_row,
            ),
            copyLink = R.id.copy_link_row,
        ),
        Menu(
            "downloads", R.layout.bottom_sheet_downloaded_dialog,
            tiles = listOf(R.id.play_next_text_view, R.id.add_to_queue_text_view, R.id.remove_all_text_view),
            visibleTiles = 3,
            rows = listOf(R.id.play_random_text_view),
            copyLink = null,
        ),
    )

    /** The one order of the icon rows in every menu: whatever a menu has comes in this relative order. */
    private val actionOrder = listOf(
        R.id.play_row, R.id.play_random_text_view, R.id.play_shuffle_row, R.id.play_radio_text_view,
        R.id.rate_text_view, R.id.go_to_album_text_view, R.id.go_to_artist_text_view, R.id.keep_synced_row,
        R.id.pin_row, R.id.unpin_row, R.id.edit_playlist_row, R.id.edit_playlist_details_row,
        R.id.copy_link_text_view, R.id.copy_link_row, R.id.share_text_view,
        R.id.remove_from_playlist_text_view, R.id.delete_row,
    )

    private fun inflate(menu: Menu): View = LayoutInflater.from(context).inflate(menu.layout, null)

    private fun ids(group: ViewGroup): List<Int> = (0 until group.childCount).map { group.getChildAt(it).id }

    private fun name(id: Int) = context.resources.getResourceEntryName(id)

    @Test
    fun everyMenuHasTheDragHandleAndTheHeader() {
        for (menu in menus) {
            val root = inflate(menu)
            val where = menu.name
            assertNotNull("$where drag handle", root.findViewById<BottomSheetDragHandleView>(R.id.item_menu_drag_handle))
            assertEquals(
                "$where drag handle name", context.getString(R.string.player_drag_handle),
                root.findViewById<View>(R.id.item_menu_drag_handle).contentDescription
            )
            assertNotNull("$where cover", root.findViewById<ImageView>(R.id.item_menu_cover))
            assertNotNull("$where title", root.findViewById<TextView>(R.id.item_menu_title))
            assertNotNull("$where subtitle", root.findViewById<TextView>(R.id.item_menu_subtitle))
            assertNotNull("$where heart", root.findViewById<View>(R.id.button_favorite))

            val cover = root.findViewById<View>(R.id.item_menu_cover)
            assertEquals("$where cover is 56 dp", dp(56), cover.layoutParams.width)
        }
    }

    @Test
    fun theTitleAndTheSubtitleTakeOneLine() {
        val root = inflate(menus.first())
        for (id in listOf(R.id.item_menu_title, R.id.item_menu_subtitle)) {
            val text = root.findViewById<TextView>(id)
            assertEquals("${name(id)} lines", 1, text.maxLines)
            assertEquals("${name(id)} ellipsis", android.text.TextUtils.TruncateAt.END, text.ellipsize)
        }
    }

    @Test
    fun quickActionsAreTonalTilesOfEachMenu() {
        for (menu in menus) {
            val root = inflate(menu)
            val row = root.findViewById<ViewGroup>(R.id.item_menu_quick_actions)
            assertNotNull("${menu.name} quick actions", row)
            assertEquals("${menu.name} tiles", menu.tiles.map(::name), ids(row).map(::name))

            val visible = (0 until row.childCount).count { row.getChildAt(it).visibility != View.GONE }
            assertEquals("${menu.name} tiles shown at first", menu.visibleTiles, visible)
            assertTrue("${menu.name} has at most four tiles at a time", visible <= 4)

            for (i in 0 until row.childCount) {
                val tile = row.getChildAt(i) as ViewGroup
                val where = "${menu.name} ${name(tile.id)}"
                assertTrue("$where is clickable", tile.isClickable)
                assertTrue("$where is at least 48 dp high", tile.minimumHeight >= dp(48))
                assertTrue("$where has an icon above its label", tile.getChildAt(0) is ImageView)
                val label = tile.getChildAt(1) as TextView
                assertTrue("$where has a label", label.text.isNotBlank())
            }
        }
    }

    @Test
    fun iconRowsFollowTheAgreedOrder() {
        for (menu in menus) {
            val root = inflate(menu)
            val rows = root.findViewById<ViewGroup>(R.id.option_linear_layout)
            assertEquals("${menu.name} rows", menu.rows.map(::name), ids(rows).map(::name))

            val ranks = ids(rows).map { id ->
                val rank = actionOrder.indexOf(id)
                assertTrue("${menu.name} ${name(id)} is not in the agreed order", rank >= 0)
                rank
            }
            assertEquals("${menu.name} rows are out of order", ranks.sorted(), ranks)
        }
    }

    @Test
    fun iconRowsHaveA24DpIconAndALabel() {
        for (menu in menus) {
            val root = inflate(menu)
            val rows = root.findViewById<ViewGroup>(R.id.option_linear_layout)
            for (i in 0 until rows.childCount) {
                val row = rows.getChildAt(i) as ViewGroup
                val where = "${menu.name} ${name(row.id)}"
                assertTrue("$where is clickable", row.isClickable)
                assertTrue("$where is at least 52 dp high", row.minimumHeight >= dp(52))
                val icon = row.getChildAt(0) as ImageView
                assertEquals("$where icon width", dp(24), icon.layoutParams.width)
                assertEquals("$where icon height", dp(24), icon.layoutParams.height)
                assertNotNull("$where icon", icon.drawable)
                val label = row.getChildAt(1) as TextView
                assertTrue("$where has a label", label.text.isNotBlank())
            }
        }
    }

    @Test
    fun copyLinkIsInSongAlbumArtistAndPlaylistMenus() {
        val copyLink = context.getString(R.string.item_menu_copy_link)
        for (menu in menus.filter { it.name != "downloads" }) {
            val root = inflate(menu)
            val row = root.findViewById<ViewGroup>(menu.copyLink!!)
            assertNotNull("${menu.name} Copy link", row)
            assertEquals("${menu.name} Copy link label", copyLink, (row.getChildAt(1) as TextView).text.toString())
        }
    }

    @Test
    fun noActionIsLostFromTheMenus() {
        // Everything each menu offered before the template is still there, as a tile or as a row.
        fun all(menu: Menu) = (menu.tiles + menu.rows).map(::name).toSet()
        val song = all(menus[0])
        assertTrue(song.containsAll(listOf(
            "play_radio_text_view", "play_next_text_view", "add_to_queue_text_view", "rate_text_view", "download_text_view",
            "remove_text_view", "remove_from_playlist_text_view", "add_to_playlist_text_view", "go_to_album_text_view",
            "go_to_artist_text_view", "share_text_view",
        )))
        val album = all(menus[1])
        assertTrue(album.containsAll(listOf(
            "play_radio_text_view", "play_random_text_view", "play_next_text_view", "add_to_queue_text_view",
            "download_all_text_view", "add_to_playlist_text_view", "remove_all_text_view", "go_to_artist_text_view", "share_text_view",
            "rate_text_view",
        )))
        val artist = all(menus[2])
        assertTrue(artist.containsAll(listOf(
            "play_radio_text_view", "play_random_text_view", "play_next_text_view", "add_to_queue_text_view",
            "download_all_text_view", "add_to_playlist_text_view",
        )))
        val playlistRow = all(menus[4])
        assertTrue(playlistRow.containsAll(listOf(
            "play_row", "play_shuffle_row", "play_next_row", "add_to_queue_row", "download_all_row", "edit_playlist_row",
            "edit_playlist_details_row", "pin_row", "unpin_row", "delete_row", "keep_synced_row",
        )))
        val downloads = all(menus[5])
        assertTrue(downloads.containsAll(listOf("play_random_text_view", "play_next_text_view", "add_to_queue_text_view", "remove_all_text_view")))
    }
}
