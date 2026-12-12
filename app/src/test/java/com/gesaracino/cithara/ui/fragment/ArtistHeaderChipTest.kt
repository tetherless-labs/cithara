package com.gesaracino.cithara.ui.fragment

import android.app.Activity
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.offline.ArtistHeaderChip
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The artist page's connection chip (ArtistHeaderChip): not in the toolbar, so the name keeps its
 * width; next to Back while the header is open, under the name once collapsed, with the bar taller
 * by the chip's line only while the chip shows. The pure placement functions, then the real layout.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class ArtistHeaderChipTest {

    // ---- the pure functions

    @Test
    fun theChipStaysWhereItIsWhileTheHeaderIsMostlyOpenAndArrivesAtTheEnd() {
        assertEquals(0f, ArtistHeaderChip.progress(0, 200), 0f)
        assertEquals(0f, ArtistHeaderChip.progress(-140, 200), 0f) // 70 % collapsed: not yet
        assertEquals(0.5f, ArtistHeaderChip.progress(-170, 200), 0.001f)
        assertEquals(1f, ArtistHeaderChip.progress(-200, 200), 0f)
        assertEquals("never past the end", 1f, ArtistHeaderChip.progress(-260, 200), 0f)
        assertEquals("an offset that is not a scroll is open", 0f, ArtistHeaderChip.progress(30, 200), 0f)
        assertEquals("nothing to collapse", 0f, ArtistHeaderChip.progress(-10, 0), 0f)
    }

    @Test
    fun theOpenPlaceCentresTheChipInTheFirstLine() {
        assertEquals(8, ArtistHeaderChip.openTop(bar = 64, chipHeight = 48))
        assertEquals(10, ArtistHeaderChip.openTop(bar = 64, chipHeight = 44))
    }

    @Test
    fun theCollapsedPlaceIsTheGapUnderTheTitleAndTheBarGrowsToHoldTheChip() {
        // bar 64, a 28 tall title line centred in it: its bottom is at 46; the visible chip starts 1 under it, 10 inside its view.
        val top = ArtistHeaderChip.collapsedTop(bar = 64, titleHeight = 28, chipInset = 10, gap = 1)
        assertEquals(37, top)
        assertEquals("the chip view ends at 85: 21 under the bar", 21, ArtistHeaderChip.growth(bar = 64, collapsedTop = top, chipHeight = 48))
        assertEquals("a chip that fits in the bar needs no growth", 0, ArtistHeaderChip.growth(bar = 64, collapsedTop = 8, chipHeight = 48))
    }

    @Test
    fun theTopGlidesBetweenTheTwoPlaces() {
        assertEquals(8, ArtistHeaderChip.top(0f, 8, 37))
        assertEquals(37, ArtistHeaderChip.top(1f, 8, 37))
        assertEquals(23, ArtistHeaderChip.top(0.5f, 8, 37))
    }

    // ---- the real layout

    private class Page(val root: View, val activity: Activity) {
        val appBar: AppBarLayout = root.findViewById(R.id.appbar)
        val header: CollapsingToolbarLayout = root.findViewById(R.id.collapsing_toolbar)
        val toolbar: Toolbar = root.findViewById(R.id.anim_toolbar)
        val chip: Chip = root.findViewById(R.id.offline_status_chip)

        /** The view the header lays its collapsed title out on: the toolbar child that is a plain View. */
        fun titleArea(): View = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.first { it.javaClass == View::class.java }
    }

    private fun frames() = repeat(8) { shadowOf(Looper.getMainLooper()).idle() }

    private fun dp(value: Int, page: Page) = (value * page.root.resources.displayMetrics.density).toInt()

    private fun open(): Page {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.create().get()
        activity.setTheme(R.style.AppTheme)
        val root = LayoutInflater.from(activity).inflate(R.layout.fragment_artist_page, null, false)
        val page = Page(root, activity)
        page.header.title = "The Quartz Quintet of the Long Name"
        page.chip.setEnsureMinTouchTargetSize(true)
        page.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material) // Back, as the fragment's action bar gives it
        ArtistHeaderChip.attach(page.appBar, page.toolbar, page.chip)
        activity.setContentView(root)
        controller.start().postCreate(null).resume().visible()
        frames()
        return page
    }

    /** The chip view's top from the top of the (pinned) bar, whatever the header's offset. */
    private fun inBar(page: Page): Float = page.chip.top - page.toolbar.top + page.chip.translationY

    private fun goOffline(page: Page) {
        page.chip.text = "Offline · Navidrome"
        page.chip.visibility = View.VISIBLE
        frames()
    }

    private fun collapse(page: Page) {
        page.appBar.setExpanded(false, false)
        frames()
    }

    @Test
    fun theChipIsAPinnedChildOfTheHeaderAndNotOfTheToolbar() {
        val page = open()

        assertSame(page.header, page.chip.parent)
        assertTrue("after the toolbar, so it is drawn over it", page.header.indexOfChild(page.chip) > page.header.indexOfChild(page.toolbar))
        assertEquals(CollapsingToolbarLayout.LayoutParams.COLLAPSE_MODE_PIN, (page.chip.layoutParams as CollapsingToolbarLayout.LayoutParams).collapseMode)
        for (i in 0 until page.toolbar.childCount) assertFalse(page.toolbar.getChildAt(i) === page.chip)
    }

    @Test
    fun onlineTheCollapsedBarIs64DpAndThereIsNoChip() {
        val page = open()
        collapse(page)

        assertEquals(View.GONE, page.chip.visibility)
        assertEquals(dp(64, page), page.toolbar.height)
        assertEquals(0, page.toolbar.titleMarginBottom)
    }

    @Test
    fun offlineTheCollapsedBarIsTallerByTheChipLineAndTheChipIsUnderTheTitleArea() {
        val page = open()
        collapse(page)
        goOffline(page)

        val bar = dp(64, page)
        assertTrue("the bar grew (${page.toolbar.height} px over $bar)", page.toolbar.height > bar)
        assertEquals("the title keeps the first line", page.toolbar.height - bar, page.toolbar.titleMarginBottom)
        val visibleTop = inBar(page) + page.chip.chipDrawable.bounds.top
        assertTrue("the visible chip is under the first line's middle", visibleTop > bar / 2)
        assertTrue("the chip is inside the bar", inBar(page) + page.chip.height <= page.toolbar.height + 1)
        val titleStart = page.titleArea().left + page.toolbar.titleMarginStart
        assertEquals("the chip starts where the title starts", titleStart.toFloat(), page.chip.left + page.chip.translationX, 1f)
    }

    @Test
    fun theTitleAreaIsAsWideOnlineAsOffline() {
        val page = open()
        collapse(page)
        val online = page.titleArea().width
        assertTrue("the title area has a width", online > 0)

        goOffline(page)

        assertEquals("the chip does not narrow the name", online, page.titleArea().width)
    }

    @Test
    fun theHeaderOpenHasTheChipNextToBackCentredInTheFirstLine() {
        val page = open()
        goOffline(page)

        val bar = dp(64, page)
        val centre = inBar(page) + page.chip.height / 2f
        assertEquals("centred in the first line", bar / 2f, centre, 1f)
        assertTrue("next to Back, not at the end", page.chip.left + page.chip.translationX < page.root.width / 2)
    }

    @Test
    fun theBarFollowsTheChipBothWaysWhileThePageIsOpen() {
        val page = open()
        collapse(page)
        val online = page.toolbar.height

        goOffline(page)
        assertTrue(page.toolbar.height > online)

        page.chip.visibility = View.GONE
        frames()
        assertEquals("back online: the bar is 64 dp again", online, page.toolbar.height)
        assertEquals(0, page.toolbar.titleMarginBottom)
    }

    @Test
    fun theMenuStaysCentredInTheFirstLineWhenTheBarGrows() {
        val page = open()
        collapse(page)
        val menu = page.root.findViewById<View>(R.id.button_more_options)
        val before = menu.top

        goOffline(page)

        assertEquals("the menu does not drift down", before, menu.top)
    }
}
