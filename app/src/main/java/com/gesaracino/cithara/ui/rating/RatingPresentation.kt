package com.gesaracino.cithara.ui.rating

import com.gesaracino.cithara.library.rating.RatingState

/** [signIn]: the pending rating waits for a new sign-in, so its label says that and not "Pending". */
data class RatingDisplay(val stars: Int, val pending: Boolean, val signIn: Boolean = false) {
    /** The label of a pending rating. */
    val label: Int @androidx.annotation.StringRes get() = if (signIn) com.gesaracino.cithara.R.string.sign_in_needed_waiting else com.gesaracino.cithara.R.string.rating_pending
}

/**
 * The value screens show: what the rating stream emits (Room's effective rating). With no row, the item's own
 * value ([fallback], e.g. the queue copy) is shown, never pending; without one, no stars.
 */
object RatingPresentation {
    @JvmStatic
    fun resolve(state: RatingState?, fallback: Int?): RatingDisplay =
        if (state == null) RatingDisplay(fallback ?: 0, false) else RatingDisplay(state.visible ?: 0, state.pending, state.pending && state.signInNeeded)
}
