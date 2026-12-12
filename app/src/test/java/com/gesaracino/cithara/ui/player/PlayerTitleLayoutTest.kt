package com.gesaracino.cithara.ui.player

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A long song title takes up to two lines on the full player (then "...") and the mini player keeps
 * one. When the title wraps the cover gives the room: everything under the title stays where it was
 * and nothing overlaps, also on a small 360 x 640 dp phone, with the taller controls row.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the legacy shadows measure every string as 0
@Config(qualifiers = "w360dp-h640dp-port-xxhdpi")
class PlayerTitleLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(): ViewGroup =
        LayoutInflater.from(context).inflate(R.layout.inner_fragment_player_controller_layout, null) as ViewGroup

    /** Lays the player out in 360 x 568 dp: a 640 dp screen less its status and navigation bars. */
    private fun layOut(root: ViewGroup, title: String): List<View> {
        root.findViewById<TextView>(R.id.player_media_title_label).text = title
        root.measure(MeasureSpec.makeMeasureSpec(dp(360), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(568), MeasureSpec.EXACTLY))
        root.layout(0, 0, dp(360), dp(568))
        return (0 until root.childCount).map { root.getChildAt(it) }
    }

    private val shortTitle = "Intro"
    private val longTitle = "The Ballad of a Very Long Song Title That Goes On and On for Quite a While Without Stopping (Live at the Royal Albert Hall)"

    @Test
    fun theFullPlayerTitleTakesTwoLinesAndTheArtistOne() {
        // One file serves the four shapes (portrait, landscape, the two tablets): no variant has a title block of its own.
        for (variant in listOf("layout-land", "layout-sw600dp", "layout-sw600dp-land")) {
            assertTrue("$variant must not have its own title block", !java.io.File("src/main/res/$variant/view_player_title_block.xml").exists())
        }
        val xml = java.io.File("src/main/res/layout/view_player_title_block.xml").readText()
        val artist = xml.substringAfter("""android:id="@+id/player_artist_name_label"""").substringBefore("/>")
        assertTrue(artist.contains("""android:maxLines="1""""))
        val inflated = inflate().findViewById<TextView>(R.id.player_media_title_label)
        assertEquals(2, inflated.maxLines)
        assertEquals(android.text.TextUtils.TruncateAt.END, inflated.ellipsize)
    }

    @Test
    fun theMiniPlayerKeepsOneLine() {
        val header = LayoutInflater.from(context).inflate(R.layout.player_header_bottom_sheet, null)
        assertEquals(1, header.findViewById<TextView>(R.id.player_header_media_title_label).maxLines)
        assertEquals(1, header.findViewById<TextView>(R.id.player_header_media_artist_label).maxLines)
    }

    @Test
    fun aLongTitleWrapsToTwoLinesAndIsCutWithDotsAfterThem() {
        val root = inflate()
        layOut(root, longTitle.repeat(3))
        val title = root.findViewById<TextView>(R.id.player_media_title_label)

        assertEquals(2, title.lineCount)
        assertTrue("the third line is cut with an ellipsis", title.layout.getEllipsisCount(1) > 0)
    }

    @Test
    fun aWrappedTitleMovesNothingUnderItAndNothingOverlaps() {
        val oneLine = inflate()
        val twoLines = inflate()
        val before = layOut(oneLine, shortTitle)
        val after = layOut(twoLines, longTitle)
        assertEquals(1, oneLine.findViewById<TextView>(R.id.player_media_title_label).lineCount)
        assertEquals(2, twoLines.findViewById<TextView>(R.id.player_media_title_label).lineCount)

        // Children, top to bottom: handle, speed/format row, cover, title block, action chips, progress, controls, bottom bar.
        assertEquals(8, after.size)
        val title = 3
        for (index in title + 1 until after.size) {
            assertEquals("child $index stays where it was", before[index].top, after[index].top)
            assertEquals("child $index keeps its height", before[index].height, after[index].height)
        }

        // The cover takes the difference, and still has room to show.
        assertTrue("the cover grows back when the title is short", before[2].height > after[2].height)
        // (122 dp with one line, 94 dp with two, on the smallest screen: 640 dp less 72 dp of system bars.)
        assertTrue("the cover keeps at least 80 dp on a 360 x 640 dp phone, has ${after[2].height / context.resources.displayMetrics.density}", after[2].height >= dp(80))

        // No overlap, nothing under the bottom edge.
        for (index in 1 until after.size) {
            assertTrue("child $index starts under child ${index - 1}", after[index].top >= after[index - 1].bottom)
        }
        assertTrue(after.last().bottom <= dp(568))
        assertTrue(after[title].height > before[title].height)
    }
}
