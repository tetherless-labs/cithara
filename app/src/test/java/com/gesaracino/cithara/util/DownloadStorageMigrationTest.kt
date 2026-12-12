package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStorageMigrationTest {
    private val events = mutableListOf<String>()

    private fun migrate(stored: Int): Boolean =
        DownloadStorageMigration.migrate(stored, { events += "cleanup" }, { events += "store $it" })

    @Test
    fun theRemovedSdCardChoiceIsCleanedUpAndReplacedByTheAppsOwnStorage() {
        assertTrue(migrate(1))
        assertEquals(listOf("cleanup", "store 0"), events)
    }

    @Test
    fun theAppsOwnStorageIsLeftAlone() {
        assertFalse(migrate(0))
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun aDownloadFolderIsLeftAlone() {
        assertFalse(migrate(2))
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun itRunsOnlyOnceBecauseTheStoredValueIsNoLongerTheRemovedChoice() {
        var stored = 1
        repeat(3) {
            DownloadStorageMigration.migrate(stored, { events += "cleanup" }, { stored = it })
        }
        assertEquals(0, stored)
        assertEquals(listOf("cleanup"), events)
    }

    @Test
    fun theNewValueIsNotStoredWhenTheCleanUpDoesNotFinish() {
        var stored = 1
        runCatching {
            DownloadStorageMigration.migrate(stored, { error("killed") }, { stored = it })
        }
        assertEquals(1, stored)
    }
}
