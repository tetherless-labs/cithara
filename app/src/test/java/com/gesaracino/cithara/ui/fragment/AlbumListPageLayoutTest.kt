package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The album list page (Home's Most played, Recently played and Recently added, the starred albums,
 * the new releases, an artist's albums, a list from the artist page) on the shared screen code
 * (AOS-10): the views `ScreenViews` needs (a line over the albums and a message instead of them),
 * that the page has one pull-to-refresh layout around the albums and the message (OUX-1.05), and where the
 * message lies in the window at 360x568 and 411x819 dp. Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths and heights: the legacy shadows measure every string as 0
class AlbumListPageLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(): View =
        LayoutInflater.from(context).inflate(R.layout.fragment_album_list_page, FrameLayout(context), false)

    private fun layOut(root: View, widthDp: Int, heightDp: Int) {
        val width = dp(widthDp)
        val height = dp(heightDp)
        root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private class Albums(val root: View) {
        val list: View = root.findViewById(R.id.album_list_recycler_view)
        val emptyLayout: View = root.findViewById(R.id.album_list_empty_layout)
        val message: TextView = root.findViewById(R.id.album_list_message_text_view)
        val notice: TextView = root.findViewById(R.id.album_list_notice_text_view)

        /** What the fragment does with the state. */
        fun apply(state: SectionState) {
            ScreenViews.apply(state, list, emptyLayout, message, notice, R.string.section_empty)
        }
    }

    private fun top(view: View): Int {
        var y = 0
        var current: View? = view
        while (current != null) {
            y += current.top
            current = current.parent as? View
        }
        return y
    }

    private fun left(view: View): Int {
        var x = 0
        var current: View? = view
        while (current != null) {
            x += current.left
            current = current.parent as? View
        }
        return x
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { descendants(group.getChildAt(it)) } } ?: emptyList())

    private fun text(view: TextView) = view.text.toString()

    // ---- the views

    @Test
    fun theViewsScreenViewsNeedAreThereAndStartHidden() {
        val albums = Albums(inflate())

        assertEquals(View.GONE, albums.notice.visibility)
        assertEquals(View.GONE, albums.emptyLayout.visibility)
        assertEquals(View.VISIBLE, albums.list.visibility)
        assertTrue("the message is inside its layout", albums.message.parent === albums.emptyLayout)
        assertTrue(albums.list is RecyclerView)
    }

    @Test
    fun theListAndTheMessageShareOneParentUnderTheNotice() {
        val root = inflate() as ViewGroup
        val albums = Albums(root)

        assertTrue("the list and the message share one parent", albums.list.parent === albums.emptyLayout.parent)
        // The page is one column: the bar, the controls, the notice, then the list and the message.
        val column = albums.notice.parent as ViewGroup
        assertTrue(column === root)
        // The list and the message sit in the pull layout, which is the next row of the column.
        val pull = root.findViewById<View>(R.id.album_list_swipe_refresh)
        assertTrue("the pull layout is a SwipeRefreshLayout", pull is SwipeRefreshLayout)
        assertTrue("under the notice", (albums.list.parent as View).parent === pull)
        assertTrue("the pull layout is in the column", pull.parent === column)
        assertTrue("the notice is above the list", column.indexOfChild(albums.notice) < column.indexOfChild(pull))
        assertEquals("the bar stays the first thing on the page", root.findViewById<View>(R.id.toolbar), root.getChildAt(0))
    }

    @Test
    fun thePageHasOnePullToRefreshLayoutAroundTheListAndTheMessage() {
        val root = inflate()
        val albums = Albums(root)

        assertEquals("exactly one pull layout", 1, descendants(root).count { it is SwipeRefreshLayout })
        val pull = root.findViewById<View>(R.id.album_list_swipe_refresh)
        assertTrue("the list is inside it", generateSequence(albums.list as View?) { it?.parent as? View }.any { it === pull })
        assertTrue("the message is inside it", generateSequence(albums.emptyLayout as View?) { it?.parent as? View }.any { it === pull })
    }

    @Test
    fun theSortButtonAndTheCountAreStillOnTheLineUnderTheBar() {
        val root = inflate()

        assertTrue(root.findViewById<View>(R.id.album_list_sort_image_view) != null)
        assertTrue(root.findViewById<View>(R.id.album_list_count_text_view) != null)
        assertTrue(root.findViewById<View>(R.id.album_list_controls) != null)
    }

    // ---- every state shows the right views

    @Test
    fun everyStateShowsTheRightViews() {
        val albums = Albums(inflate())

        albums.apply(SectionState.DATA)
        assertEquals(View.VISIBLE, albums.list.visibility)
        assertEquals(View.GONE, albums.notice.visibility)
        assertEquals(View.GONE, albums.emptyLayout.visibility)

        albums.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals(View.VISIBLE, albums.list.visibility)
        assertEquals(View.VISIBLE, albums.notice.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(albums.notice))
        assertEquals(View.GONE, albums.emptyLayout.visibility)

        albums.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals(View.GONE, albums.list.visibility)
        assertEquals(View.GONE, albums.notice.visibility)
        assertEquals(View.VISIBLE, albums.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_offline_nothing_saved), text(albums.message))

        albums.apply(SectionState.NOTICE_ONLY)
        assertEquals(View.GONE, albums.list.visibility)
        assertEquals(View.VISIBLE, albums.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(albums.message))

        albums.apply(SectionState.EMPTY)
        assertEquals(View.GONE, albums.list.visibility)
        assertEquals(View.VISIBLE, albums.emptyLayout.visibility)
        assertEquals("No content", context.getString(R.string.section_empty), text(albums.message))

        albums.apply(SectionState.LOADING)
        assertEquals("loading hides the list", View.GONE, albums.list.visibility)
        assertEquals(View.VISIBLE, albums.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_loading), text(albums.message))
        assertEquals(View.GONE, albums.notice.visibility)

        albums.apply(SectionState.DATA_SAVED_ONLY)
        assertEquals(View.VISIBLE, albums.list.visibility)
        assertEquals(View.VISIBLE, albums.notice.visibility)
        assertEquals(context.getString(R.string.section_saved_only), text(albums.notice))
        assertEquals(View.GONE, albums.emptyLayout.visibility)
    }

    @Test @Config(qualifiers = "it-w411dp-h819dp")
    fun theMessagesAreInItalianToo() {
        val albums = Albums(inflate())

        albums.apply(SectionState.EMPTY)
        assertEquals("Nessun contenuto", text(albums.message))
        albums.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals("Sei offline e sul dispositivo non è ancora salvato nulla", text(albums.message))
        albums.apply(SectionState.NOTICE_ONLY)
        assertEquals("Impossibile aggiornare", text(albums.message))
        albums.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals("Impossibile aggiornare", text(albums.notice))
    }

    // ---- where the message lies in the window

    private val messageStates = listOf(SectionState.UNAVAILABLE_OFFLINE, SectionState.NOTICE_ONLY, SectionState.EMPTY)

    private fun assertMessageUnderTheBar(widthDp: Int, heightDp: Int) {
        val root = inflate()
        val albums = Albums(root)
        val toolbar = root.findViewById<View>(R.id.toolbar)

        for (state in messageStates) {
            albums.apply(state)
            layOut(root, widthDp, heightDp)

            val where = "$state at ${widthDp}x$heightDp dp"
            assertTrue("$where: the message has a size", albums.message.height > 0 && albums.message.width > 0)
            assertTrue("$where: under the bar", top(albums.message) >= top(toolbar) + toolbar.height)
            assertTrue("$where: inside the window (bottom ${top(albums.message) + albums.message.height} of ${dp(heightDp)})",
                top(albums.message) + albums.message.height <= dp(heightDp))
            assertTrue("$where: inside the window sideways",
                left(albums.message) >= 0 && left(albums.message) + albums.message.width <= dp(widthDp))
        }
    }

    @Test @Config(qualifiers = "w360dp-h568dp")
    fun theMessageIsUnderTheBarAndInTheWindowAt360x568() = assertMessageUnderTheBar(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theMessageIsUnderTheBarAndInTheWindowAt411x819() = assertMessageUnderTheBar(411, 819)

    @Test @Config(qualifiers = "it-w360dp-h568dp")
    fun theMessageIsUnderTheBarAndInTheWindowAt360x568InItalian() = assertMessageUnderTheBar(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theNoticeIsAboveTheAlbums() {
        val root = inflate()
        val albums = Albums(root)

        albums.apply(SectionState.DATA_WITH_NOTICE)
        layOut(root, 411, 819)

        assertTrue(albums.notice.height > 0)
        assertTrue("the albums start under the notice", top(albums.list) >= top(albums.notice) + albums.notice.height)
        assertFalse("the list has room", albums.list.height <= 0)
    }
}
