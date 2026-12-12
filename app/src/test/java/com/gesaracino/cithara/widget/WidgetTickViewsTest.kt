package com.gesaracino.cithara.widget

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The per-second tick sets only the times and the progress. The system merges it into the widget
 * it already has, which these tests stand in for with [RemoteViews.reapply] on the drawn view.
 */
@RunWith(AndroidJUnit4::class)
class WidgetTickViewsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val layouts: List<Pair<Int, () -> RemoteViews>> = listOf(
        R.layout.widget_layout_compact to { full(WidgetViewsFactory::populateCompact) },
        R.layout.widget_layout_medium to { full(WidgetViewsFactory::populateMedium) },
        R.layout.widget_layout_large_short to { full(WidgetViewsFactory::populateLarge) },
        R.layout.widget_layout_large to { full(WidgetViewsFactory::populateExpanded) },
    )

    private fun interface Populate {
        fun build(
            ctx: Context, title: String, subtitle: String, album: String, art: Bitmap?, playing: Boolean,
            elapsed: String, total: String, progress: Int, shuffle: Boolean, repeat: Int,
        ): RemoteViews
    }

    private fun full(populate: Populate): RemoteViews {
        val art = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val rv = populate.build(context, "Title", "Artist", "Album", art, true, "0:10", "3:00", 50, true, 0)
        WidgetProvider.attachIntents(context, rv, 0, "cithara://asset/song/s1", "cithara://asset/album/al1", "cithara://asset/artist/ar1")
        return rv
    }

    private fun text(root: View, id: Int): String = root.findViewById<TextView>(id).text.toString()

    @Test
    fun theTickMovesTheTimesAndTheProgress() {
        for ((layout, drawn) in layouts) {
            val root = drawn().apply(context, FrameLayout(context))
            assertEquals("layout $layout", "0:10", text(root, R.id.time_elapsed))

            WidgetViewsFactory.progressOnly(context, layout, "1:30", "3:00", 500).reapply(context, root)

            assertEquals("layout $layout", "1:30", text(root, R.id.time_elapsed))
            assertEquals("layout $layout", "3:00", text(root, R.id.time_total))
            assertEquals("layout $layout", 500, root.findViewById<ProgressBar>(R.id.progress).progress)
            assertEquals("layout $layout", 1000, root.findViewById<ProgressBar>(R.id.progress).max)
        }
    }

    @Test
    fun theTickLeavesTheTitleTheCoverAndTheButtonsAlone() {
        for ((layout, drawn) in layouts) {
            val root = drawn().apply(context, FrameLayout(context))
            val cover = root.findViewById<ImageView>(R.id.album_art).drawable
            val playPause = root.findViewById<ImageView>(R.id.btn_play_pause).drawable
            assertNotNull(cover)

            WidgetViewsFactory.progressOnly(context, layout, "1:30", "3:00", 500).reapply(context, root)

            assertEquals("layout $layout", "Title", text(root, R.id.title))
            assertEquals("layout $layout", "Artist", text(root, R.id.subtitle))
            assertSame("layout $layout", cover, root.findViewById<ImageView>(R.id.album_art).drawable)
            assertSame("layout $layout", playPause, root.findViewById<ImageView>(R.id.btn_play_pause).drawable)
            assertTrue("layout $layout", root.findViewById<View>(R.id.btn_play_pause).hasOnClickListeners())
            assertTrue("layout $layout", root.findViewById<View>(R.id.title).hasOnClickListeners())
        }
    }
}
