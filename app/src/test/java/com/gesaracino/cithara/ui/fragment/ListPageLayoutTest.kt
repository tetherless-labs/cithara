package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.appbar.MaterialToolbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The eleven list pages share one top: a 64 dp bar with the back arrow and the page's name that
 * never collapses (no 172 dp band, no collapsing toolbar), then, where the page has them, one row
 * with the count and one labelled sort button. Inflated on the JVM with Robolectric, and read as
 * text for what must not come back.
 */
@RunWith(AndroidJUnit4::class)
class ListPageLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(layout: Int): View =
        LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)

    private fun name(id: Int) = context.resources.getResourceEntryName(id)

    /** layout -> the sort button it has, if any. */
    private val pages = mapOf(
        R.layout.fragment_album_catalogue to R.id.album_list_sort_image_view,
        R.layout.fragment_artist_catalogue to R.id.artist_list_sort_image_view,
        R.layout.fragment_genre_catalogue to R.id.genre_list_sort_image_view,
        R.layout.fragment_playlist_catalogue to R.id.playlist_list_sort_image_view,
        R.layout.fragment_podcast_channel_catalogue to null,
        R.layout.fragment_album_list_page to R.id.album_list_sort_image_view,
        R.layout.fragment_artist_list_page to R.id.artist_list_sort_image_view,
        R.layout.fragment_song_list_page to R.id.song_list_sort_image_view,
        R.layout.fragment_directory to null,
        R.layout.fragment_index to null,
        R.layout.fragment_filter to null,
    )

    /** The pages whose name does not come from the page's arguments, so the layout names them. */
    private val fixedTitles = mapOf(
        R.layout.fragment_album_catalogue to R.string.album_catalogue_title,
        R.layout.fragment_artist_catalogue to R.string.artist_catalogue_title,
        R.layout.fragment_genre_catalogue to R.string.genre_catalogue_title,
        R.layout.fragment_playlist_catalogue to R.string.playlist_catalogue_title,
        R.layout.fragment_podcast_channel_catalogue to R.string.podcast_channel_catalogue_title,
        R.layout.fragment_filter to R.string.filter_title,
    )

    @Test
    fun theElevenPagesHaveNoBandAndNoCollapsingToolbar() {
        for (layout in pages.keys) {
            val root = inflate(layout)
            val where = context.resources.getResourceEntryName(layout)

            assertEquals("$where has no AppBarLayout", 0, descendants(root).count { it is AppBarLayout })
            assertEquals("$where has no CollapsingToolbarLayout", 0, descendants(root).count { it is CollapsingToolbarLayout })
        }
    }

    @Test
    fun noLayoutFileOfThePagesHasA172dpBandInAnyVariant() {
        val resDir = listOf("src/main/res", "app/src/main/res").map { File(it) }.first { it.isDirectory }
        val names = pages.keys.map { context.resources.getResourceEntryName(it) + ".xml" }.toSet()

        val files = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("layout") }!!
            .flatMap { dir -> dir.listFiles { f -> f.name in names }!!.toList() }
        assertTrue("the eleven layouts are there", files.size >= pages.size)
        for (file in files) {
            val where = "${file.parentFile!!.name}/${file.name}"
            val text = file.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
            assertFalse("$where has a 172dp band", text.contains("172dp"))
            assertFalse("$where has a collapsing band", text.contains("exitUntilCollapsed"))
            assertFalse("$where has a CollapsingToolbarLayout", text.contains("CollapsingToolbarLayout"))
        }
    }

    @Test
    fun theElevenPagesHaveA64dpBarWithTheBackArrowAndANamedStyle() {
        for (layout in pages.keys) {
            val root = inflate(layout)
            val where = context.resources.getResourceEntryName(layout)

            val toolbar = root.findViewById<MaterialToolbar>(R.id.toolbar)
            assertNotNull("$where has a toolbar", toolbar)
            assertEquals("$where: the bar is 64 dp", dp(64), toolbar.layoutParams.height)
            assertNotNull("$where: the bar has the back arrow", toolbar.navigationIcon)
            // The bar is the first thing on the page, above everything else.
            assertTrue("$where: the bar is the first child", (root as ViewGroup).getChildAt(0) === toolbar)
        }
    }

    @Test
    fun thePagesWhoseNameIsFixedNameItOnTheBar() {
        for ((layout, title) in fixedTitles) {
            val toolbar = inflate(layout).findViewById<MaterialToolbar>(R.id.toolbar)

            assertEquals(
                "${context.resources.getResourceEntryName(layout)} titles its bar",
                context.getString(title), toolbar.title.toString(),
            )
        }
    }

    @Test
    fun theBarTitleIsTheTitleSize() {
        val toolbar = inflate(R.layout.fragment_album_catalogue).findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.measure(View.MeasureSpec.makeMeasureSpec(dp(360), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        toolbar.layout(0, 0, dp(360), dp(64))

        val title = descendants(toolbar).filterIsInstance<TextView>().first { it.text.toString() == toolbar.title.toString() }
        val twentyTwoSp = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 22f, context.resources.displayMetrics,
        )
        assertEquals("the title is 22 sp", twentyTwoSp, title.textSize, 0.5f)
    }

    @Test
    fun theSortIsOneLabelledButtonNotAnIconAlone() {
        for ((layout, sortId) in pages) {
            if (sortId == null) continue
            val sort = inflate(layout).findViewById<View>(sortId)

            assertTrue("${name(sortId)} is a Button", sort is Button)
            assertTrue("${name(sortId)} has a label", (sort as Button).text.isNotEmpty())
            assertTrue("${name(sortId)} is 48 dp to touch", sort.minHeight >= dp(48))
        }
    }

    @Test
    fun theCountIsOnTheLeftOfTheSortInOneRow() {
        for ((layout, sortId) in pages) {
            if (sortId == null) continue
            val root = inflate(layout)
            val sort = root.findViewById<View>(sortId)
            val row = sort.parent as ViewGroup
            val count = (0 until row.childCount).map { row.getChildAt(it) }
                .first { it is TextView && it !is Button && it.id != View.NO_ID }

            assertTrue("${name(count.id)} comes before the sort button", row.indexOfChild(count) < row.indexOfChild(sort))
            assertEquals("the count takes the room the button leaves", 1f, (count.layoutParams as android.widget.LinearLayout.LayoutParams).weight, 0f)
        }
    }

    @Test
    fun aWholeEmptyScreenIsAnIllustrationAndALine() {
        // Each also offers Retry under the line, when nothing is saved and a pull failed; it starts hidden.
        val withRetry = mapOf(
            R.id.album_catalogue_empty_layout to R.id.album_catalogue_empty_retry,
            R.id.artist_catalogue_empty_layout to R.id.artist_catalogue_empty_retry,
            R.id.genre_catalogue_empty_layout to R.id.genre_catalogue_empty_retry,
            R.id.playlist_catalogue_empty_layout to R.id.playlist_catalogue_empty_retry,
            R.id.album_list_empty_layout to R.id.album_list_empty_retry,
            R.id.artist_list_empty_layout to R.id.artist_list_empty_retry,
            R.id.song_list_empty_layout to R.id.song_list_empty_retry,
        )
        val emptyStates = mapOf(
            R.layout.fragment_album_catalogue to R.id.album_catalogue_empty_layout,
            R.layout.fragment_artist_catalogue to R.id.artist_catalogue_empty_layout,
            R.layout.fragment_genre_catalogue to R.id.genre_catalogue_empty_layout,
            R.layout.fragment_playlist_catalogue to R.id.playlist_catalogue_empty_layout,
        )
        for ((layout, id) in emptyStates) {
            val empty = inflate(layout).findViewById<ViewGroup>(id)
            val where = name(id)

            assertEquals("$where starts hidden", View.GONE, empty.visibility)
            val retry = withRetry[id]
            assertEquals("$where is an illustration then a line", if (retry == null) 2 else 3, empty.childCount)
            if (retry != null) {
                assertEquals("$where offers Retry last", retry, empty.getChildAt(2).id)
                assertEquals("$where's Retry starts hidden", View.GONE, empty.getChildAt(2).visibility)
            }
            assertTrue("$where starts with the illustration", empty.getChildAt(0) is ImageView)
            assertTrue("$where's second child is the line", empty.getChildAt(1) is TextView)
            assertNotNull("$where's illustration is a drawable", (empty.getChildAt(0) as ImageView).drawable)
        }
    }

    private fun descendants(view: View): List<View> =
        if (view is ViewGroup) listOf(view) + (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else listOf(view)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theCountAndTheLongestSortLabelFitA360dpRow() {
        val root = inflate(R.layout.fragment_playlist_catalogue)
        val sort = root.findViewById<Button>(R.id.playlist_list_sort_image_view)
        val row = sort.parent as ViewGroup
        sort.setText(R.string.playlist_sort_last_updated)
        root.findViewById<TextView>(R.id.playlist_catalogue_count_text_view).text = "124 playlists"

        val width = dp(360)
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        row.layout(0, 0, width, row.measuredHeight)

        assertTrue("the sort button ends inside the row (${sort.right} of $width)", sort.right <= width)
        assertTrue("the button is at least 48 dp high", sort.height >= dp(48))
    }
}
