package com.gesaracino.cithara.ui.feedback

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.ActionResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** OUX-2.03: the texts of share, Scan library and the playlist editor entry, offline and online. */
@RunWith(AndroidJUnit4::class)
class LegacyActionMessagesTest {
    private val offlineBefore = OfflineNotice.offlineSource

    @After
    fun restore() {
        OfflineNotice.offlineSource = offlineBefore
    }

    @Test
    fun shareFailureWhileOfflineSaysOffline() {
        OfflineNotice.offlineSource = { true }
        assertEquals(R.string.share_offline, LegacyActionMessages.shareText(ActionResult.FAILED))
    }

    @Test
    fun shareFailureWhileOnlineSaysItCouldNotBeCreated() {
        OfflineNotice.offlineSource = { false }
        assertEquals(R.string.share_failed, LegacyActionMessages.shareText(ActionResult.FAILED))
        assertEquals("no outcome reported is a failure", R.string.share_failed, LegacyActionMessages.shareText(null))
    }

    @Test
    fun theUnsupportedTextIsOnlyForARealNotSupportedAnswer() {
        OfflineNotice.offlineSource = { false }
        assertEquals(R.string.share_unsupported_error, LegacyActionMessages.shareText(ActionResult.NOT_SUPPORTED))
        assertEquals(R.string.share_failed, LegacyActionMessages.shareText(ActionResult.EMPTY))
        assertEquals(R.string.share_failed, LegacyActionMessages.shareText(ActionResult.FAILED))
    }

    @Test
    fun scanSaysOfflineOrFailedAndNeverTheRawError() {
        OfflineNotice.offlineSource = { true }
        assertEquals(R.string.scan_offline, LegacyActionMessages.scanText(ActionResult.FAILED))
        OfflineNotice.offlineSource = { false }
        assertEquals(R.string.scan_failed, LegacyActionMessages.scanText(ActionResult.FAILED))
        assertEquals(R.string.scan_unsupported, LegacyActionMessages.scanText(ActionResult.NOT_SUPPORTED))
    }

    // REM-020: a non-administrator (Subsonic error 50) is told so, even when the app is offline by now.
    @Test
    fun scanSaysOnlyAnAdministratorCanScanForError50() {
        OfflineNotice.offlineSource = { false }
        assertEquals(R.string.scan_not_administrator, LegacyActionMessages.scanText(ActionResult.FAILED, 50))
        assertEquals(R.string.scan_failed, LegacyActionMessages.scanText(ActionResult.FAILED, 0))
        OfflineNotice.offlineSource = { true }
        assertEquals(R.string.scan_not_administrator, LegacyActionMessages.scanText(ActionResult.FAILED, 50))
        assertEquals(R.string.scan_offline, LegacyActionMessages.scanText(ActionResult.FAILED, null))
    }

    @Test
    fun aFinishedScanIsNeverWordedAsScanning() {
        val state = LegacyActionMessages::scanStateOf
        assertEquals(LegacyActionMessages.ScanState.FINISHED_WITH_COUNT, state(false, 2659L))
        assertEquals(LegacyActionMessages.ScanState.FINISHED_WITH_COUNT, state(false, 0L))
        assertEquals(LegacyActionMessages.ScanState.FINISHED, state(false, null))
        assertEquals(LegacyActionMessages.ScanState.RUNNING_WITH_COUNT, state(true, 5L))
        assertEquals(LegacyActionMessages.ScanState.RUNNING, state(true, null))
    }

    @Test
    fun theScanStatusFailureIsWorded() {
        OfflineNotice.offlineSource = { true }
        assertEquals(R.string.scan_offline, LegacyActionMessages.scanStatusText())
        OfflineNotice.offlineSource = { false }
        assertEquals(R.string.scan_status_failed, LegacyActionMessages.scanStatusText())
    }

    @Test
    fun theEditorIsBlockedOnlyOfflineWithNothingSavedOrPending() {
        assertEquals(R.string.playlist_edit_needs_online_once, LegacyActionMessages.editorBlockedTextFor(offline = true, hasSavedOrPendingTracks = false))
        assertEquals("saved or pending tracks open it", 0, LegacyActionMessages.editorBlockedTextFor(offline = true, hasSavedOrPendingTracks = true))
        assertEquals("online it opens as today", 0, LegacyActionMessages.editorBlockedTextFor(offline = false, hasSavedOrPendingTracks = false))
    }
}
