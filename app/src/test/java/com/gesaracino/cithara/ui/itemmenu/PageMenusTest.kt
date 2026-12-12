package com.gesaracino.cithara.ui.itemmenu

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The ⋮ at the top of the album, artist and playlist pages opens the item's tray, the same sheet as from
 * the item's ⋮ in a list; nothing the page's own menu offered is lost from the tray. The menus and the
 * trays are inflated on the JVM with Robolectric; how the pages open them is checked in their sources.
 */
@RunWith(AndroidJUnit4::class)
class PageMenusTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String) = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    private fun menu(res: Int): Menu {
        val menu = PopupMenu(context, View(context)).menu
        MenuInflater(context).inflate(res, menu)
        return menu
    }

    private fun ids(menu: Menu) = (0 until menu.size()).map { menu.getItem(it).itemId }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun label(row: View) = ((row as ViewGroup).getChildAt(1) as TextView).text.toString()

    @Test
    fun theAlbumPageMenuIsOnlyTheMoreButton() {
        val menu = menu(R.menu.album_page_menu)

        assertEquals(listOf(R.id.action_more_options), ids(menu))
        val more = menu.findItem(R.id.action_more_options)
        assertEquals(context.getString(R.string.content_description_more_options), more.title.toString())
        assertNotNull(more.icon)
    }

    @Test
    fun thePlaylistPageMenuIsSearchAndTheMoreButton() {
        val menu = menu(R.menu.playlist_page_menu)

        assertEquals(listOf(R.id.action_search, R.id.action_more_options), ids(menu))
        assertEquals(context.getString(R.string.content_description_more_options), menu.findItem(R.id.action_more_options).title.toString())
    }

    @Test
    fun eachPageOpensItsItemTray() {
        assertTrue(source("ui/fragment/AlbumPageFragment.java").contains("PageTray.open(this, R.id.albumPageFragment, R.id.albumBottomSheetDialog, bundle)"))
        assertTrue(source("ui/fragment/PlaylistPageFragment.java").contains("PageTray.open(this, R.id.playlistPageFragment, R.id.playlistRowBottomSheetDialog, bundle)"))
        assertTrue(source("ui/fragment/ArtistPageFragment.java").contains("PageTray.open(this, R.id.artistPageFragment, R.id.artistBottomSheetDialog, bundle)"))
    }

    @Test
    fun thePagesHandleNoOtherMenuAction() {
        // Menu ids are snake_case; navigation actions (action_albumPageFragment_to_…) are not menu items.
        fun menuActions(page: String) = Regex("""R\.id\.action_[a-z_]+\b""").findAll(source(page)).map { it.value }.toSet()

        assertEquals(setOf("R.id.action_more_options"), menuActions("ui/fragment/AlbumPageFragment.java"))
        assertEquals(setOf("R.id.action_more_options", "R.id.action_search"), menuActions("ui/fragment/PlaylistPageFragment.java"))
    }

    @Test
    fun theHeartOnTheAlbumAndArtistPagesFollowsTheirTray() {
        assertTrue(source("ui/fragment/AlbumPageFragment.java").contains("PageTray.onClosed(this, AlbumBottomSheetDialog.class"))
        assertTrue(source("ui/fragment/ArtistPageFragment.java").contains("PageTray.onClosed(this, ArtistBottomSheetDialog.class"))
    }

    @Test
    fun deletingThePlaylistFromItsTrayClosesItsPage() {
        val tray = source("ui/fragment/bottomsheetdialog/PlaylistRowBottomSheetDialog.java")
        val page = source("ui/fragment/PlaylistPageFragment.java")

        assertTrue(tray.contains("setFragmentResult(DELETED_REQUEST_KEY, result)"))
        assertTrue(page.contains("setFragmentResultListener(PlaylistRowBottomSheetDialog.DELETED_REQUEST_KEY"))
        assertTrue(page.contains("popBackStack(R.id.playlistPageFragment, true)"))
    }

    @Test
    fun theAlbumTrayHasRateAlbum() {
        val tray = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_album_dialog, null)
        val rate = tray.findViewById<View>(R.id.rate_text_view)

        assertNotNull(rate)
        assertEquals(context.getString(R.string.menu_rate_album), label(rate))
        val code = source("ui/fragment/bottomsheetdialog/AlbumBottomSheetDialog.java")
        assertTrue(code.contains("R.id.rate_text_view"))
        assertTrue(code.contains("bundle.putParcelable(Constants.ALBUM_OBJECT, album)"))
        assertTrue(code.contains("new RatingDialog()"))
    }

    @Test
    fun thePlaylistTrayHasKeepSyncedWithASwitchThatOnlyShowsTheState() {
        val tray = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_playlist_row_dialog, null)
        val row = tray.findViewById<ViewGroup>(R.id.keep_synced_row)
        val switch = tray.findViewById<MaterialSwitch>(R.id.keep_synced_switch)

        assertEquals(context.getString(R.string.menu_keep_synced_button), label(row))
        assertEquals(row, switch.parent)
        assertEquals("the switch comes after the label", 2, row.indexOfChild(switch))
        assertTrue(row.isClickable)
        assertFalse(switch.isClickable)
        assertFalse(switch.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, switch.importantForAccessibility)

        // The switch keeps the row as high as the others.
        val width = View.MeasureSpec.makeMeasureSpec(dp(400), View.MeasureSpec.EXACTLY)
        val height = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val plain = tray.findViewById<View>(R.id.play_shuffle_row)
        row.measure(width, height)
        plain.measure(width, height)
        assertEquals(plain.measuredHeight, row.measuredHeight)
    }

    @Test
    fun keepSyncedInTheTrayReadsAndWritesTheSameFlagAsBefore() {
        val code = source("ui/fragment/bottomsheetdialog/PlaylistRowBottomSheetDialog.java")

        assertTrue(code.contains("playlistRepository.isKeptSynced(playlist.getId())"))
        assertTrue(code.contains("playlistRepository.insertIfAbsent(playlist);\n            if (!playlistRepository.setKeptSynced(playlist.getId(), turnOn))"))
        assertTrue("the row is announced as a switch", code.contains("info.setClassName(Switch.class.getName())"))
        // The page still fetches the songs a kept playlist gained.
        assertTrue(source("ui/fragment/PlaylistPageFragment.java").contains("if (keptSynced) syncIfChanged(songs)"))
    }

    @Test
    fun theArtistPageMoreButtonOpensTheArtistItemMenu() {
        // The artist page has no menu of its own: its More options opens the artist sheet, which has Copy link.
        val sheet = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_artist_dialog, null)

        assertEquals(true, sheet.findViewById<View>(R.id.copy_link_text_view) != null)
    }
}
