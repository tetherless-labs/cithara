package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadIdsTest {
    @Test
    fun theIdIsTheServerThenTheSong() {
        assertEquals("srv-1|song-9", DownloadIds.requestId("srv-1", "song-9"))
    }

    @Test
    fun parseGivesBackWhatRequestIdBuilt() {
        assertEquals(DownloadIds.Parsed("srv-1", "song-9"), DownloadIds.parse(DownloadIds.requestId("srv-1", "song-9")))
    }

    @Test
    fun aSongIdWithABarIsSplitAtTheFirstOne() {
        val id = DownloadIds.requestId("4a1c0000-0000-4000-8000-000000000001", "a|b|c")
        assertEquals(DownloadIds.Parsed("4a1c0000-0000-4000-8000-000000000001", "a|b|c"), DownloadIds.parse(id))
    }

    @Test
    fun anIdWithoutABarIsTheOldFormat() {
        assertNull(DownloadIds.parse("song-9"))
        assertNull(DownloadIds.parse(null))
    }

    @Test
    fun anEmptyServerAndAnEmptySongStillRoundTrip() {
        assertEquals(DownloadIds.Parsed("", "s"), DownloadIds.parse(DownloadIds.requestId("", "s")))
        assertEquals(DownloadIds.Parsed("srv", ""), DownloadIds.parse(DownloadIds.requestId("srv", "")))
    }
}
