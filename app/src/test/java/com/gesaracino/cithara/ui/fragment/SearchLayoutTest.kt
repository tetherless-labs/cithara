package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.search.SearchBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The results of the Search tab start right below the pinned bar and the chip row: the first thing
 * in the results (the "Top result" title) must not sit under the app bar. Inflated on the JVM with
 * Robolectric and laid out at phone sizes, in portrait and landscape.
 */
@RunWith(AndroidJUnit4::class)
class SearchLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun inflate(): View {
        val root = LayoutInflater.from(context).inflate(R.layout.fragment_search, FrameLayout(context), false)
        // What a loaded page shows above the first list: the chips, the "Top result" title and its card.
        root.findViewById<View>(R.id.search_chips_scroll).visibility = View.VISIBLE
        root.findViewById<View>(R.id.search_top_result_title_label).visibility = View.VISIBLE
        root.findViewById<View>(R.id.search_top_result).visibility = View.VISIBLE
        return root
    }

    private fun layOut(root: View, width: Int, height: Int) {
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, width, height)
    }

    private fun top(view: View, root: View): Int {
        var y = 0
        var v: View = view
        while (v !== root) {
            y += v.top
            v = v.parent as ViewGroup
        }
        return y
    }

    private fun check(width: Int, height: Int) {
        val root = inflate()
        layOut(root, width, height)

        val appBar = root.findViewById<View>(R.id.search_app_bar)
        val chips = root.findViewById<View>(R.id.search_chips_scroll)
        val scroll = root.findViewById<View>(R.id.search_result_nested_scroll_view)
        val title = root.findViewById<View>(R.id.search_top_result_title_label)
        val appBarBottom = top(appBar, root) + appBar.height

        // The behavior of the Material search bar lets the content scroll UNDER the app bar and turns
        // the app bar transparent (it is made for a floating bar): the results hid behind the chips.
        val behavior = (scroll.layoutParams as CoordinatorLayout.LayoutParams).behavior
        assertTrue("the results use the plain app bar behavior, not $behavior", behavior is AppBarLayout.ScrollingViewBehavior)
        assertTrue("not the search bar's overlapping behavior", behavior !is SearchBar.ScrollingViewBehavior)

        assertTrue("the chip row is inside the app bar", top(chips, root) + chips.height <= appBarBottom)
        assertTrue("the app bar has a height", appBarBottom > 0)
        assertTrue(
            "the results start at ${top(scroll, root)}, above the bottom of the app bar ($appBarBottom)",
            top(scroll, root) >= appBarBottom,
        )
        assertTrue("the first title is below the app bar", top(title, root) >= appBarBottom)
        assertEquals("the results fill the rest of the screen", height, top(scroll, root) + scroll.height)
    }

    @Test
    fun resultsStartBelowTheBarAndTheChipsInPortrait() = check(1080, 2200)

    @Test
    fun resultsStartBelowTheBarAndTheChipsInLandscape() = check(2200, 1000)
}
