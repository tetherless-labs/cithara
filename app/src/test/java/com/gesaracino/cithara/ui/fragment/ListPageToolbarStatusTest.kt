package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.offline.TopBarStatusChip
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The offline chip in the top bar (TopBarStatusChip): the toolbar is the one at HEAD (64 dp, its own
 * title), the chip is its next sibling, gone while online, and offline it sits under the title (list
 * screens, the podcast channel page, the album and playlist pages once their name is in the bar) or
 * in the bar's empty title row (the album and playlist pages while their bar has no title).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class ListPageToolbarStatusTest {

    /** Pattern A: layout, the toolbar's id, a title. */
    private val listScreens = listOf(
        Triple(R.layout.fragment_album_catalogue, R.id.toolbar, "Albums"),
        Triple(R.layout.fragment_index, R.id.toolbar, "Classical music collection"),
        Triple(R.layout.fragment_directory, R.id.toolbar, "Folder"),
        Triple(R.layout.fragment_song_list_page, R.id.toolbar, "Top songs"),
        Triple(R.layout.fragment_podcast_channel_catalogue, R.id.toolbar, "Podcasts"),
    )

    private fun context(fontScale: Float): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(base.resources.configuration).apply { this.fontScale = fontScale }
        return ContextThemeWrapper(base.createConfigurationContext(config), R.style.AppTheme)
    }

    private fun inflate(layout: Int, fontScale: Float = 1f): View {
        val context = context(fontScale)
        return LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)
    }

    private fun dp(root: View, value: Int) = (value * root.resources.displayMetrics.density).toInt()

    /** One frame after another until the margins settle (the helper reacts to a layout with a new layout). */
    private fun layOut(root: View) {
        val width = dp(root, 360)
        repeat(4) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(root, 640), View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
    }

    private fun top(view: View, root: View): Int {
        var y = 0
        var current: View? = view
        while (current != null && current !== root) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    private fun titleView(toolbar: Toolbar, title: String): TextView =
        (0 until toolbar.childCount).map { toolbar.getChildAt(it) }
            .filterIsInstance<TextView>().first { it.text.toString() == title }

    /** Where the chip you can see starts, from the root's top: the view's top plus the touch target's padding. */
    private fun visibleTop(chip: Chip, root: View) = top(chip, root) + chip.chipDrawable.bounds.top

    private fun showOffline(chip: Chip) {
        chip.setEnsureMinTouchTargetSize(true)
        chip.text = "Offline · Navidrome home server"
        chip.visibility = View.VISIBLE
    }

    // ---- pattern A ---------------------------------------------------------------------------

    @Test
    fun onlineTheBarIs64dpAndTheChipIsGone() {
        for ((layout, toolbarId, title) in listScreens) {
            val root = inflate(layout)
            val toolbar = root.findViewById<Toolbar>(toolbarId)
            val chip = root.findViewById<Chip>(R.id.offline_status_chip)
            toolbar.title = title
            TopBarStatusChip.attach(toolbar, chip)
            layOut(root)

            val where = root.resources.getResourceEntryName(layout)
            assertEquals("$where: the bar is 64 dp", dp(root, 64), toolbar.height)
            assertEquals("$where: the chip is gone", View.GONE, chip.visibility)
            assertTrue("$where: the chip comes right after the bar", (root as ViewGroup).indexOfChild(chip) == root.indexOfChild(toolbar) + 1)
        }
    }

    @Test
    fun offlineTheChipIsUnderTheTitleAndTheBarDoesNotMove() = checkListScreens(1f)

    @Test
    fun offlineTheChipIsUnderTheTitleAtLargeText() = checkListScreens(1.5f)

    @Test
    fun offlineTheChipIsUnderTheTitleAtTheLargestText() = checkListScreens(2f)

    private fun checkListScreens(fontScale: Float) {
        for ((layout, toolbarId, title) in listScreens) {
            val where = context(fontScale).resources.getResourceEntryName(layout) + " at font scale $fontScale"

            val online = inflate(layout, fontScale)
            val onlineToolbar = online.findViewById<Toolbar>(toolbarId)
            onlineToolbar.title = title
            TopBarStatusChip.attach(onlineToolbar, online.findViewById(R.id.offline_status_chip))
            layOut(online)
            val onlineTitleTop = titleView(onlineToolbar, title).top

            val root = inflate(layout, fontScale)
            val toolbar = root.findViewById<Toolbar>(toolbarId)
            val chip = root.findViewById<Chip>(R.id.offline_status_chip)
            toolbar.title = title
            TopBarStatusChip.attach(toolbar, chip)
            showOffline(chip)
            layOut(root)
            val titleView = titleView(toolbar, title)

            assertEquals("$where: the bar is still 64 dp", dp(root, 64), toolbar.height)
            assertEquals("$where: the title does not move", onlineTitleTop, titleView.top)
            assertEquals("$where: the chip starts where the title starts", titleView.left, chip.left)
            val gap = visibleTop(chip, root) - (top(toolbar, root) + titleView.bottom)
            assertTrue("$where: the visible chip starts ${gap}px under the title's text view", gap >= 0 && gap <= dp(root, 2))
            assertTrue("$where: the chip is on the bar's side of the content", chip.top < toolbar.bottom)
            assertTrue("$where: the area ends under the visible chip", chip.bottom >= visibleTop(chip, root) + dp(root, 28))
        }
    }

    @Test
    fun theChipKeepsItsWidthWhileTheSearchIsOpen() {
        val title = "Albums"
        val closed = inflate(R.layout.fragment_album_catalogue)
        val closedChip = closed.findViewById<Chip>(R.id.offline_status_chip)
        withSearch(closed.findViewById(R.id.toolbar), title, closedChip)
        showOffline(closedChip)
        layOut(closed)

        val open = inflate(R.layout.fragment_album_catalogue)
        val openChip = open.findViewById<Chip>(R.id.offline_status_chip)
        val search = withSearch(open.findViewById(R.id.toolbar), title, openChip)
        showOffline(openChip)
        layOut(open)
        // What a tap on the search icon does: the SearchView (not collapsible) opens in the action menu.
        val searchView = search.actionView as SearchView
        searchView.isIconified = false
        layOut(open)

        assertTrue("the search field is open", !searchView.isIconified)
        assertTrue("the chip has a width", openChip.width > 0)
        assertEquals("the chip is as wide as without the search", closedChip.width, openChip.width)
        assertEquals("the chip starts at the same place", closedChip.left, openChip.left)
        val searchBottom = top(searchView, open) + searchView.height
        assertTrue(
            "the visible chip (${visibleTop(openChip, open)}) is under the search field (bottom $searchBottom)",
            visibleTop(openChip, open) >= searchBottom,
        )
    }

    /** A toolbar with a search and a button after it, as the list screens have; the search is not collapsible. */
    private fun withSearch(toolbar: Toolbar, title: String, chip: Chip): MenuItem {
        toolbar.title = title
        val menu: Menu = toolbar.menu
        val search = menu.add(0, 1, 0, "Search")
        search.actionView = SearchView(toolbar.context)
        search.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 2, 1, "Sort").setIcon(R.drawable.ic_search).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        TopBarStatusChip.attach(toolbar, chip)
        return search
    }

    @Test
    fun theChipMirrorsInARightToLeftLayout() {
        val root = inflate(R.layout.fragment_album_catalogue)
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val toolbar = root.findViewById<Toolbar>(R.id.toolbar)
        val chip = root.findViewById<Chip>(R.id.offline_status_chip)
        toolbar.title = "Albums"
        TopBarStatusChip.attach(toolbar, chip)
        showOffline(chip)
        layOut(root)

        val title = titleView(toolbar, "Albums")
        assertEquals("the chip's right edge is the title's right edge", title.right, chip.right)
        val gap = visibleTop(chip, root) - title.bottom
        assertTrue("the visible chip is right under the title ($gap px)", gap >= 0 && gap <= dp(root, 2))
    }

    // ---- pattern B ---------------------------------------------------------------------------

    private class Page(val root: View, val toolbar: Toolbar, val chip: Chip, val below: View, val controller: TopBarStatusChip.Controller)

    private fun page(layout: Int, belowId: Int, fontScale: Float = 1f, offline: Boolean): Page {
        val root = inflate(layout, fontScale)
        val toolbar = root.findViewById<Toolbar>(R.id.anim_toolbar)
        val chip = root.findViewById<Chip>(R.id.offline_status_chip)
        val controller = TopBarStatusChip.attachScrolled(toolbar, chip)
        if (offline) showOffline(chip)
        layOut(root)
        return Page(root, toolbar, chip, root.findViewById(belowId), controller)
    }

    @Test
    fun theAlbumPageChipIsCentredInTheEmptyTitleRowAndTheContentDoesNotMove() {
        val online = page(R.layout.fragment_album_page, R.id.album_page_swipe_refresh, offline = false)
        val offline = page(R.layout.fragment_album_page, R.id.album_page_swipe_refresh, offline = true)

        assertEquals(TopBarStatusChip.Mode.IN_TITLE_SLOT, offline.controller.currentMode)
        assertEquals("the bar is 64 dp", dp(offline.root, 64), offline.toolbar.height)
        val centre = (offline.chip.top + offline.chip.bottom) / 2
        assertTrue("the chip is centred in the bar's row (${offline.chip.top}..${offline.chip.bottom} in ${offline.toolbar.height})",
            Math.abs(centre - offline.toolbar.height / 2) <= 1)
        assertEquals("the content starts where it does online", online.below.top, offline.below.top)
        assertEquals("the page is as tall as online", online.root.height, offline.root.height)
        assertTrue("the chip is not under the content", offline.chip.bottom <= offline.below.top)
    }

    @Test
    fun theSlotStartsWhereTheTitleStartsOnceItIsThere() {
        val page = page(R.layout.fragment_album_page, R.id.album_page_swipe_refresh, offline = true)
        val slotLeft = page.chip.left

        page.toolbar.title = "A very long album name"
        page.controller.setNameInBar(true)
        layOut(page.root)

        val title = titleView(page.toolbar, "A very long album name")
        assertEquals("the title starts where the chip started in the slot", title.left, slotLeft)
        assertEquals("under the title the chip still starts at the title", title.left, page.chip.left)
    }

    @Test
    fun theAlbumPageChipIsUnderTheTitleOnceTheNameIsInTheBar() {
        for (fontScale in listOf(1f, 1.5f)) {
            val page = page(R.layout.fragment_album_page, R.id.album_page_swipe_refresh, fontScale, offline = true)
            page.toolbar.title = "Abbey Road"
            page.controller.setNameInBar(true)
            layOut(page.root)

            val title = titleView(page.toolbar, "Abbey Road")
            val gap = visibleTop(page.chip, page.root) - (top(page.toolbar, page.root) + title.bottom)
            assertEquals(TopBarStatusChip.Mode.UNDER_TITLE, page.controller.currentMode)
            assertEquals("the chip starts at the title", title.left, page.chip.left)
            assertTrue("the visible chip is ${gap}px under the title at font scale $fontScale", gap >= 0 && gap <= dp(page.root, 2))
            assertTrue("the bar is one chip line taller", page.chip.bottom > page.toolbar.bottom)
        }
    }

    @Test
    fun theChipGoesBackToTheSlotWhenTheNameLeavesTheBar() {
        val page = page(R.layout.fragment_album_page, R.id.album_page_swipe_refresh, offline = true)
        val slotTop = page.chip.top
        val belowTop = page.below.top
        page.toolbar.title = "Abbey Road"
        page.controller.setNameInBar(true)
        layOut(page.root)
        assertTrue("under the title the content is lower", page.below.top > belowTop)

        page.toolbar.title = ""
        page.controller.setNameInBar(false)
        layOut(page.root)

        assertEquals(TopBarStatusChip.Mode.IN_TITLE_SLOT, page.controller.currentMode)
        assertEquals("the chip is where it was in the slot", slotTop, page.chip.top)
        assertEquals("the content is where it was", belowTop, page.below.top)
    }

    @Test
    fun thePlaylistPageChipIsUnderTheBarWhileTheSearchIsOpen() {
        val page = page(R.layout.fragment_playlist_page, R.id.playlist_page_swipe_refresh, offline = true)
        assertEquals(TopBarStatusChip.Mode.IN_TITLE_SLOT, page.controller.currentMode)
        val belowTop = page.below.top
        // As playlist_page_menu.xml has it: a framework SearchView, ifRoom, not collapsible; a tap opens it.
        val searchView = android.widget.SearchView(page.toolbar.context)
        val item = page.toolbar.menu.add(0, 1, 0, "Search")
        item.actionView = searchView
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        layOut(page.root)
        assertEquals("a closed search keeps the slot", TopBarStatusChip.Mode.IN_TITLE_SLOT, page.controller.currentMode)

        searchView.isIconified = false
        layOut(page.root)
        assertTrue("the search field is open", !searchView.isIconified)

        assertEquals(TopBarStatusChip.Mode.UNDER_TITLE, page.controller.currentMode)
        assertTrue("the chip is under the bar's row, not in it", visibleTop(page.chip, page.root) > top(page.toolbar, page.root) + page.toolbar.height / 2)
        assertTrue("the content is lower by the chip's line", page.below.top > belowTop)

        searchView.isIconified = true
        layOut(page.root)
        assertEquals(TopBarStatusChip.Mode.IN_TITLE_SLOT, page.controller.currentMode)
        assertEquals("the content is back", belowTop, page.below.top)
    }

    @Test
    fun theChipInTheSlotNeverReachesAnActionButton() {
        val page = page(R.layout.fragment_playlist_page, R.id.playlist_page_swipe_refresh, offline = false)
        val menu = page.toolbar.menu
        menu.add(0, 1, 0, "Search").setIcon(R.drawable.ic_search).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 1, "More").setIcon(R.drawable.ic_search).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        showOffline(page.chip)
        page.chip.text = "Offline · A server with a really long name that must ellipsize"
        layOut(page.root)

        val actions = (0 until page.toolbar.childCount).map { page.toolbar.getChildAt(it) }
            .first { it is androidx.appcompat.widget.ActionMenuView }
        assertNotNull(actions)
        assertTrue("the chip (ends at ${page.chip.right}) stops before the actions (start at ${actions.left})", page.chip.right <= actions.left)
    }
}
