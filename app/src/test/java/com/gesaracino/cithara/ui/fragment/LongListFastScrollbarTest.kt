package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.content.res.XmlResourceParser
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.helper.recyclerview.FastScrollbar
import com.gesaracino.cithara.helper.recyclerview.ScrollbarFixture
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.Artist
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.adapter.DownloadHorizontalAdapter
import com.gesaracino.cithara.ui.adapter.MusicIndexAdapter
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock

/**
 * A long list behaves like a short one. The Downloads list and the music folder index, the two
 * lists with a fast scroller, keep no lane for its handle: the rows end where they end in every
 * other song list, whatever the length. The handle is out of sight at rest, shows while the list
 * scrolls and fades out after it is idle.
 */
@RunWith(AndroidJUnit4::class)
class LongListFastScrollbarTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private val density get() = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    // ---- The layouts, read as the file says.

    /** A dimension attribute of the one view with this id in a layout, 0 where it has none. */
    private fun dimension(layout: Int, viewId: Int, attr: Int): Int {
        val parser: XmlResourceParser = context.resources.getLayout(layout)
        try {
            while (parser.next() != XmlResourceParser.END_DOCUMENT) {
                if (parser.eventType != XmlResourceParser.START_TAG) continue
                if (parser.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", 0) != viewId) continue
                val styled = context.obtainStyledAttributes(parser, intArrayOf(attr))
                try {
                    return styled.getDimensionPixelSize(0, 0)
                } finally {
                    styled.recycle()
                }
            }
        } finally {
            parser.close()
        }
        throw AssertionError("no view ${context.resources.getResourceEntryName(viewId)} in the layout")
    }

    @Test
    fun theDownloadsListKeepsNoLaneAtItsEndForTheHandle() {
        val list = R.id.downloaded_recycler_view
        val layout = R.layout.fragment_download

        assertEquals(0, dimension(layout, list, android.R.attr.paddingEnd))
        assertEquals(0, dimension(layout, list, android.R.attr.paddingRight))
        assertEquals(0, dimension(layout, list, android.R.attr.padding))
        // The start keeps the screen margin the rows start at.
        assertEquals(dp(16), dimension(layout, list, android.R.attr.paddingStart))
    }

    @Test
    fun theMusicFolderIndexKeepsNoLaneAtItsEndForTheHandle() {
        val list = R.id.index_recycler_view
        val layout = R.layout.fragment_index

        assertEquals(0, dimension(layout, list, android.R.attr.paddingEnd))
        assertEquals(0, dimension(layout, list, android.R.attr.paddingRight))
        assertEquals(0, dimension(layout, list, android.R.attr.padding))
    }

    // ---- Where the rows end.

    private fun songs(count: Int): List<Child> = (1..count).map { n ->
        Child("id$n").apply {
            title = "Song $n"
            album = "Album $n"
            albumId = "album$n"
            artist = "Artist $n"
            artistId = "artist$n"
        }
    }

    /** The adapter as it is, but the rows are not bound: no cover to fetch. */
    private class UnboundDownloadAdapter : DownloadHorizontalAdapter(mock(ClickCallback::class.java)) {
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = Unit
    }

    private class Edges(val moreIconRight: Int, val headingLineStart: Int, val headingLineEnd: Int)

    /**
     * The Downloads list as the layout file has it (the paddings are read from it) with this many
     * songs, and the distances of the first row's more button and heading line from the screen's
     * right edge (and the line's start from the left).
     */
    private fun downloadsEdges(songCount: Int): Edges {
        val layout = R.layout.fragment_download
        val list = R.id.downloaded_recycler_view
        val recycler = RecyclerView(context)
        recycler.clipToPadding = false
        recycler.setPaddingRelative(
            dimension(layout, list, android.R.attr.paddingStart),
            dimension(layout, list, android.R.attr.paddingTop),
            dimension(layout, list, android.R.attr.paddingEnd),
            dimension(layout, list, android.R.attr.paddingBottom),
        )
        recycler.layoutManager = LinearLayoutManager(context)
        val adapter = UnboundDownloadAdapter()
        adapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, Constants.DOWNLOAD_TYPE_TRACK, null, songs(songCount))
        recycler.adapter = adapter
        val width = dp(ScrollbarFixture.WIDTH_DP)
        recycler.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(ScrollbarFixture.HEIGHT_DP), View.MeasureSpec.EXACTLY),
        )
        recycler.layout(0, 0, width, dp(ScrollbarFixture.HEIGHT_DP))

        val row = recycler.getChildAt(0)
        assertNotNull(row)
        val more = row.findViewById<View>(R.id.downloaded_item_more_button)
        val heading = row.findViewById<ViewGroup>(R.id.divider)
        // The icon is inside the button's end padding; the heading's end margin is outside its frame.
        return Edges(
            moreIconRight = width - (row.left + more.right - more.paddingEnd),
            headingLineStart = row.left + heading.left,
            headingLineEnd = width - (row.left + heading.right),
        )
    }

    /** The reference: the song list's track row (album, playlist and every other song page), no list padding. */
    private fun songListEdges(): Edges {
        val width = dp(ScrollbarFixture.WIDTH_DP)
        val row = LayoutInflater.from(context).inflate(R.layout.item_horizontal_track, FrameLayout(context), false)
        val sector = row.findViewById<ViewGroup>(R.id.different_disk_divider_sector)
        sector.visibility = View.VISIBLE
        row.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        row.layout(0, 0, width, row.measuredHeight)
        val more = row.findViewById<View>(R.id.search_result_song_more_button)
        val line = row.findViewById<View>(R.id.different_disk_divider)
        return Edges(
            moreIconRight = width - (more.right - more.paddingEnd),
            headingLineStart = sector.left + sector.paddingStart,
            headingLineEnd = width - (sector.left + line.right),
        )
    }

    @Test
    fun aLongDownloadsListEndsWhereAShortOneDoes() {
        val short = downloadsEdges(2)
        val long = downloadsEdges(200)

        assertEquals(short.moreIconRight, long.moreIconRight)
        assertEquals(short.headingLineStart, long.headingLineStart)
        assertEquals(short.headingLineEnd, long.headingLineEnd)
    }

    @Test
    fun theDownloadsRowsEndWhereTheSongListRowsDo() {
        val reference = songListEdges()
        val long = downloadsEdges(200)

        // The three dots sit 12 dp from the right edge in both.
        assertEquals(dp(12), reference.moreIconRight)
        assertEquals(reference.moreIconRight, long.moreIconRight)
        // The group heading's line ends as far from the right edge as it starts from the left: 16 dp.
        assertEquals(dp(16), long.headingLineStart)
        assertEquals(long.headingLineStart, long.headingLineEnd)
        // ... which is where the song list's disc heading line ends.
        assertEquals(dp(16), reference.headingLineStart)
        assertEquals(reference.headingLineEnd, long.headingLineEnd)
    }

    // ---- The handle.

    private fun downloadsFixture(songCount: Int): ScrollbarFixture {
        val layout = R.layout.fragment_download
        val list = R.id.downloaded_recycler_view
        val recycler = RecyclerView(context)
        recycler.clipToPadding = false
        recycler.setPaddingRelative(
            dimension(layout, list, android.R.attr.paddingStart),
            dimension(layout, list, android.R.attr.paddingTop),
            dimension(layout, list, android.R.attr.paddingEnd),
            dimension(layout, list, android.R.attr.paddingBottom),
        )
        recycler.layoutManager = LinearLayoutManager(context)
        val adapter = UnboundDownloadAdapter()
        recycler.adapter = adapter
        val scrollbar = FastScrollbar(context)
        // The same three calls as DownloadFragment.
        scrollbar.setViewsToUse(R.layout.layout_fast_scrollbar, R.id.fastscroller_bubble, R.id.fastscroller_handle)
        scrollbar.setRecyclerView(recycler)
        adapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, Constants.DOWNLOAD_TYPE_TRACK, null, songs(songCount))
        val frame = FrameLayout(context)
        frame.addView(recycler, FrameLayout.LayoutParams(-1, -1))
        frame.addView(scrollbar, FrameLayout.LayoutParams(-2, -1, android.view.Gravity.END))
        return ScrollbarFixture(frame, recycler, scrollbar)
    }

    private class UnboundIndexAdapter : MusicIndexAdapter(mock(ClickCallback::class.java)) {
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = Unit
    }

    /** The real fragment_index, with its recycler view and scroller, as IndexFragment wires them. */
    private fun indexFixture(folderCount: Int): ScrollbarFixture {
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_index, FrameLayout(context), false)
        val recycler = root.findViewById<RecyclerView>(R.id.index_recycler_view)
        val scrollbar = root.findViewById<FastScrollbar>(R.id.fast_scrollbar)
        recycler.layoutManager = LinearLayoutManager(context)
        val adapter = UnboundIndexAdapter()
        recycler.adapter = adapter
        adapter.setItems((1..folderCount).map { Artist("id$it", "Folder $it") })
        scrollbar.setRecyclerView(recycler)
        scrollbar.setViewsToUse(R.layout.layout_fast_scrollbar, R.id.fastscroller_bubble, R.id.fastscroller_handle)
        return ScrollbarFixture(root, recycler, scrollbar)
    }

    private fun assertHandleOnlyWhileScrolling(f: ScrollbarFixture) {
        assertTrue("the list should be longer than the screen", f.recycler.canScrollVertically(1))
        // At rest it is hidden, however long the list is.
        f.idle(3000)
        assertFalse(f.scrollbar.isHandleShown)
        assertEquals(0f, f.handle.alpha, 0f)

        // It shows while the list scrolls.
        f.scroll()
        f.idle(400)
        assertTrue(f.scrollbar.isHandleShown)
        assertEquals(1f, f.handle.alpha, 0.001f)

        // And it fades out about 1.5 s after the list is idle.
        f.idle(1000)
        assertTrue(f.scrollbar.isHandleShown)
        f.idle(300)
        assertFalse(f.scrollbar.isHandleShown)
        f.idle(500)
        assertEquals(0f, f.handle.alpha, 0.001f)
    }

    @Test
    fun aLongDownloadsListHidesTheHandleAtRestAndShowsItWhileScrolling() {
        assertHandleOnlyWhileScrolling(downloadsFixture(200))
    }

    @Test
    fun aShortDownloadsListNeverShowsTheHandle() {
        val f = downloadsFixture(3)

        f.scroll()
        f.idle(400)

        assertFalse(f.recycler.canScrollVertically(1))
        assertFalse(f.scrollbar.isHandleShown)
        assertEquals(0f, f.handle.alpha, 0f)
    }

    @Test
    fun aLongDownloadsListTakesNoTouchOffTheHandleSoTheMoreButtonsWork() {
        val f = downloadsFixture(200)
        val x = f.widthPx - f.dp(20).toFloat()
        val y = f.heightPx / 2f

        // Hidden: the more button's place is the list's.
        assertFalse(f.scrollbar.onTouchEvent(f.down(x, y)))

        f.scroll()
        f.idle(400)

        // Shown, and the touch is below the handle: still the list's.
        assertFalse(f.scrollbar.onTouchEvent(f.down(x, f.handle.y + f.handle.height + f.dp(100))))
    }

    @Test
    fun aLongMusicFolderIndexHidesTheHandleAtRestAndShowsItWhileScrolling() {
        assertHandleOnlyWhileScrolling(indexFixture(200))
    }

    @Test
    fun aShortMusicFolderIndexNeverShowsTheHandle() {
        val f = indexFixture(3)

        f.scroll()
        f.idle(400)

        assertFalse(f.scrollbar.isHandleShown)
    }

    @Test
    fun theMusicFolderIndexTakesNoTouchWhileTheHandleIsHidden() {
        val f = indexFixture(200)
        val (x, y) = f.handleCentre()

        assertFalse(f.scrollbar.onTouchEvent(f.down(x, y)))
    }
}
