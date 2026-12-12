package com.gesaracino.cithara.service

import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.UnavailableOfflineRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** OUX-3.03: where a queue started offline begins, and which rows are dimmed. Pure rules, no I/O. */
class OfflineQueueStartTest {
    private val ids = listOf("R1", "D2", "R3", "D4")
    private val downloaded = setOf("D2", "D4")

    @Test
    fun offlineAlbumStartsAtTheFirstSongThatCanPlay() {
        assertEquals(1, QueueStartIndex.choose(true, 0, ids, downloaded))
    }

    @Test
    fun aPlayableChosenIndexIsKept() {
        assertEquals(3, QueueStartIndex.choose(true, 3, ids, downloaded))
    }

    @Test
    fun anUnplayableChosenIndexMovesToTheNextPlayableSong() {
        assertEquals(3, QueueStartIndex.choose(true, 2, ids, downloaded))
    }

    @Test
    fun whenNothingAfterPlaysItWrapsToTheFirstPlayableSong() {
        assertEquals(1, QueueStartIndex.choose(true, 2, ids, setOf("D2")))
    }

    @Test
    fun whenNothingPlaysTheChosenIndexIsKept() {
        assertEquals(2, QueueStartIndex.choose(true, 2, ids, emptySet()))
    }

    @Test
    fun onlineTheChosenIndexIsUnchanged() {
        assertEquals(0, QueueStartIndex.choose(false, 0, ids, downloaded))
        assertEquals(2, QueueStartIndex.choose(false, 2, ids, downloaded))
    }

    @Test
    fun anIndexOutsideTheListIsUnchanged() {
        assertEquals(9, QueueStartIndex.choose(true, 9, ids, downloaded))
        assertEquals(-1, QueueStartIndex.choose(true, -1, ids, downloaded))
        assertEquals(0, QueueStartIndex.choose(true, 0, emptyList(), downloaded))
    }

    @Test
    fun aShuffledListStillShufflesBecauseOnlyTheStartMoves() {
        // The caller shuffles first and passes the shuffled list: the order is never touched here.
        val shuffled = listOf("D4", "R1", "D2", "R3")
        assertEquals(0, QueueStartIndex.choose(true, 0, shuffled, downloaded))
        val shuffledUnplayableFirst = listOf("R3", "D4", "R1", "D2")
        assertEquals(1, QueueStartIndex.choose(true, 0, shuffledUnplayableFirst, downloaded))
    }

    private fun songs() = ids.map { Child(it) }

    @Test
    fun dimmedIdsAreTheSongsThatCannotPlayOffline() {
        val dimmed = UnavailableOfflineRows.unavailableIds(true, "server", songs()) { _, _ -> downloaded }
        assertEquals(setOf("R1", "R3"), dimmed)
    }

    @Test
    fun nothingIsDimmedOnline() {
        val dimmed = UnavailableOfflineRows.unavailableIds(false, "server", songs()) { _, _ -> emptySet() }
        assertTrue(dimmed.isEmpty())
    }

    @Test
    fun nothingIsDimmedWhenTheLookupFails() {
        val dimmed = UnavailableOfflineRows.unavailableIds(true, "server", songs()) { _, _ -> throw IllegalStateException("store") }
        assertTrue(dimmed.isEmpty())
    }
}
