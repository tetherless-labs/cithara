package com.gesaracino.cithara.ui.feedback

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.ActionResult
import com.gesaracino.cithara.subsonic.models.ErrorCode

/**
 * The texts of the actions that have no outbox (share creation, Scan library, the playlist track
 * editor's entry, "Load queue"), chosen from how the action ended. A [ActionResult.FAILED] is worded
 * from the offline state at the moment the failure is known (as `RefreshFeedback.failed` does), so a
 * failure that made the app offline says so. The `@JvmStatic` forms without `offline` read
 * [OfflineNotice.isOffline]; the pure forms are for tests.
 */
object LegacyActionMessages {
    /** The text for a share that did not get created, or 0 for [ActionResult.DONE]. Pure. */
    @JvmStatic
    @StringRes
    fun shareTextFor(result: ActionResult, offline: Boolean): Int = when (result) {
        ActionResult.DONE -> 0
        ActionResult.NOT_SUPPORTED -> R.string.share_unsupported_error
        ActionResult.EMPTY, ActionResult.FAILED -> if (offline) R.string.share_offline else R.string.share_failed
    }

    /** [shareTextFor] with the offline state right now; no outcome reported counts as a failure. */
    @JvmStatic
    @StringRes
    fun shareText(result: ActionResult?): Int = shareTextFor(result ?: ActionResult.FAILED, OfflineNotice.isOffline())

    /** The summary of "Scan library" when the scan could not be started, or 0 for [ActionResult.DONE]. Pure. */
    @JvmStatic
    @JvmOverloads
    @StringRes
    fun scanTextFor(result: ActionResult, offline: Boolean, errorCode: Int? = null): Int = when {
        result == ActionResult.DONE -> 0
        // An answer came back, so the server is reachable: say who may scan, not that the phone is offline.
        errorCode == ErrorCode.USER_NOT_AUTHORIZED -> R.string.scan_not_administrator
        result == ActionResult.NOT_SUPPORTED -> R.string.scan_unsupported
        else -> if (offline) R.string.scan_offline else R.string.scan_failed
    }

    @JvmStatic
    @JvmOverloads
    @StringRes
    fun scanText(result: ActionResult, errorCode: Int? = null): Int = scanTextFor(result, OfflineNotice.isOffline(), errorCode)

    /** What the "Scan library" summary says about a scan status the server reported. */
    enum class ScanState { RUNNING_WITH_COUNT, RUNNING, FINISHED_WITH_COUNT, FINISHED }

    /** Which text a scan status gets: the count only counts as "counting" while the scan runs. Pure. */
    @JvmStatic
    fun scanStateOf(isScanning: Boolean, count: Long?): ScanState = when {
        isScanning -> if (count != null) ScanState.RUNNING_WITH_COUNT else ScanState.RUNNING
        else -> if (count != null) ScanState.FINISHED_WITH_COUNT else ScanState.FINISHED
    }

    /** The summary of "Scan library" when the status of a running scan could not be read. Pure. */
    @JvmStatic
    @StringRes
    fun scanStatusTextFor(offline: Boolean): Int = if (offline) R.string.scan_offline else R.string.scan_status_failed

    @JvmStatic
    @StringRes
    fun scanStatusText(): Int = scanStatusTextFor(OfflineNotice.isOffline())

    /**
     * The sentence for the playlist track editor's entry when it cannot open, or 0 when it opens.
     * Offline with no saved tracks and no pending change ([hasSavedOrPendingTracks] false) there
     * is nothing to edit: the editor would open on nothing and close with a failure. Pure.
     */
    @JvmStatic
    @StringRes
    fun editorBlockedTextFor(offline: Boolean, hasSavedOrPendingTracks: Boolean): Int =
        if (offline && !hasSavedOrPendingTracks) R.string.playlist_edit_needs_online_once else 0

    /**
     * The text for asking the server to download a podcast episode, from how the call ended (it is said only
     * after it ended). [ActionResult.DONE] is the one text that says the request went to the server. Pure.
     */
    @JvmStatic
    @StringRes
    fun podcastDownloadTextFor(result: ActionResult, offline: Boolean): Int = when (result) {
        ActionResult.DONE -> R.string.podcast_episode_download_request_snackbar
        ActionResult.NOT_SUPPORTED -> R.string.podcast_channel_not_supported_snackbar
        ActionResult.EMPTY, ActionResult.FAILED -> if (offline) R.string.podcast_download_offline else R.string.podcast_action_failed
    }

    @JvmStatic
    @StringRes
    fun podcastDownloadText(result: ActionResult): Int = podcastDownloadTextFor(result, OfflineNotice.isOffline())

    /**
     * What a queued podcast change that needs attention says, by its outbox state, or 0 when it needs no announcement. A
     * change the server refused says so (it is not a failure to save on this phone: the change is saved, and listed
     * with Retry or Discard); [podcastDownloadTextFor]'s "couldn't save" is for a local failure only. Pure.
     */
    @JvmStatic
    @StringRes
    fun podcastChangeTextFor(state: String?): Int = when (state) {
        "auth" -> R.string.podcast_action_sign_in
        "refused" -> R.string.session_error_server_refused
        "uncertain" -> R.string.podcast_action_uncertain
        else -> 0
    }

    /** The text "Load queue" says when it has no queue to load. Pure. */
    @JvmStatic
    @StringRes
    fun loadQueueTextFor(result: ActionResult, offline: Boolean): Int = when (result) {
        ActionResult.DONE -> 0
        ActionResult.EMPTY -> R.string.player_queue_no_saved_queue
        ActionResult.NOT_SUPPORTED -> R.string.player_queue_no_saved_queue
        ActionResult.FAILED -> if (offline) R.string.player_queue_load_offline else R.string.player_queue_load_failed
    }

    @JvmStatic
    @StringRes
    fun loadQueueText(result: ActionResult): Int = loadQueueTextFor(result, OfflineNotice.isOffline())
}
