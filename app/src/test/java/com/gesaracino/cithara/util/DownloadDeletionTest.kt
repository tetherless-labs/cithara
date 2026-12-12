package com.gesaracino.cithara.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(UnstableApi::class)
class DownloadDeletionTest {
    private val events = mutableListOf<String>()

    private val steps = object : DownloadDeletion.Steps {
        override fun cancelFolderDownloads() { events += "cancel folder works" }
        override fun removeInternalDownloads() { events += "remove internal" }
        override fun markAllRemoved() { events += "mark removed" }
        override fun deleteTrackedFiles() { events += "delete files" }
        override fun deleteAllRows() { events += "delete all rows" }
        override fun refreshCaches() { events += "refresh caches" }
    }

    @Test
    fun withAFolderTheWorksAreCancelledBeforeTheFilesAreDeletedAndEveryRowGoes() {
        DownloadDeletion.deleteAll(true, steps)

        assertEquals(
            listOf("mark removed", "cancel folder works", "delete files", "delete all rows", "refresh caches"),
            events,
        )
    }

    @Test
    fun theRemovalIsCountedBeforeAnythingSoASyncInFlightQueuesNothingAfterIt() {
        DownloadDeletion.deleteAll(true, steps)

        assertEquals("mark removed", events.first())
    }

    @Test
    fun inTheAppsOwnStorageTheDownloadManagerRemovesEverythingAndNoFileIsTouched() {
        DownloadDeletion.deleteAll(false, steps)

        assertEquals(listOf("cancel folder works", "remove internal"), events)
    }

    @Test
    fun theDownloadFolderIsNotListedWhenThereIsNone() {
        DownloadDeletion.deleteAll(false, steps)

        assertFalse(events.contains("delete files"))
        assertFalse(events.contains("delete all rows"))
    }
}
