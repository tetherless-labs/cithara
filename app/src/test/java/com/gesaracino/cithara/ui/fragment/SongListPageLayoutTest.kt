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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The song list page (a genre's songs, a decade, the genre filter, an artist's top songs, the starred
 * songs) on the shared screen code (AOS-5): the views `ScreenViews` needs (a line over the songs and a
 * message instead of them), that they lie inside the pull-to-refresh layout so a pull starts while
 * the message shows, and where the message lies in the window at 360x568 and 411x819 dp (the
 * illustration of an empty state, shared with the other list screens, leaves no room for its line at
 * 640x336 dp, so that size is not asserted here). Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths and heights: the legacy shadows measure every string as 0
class SongListPageLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(): View =
        LayoutInflater.from(context).inflate(R.layout.fragment_song_list_page, FrameLayout(context), false)

    private fun layOut(root: View, widthDp: Int, heightDp: Int) {
        val width = dp(widthDp)
        val height = dp(heightDp)
        root.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private class Songs(val root: View) {
        val list: View = root.findViewById(R.id.song_list_recycler_view)
        val emptyLayout: View = root.findViewById(R.id.song_list_empty_layout)
        val message: TextView = root.findViewById(R.id.song_list_message_text_view)
        val notice: TextView = root.findViewById(R.id.song_list_notice_text_view)
        val refresh: SwipeRefreshLayout = root.findViewById(R.id.swipe_song_list_to_refresh)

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

    private fun isInside(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    private fun text(view: TextView) = view.text.toString()

    // ---- the views

    @Test
    fun theViewsScreenViewsNeedAreThereAndStartHidden() {
        val songs = Songs(inflate())

        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals(View.GONE, songs.emptyLayout.visibility)
        assertEquals(View.VISIBLE, songs.list.visibility)
        assertTrue("the message is inside its layout", songs.message.parent === songs.emptyLayout)
        assertTrue(songs.list is RecyclerView)
    }

    @Test
    fun theNoticeTheListAndTheMessageAreInsideThePullLayout() {
        val songs = Songs(inflate())

        assertNotNull(songs.refresh)
        assertTrue("the notice is inside the pull layout", isInside(songs.notice, songs.refresh))
        assertTrue("the list is inside the pull layout", isInside(songs.list, songs.refresh))
        assertTrue("the message is inside the pull layout", isInside(songs.emptyLayout, songs.refresh))
        // The pull layout has one content child (it also holds its own spinner): the column.
        val content = songs.notice.parent as ViewGroup
        assertEquals(songs.refresh as ViewGroup, content.parent)
        assertTrue("the list and the message share one parent", songs.list.parent === songs.emptyLayout.parent)
        assertTrue("under the notice", (songs.list.parent as View).parent === content)
    }

    @Test
    fun theSortButtonAndShuffleAreStillOnTheLineUnderTheBar() {
        val root = inflate()

        assertNotNull(root.findViewById<View>(R.id.song_list_shuffle_image_view))
        assertNotNull(root.findViewById<View>(R.id.song_list_sort_image_view))
        assertNotNull(root.findViewById<View>(R.id.song_list_count_text_view))
        assertFalse("the controls are not inside the pull area", isInside(root.findViewById(R.id.song_list_controls), root.findViewById(R.id.swipe_song_list_to_refresh)))
    }

    // ---- every state shows the right views

    @Test
    fun everyStateShowsTheRightViews() {
        val songs = Songs(inflate())

        songs.apply(SectionState.DATA)
        assertEquals(View.VISIBLE, songs.list.visibility)
        assertEquals(View.GONE, songs.notice.visibility)
        assertEquals(View.GONE, songs.emptyLayout.visibility)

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

        songs.apply(SectionState.NOTICE_ONLY)
        assertEquals(View.GONE, songs.list.visibility)
        assertEquals(View.VISIBLE, songs.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_update_failed), text(songs.message))

        songs.apply(SectionState.EMPTY)
        assertEquals(View.GONE, songs.list.visibility)
        assertEquals(View.VISIBLE, songs.emptyLayout.visibility)
        assertEquals("No content", context.getString(R.string.section_empty), text(songs.message))

        songs.apply(SectionState.LOADING)
        assertEquals("loading hides the list", View.GONE, songs.list.visibility)
        assertEquals(View.VISIBLE, songs.emptyLayout.visibility)
        assertEquals(context.getString(R.string.section_loading), text(songs.message))
        assertEquals(View.GONE, songs.notice.visibility)
    }

    @Test @Config(qualifiers = "it-w411dp-h819dp")
    fun theMessagesAreInItalianToo() {
        val songs = Songs(inflate())

        songs.apply(SectionState.EMPTY)
        assertEquals("Nessun contenuto", text(songs.message))
        songs.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals("Sei offline e sul dispositivo non è ancora salvato nulla", text(songs.message))
        songs.apply(SectionState.NOTICE_ONLY)
        assertEquals("Impossibile aggiornare", text(songs.message))
        songs.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals("Impossibile aggiornare", text(songs.notice))
    }

    // ---- where the message lies in the window

    private val messageStates = listOf(SectionState.UNAVAILABLE_OFFLINE, SectionState.NOTICE_ONLY, SectionState.EMPTY)

    private fun assertMessageUnderTheControls(widthDp: Int, heightDp: Int) {
        val root = inflate()
        val songs = Songs(root)
        val controls = root.findViewById<View>(R.id.song_list_controls)

        for (state in messageStates) {
            songs.apply(state)
            layOut(root, widthDp, heightDp)

            val where = "$state at ${widthDp}x$heightDp dp"
            assertTrue("$where: the message has a size", songs.message.height > 0 && songs.message.width > 0)
            assertTrue("$where: under the controls", top(songs.message) >= top(controls) + controls.height)
            assertTrue("$where: inside the window (bottom ${top(songs.message) + songs.message.height} of ${dp(heightDp)})",
                top(songs.message) + songs.message.height <= dp(heightDp))
            assertTrue("$where: inside the window sideways",
                left(songs.message) >= 0 && left(songs.message) + songs.message.width <= dp(widthDp))
        }
    }

    @Test @Config(qualifiers = "w360dp-h568dp")
    fun theMessageIsUnderTheControlsAndInTheWindowAt360x568() = assertMessageUnderTheControls(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theMessageIsUnderTheControlsAndInTheWindowAt411x819() = assertMessageUnderTheControls(411, 819)

    @Test @Config(qualifiers = "it-w360dp-h568dp")
    fun theMessageIsUnderTheControlsAndInTheWindowAt360x568InItalian() = assertMessageUnderTheControls(360, 568)

    @Test @Config(qualifiers = "w411dp-h819dp")
    fun theNoticeIsTheFirstLineOfThePullAreaAboveTheSongs() {
        val root = inflate()
        val songs = Songs(root)

        songs.apply(SectionState.DATA_WITH_NOTICE)
        layOut(root, 411, 819)

        val column = songs.notice.parent as ViewGroup
        assertEquals(songs.notice, column.getChildAt(0))
        assertTrue(songs.notice.height > 0)
        assertTrue("the songs start under the notice", top(songs.list) >= top(songs.notice) + songs.notice.height)
    }

    // ---- the pull to refresh

    @Test
    fun aPullStartsWhileTheMessageShows() {
        val songs = Songs(inflate())
        songs.refresh.setOnChildScrollUpCallback { _, _ -> (songs.list as RecyclerView).canScrollVertically(-1) }

        for (state in messageStates) {
            songs.apply(state)
            assertEquals(View.GONE, songs.list.visibility)
            assertFalse("a pull starts with the message shown ($state): the hidden list does not hold it", songs.refresh.canChildScrollUp())
        }
    }
}
