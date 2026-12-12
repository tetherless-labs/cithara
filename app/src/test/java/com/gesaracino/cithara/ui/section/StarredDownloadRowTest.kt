package com.gesaracino.cithara.ui.section

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The text of the download row of Home, and when a dismissed row stays away. Runs on the JVM with Robolectric. */
@RunWith(AndroidJUnit4::class)
class StarredDownloadRowTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @After
    fun newProcess() = StarredDownloadRow.forget()

    @Test
    fun theTextNamesTheTypesThatHaveSomethingMissing() {
        assertEquals("12 starred songs aren't downloaded", MissingStarred(12, 0, 0).describe(resources))
        assertEquals("2 albums aren't downloaded", MissingStarred(0, 2, 0).describe(resources))
        assertEquals("12 starred songs and 2 albums aren't downloaded", MissingStarred(12, 2, 0).describe(resources))
        assertEquals("2 albums and 1 artist aren't downloaded", MissingStarred(0, 2, 1).describe(resources))
        assertEquals(
            "12 starred songs, 2 albums and 1 artist aren't downloaded",
            MissingStarred(12, 2, 1).describe(resources),
        )
    }

    @Test
    fun oneThingMissingIsNotDownloadedInTheSingular() {
        assertEquals("1 starred song isn't downloaded", MissingStarred(1, 0, 0).describe(resources))
        assertEquals("1 artist isn't downloaded", MissingStarred(0, 0, 1).describe(resources))
    }

    @Test
    fun theCountsAloneAreTheTextOfTheDataWarning() {
        assertEquals("12 starred songs and 2 albums", MissingStarred(12, 2, 0).describeCounts(resources))
    }

    @Test
    fun aRowThatWasNotDismissedIsShown() {
        assertFalse(StarredDownloadRow.isDismissed(MissingStarred(12, 2, 1)))
    }

    @Test
    fun aDismissedRowStaysAwayWhileNothingGrows() {
        StarredDownloadRow.dismiss(MissingStarred(12, 2, 1))

        assertTrue(StarredDownloadRow.isDismissed(MissingStarred(12, 2, 1)))
        assertTrue(StarredDownloadRow.isDismissed(MissingStarred(5, 0, 1)))
    }

    @Test
    fun aDismissedRowComesBackWhenAnyCountGrows() {
        StarredDownloadRow.dismiss(MissingStarred(12, 2, 1))

        assertFalse(StarredDownloadRow.isDismissed(MissingStarred(13, 2, 1)))
        assertFalse(StarredDownloadRow.isDismissed(MissingStarred(12, 3, 1)))
        assertFalse(StarredDownloadRow.isDismissed(MissingStarred(12, 2, 2)))
    }
}
