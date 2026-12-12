package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.components.PageSwipeRefreshLayout
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import com.google.android.material.appbar.AppBarLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The song list of the playlist page on the shared screen code (AOS-4), the twin of
 * [AlbumPageTracksLayoutTest]: the views `ScreenViews` needs (a line over the songs and a message
 * instead of them), the spinner of the first load, where each lies in the window under the
 * collapsing header (portrait) or in the songs pane (landscape) at 360x568, 411x819 and 640x336 dp,
 * that the pull-to-refresh layout still lets a pull start while the message shows, and that the old
 * views are gone. Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths and heights: the legacy shadows measure every string as 0
class PlaylistPageTracksLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(): View =
        LayoutInflater.from(context).inflate(R.layout.fragment_playlist_page, FrameLayout(context), false)

    /** Measures and lays [root] out in a window of [widthDp] by [heightDp] (no insets). */
    private fun layOut(root: View, widthDp: Int, heightDp: Int) {
        val width = dp(widthDp)
        val height = dp(heightDp)
        root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private class Songs(val root: View) {
        val list: View = root.findViewById(R.id.song_recycler_view)
        val emptyLayout: View = root.findViewById(R.id.playlist_tracks_empty_layout)
        val message: TextView = root.findViewById(R.id.playlist_tracks_message_text_view)
        val notice: TextView = root.findViewById(R.id.playlist_tracks_notice_text_view)
        val spinner: View = root.findViewById(R.id.song_recycler_view_placeholder)

        /** What the fragment does with the state. */
        fun apply(state: SectionState) {
            // As PlaylistPageFragment: the page owns its placeholder while loading.
            ScreenViews.apply(state, list, emptyLayout, message, notice, R.string.playlist_page_empty, true)
            spinner.visibility = if (state == SectionState.LOADING) View.VISIBLE else View.GONE
        }
    }

    /** The position of [view] in the window, summing the offsets of its parents. */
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

    private fun text(view: TextView) = view.text.toString()

    // ---- the views

    @Test
    fun theViewsScreenViewsNeedAreThereInPortraitAndStartHidden() {
        val songs = Songs(inflate())

        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals(View.GONE, songs.emptyLayout.visibility)
        assertEquals("the spinner starts off and is driven by the state", View.GONE, songs.spinner.visibility)
        assertEquals(View.VISIBLE, songs.list.visibility)
        assertTrue("the message is inside its layout", songs.message.parent === songs.emptyLayout)
    }

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun theViewsScreenViewsNeedAreThereInLandscapeToo() {
        val root = inflate()
        assertNotNull("this is the landscape layout", root.findViewById<View>(R.id.playlist_info_scroll_view))
        val songs = Songs(root)

        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals(View.GONE, songs.emptyLayout.visibility)
        assertEquals(View.GONE, songs.spinner.visibility)
        assertEquals(View.VISIBLE, songs.list.visibility)
        assertTrue("the message is inside its layout", songs.message.parent === songs.emptyLayout)
    }

    @Test
    fun theOldEmptyLabelIsGoneAndTheSpinnerLeftTheHeader() {
        val root = inflate()

        assertEquals("the old view id is gone", 0, context.resources.getIdentifier("empty_playlist_label", "id", context.packageName))
        assertFalse("the spinner is not in the header any more",
            isInside(root.findViewById(R.id.song_recycler_view_placeholder), root.findViewById(R.id.app_bar_layout)))
        assertTrue("it is in the songs pane", root.findViewById<View>(R.id.song_recycler_view_placeholder).parent === root.findViewById(R.id.playlist_tracks_pane))
    }

    private fun isInside(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    // ---- every state shows the right views

    private fun assertStates(root: View) {
        val songs = Songs(root)

        songs.apply(SectionState.DATA)
        assertEquals(View.VISIBLE, songs.list.visibility)
        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals(View.GONE, songs.emptyLayout.visibility)
        assertEquals(View.GONE, songs.spinner.visibility)

        songs.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals(View.VISIBLE, songs.list.visibility)
        assertEquals(View.VISIBLE, songs.notice.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(songs.notice))
        assertEquals(View.GONE, songs.emptyLayout.visibility)

        songs.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals(View.GONE, songs.list.visibility)
        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals(View.VISIBLE, songs.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_offline_nothing_saved), text(songs.message))
        assertEquals(View.GONE, songs.spinner.visibility)

        songs.apply(SectionState.NOTICE_ONLY)
        assertEquals(View.GONE, songs.list.visibility)
        assertEquals(View.VISIBLE, songs.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(songs.message))
        assertEquals(View.GONE, songs.spinner.visibility)

        songs.apply(SectionState.EMPTY)
        assertEquals(View.GONE, songs.list.visibility)
        assertEquals(View.VISIBLE, songs.emptyLayout.visibility)
        assertEquals("the page's own line", context.getString(R.string.playlist_page_empty), text(songs.message))
        assertEquals(View.GONE, songs.spinner.visibility)

        songs.apply(SectionState.LOADING)
        assertEquals("loading keeps the list's own appearance", View.VISIBLE, songs.list.visibility)
        assertEquals(View.GONE, songs.emptyLayout.visibility)
        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals("the spinner is on only while loading", View.VISIBLE, songs.spinner.visibility)

        songs.apply(SectionState.DATA)
        assertEquals("and off again with any other state", View.GONE, songs.spinner.visibility)
    }

    @Test fun everyStateShowsTheRightViewsInPortrait() = assertStates(inflate())

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun everyStateShowsTheRightViewsInLandscape() = assertStates(inflate())

    @Test @Config(qualifiers = "it-w411dp-h819dp")
    fun theMessagesAreInItalianToo() {
        val songs = Songs(inflate())

        songs.apply(SectionState.EMPTY)
        assertEquals("Nessun brano in questa playlist", text(songs.message))
        songs.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals("Sei offline e sul dispositivo non è ancora salvato nulla", text(songs.message))
        songs.apply(SectionState.NOTICE_ONLY)
        assertEquals("Impossibile aggiornare", text(songs.message))
        songs.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals("Impossibile aggiornare", text(songs.notice))
    }

    // ---- where the message lies in the window

    private val messageStates = listOf(
        SectionState.UNAVAILABLE_OFFLINE, SectionState.NOTICE_ONLY, SectionState.EMPTY,
    )

    /** Portrait: the message is under the collapsing header and inside the window. */
    private fun assertMessageUnderTheHeader(widthDp: Int, heightDp: Int) {
        val root = inflate()
        val songs = Songs(root)
        val header = root.findViewById<View>(R.id.app_bar_layout)

        for (state in messageStates) {
            songs.apply(state)
            layOut(root, widthDp, heightDp)

            val where = "$state at ${widthDp}x$heightDp dp"
            assertEquals("$where: shown", View.VISIBLE, songs.message.visibility)
            val messageTop = top(songs.message)
            val messageBottom = messageTop + songs.message.height
            assertTrue("$where: the message has a size", songs.message.height > 0 && songs.message.width > 0)
            assertTrue("$where: under the header (message top $messageTop, header bottom ${top(header) + header.height})",
                messageTop >= top(header) + header.height)
            assertTrue("$where: inside the window (message bottom $messageBottom of ${dp(heightDp)})", messageBottom <= dp(heightDp))
            assertTrue("$where: inside the window sideways",
                left(songs.message) >= 0 && left(songs.message) + songs.message.width <= dp(widthDp))
        }
    }

    @Test @Config(qualifiers = "w360dp-h568dp")
    fun theMessageIsUnderTheHeaderAndInTheWindowAt360x568() = assertMessageUnderTheHeader(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theMessageIsUnderTheHeaderAndInTheWindowAt411x819() = assertMessageUnderTheHeader(411, 819)

    @Test @Config(qualifiers = "it-w360dp-h568dp")
    fun theMessageIsUnderTheHeaderAndInTheWindowAt360x568InItalian() = assertMessageUnderTheHeader(360, 568)

    @Test @Config(qualifiers = "w568dp-h360dp")
    fun theMessageIsInTheSongsPaneAndInTheWindowAt568x360() = assertMessageInTheSongsPane(568, 360)

    /** Landscape: the message is in the songs pane, to the right of the header's pane, and inside the window. */
    private fun assertMessageInTheSongsPane(widthDp: Int, heightDp: Int) {
        val root = inflate()
        assertNotNull("this is the landscape layout", root.findViewById<View>(R.id.playlist_info_scroll_view))
        val songs = Songs(root)
        val infoPane = root.findViewById<View>(R.id.playlist_info_scroll_view)
        val songsPane = root.findViewById<View>(R.id.playlist_tracks_pane)

        for (state in messageStates) {
            songs.apply(state)
            layOut(root, widthDp, heightDp)

            val where = "$state at ${widthDp}x$heightDp dp"
            assertTrue("$where: the message has a size", songs.message.height > 0 && songs.message.width > 0)
            assertTrue("$where: beside the header, not over it", left(songs.message) >= left(infoPane) + infoPane.width)
            assertTrue("$where: in the songs pane", left(songs.message) >= left(songsPane))
            assertTrue("$where: inside the window sideways", left(songs.message) + songs.message.width <= dp(widthDp))
            assertTrue("$where: under the toolbar", top(songs.message) >= top(songsPane))
            assertTrue("$where: inside the window (message bottom ${top(songs.message) + songs.message.height} of ${dp(heightDp)})",
                top(songs.message) + songs.message.height <= dp(heightDp))
        }
    }

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun theMessageIsInTheSongsPaneAndInTheWindowAt640x336() = assertMessageInTheSongsPane(640, 336)

    @Test @Config(qualifiers = "it-w640dp-h336dp")
    fun theMessageIsInTheSongsPaneAndInTheWindowAt640x336InItalian() = assertMessageInTheSongsPane(640, 336)

    // ---- the line over the songs and the spinner

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theNoticeIsTheFirstLineOfTheSongsPaneAboveTheSongs() {
        val root = inflate()
        val songs = Songs(root)
        val pane = root.findViewById<ViewGroup>(R.id.playlist_tracks_pane)

        songs.apply(SectionState.DATA_WITH_NOTICE)
        layOut(root, 411, 819)

        assertEquals(
            listOf(R.id.playlist_tracks_notice_text_view, R.id.song_recycler_view_placeholder, R.id.song_recycler_view, R.id.playlist_tracks_empty_layout),
            (0 until pane.childCount).map { pane.getChildAt(it).id },
        )
        assertTrue(songs.notice.height > 0)
        assertTrue("the songs start under the notice", top(songs.list) >= top(songs.notice) + songs.notice.height)
    }

    private fun assertSpinnerUnderTheHeader(widthDp: Int, heightDp: Int) {
        val root = inflate()
        val songs = Songs(root)
        val header = root.findViewById<View>(R.id.app_bar_layout)

        songs.apply(SectionState.LOADING)
        layOut(root, widthDp, heightDp)

        val where = "loading at ${widthDp}x$heightDp dp"
        assertTrue("$where: the spinner has a size", songs.spinner.height > 0 && songs.spinner.width > 0)
        assertTrue("$where: under the header", top(songs.spinner) >= top(header) + header.height)
        assertTrue("$where: inside the window", top(songs.spinner) + songs.spinner.height <= dp(heightDp))
    }

    @Test @Config(qualifiers = "w360dp-h568dp")
    fun theSpinnerOfTheFirstLoadIsUnderTheHeaderAndInTheWindowAt360x568() = assertSpinnerUnderTheHeader(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theSpinnerOfTheFirstLoadIsUnderTheHeaderAndInTheWindowAt411x819() = assertSpinnerUnderTheHeader(411, 819)

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun theSpinnerOfTheFirstLoadIsInTheSongsPaneAt640x336() {
        val root = inflate()
        val songs = Songs(root)
        val infoPane = root.findViewById<View>(R.id.playlist_info_scroll_view)

        songs.apply(SectionState.LOADING)
        layOut(root, 640, 336)

        assertTrue("the spinner has a size", songs.spinner.height > 0 && songs.spinner.width > 0)
        assertTrue("beside the header", left(songs.spinner) >= left(infoPane) + infoPane.width)
        assertTrue("inside the window", top(songs.spinner) + songs.spinner.height <= dp(336))
    }

    // ---- the pull to refresh

    private fun assertPullStillStarts(root: View) {
        val songs = Songs(root)
        val refresh = root.findViewById<PageSwipeRefreshLayout>(R.id.playlist_page_swipe_refresh)
        refresh.setScrollTargets(root.findViewById<AppBarLayout>(R.id.app_bar_layout), songs.list, root.findViewById(R.id.playlist_info_scroll_view))

        for (state in messageStates) {
            songs.apply(state)
            assertEquals(View.GONE, songs.list.visibility)
            assertFalse("a pull starts with the message shown ($state): the hidden list does not hold it", refresh.canChildScrollUp())
            assertEquals(0, refresh.appBarOffset)
        }
        // The message lies inside the pull layout, so the gesture reaches it.
        assertTrue("the message is inside the pull layout", isInside(songs.emptyLayout, refresh))
    }

    @Test fun thePullToRefreshStillStartsWhileTheMessageShowsInPortrait() = assertPullStillStarts(inflate())

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun thePullToRefreshStillStartsWhileTheMessageShowsInLandscape() = assertPullStillStarts(inflate())
}
