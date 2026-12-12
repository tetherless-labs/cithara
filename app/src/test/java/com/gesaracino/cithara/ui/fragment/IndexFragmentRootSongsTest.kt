package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.Artist
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Indexes
import com.gesaracino.cithara.ui.adapter.MusicDirectoryAdapter
import com.gesaracino.cithara.ui.adapter.MusicIndexAdapter
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The top of a music folder lists its folders, then the songs stored directly in it (F-20). The
 * fragment itself needs the activity and a server, so this covers what it is made of: the choice
 * of the songs from the answer, and the two adapters together in one list, with the row of a song
 * playing the songs of the folder from that song.
 */
@RunWith(AndroidJUnit4::class)
class IndexFragmentRootSongsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun song(id: String, track: Int) = Child(id).apply {
        title = "Song $id"
        this.track = track
    }

    private fun folder(id: String) = Child(id).apply {
        title = "Folder $id"
        isDir = true
    }

    @Test
    fun onlyTheSongsOfTheAnswerAreTheRootSongs() {
        val indexes = Indexes().apply { children = listOf(song("1", 1), folder("2"), song("3", 2)) }

        assertEquals(listOf("1", "3"), IndexFragment.getRootSongs(indexes).map { it.id })
    }

    @Test
    fun anAnswerWithoutChildHasNoRootSongs() {
        assertTrue(IndexFragment.getRootSongs(Indexes()).isEmpty())
        assertTrue(IndexFragment.getRootSongs(Indexes().apply { children = emptyList() }).isEmpty())
    }

    /** The rows are not bound (no cover to fetch); the clicks stay wired. */
    private class UnboundIndexAdapter(click: ClickCallback) : MusicIndexAdapter(click) {
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = Unit
    }

    private class UnboundDirectoryAdapter(click: ClickCallback) : MusicDirectoryAdapter(click) {
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = Unit
    }

    /**
     * The real fragment_index list and scroller, as IndexFragment wires them, with the folders and
     * the root songs in one ConcatAdapter: the scroller is dragged down the list.
     */
    @Test
    fun theFastScrollerNamesAFolderRowAndGivesNoBubbleForASongRow() {
        val callback = object : ClickCallback {}
        val root = android.view.LayoutInflater.from(context).inflate(R.layout.fragment_index, FrameLayout(context), false)
        val recycler = root.findViewById<RecyclerView>(R.id.index_recycler_view)
        val scrollbar = root.findViewById<com.gesaracino.cithara.helper.recyclerview.FastScrollbar>(R.id.fast_scrollbar)
        recycler.layoutManager = LinearLayoutManager(context)
        val folders = UnboundIndexAdapter(callback).apply {
            setItems((1..100).map { Artist("f$it", "Folder $it") })
        }
        val songs = UnboundDirectoryAdapter(callback).apply {
            setItems((1..100).map { song("s$it", it) })
        }
        recycler.adapter = ConcatAdapter(folders, songs)
        scrollbar.setRecyclerView(recycler)
        scrollbar.setViewsToUse(R.layout.layout_fast_scrollbar, R.id.fastscroller_bubble, R.id.fastscroller_handle)
        val f = com.gesaracino.cithara.helper.recyclerview.ScrollbarFixture(root, recycler, scrollbar)
        f.scroll()
        f.idle(400)
        val bubble = scrollbar.findViewById<android.widget.TextView>(R.id.fastscroller_bubble)
        val (x, handleY) = f.handleCentre()

        // Taking the handle near the top: a folder row, so the letter of its name.
        scrollbar.onTouchEvent(f.down(x, handleY))
        scrollbar.onTouchEvent(f.event(android.view.MotionEvent.ACTION_MOVE, x, f.heightPx * 0.2f))
        assertEquals("F", bubble.text.toString())

        // Dragging on into the songs: no letter for them, and no exception.
        scrollbar.onTouchEvent(f.event(android.view.MotionEvent.ACTION_MOVE, x, f.heightPx * 0.8f))
        assertEquals("", bubble.text.toString())

        // And back to the folders.
        scrollbar.onTouchEvent(f.event(android.view.MotionEvent.ACTION_MOVE, x, f.heightPx * 0.3f))
        assertEquals("F", bubble.text.toString())
        scrollbar.onTouchEvent(f.event(android.view.MotionEvent.ACTION_UP, x, f.heightPx * 0.3f))
    }

    @Test
    fun theFoldersComeFirstAndTheSongRowsPlayTheRootSongsFromThatSong() {
        var played: Bundle? = null
        var openedFolder: Bundle? = null
        val callback = object : ClickCallback {
            override fun onMediaClick(bundle: Bundle) {
                played = bundle
            }

            override fun onMusicIndexClick(bundle: Bundle) {
                openedFolder = bundle
            }
        }
        val folders = UnboundIndexAdapter(callback).apply {
            setItems(listOf(Artist("f1", "Folder one"), Artist("f2", "Folder two")))
        }
        val songs = UnboundDirectoryAdapter(callback).apply {
            // Out of order on purpose: the adapter sorts by track, as in a folder's page.
            setItems(listOf(song("s2", 2), song("s1", 1)))
        }
        val recycler = RecyclerView(context)
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = ConcatAdapter(folders, songs)
        recycler.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY),
        )
        recycler.layout(0, 0, 1080, 4000)
        FrameLayout(context).addView(recycler)

        assertEquals(4, recycler.adapter!!.itemCount)

        // The first two rows are the folders: a tap opens the folder, as before.
        recycler.getChildAt(1).performClick()
        assertEquals("f2", openedFolder!!.getString(Constants.MUSIC_DIRECTORY_ID))

        // The third row is the first song (track 1): the queue is the root songs, from position 0.
        recycler.getChildAt(2).performClick()
        val queue = played!!.getParcelableArrayList<Child>(Constants.TRACKS_OBJECT)!!
        assertEquals(listOf("s1", "s2"), queue.map { it.id })
        assertEquals(0, played!!.getInt(Constants.ITEM_POSITION))

        // The fourth is the second song.
        recycler.getChildAt(3).performClick()
        assertEquals(1, played!!.getInt(Constants.ITEM_POSITION))
    }
}
