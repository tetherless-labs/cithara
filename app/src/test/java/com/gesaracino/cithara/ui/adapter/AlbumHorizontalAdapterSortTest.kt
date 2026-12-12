package com.gesaracino.cithara.ui.adapter

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Shadows.shadowOf
import java.util.Date

/**
 * The order the user chose on the album list page (AOS-10): it applies to every list the adapter is
 * given and to every search, because the filter that builds the shown list applies it each time (a
 * list from the server replaces the saved one, and the starred albums follow their saved copy).
 */
@RunWith(AndroidJUnit4::class)
class AlbumHorizontalAdapterSortTest {
    private fun album(name: String, starred: Long? = null) =
        AlbumID3(id = name, name = name, starred = starred?.let { Date(it) })

    private fun names(list: List<AlbumID3>) = list.map { it.name }

    // ---- the order itself

    @Test
    fun byNameSortsAscending() {
        val list = mutableListOf(album("b"), album("c"), album("a"))

        AlbumHorizontalAdapter.applySort(list, Constants.ALBUM_ORDER_BY_NAME)

        assertEquals(listOf("a", "b", "c"), names(list))
    }

    @Test
    fun mostRecentlyStarredPutsTheNewestStarFirstAndTheUnstarredLast() {
        val list = mutableListOf(album("old", 1), album("none"), album("new", 9))

        AlbumHorizontalAdapter.applySort(list, Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED)

        assertEquals(listOf("new", "old", "none"), names(list))
    }

    @Test
    fun leastRecentlyStarredPutsTheOldestStarFirstAndTheUnstarredLast() {
        val list = mutableListOf(album("old", 1), album("none"), album("new", 9))

        AlbumHorizontalAdapter.applySort(list, Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED)

        assertEquals(listOf("old", "new", "none"), names(list))
    }

    @Test
    fun noOrderAndAnUnknownOrderLeaveTheListAsItCame() {
        val list = mutableListOf(album("b"), album("a"))

        AlbumHorizontalAdapter.applySort(list, null)
        AlbumHorizontalAdapter.applySort(list, Constants.ALBUM_ORDER_BY_YEAR)

        assertEquals(listOf("b", "a"), names(list))
    }

    // ---- kept for every list the adapter is given

    private fun AlbumHorizontalAdapter.shown() = (0 until itemCount).map { getItem(it).name }

    /** The filter runs on its own thread and publishes on the main looper: wait until it shows [expected]. */
    private fun AlbumHorizontalAdapter.await(expected: List<String>): List<String?> {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (shown() == expected) return shown()
            Thread.sleep(10)
        }
        return shown()
    }

    @Test
    fun theOrderIsKeptWhenAnotherListIsSet() {
        val adapter = AlbumHorizontalAdapter(mock(ClickCallback::class.java))
        adapter.sort(Constants.ALBUM_ORDER_BY_NAME)

        adapter.setItems(listOf(album("b"), album("a")))
        assertEquals(listOf("a", "b"), adapter.await(listOf("a", "b")))

        // The server's list replaces the saved one: another list, the same order.
        adapter.setItems(listOf(album("z"), album("x"), album("y"), album("w")))
        assertEquals(listOf("w", "x", "y", "z"), adapter.await(listOf("w", "x", "y", "z")))
    }

    @Test
    fun theOrderChosenAfterTheListAppliesToIt() {
        val adapter = AlbumHorizontalAdapter(mock(ClickCallback::class.java))
        adapter.setItems(listOf(album("b"), album("a")))
        assertEquals(listOf("b", "a"), adapter.await(listOf("b", "a")))

        adapter.sort(Constants.ALBUM_ORDER_BY_NAME)

        assertEquals(listOf("a", "b"), adapter.await(listOf("a", "b")))
    }

    @Test
    fun aSearchKeepsTheOrder() {
        val adapter = AlbumHorizontalAdapter(mock(ClickCallback::class.java))
        adapter.sort(Constants.ALBUM_ORDER_BY_NAME)
        adapter.setItems(listOf(album("b2"), album("a"), album("b1")))
        assertEquals(listOf("a", "b1", "b2"), adapter.await(listOf("a", "b1", "b2")))

        adapter.filter.filter("b")

        assertEquals(listOf("b1", "b2"), adapter.await(listOf("b1", "b2")))
    }

    @Test
    fun aListWithNoOrderStaysInTheServersOrder() {
        val adapter = AlbumHorizontalAdapter(mock(ClickCallback::class.java))

        adapter.setItems(listOf(album("b"), album("a")))

        assertEquals(listOf("b", "a"), adapter.await(listOf("b", "a")))
    }
}
