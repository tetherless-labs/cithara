package com.gesaracino.cithara.ui.feedback

import com.gesaracino.cithara.service.PlaybackFailureNotice

/**
 * What the popup does when the failure notice changes, with no Android in it. A notice is shown once ([markShown]
 * true only the first time an id is seen, so a recreated activity does not repeat it); the bar on screen goes when
 * the notice is withdrawn or a newer one replaces it. While the phone's player is not in use (a remote session) the
 * notice is consumed and nothing is shown.
 */
class PlaybackFailurePopupRule(private val markShown: (Long) -> Boolean) {
    sealed interface Step {
        /** Nothing to do. */
        data object Nothing : Step

        /** Show [notice]'s bar, taking away the one on screen, if any. */
        data class Show(val notice: PlaybackFailureNotice) : Step

        /** Take away the bar on screen. */
        data object Dismiss : Step
    }

    private var onScreenId: Long? = null

    /** What to do for [notice], the new value of the published notice. */
    fun onNotice(notice: PlaybackFailureNotice?, remoteSession: Boolean): Step {
        val previous = onScreenId
        if (notice == null) {
            onScreenId = null
            return if (previous != null) Step.Dismiss else Step.Nothing
        }
        if (!markShown(notice.id) || remoteSession) {
            // Already told (by this or an earlier screen), or not for this player: nothing new. A bar of
            // another notice that is still up is withdrawn.
            if (previous != null && previous != notice.id) {
                onScreenId = null
                return Step.Dismiss
            }
            return Step.Nothing
        }
        onScreenId = notice.id
        return Step.Show(notice)
    }
}
