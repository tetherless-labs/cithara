package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The name is in the page's body or in the bar, never both: the bar shows it once the big title is under it. */
@RunWith(AndroidJUnit4::class)
class ScrolledPageTitleTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private val toolbar = Toolbar(context)
    private val bigTitle = TextView(context).apply { layout(0, 100, 300, 150) } // its bottom edge is 150 px down

    private fun barTitle() = toolbar.title.toString()

    @Test
    fun theBarTitleIsEmptyAtFirstAndWhileTheBigTitleIsInView() {
        val title = ScrolledPageTitle(toolbar, bigTitle)
        title.setName("Abbey Road")
        assertEquals("", barTitle())

        title.setScrolled(0)
        assertEquals("", barTitle())
        title.setScrolled(149)
        assertEquals("one pixel of the big title is still in view", "", barTitle())
    }

    @Test
    fun theBarShowsTheNameOnceTheBigTitleIsUnderIt() {
        val title = ScrolledPageTitle(toolbar, bigTitle)
        title.setName("Abbey Road")

        title.setScrolled(150)
        assertEquals("Abbey Road", barTitle())
        title.setScrolled(600)
        assertEquals("Abbey Road", barTitle())
    }

    @Test
    fun scrollingBackToTheTopEmptiesTheBarAgain() {
        val title = ScrolledPageTitle(toolbar, bigTitle)
        title.setName("Abbey Road")
        title.setScrolled(400)
        title.setScrolled(10)

        assertEquals("", barTitle())
    }

    @Test
    fun aRenameWhileTheNameIsInTheBarShowsTheNewName() {
        val title = ScrolledPageTitle(toolbar, bigTitle)
        title.setName("Old")
        title.setScrolled(400)
        title.setName("New")

        assertEquals("New", barTitle())
    }

    @Test
    fun aNameSetWhileScrolledShowsRightAway() {
        val title = ScrolledPageTitle(toolbar, bigTitle)
        title.setScrolled(400)
        title.setName("Late")

        assertEquals("Late", barTitle())
    }

    @Test
    fun theRuleIsTheBottomEdgeOfTheBigTitleAgainstTheScroll() {
        assertFalse(ScrolledPageTitle.isUnderBar(150, 0, true))
        assertFalse(ScrolledPageTitle.isUnderBar(150, 149, true))
        assertTrue(ScrolledPageTitle.isUnderBar(150, 150, true))
        assertFalse("a title that is not laid out yet is in view", ScrolledPageTitle.isUnderBar(0, 0, false))
    }
}
