package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OUX-2.05: what the two folder browsing layouts show per [SectionState], through the same
 * `ScreenViews.apply` call the fragments make. Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class DirectoryScreenViewsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private class Screen(val list: View, val emptyLayout: View, val message: TextView, val notice: TextView) {
        fun apply(state: SectionState) = ScreenViews.apply(state, list, emptyLayout, message, notice, R.string.section_empty)
    }

    private fun inflate(layout: Int): View =
        LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)

    private fun directory(): Screen = inflate(R.layout.fragment_directory).let {
        Screen(
            it.findViewById(R.id.directory_recycler_view),
            it.findViewById(R.id.directory_empty_layout),
            it.findViewById(R.id.directory_message_text_view),
            it.findViewById(R.id.directory_notice_text_view),
        )
    }

    private fun index(): Screen = inflate(R.layout.fragment_index).let {
        Screen(
            it.findViewById(R.id.index_content),
            it.findViewById(R.id.index_empty_layout),
            it.findViewById(R.id.index_message_text_view),
            it.findViewById(R.id.index_notice_text_view),
        )
    }

    private fun check(screen: Screen) {
        screen.apply(SectionState.LOADING)
        assertEquals(View.GONE, screen.list.visibility)
        assertEquals(View.VISIBLE, screen.emptyLayout.visibility)
        assertEquals("Loading…", screen.message.text.toString())

        screen.apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals(View.GONE, screen.list.visibility)
        assertEquals(context.getString(R.string.section_offline_nothing_saved), screen.message.text.toString())

        screen.apply(SectionState.NOTICE_ONLY)
        assertEquals(View.GONE, screen.list.visibility)
        assertEquals(context.getString(R.string.section_update_failed), screen.message.text.toString())

        screen.apply(SectionState.EMPTY)
        assertEquals(View.GONE, screen.list.visibility)
        assertEquals(context.getString(R.string.section_empty), screen.message.text.toString())

        screen.apply(SectionState.DATA_WITH_NOTICE)
        assertEquals(View.VISIBLE, screen.list.visibility)
        assertEquals(View.GONE, screen.emptyLayout.visibility)
        assertEquals(View.VISIBLE, screen.notice.visibility)
        assertEquals(context.getString(R.string.section_update_failed), screen.notice.text.toString())

        screen.apply(SectionState.DATA)
        assertEquals(View.VISIBLE, screen.list.visibility)
        assertEquals(View.GONE, screen.emptyLayout.visibility)
        assertEquals(View.GONE, screen.notice.visibility)
    }

    @Test
    fun theDirectoryPageShowsEachState() = check(directory())

    @Test
    fun theIndexPageShowsEachState() = check(index())

    @Test
    fun bothPagesCarryTheConnectionChip() {
        for (layout in listOf(R.layout.fragment_directory, R.layout.fragment_index)) {
            assertEquals(View.GONE, inflate(layout).findViewById<View>(R.id.offline_status_chip).visibility)
        }
    }
}
