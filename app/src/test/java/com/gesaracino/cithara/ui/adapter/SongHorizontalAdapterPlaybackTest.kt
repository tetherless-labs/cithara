package com.gesaracino.cithara.ui.adapter

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which rows get their play/pause icon rebound when the playing song changes. The rows are found in the
 * list as it is at the change, never from positions remembered earlier: the album page gets the playing
 * song before its list is loaded, so remembered positions were empty and the row of the song that played
 * before kept its pause icon next to the new one's.
 */
class SongHorizontalAdapterPlaybackTest {
    private val album = listOf("a", "b", "c", "d")

    @Test
    fun anotherSongRebindsTheRowOfTheOldOneAndOfTheNewOne() =
        assertEquals(listOf(1, 2), SongHorizontalAdapter.playbackRowsToRebind(album, "b", "c"))

    @Test
    fun theOldRowIsFoundEvenWhenNothingWasRememberedForIt() {
        // The playing song was set while the list was still empty: nothing to rebind then.
        assertEquals(emptyList<Int>(), SongHorizontalAdapter.playbackRowsToRebind(emptyList(), null, "b"))
        // Once the list is there, a tap on another song still finds the row that shows the old one.
        assertEquals(listOf(1, 3), SongHorizontalAdapter.playbackRowsToRebind(album, "b", "d"))
    }

    @Test
    fun aSongThatIsTwiceInTheListRebindsBothRows() =
        assertEquals(listOf(0, 1, 3), SongHorizontalAdapter.playbackRowsToRebind(listOf("a", "b", "c", "a"), "a", "b"))

    @Test
    fun playbackStoppingRebindsOnlyTheOldRow() =
        assertEquals(listOf(2), SongHorizontalAdapter.playbackRowsToRebind(album, "c", null))

    @Test
    fun aSongThatIsNotInTheListRebindsNothingForIt() =
        assertEquals(listOf(0), SongHorizontalAdapter.playbackRowsToRebind(album, "x", "a"))

    @Test
    fun positionsOfANullIdAreNone() =
        assertEquals(emptyList<Int>(), SongHorizontalAdapter.positionsOf(album, null))
}
