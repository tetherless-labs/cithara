package com.gesaracino.cithara.viewmodel

import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Downloads screen's "Waiting" group follows the queued rows (OUX-2.10). */
class DownloadWaitingGroupTest {
    private fun songs(count: Int) = List(count) { Child("s$it") }

    @Test
    fun noWaitingRowsMeansNoGroup() {
        assertFalse(DownloadWaitingGroup.of(emptyList()).visible)
        assertFalse(DownloadWaitingGroup.of(null).visible)
    }

    @Test
    fun theGroupIsVisibleWhileRowsWaitEvenWithNothingDownloaded() {
        val group = DownloadWaitingGroup.of(songs(6))

        assertTrue(group.visible)
        assertEquals(6, group.total)
        // The empty screen still says nothing is downloaded; the group sits above it.
        assertTrue(DownloadWaitingGroup.emptyScreenVisible(emptyList()))
        assertFalse(DownloadWaitingGroup.emptyScreenVisible(songs(1)))
    }

    @Test
    fun aRowThatCompletesLeavesTheGroupAndTheGroupGoesWhenTheLastOneDoes() {
        val six = songs(6)
        assertEquals(6, DownloadWaitingGroup.of(six).total)

        val five = six.drop(1)
        assertEquals(5, DownloadWaitingGroup.of(five).total)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), DownloadWaitingGroup.of(five).rows.map { it.id })

        assertFalse(DownloadWaitingGroup.of(emptyList()).visible)
    }

    @Test
    fun aLongQueueListsAFewAndCountsTheRest() {
        val group = DownloadWaitingGroup.of(songs(12))

        assertEquals(DownloadWaitingGroup.MAX_ROWS, group.rows.size)
        assertEquals(12, group.total)
        assertEquals(12 - DownloadWaitingGroup.MAX_ROWS, group.hidden)
    }

    @Test
    fun aFailedSongStaysInTheGroupAndIsMarked() {
        val group = DownloadWaitingGroup.of(songs(3), setOf("s1"))

        assertEquals(3, group.total)
        assertTrue(group.hasFailed)
        assertTrue(group.isFailed(Child("s1")))
        assertFalse(group.isFailed(Child("s0")))
    }

    @Test
    fun noFailureMeansNoRetryAction() {
        assertFalse(DownloadWaitingGroup.of(songs(3)).hasFailed)
        // An id that is not waiting (it completed) is not a failure of the group.
        assertFalse(DownloadWaitingGroup.of(songs(3), setOf("gone")).hasFailed)
    }

    @Test
    fun theFailedSongsAreListedFirstSoALongQueueDoesNotHideThem() {
        val group = DownloadWaitingGroup.of(songs(12), setOf("s10", "s11"))

        assertEquals(listOf("s10", "s11"), group.rows.take(2).map { it.id })
        assertEquals(DownloadWaitingGroup.MAX_ROWS, group.rows.size)
        assertEquals(setOf("s10", "s11"), group.failed)
        assertEquals(12, group.total)
    }

    @Test
    fun theListItIsGivenIsNotChanged() {
        val rows = java.util.Collections.unmodifiableList(songs(8))

        DownloadWaitingGroup.of(rows)

        assertEquals(8, rows.size)
    }
}
