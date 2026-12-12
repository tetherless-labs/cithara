package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * The album page keeps its track adapter and gives it each new list (OUX-2.11): a refreshed
 * emission, as a reconnect revalidation sends it, is applied in place, so the tracks stay where
 * the user scrolled them. The page's code is `AlbumPageFragment`; this is the adapter and the
 * list it sets, on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlbumPageScrollKeptTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun tracks(count: Int) = (1..count).map { n ->
        Child("track-$n").also {
            it.title = "Track $n"
            it.track = n
            it.discNumber = 1
            it.duration = 200
        }
    }

    private fun album(name: String) = AlbumID3("album-1").also { it.name = name }

    private fun list(adapter: SongHorizontalAdapter): RecyclerView = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        this.adapter = adapter
        measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        layout(0, 0, 1080, 1200)
    }

    /** The adapter diffs on a worker thread and posts the result to the main looper. */
    private fun until(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("the list was not applied in time", condition())
    }

    private fun relayout(view: RecyclerView) {
        view.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
        view.layout(0, 0, 1080, 1200)
    }

    @Test
    fun aRefreshedEmissionKeepsTheAdapterAndTheFirstVisibleTrack() {
        val adapter = SongHorizontalAdapter(null, null, false, false, album("First"))
        val view = list(adapter)
        adapter.setItems(tracks(100))
        until { adapter.itemCount >= 100 }
        relayout(view)

        val manager = view.layoutManager as LinearLayoutManager
        manager.scrollToPositionWithOffset(70, 0)
        relayout(view)
        assertEquals(70, manager.findFirstVisibleItemPosition())

        // A revalidation: the same tracks as new objects, and a newer instance of the album.
        val sameAdapter = view.adapter
        adapter.setAlbum(album("First"))
        adapter.setItems(tracks(100))
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        relayout(view)

        assertSame(sameAdapter, view.adapter)
        assertEquals(100, adapter.itemCount)
        assertEquals(70, manager.findFirstVisibleItemPosition())
    }

    /** The fragment needs `MainActivity`, so what it does is pinned as source. */
    @Test
    fun theFragmentCreatesTheTrackAdapterOnceAndHomeSetsEachGridManagerOnce() {
        val root = listOf(".", "app").map { java.io.File(it) }.first { java.io.File(it, "src/main/java").isDirectory }
        val fragments = java.io.File(root, "src/main/java/com/gesaracino/cithara/ui/fragment")
        val album = java.io.File(fragments, "AlbumPageFragment.java").readText()
        val home = java.io.File(fragments, "HomeTabMusicFragment.java").readText()

        assertEquals(1, Regex("new SongHorizontalAdapter\\(").findAll(album).count())
        assertTrue(album.contains("songHorizontalAdapter.setAlbum(album)"))
        // The only place a grid manager is built in Home is the helper that sets it the first time.
        assertEquals(1, Regex("new GridLayoutManager\\(").findAll(home).count())
        assertEquals(7, Regex("setRowSpanCount\\(bind\\.").findAll(home).count())
    }

    @Test
    fun aListWithAnAddedTrackStillKeepsThePlace() {
        val adapter = SongHorizontalAdapter(null, null, false, false, album("First"))
        val view = list(adapter)
        adapter.setItems(tracks(100))
        until { adapter.itemCount >= 100 }
        relayout(view)
        val manager = view.layoutManager as LinearLayoutManager
        manager.scrollToPositionWithOffset(70, 0)
        relayout(view)

        adapter.setItems(tracks(101))
        until { adapter.itemCount == 101 }
        relayout(view)

        assertEquals(70, manager.findFirstVisibleItemPosition())
    }
}
