package com.gesaracino.cithara.service

import androidx.media3.exoplayer.scheduler.Requirements
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What the download notification says while the manager waits for its network requirement (OUX-2.10). */
@RunWith(AndroidJUnit4::class)
class DownloadNotificationTextTest {
    private val resources = ApplicationProvider.getApplicationContext<android.content.Context>().resources

    @Test
    fun anUnmetNetworkRequirementSaysWaitingForNetwork() {
        assertEquals("Waiting for network", DownloaderService.waitingText(resources, Requirements.NETWORK))
    }

    @Test
    fun anUnmetUnmeteredRequirementSaysWaitingForWifi() {
        assertEquals("Waiting for Wi-Fi", DownloaderService.waitingText(resources, Requirements.NETWORK_UNMETERED))
    }

    @Test
    fun theTitleSaysDownloadsWaitingInsteadOfTheSongWhileWaiting() {
        assertEquals("Downloads waiting", DownloaderService.notificationTitle(resources, "Last Arrival", true))
        assertEquals("Downloads waiting", DownloaderService.notificationTitle(resources, null, true))
        assertEquals("Downloading Last Arrival", DownloaderService.notificationTitle(resources, "Last Arrival", false))
        assertEquals("Downloading", DownloaderService.notificationTitle(resources, null, false))
    }

    @Test
    fun aMetRequirementKeepsTheProgressText() {
        assertNull(DownloaderService.waitingText(resources, 0))
    }

    @Test
    @Config(qualifiers = "it")
    fun theTextsAreTranslatedToItalian() {
        assertEquals("In attesa della rete", DownloaderService.waitingText(resources, Requirements.NETWORK))
        assertEquals("In attesa del Wi-Fi", DownloaderService.waitingText(resources, Requirements.NETWORK_UNMETERED))
    }
}
