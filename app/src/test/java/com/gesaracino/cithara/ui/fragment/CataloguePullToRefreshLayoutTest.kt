package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The genre and playlist lists refresh with a pull down. The pull layout holds the list and the
 * empty state together, so the pull also works while the offline message or "Couldn't update"
 * is shown. Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class CataloguePullToRefreshLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun inflate(layout: Int): View =
        LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)

    private fun isInside(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    private fun check(layout: Int, swipe: Int, list: Int, emptyState: Int) {
        val root = inflate(layout)
        val refresh = root.findViewById<View>(swipe)

        assertTrue("the pull layout is a SwipeRefreshLayout", refresh is SwipeRefreshLayout)
        assertNotNull(root.findViewById<View>(list))
        assertTrue("the list is inside the pull layout", isInside(root.findViewById(list), refresh))
        assertTrue("the empty state is inside the pull layout", isInside(root.findViewById(emptyState), refresh))
        // They share one content view, a direct child of the pull layout (which holds its spinner too).
        val content = root.findViewById<View>(list).parent
        assertTrue("the list and the empty state are siblings", content === root.findViewById<View>(emptyState).parent)
        assertEquals("their parent is the content of the pull layout", refresh as ViewGroup, (content as View).parent)
    }

    @Test
    fun theGenreListIsInsideItsPullLayout() =
        check(
            R.layout.fragment_genre_catalogue, R.id.genre_catalogue_swipe_refresh,
            R.id.genre_catalogue_recycler_view, R.id.genre_catalogue_empty_layout,
        )

    @Test
    fun thePlaylistListIsInsideItsPullLayout() =
        check(
            R.layout.fragment_playlist_catalogue, R.id.playlist_catalogue_swipe_refresh,
            R.id.playlist_catalogue_recycler_view, R.id.playlist_catalogue_empty_layout,
        )
}
