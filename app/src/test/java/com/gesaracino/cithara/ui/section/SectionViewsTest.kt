package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** What each [SectionState] puts on the views of a section. Runs on the JVM with Robolectric. */
@RunWith(AndroidJUnit4::class)
class SectionViewsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sector = LinearLayout(context)
    private val content = View(context)
    private val notice = TextView(context)

    private fun apply(state: SectionState) = SectionViews.apply(state, sector, content, notice)

    @Test
    fun dataShowsTheContentOnly() {
        apply(SectionState.DATA)

        assertEquals(View.VISIBLE, sector.visibility)
        assertEquals(View.VISIBLE, content.visibility)
        assertEquals(View.GONE, notice.visibility)
    }

    @Test
    fun noDataOfflineKeepsTheSectionAndSaysNothingIsSavedYet() {
        apply(SectionState.UNAVAILABLE_OFFLINE)

        assertEquals(View.VISIBLE, sector.visibility)
        assertEquals(View.GONE, content.visibility)
        assertEquals(View.VISIBLE, notice.visibility)
        assertEquals("You're offline, and nothing is saved on your device yet", notice.text.toString())
    }

    @Test
    fun dataThatCouldNotBeRefreshedKeepsTheContentAndSaysCouldntUpdate() {
        apply(SectionState.DATA_WITH_NOTICE)

        assertEquals(View.VISIBLE, content.visibility)
        assertEquals("Couldn't update", notice.text.toString())
    }

    @Test
    fun savedOnlyKeepsTheContentAndSaysWhatIsSaved() {
        apply(SectionState.DATA_SAVED_ONLY)

        assertEquals(View.VISIBLE, sector.visibility)
        assertEquals(View.VISIBLE, content.visibility)
        assertEquals(View.VISIBLE, notice.visibility)
        assertEquals("Showing what's saved on this phone", notice.text.toString())
        assertEquals("a plain line above the content, not a box", 0, notice.minHeight)
        assertNull(notice.background)
    }

    @Test
    fun noDataAfterAFailedLoadHidesTheContentAndSaysCouldntUpdate() {
        apply(SectionState.NOTICE_ONLY)

        assertEquals(View.GONE, content.visibility)
        assertEquals("Couldn't update", notice.text.toString())
    }

    @Test
    fun aSectionStillLoadingIsShownAndSaysLoading() {
        apply(SectionState.LOADING)

        assertEquals(View.VISIBLE, sector.visibility)
        assertEquals(View.GONE, content.visibility)
        assertEquals(View.VISIBLE, notice.visibility)
        assertEquals("Loading…", notice.text.toString())
    }

    @Test
    fun anEmptyAnswerKeepsTheSectionAndSaysNoContent() {
        apply(SectionState.EMPTY)

        assertEquals(View.VISIBLE, sector.visibility)
        assertEquals(View.GONE, content.visibility)
        assertEquals(View.VISIBLE, notice.visibility)
        assertEquals("No content", notice.text.toString())
    }

    @Test
    fun aMessageWithoutContentIsAPlaceholderBoxAndAboveContentAPlainLine() {
        val boxHeight = context.resources.getDimensionPixelSize(com.gesaracino.cithara.R.dimen.section_placeholder_min_height)

        apply(SectionState.NOTICE_ONLY)
        assertEquals(boxHeight, notice.minHeight)
        assertNotNull(notice.background)

        apply(SectionState.DATA_WITH_NOTICE)
        assertEquals(0, notice.minHeight)
        assertNull(notice.background)

        apply(SectionState.UNAVAILABLE_OFFLINE)
        assertEquals(boxHeight, notice.minHeight)
        assertNotNull(notice.background)
    }

    @Test
    fun hiddenHidesTheWholeSection() {
        apply(SectionState.DATA)
        apply(SectionState.HIDDEN)

        assertEquals(View.GONE, sector.visibility)
        assertEquals(View.GONE, notice.visibility)
    }
}
