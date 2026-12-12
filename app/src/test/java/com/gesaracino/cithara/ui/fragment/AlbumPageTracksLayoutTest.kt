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
 * The track list of the album page on the shared screen code (AOS-3): the views `ScreenViews` needs
 * (a line over the tracks and a message instead of them), where each lies in the window under the
 * collapsing header (portrait) or in the tracks pane (landscape) at 360x568, 411x819 and 640x336 dp,
 * that the pull-to-refresh layout still lets a pull start while the message shows, and that the old
 * "aren't available offline yet" view is gone. Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths and heights: the legacy shadows measure every string as 0
class AlbumPageTracksLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(): View =
        LayoutInflater.from(context).inflate(R.layout.fragment_album_page, FrameLayout(context), false)

    /** Measures and lays [root] out in a window of [widthDp] by [heightDp] (no insets). */
    private fun layOut(root: View, widthDp: Int, heightDp: Int) {
        val width = dp(widthDp)
        val height = dp(heightDp)
        root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private class Tracks(val root: View) {
        val list: View = root.findViewById(R.id.song_recycler_view)
        val emptyLayout: View = root.findViewById(R.id.album_tracks_empty_layout)
        val message: TextView = root.findViewById(R.id.album_tracks_message_text_view)
        val notice: TextView = root.findViewById(R.id.album_tracks_notice_text_view)

        /** What the fragment does with the state. */
        fun apply(state: SectionState) =
            ScreenViews.apply(state, list, emptyLayout, message, notice, R.string.section_empty)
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
        val tracks = Tracks(inflate())

        assertEquals(View.GONE, tracks.notice.visibility)
        assertEquals(View.GONE, tracks.emptyLayout.visibility)
        assertEquals(View.VISIBLE, tracks.list.visibility)
        assertTrue("the message is inside its layout", tracks.message.parent === tracks.emptyLayout)
    }

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun theViewsScreenViewsNeedAreThereInLandscapeToo() {
        val root = inflate()
        assertNotNull("this is the landscape layout", root.findViewById<View>(R.id.album_info_scroll_view))
        val tracks = Tracks(root)

        assertEquals(View.GONE, tracks.notice.visibility)
        assertEquals(View.GONE, tracks.emptyLayout.visibility)
        assertEquals(View.VISIBLE, tracks.list.visibility)
        assertTrue("the message is inside its layout", tracks.message.parent === tracks.emptyLayout)
    }

    @Test
    fun theOldTracksUnavailableViewAndItsStringAreGone() {
        assertEquals("the view id is gone", 0, context.resources.getIdentifier("album_tracks_unavailable_text_view", "id", context.packageName))
        assertEquals("the string is gone", 0, context.resources.getIdentifier("album_page_tracks_unavailable", "string", context.packageName))
    }

    @Test
    fun theNotesStartHiddenSoANoteLessAlbumShowsNoPlaceholder() {
        val notes = inflate().findViewById<View>(R.id.album_notes_textview)

        assertEquals("the layout's placeholder text is never shown", View.GONE, notes.visibility)
    }

    // ---- every state shows the right views

    private fun assertStates(root: View) {
        val tracks = Tracks(root)

        tracks.apply(SectionState.DATA)
        assertEquals(View.VISIBLE, tracks.list.visibility)
        assertEquals(View.GONE, tracks.notice.visibility)
        assertEquals(View.GONE, tracks.emptyLayout.visibility)

        tracks.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals(View.VISIBLE, tracks.list.visibility)
        assertEquals(View.VISIBLE, tracks.notice.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(tracks.notice))
        assertEquals(View.GONE, tracks.emptyLayout.visibility)

        tracks.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals(View.GONE, tracks.list.visibility)
        assertEquals(View.GONE, tracks.notice.visibility)
        assertEquals(View.VISIBLE, tracks.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_offline_nothing_saved), text(tracks.message))

        tracks.apply(SectionState.NOTICE_ONLY)
        assertEquals(View.GONE, tracks.list.visibility)
        assertEquals(View.VISIBLE, tracks.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(tracks.message))

        tracks.apply(SectionState.EMPTY)
        assertEquals(View.GONE, tracks.list.visibility)
        assertEquals(View.VISIBLE, tracks.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_empty), text(tracks.message))

        tracks.apply(SectionState.LOADING)
        assertEquals("loading hides the list", View.GONE, tracks.list.visibility)
        assertEquals(View.VISIBLE, tracks.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_loading), text(tracks.message))
        assertEquals(View.GONE, tracks.notice.visibility)
    }

    @Test fun everyStateShowsTheRightViewsInPortrait() = assertStates(inflate())

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun everyStateShowsTheRightViewsInLandscape() = assertStates(inflate())

    @Test @Config(qualifiers = "it-w411dp-h819dp")
    fun theMessagesAreInItalianToo() {
        val tracks = Tracks(inflate())

        tracks.apply(SectionState.EMPTY)
        assertEquals("Nessun contenuto", text(tracks.message))
        tracks.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals("Sei offline e sul dispositivo non è ancora salvato nulla", text(tracks.message))
        tracks.apply(SectionState.NOTICE_ONLY)
        assertEquals("Impossibile aggiornare", text(tracks.message))
    }

    // ---- where the message lies in the window

    private val messageStates = listOf(
        SectionState.UNAVAILABLE_OFFLINE, SectionState.NOTICE_ONLY, SectionState.EMPTY,
    )

    /** Portrait: the message is under the collapsing header and inside the window. */
    private fun assertMessageUnderTheHeader(widthDp: Int, heightDp: Int) {
        val root = inflate()
        val tracks = Tracks(root)
        val header = root.findViewById<View>(R.id.app_bar_layout)

        for (state in messageStates) {
            tracks.apply(state)
            layOut(root, widthDp, heightDp)

            val where = "$state at ${widthDp}x$heightDp dp"
            assertEquals("$where: shown", View.VISIBLE, tracks.message.visibility)
            val messageTop = top(tracks.message)
            val messageBottom = messageTop + tracks.message.height
            assertTrue("$where: the message has a size", tracks.message.height > 0 && tracks.message.width > 0)
            assertTrue("$where: under the header (message top $messageTop, header bottom ${top(header) + header.height})",
                messageTop >= top(header) + header.height)
            assertTrue("$where: inside the window (message bottom $messageBottom of ${dp(heightDp)})", messageBottom <= dp(heightDp))
            assertTrue("$where: inside the window sideways",
                left(tracks.message) >= 0 && left(tracks.message) + tracks.message.width <= dp(widthDp))
        }
    }

    @Test @Config(qualifiers = "w360dp-h568dp")
    fun theMessageIsUnderTheHeaderAndInTheWindowAt360x568() = assertMessageUnderTheHeader(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theMessageIsUnderTheHeaderAndInTheWindowAt411x819() = assertMessageUnderTheHeader(411, 819)

    @Test @Config(qualifiers = "it-w360dp-h568dp")
    fun theMessageIsUnderTheHeaderAndInTheWindowAt360x568InItalian() = assertMessageUnderTheHeader(360, 568)

    @Test @Config(qualifiers = "w568dp-h360dp")
    fun theMessageIsInTheTracksPaneAndInTheWindowAt568x360() = assertMessageInTheTracksPane(568, 360)

    /** Landscape: the message is in the tracks pane, to the right of the header's pane, and inside the window. */
    private fun assertMessageInTheTracksPane(widthDp: Int, heightDp: Int) {
        val root = inflate()
        assertNotNull("this is the landscape layout", root.findViewById<View>(R.id.album_info_scroll_view))
        val tracks = Tracks(root)
        val infoPane = root.findViewById<View>(R.id.album_info_scroll_view)
        val tracksPane = root.findViewById<View>(R.id.album_tracks_pane)

        for (state in messageStates) {
            tracks.apply(state)
            layOut(root, widthDp, heightDp)

            val where = "$state at ${widthDp}x$heightDp dp"
            assertTrue("$where: the message has a size", tracks.message.height > 0 && tracks.message.width > 0)
            assertTrue("$where: beside the header, not over it", left(tracks.message) >= left(infoPane) + infoPane.width)
            assertTrue("$where: in the tracks pane", left(tracks.message) >= left(tracksPane))
            assertTrue("$where: inside the window sideways", left(tracks.message) + tracks.message.width <= dp(widthDp))
            assertTrue("$where: under the toolbar", top(tracks.message) >= top(tracksPane))
            assertTrue("$where: inside the window (message bottom ${top(tracks.message) + tracks.message.height} of ${dp(heightDp)})",
                top(tracks.message) + tracks.message.height <= dp(heightDp))
        }
    }

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun theMessageIsInTheTracksPaneAndInTheWindowAt640x336() = assertMessageInTheTracksPane(640, 336)

    @Test @Config(qualifiers = "it-w640dp-h336dp")
    fun theMessageIsInTheTracksPaneAndInTheWindowAt640x336InItalian() = assertMessageInTheTracksPane(640, 336)

    // ---- the line over the tracks

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theNoticeIsTheFirstLineOfTheTracksPaneAboveTheTracks() {
        val root = inflate()
        val tracks = Tracks(root)
        val pane = root.findViewById<ViewGroup>(R.id.album_tracks_pane)

        tracks.apply(SectionState.DATA_WITH_NOTICE)
        layOut(root, 411, 819)

        assertEquals(listOf(R.id.album_tracks_notice_text_view, R.id.song_recycler_view, R.id.album_tracks_empty_layout),
            (0 until pane.childCount).map { pane.getChildAt(it).id })
        assertTrue(tracks.notice.height > 0)
        assertTrue("the tracks start under the notice", top(tracks.list) >= top(tracks.notice) + tracks.notice.height)
    }

    // ---- the pull to refresh

    private fun assertPullStillStarts(root: View) {
        val tracks = Tracks(root)
        val refresh = root.findViewById<PageSwipeRefreshLayout>(R.id.album_page_swipe_refresh)
        refresh.setScrollTargets(root.findViewById<AppBarLayout>(R.id.app_bar_layout), tracks.list, root.findViewById(R.id.album_info_scroll_view))

        for (state in messageStates) {
            tracks.apply(state)
            assertEquals(View.GONE, tracks.list.visibility)
            assertFalse("a pull starts with the message shown ($state): the hidden list does not hold it", refresh.canChildScrollUp())
            assertEquals(0, refresh.appBarOffset)
        }
        // The message lies inside the pull layout, so the gesture reaches it.
        var parent = tracks.emptyLayout.parent
        var inside = false
        while (parent != null) {
            if (parent === refresh) inside = true
            parent = (parent as? View)?.parent
        }
        assertTrue("the message is inside the pull layout", inside)
    }

    @Test fun thePullToRefreshStillStartsWhileTheMessageShowsInPortrait() = assertPullStillStarts(inflate())

    @Test @Config(qualifiers = "w640dp-h336dp")
    fun thePullToRefreshStillStartsWhileTheMessageShowsInLandscape() = assertPullStillStarts(inflate())
}
