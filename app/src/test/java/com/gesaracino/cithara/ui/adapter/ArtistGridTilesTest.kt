package com.gesaracino.cithara.ui.adapter

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.helper.recyclerview.GridItemDecoration
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.util.TileSizeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UX-070: the tiles of the artist page's "Similar artists" grid fit their cell at any screen width,
 * density and span count. The real adapter, grid layout manager and decoration of the artist page are
 * laid out on the JVM; each tile's photo must lie inside the tile, be square, and the name must start
 * at the photo's left edge, with the "more" button inside the tile.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths
class ArtistGridTilesTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private val noClicks = object : ClickCallback {}

    private fun artists() = listOf(
        "Metallica", "Queen", "A name that is much too long to fit in half of a phone screen",
        "星屑ラジオ", "Various Artists", "Oriel Hart", "Renée Caillaux",
    ).mapIndexed { index, name -> ArtistID3("ar-$index", name, null, 1) }

    /** Lays the grid out as the artist page does, at the width of the screen, and returns it. */
    private fun grid(spanCount: Int, spacing: Int): RecyclerView {
        val metrics = context.resources.displayMetrics
        val margin = context.resources.getDimensionPixelSize(R.dimen.screen_margin)
        val adapter = ArtistCarouselAdapter(noClicks).apply { setItems(artists()) }
        val recycler = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, spanCount)
            addItemDecoration(GridItemDecoration(spanCount, spacing, false))
            setPadding(margin, 0, margin, 0)
            clipToPadding = false
            setHasFixedSize(true)
            this.adapter = adapter
        }
        recycler.measure(
            MeasureSpec.makeMeasureSpec(metrics.widthPixels, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(10_000, MeasureSpec.AT_MOST),
        )
        recycler.layout(0, 0, recycler.measuredWidth, recycler.measuredHeight)
        return recycler
    }

    private fun assertTilesFit(spanCount: Int, spacing: Int) {
        val recycler = grid(spanCount, spacing)
        val margin = context.resources.getDimensionPixelSize(R.dimen.screen_margin)
        assertEquals("every artist has a tile", artists().size, recycler.childCount)
        val contentLeft = margin
        val contentRight = recycler.width - margin
        val rows = HashMap<Int, MutableList<View>>()

        for (index in 0 until recycler.childCount) {
            val tile = recycler.getChildAt(index)
            val name = "tile $index at ${recycler.width}px, $spanCount columns"
            val photo = tile.findViewById<View>(R.id.artist_cover_image_view)
            val label = tile.findViewById<TextView>(R.id.artist_name_label)
            val more = tile.findViewById<View>(R.id.artist_card_more_button)
            assertNotNull(name, photo)

            assertTrue("$name: the tile is inside the grid's content area", tile.left >= contentLeft && tile.right <= contentRight)
            assertTrue("$name: the photo has a size", photo.width > 0)
            assertEquals("$name: the photo is square", photo.width, photo.height)
            assertTrue("$name: the photo is inside the tile (left)", photo.left >= 0)
            assertTrue("$name: the photo is inside the tile (right)", photo.right <= tile.width)
            assertEquals("$name: the photo is as wide as the tile", tile.width, photo.width)
            assertEquals("$name: the name starts at the photo's left edge", photo.left, label.left)
            assertTrue("$name: the name ends before the more button", label.right <= more.left)
            assertTrue("$name: the more button is inside the tile", more.left >= 0 && more.right <= tile.width)
            assertTrue("$name: the name has some width", label.width > 0)
            assertEquals("$name: the name is on one line", 1, label.maxLines)
            rows.getOrPut(tile.top) { ArrayList() }.add(tile)
        }
        // Neighbours of one row do not overlap.
        for (row in rows.values) {
            val sorted = row.sortedBy { it.left }
            for (i in 1 until sorted.size) {
                assertTrue("tiles of a row overlap at ${recycler.width}px", sorted[i - 1].right <= sorted[i].left)
            }
        }
    }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun twoColumnsAt360dp() = assertTilesFit(2, spacingFor())

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun threeColumnsAt360dp() = assertTilesFit(3, spacingFor())

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi")
    fun twoColumnsAt411dp() = assertTilesFit(2, spacingFor())

    @Test @Config(qualifiers = "w411dp-h891dp-420dpi")
    fun threeColumnsAt411dp() = assertTilesFit(3, spacingFor())

    /** A small API 24 phone. */
    @Test @Config(qualifiers = "w320dp-h480dp-xhdpi")
    fun twoColumnsAt320dp() = assertTilesFit(2, spacingFor())

    @Test @Config(qualifiers = "w320dp-h480dp-xhdpi")
    fun threeColumnsAt320dp() = assertTilesFit(3, spacingFor())

    /** The columns and spacing the artist page really takes from the tile size setting. */
    @Test @Config(qualifiers = "w411dp-h891dp-420dpi")
    fun theColumnsOfTheTileSizeSettingFit() {
        TileSizeManager.getInstance().calculateTileSize(context)
        assertTilesFit(TileSizeManager.getInstance().getTileSpanCount(context), TileSizeManager.getInstance().getTileSpacing(context))
    }

    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun theColumnsOfTheTileSizeSettingFitAt360dp() {
        TileSizeManager.getInstance().calculateTileSize(context)
        assertTilesFit(TileSizeManager.getInstance().getTileSpanCount(context), TileSizeManager.getInstance().getTileSpacing(context))
    }

    private fun spacingFor(): Int {
        TileSizeManager.getInstance().calculateTileSize(context)
        return TileSizeManager.getInstance().getTileSpacing(context)
    }
}
