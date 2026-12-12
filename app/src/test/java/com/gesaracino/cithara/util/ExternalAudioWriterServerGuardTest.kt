package com.gesaracino.cithara.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic

/**
 * A folder download fetches from the active server. A transfer asked for another server (the user
 * switched after enqueueing it) must wait, not fetch that id from the wrong server and record it.
 * With no network or folder set up here, reaching either would throw: RETRY proves it stopped first.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class ExternalAudioWriterServerGuardTest {
    private fun transferFor(requested: String?, active: String?): FolderTransferOutcome =
        mockStatic(ActiveServer::class.java).use { server ->
            server.`when`<String?> { ActiveServer.current() }.thenReturn(active)
            ExternalAudioWriter.transfer(ApplicationProvider.getApplicationContext(), requested, Child("s1"), null, null) { false }
        }

    @Test
    fun aTransferForAnotherServerRetriesWithoutTouchingTheNetworkOrTheFolder() {
        assertEquals(FolderTransferOutcome.RETRY, transferFor("A", "B"))
    }

    @Test
    fun aTransferWhileNoServerIsActiveRetries() {
        assertEquals(FolderTransferOutcome.RETRY, transferFor("A", null))
    }

    @Test
    fun aWorkQueuedBeforeDownloadsHadAServerRetries() {
        assertEquals(FolderTransferOutcome.RETRY, transferFor("", "B"))
    }
}
