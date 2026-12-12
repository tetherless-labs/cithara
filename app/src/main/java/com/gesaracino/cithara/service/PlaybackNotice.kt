package com.gesaracino.cithara.service

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider

/**
 * The one line the media notification shows in place of the artist while an offline notice is active (OUX-3.04):
 * what was skipped, or why playback stopped. Pure state, so the rules are tested without a service.
 *
 * - A stop notice lasts until playback is asked for again or the media item changes.
 * - A skip notice is shown for the song played after the skip and ends by itself after [SKIP_NOTICE_MS]
 *   (the skip's own seek is a media item transition, so a transition cannot end it).
 *
 * Main thread only, like the notification provider that reads it.
 */
class PlaybackNotice {
    enum class Kind { SKIP, STOP }

    var kind: Kind? = null
        private set
    var text: CharSequence? = null
        private set

    fun showSkip(text: CharSequence) {
        kind = Kind.SKIP
        this.text = text
    }

    fun showStop(text: CharSequence) {
        kind = Kind.STOP
        this.text = text
    }

    /** Playback was asked for. Returns true when a notice was cleared. */
    fun onPlayRequested(): Boolean = clearIf(Kind.STOP)

    /** The current media item changed. Returns true when a notice was cleared. */
    fun onItemTransition(): Boolean = clearIf(Kind.STOP)

    /** The skip notice ran its time. Returns true when a notice was cleared. */
    fun onSkipExpired(): Boolean = clearIf(Kind.SKIP)

    /** Clears whatever is shown. Returns true when there was a notice. */
    fun clear(): Boolean = clearIf(null)

    /** The notification's content text: the notice when one is active, otherwise [default] (the artist). */
    fun contentText(default: CharSequence?): CharSequence? = text ?: default

    private fun clearIf(only: Kind?): Boolean {
        if (kind == null || (only != null && kind != only)) return false
        kind = null
        text = null
        return true
    }

    companion object {
        const val SKIP_NOTICE_MS = 10_000L
    }
}

/** Media3's default media notification with the offline notice in the content text; the title stays the song's. */
@OptIn(UnstableApi::class)
class PlaybackNoticeNotificationProvider(
    context: Context,
    private val notice: PlaybackNotice,
) : DefaultMediaNotificationProvider(context) {
    public override fun getNotificationContentText(metadata: MediaMetadata): CharSequence? =
        notice.contentText(super.getNotificationContentText(metadata))
}
