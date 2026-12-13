package com.gesaracino.cithara.ui.feedback

import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.R
import com.gesaracino.cithara.lan.LanRemoteSession
import com.gesaracino.cithara.service.PlaybackFailureNotices
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.playback.PlayRequest

/**
 * Tells the person, with the app's message bar and a Retry action, that the song did not play. Attached once by the
 * main activity: it follows [PlaybackFailureNotices] while the activity is alive. The bar stays about as long as an
 * Undo ([ActionFeedback.UNDO_DURATION_MS]) and goes by itself; afterwards the Play button does what Retry does. It
 * goes at once when playback is asked for again, another song becomes current or something plays (the service
 * withdraws the notice), and when a newer notice replaces it. The Up next sheet shows it through
 * [ActionFeedback.OverlayHost], like every message of the activity.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object PlaybackFailurePopup {
    @JvmStatic
    fun attach(activity: MainActivity) {
        val rule = PlaybackFailurePopupRule(PlaybackFailureNotices::markShown)
        var onScreen: ActionFeedback.Handle? = null
        PlaybackFailureNotices.asLiveData().observe(activity, Observer { notice ->
            when (val step = rule.onNotice(notice, LanRemoteSession.isActive())) {
                PlaybackFailurePopupRule.Step.Nothing -> Unit
                PlaybackFailurePopupRule.Step.Dismiss -> {
                    onScreen?.dismiss()
                    onScreen = null
                }
                is PlaybackFailurePopupRule.Step.Show -> {
                    onScreen?.dismiss()
                    onScreen = ActionFeedback.showWithHandle(
                        activity,
                        PlaybackFailureText.text(activity, step.notice),
                        R.string.player_error_retry,
                    ) { retry(activity) }
                }
            }
        })
    }

    /** Retry is what Play does: checks the server first when it was unreachable, prepares an idle player, restarts an ended one, then plays. */
    private fun retry(activity: MainActivity) {
        val future = activity.mediaBrowserListenableFuture ?: return
        future.addListener({
            if (activity.isDestroyed) return@addListener
            try {
                PlayRequest.request(future.get())
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(activity))
    }
}
