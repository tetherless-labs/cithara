package com.gesaracino.cithara.util

import com.gesaracino.cithara.util.DownloadStorage.Choice
import org.junit.Assert.assertEquals
import org.junit.Test

/** What choosing a download storage means: re-picking the one in use must never delete anything. */
class DownloadStorageChoiceTest {
    private val a = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FA"
    private val b = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FB"

    @Test
    fun theSameFolderIsAlreadyInUseWhateverIsDownloaded() {
        assertEquals(Choice.ALREADY_IN_USE, DownloadStorage.decide(a, a, 0))
        assertEquals(Choice.ALREADY_IN_USE, DownloadStorage.decide(a, a, 250))
    }

    @Test
    fun theAppsOwnStorageChosenAgainIsAlreadyInUse() {
        assertEquals(Choice.ALREADY_IN_USE, DownloadStorage.decide(null, null, 12))
        assertEquals(Choice.ALREADY_IN_USE, DownloadStorage.decide("", null, 12))
    }

    @Test
    fun aDifferentFolderWithDownloadsAsksFirst() {
        assertEquals(Choice.CONFIRM, DownloadStorage.decide(a, b, 3))
    }

    @Test
    fun switchingBetweenAFolderAndTheAppsStorageWithDownloadsAsksFirst() {
        assertEquals(Choice.CONFIRM, DownloadStorage.decide(a, null, 1))
        assertEquals(Choice.CONFIRM, DownloadStorage.decide(null, a, 1))
    }

    @Test
    fun withNothingDownloadedTheSwitchHappensWithoutAsking() {
        assertEquals(Choice.SWITCH, DownloadStorage.decide(a, b, 0))
        assertEquals(Choice.SWITCH, DownloadStorage.decide(null, a, 0))
    }
}
