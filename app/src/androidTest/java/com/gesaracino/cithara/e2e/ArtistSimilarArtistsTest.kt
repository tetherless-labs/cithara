package com.gesaracino.cithara.e2e

import android.graphics.Rect
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.R
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.LibraryNav
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.Pages
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.ui.activity.MainActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UX-070: the "Similar artists" grid of the artist page. Every tile must lie inside the grid's
 * content area, whatever the screen width, the density and the language: the whole circle, the name
 * starting at the circle's left edge, the "more" button inside the tile, and no tile over the next.
 *
 * Read-only on the server (an artist page is opened, nothing is written). LMS is the server whose
 * dataset artists have similar artists (`getArtistInfo2` of the artist "Lumen Fields").
 *
 * What UI Automator sees are the views' bounds, so a photo that is wider than its cell shows as a
 * photo that sticks out of the grid's content area (or over its neighbour), and a name that starts
 * left of the circle as a name left of the circle's left edge. The screenshot of the page is saved
 * on the device (`/data/local/tmp/ux-070-<name>.png`) for whoever pulls it.
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh lms <serial>
 * --reuse --class com.gesaracino.cithara.e2e.ArtistSimilarArtistsTest`.
 */
@RunWith(AndroidJUnit4::class)
class ArtistSimilarArtistsTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun tearDown() {
        runCatching { scenario?.close() }
        scenario = null
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
    }

    /** What one similar-artist tile shows, in screen pixels. */
    private class Tile(val name: String, val photo: Rect, val label: Rect, val more: Rect)

    @Test
    fun everySimilarArtistTileFitsItsCell() {
        provisioning.signIn(e2e.config)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
        LibraryRobot().open()
        LibraryNav.openArtist(ARTIST).waitForLoaded()

        val page = Ui.id("fragment_artist_page_nested_scroll_view")
        val title = By.text(Ui.string(R.string.artist_page_title_album_more_like_this_button))
        Ui.scrollTo("the Similar artists section", page, title)
        Pages.bringToUpperHalf(page, title)
        Pages.waitForStill(Ui.id("similar_artists_recycler_view"))
        Ui.await("the similar artists", Ui.id("artist_cover_image_view"))
        screenshot("section")

        val margin = InstrumentationRegistry.getInstrumentation().targetContext.resources.getDimensionPixelSize(R.dimen.screen_margin)
        val seen = LinkedHashMap<String, Tile>()
        var before: List<String> = emptyList()
        repeat(MAX_SWIPES) {
            val grid = Ui.device.findObject(Ui.id("similar_artists_recycler_view")) ?: return@repeat
            for (tile in tilesOf(grid)) seen[tile.name] = tile
            val shown = Ui.textsOf(Ui.id("artist_name_label"))
            if (shown == before) return@repeat
            before = shown
            Pages.swipe(Ui.device.findObject(page), horizontal = false, towardsEnd = true, fraction = 0.45f)
        }
        screenshot("end")

        val grid = Ui.device.findObject(Ui.id("similar_artists_recycler_view"))
        val left = grid.visibleBounds.left + margin
        val right = grid.visibleBounds.right - margin
        val problems = ArrayList<String>()
        for (tile in seen.values) {
            val photo = tile.photo
            if (photo.left < left - TOLERANCE_PX) problems += "${tile.name}: the photo starts ${left - photo.left}px left of the grid's content"
            if (photo.right > right + TOLERANCE_PX) problems += "${tile.name}: the photo ends ${photo.right - right}px right of the grid's content"
            if (photo.height() > photo.width() + TOLERANCE_PX) problems += "${tile.name}: the photo is not square (${photo.width()}x${photo.height()})"
            if (Math.abs(tile.label.left - photo.left) > TOLERANCE_PX) problems += "${tile.name}: the name starts ${tile.label.left - photo.left}px from the photo's left edge"
            if (tile.label.left < left - TOLERANCE_PX) problems += "${tile.name}: the name starts left of the grid's content"
            if (tile.more.right > photo.right + TOLERANCE_PX) problems += "${tile.name}: the more button ends ${tile.more.right - photo.right}px right of the photo"
            if (tile.more.right > right + TOLERANCE_PX) problems += "${tile.name}: the more button is outside the grid's content"
            if (tile.more.left < tile.label.right - TOLERANCE_PX) problems += "${tile.name}: the more button overlaps the name"
        }
        // Two tiles of one row do not overlap.
        val tiles = seen.values.toList()
        for (a in tiles) for (b in tiles) {
            if (a !== b && Math.abs(a.photo.top - b.photo.top) <= TOLERANCE_PX && a.photo.left < b.photo.left && a.photo.right > b.photo.left + TOLERANCE_PX) {
                problems += "${a.name} and ${b.name}: the photos overlap by ${a.photo.right - b.photo.left}px"
            }
        }
        val columns = tiles.map { it.photo.left }.distinct().size
        reportE2e("ux070", "${tiles.size} tiles checked, $columns columns, ${problems.size} problems")
        assertTrue("the similar artists grid holds ${tiles.size} tiles, which is too few to judge (at least 4)", tiles.size >= MIN_TILES)
        assertTrue("similar artist tiles that do not fit their cell: ${problems.joinToString("; ")}", problems.isEmpty())
    }

    /** The tiles of [grid] that are whole on the screen: photo, name and button, paired by position. */
    private fun tilesOf(grid: androidx.test.uiautomator.UiObject2): List<Tile> {
        val bottomLimit = (Ui.device.displayHeight * BOTTOM_BAR_FRACTION).toInt()
        val photos = grid.findObjects(Ui.id("artist_cover_image_view")).map { it.visibleBounds }
        val labels = grid.findObjects(Ui.id("artist_name_label")).map { it to it.visibleBounds }
        val buttons = grid.findObjects(Ui.id("artist_card_more_button")).map { it.visibleBounds }
        val tiles = ArrayList<Tile>()
        for (photo in photos) {
            if (photo.bottom > bottomLimit || photo.height() < photo.width() - TOLERANCE_PX) continue // cut by the screen, not by the layout
            // The name under this photo: the nearest label below it that starts within the photo's span (or left of it: the defect).
            val label = labels.filter { it.second.top >= photo.bottom - TOLERANCE_PX && it.second.left < photo.right }
                .filter { Math.abs(it.second.centerX() - photo.centerX()) < photo.width() }
                .minByOrNull { it.second.top } ?: continue
            val more = buttons.filter { it.centerY() in label.second.top - LABEL_SLACK_PX..label.second.bottom + LABEL_SLACK_PX && it.left >= label.second.right - TOLERANCE_PX }
                .minByOrNull { it.left } ?: continue
            val text = label.first.text ?: continue
            tiles += Tile(text, Rect(photo), Rect(label.second), Rect(more))
        }
        return tiles
    }

    private fun screenshot(name: String) {
        // The shell's own screenshot, written where the shell can pull it from; nothing about the server is on screen but the dataset.
        Ui.device.executeShellCommand("screencap -p /data/local/tmp/ux-070-$name.png")
    }

    private companion object {
        const val ARTIST = "Lumen Fields"
        const val MAX_SWIPES = 8
        const val MIN_TILES = 4
        const val TOLERANCE_PX = 2
        const val LABEL_SLACK_PX = 60
        const val BOTTOM_BAR_FRACTION = 0.86f
    }
}
