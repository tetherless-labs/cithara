package com.gesaracino.cithara.ui.section

import android.view.View

/**
 * Applies a [SectionState] to the Albums section of the artist page: [SectionViews.apply], plus its
 * own "Albums" title row.
 *
 * This is the one deviation from a plain [SectionViews.apply]. When the artist's albums are shown,
 * the adapter gives each kind of release its own title ("Albums", "EPs", "Singles", ...), so the
 * section's own title row must not show then: never two "Albums". In every other state ("Loading…",
 * "You're offline, and nothing is saved on your device yet", "Couldn't update", "No content") there is no such title, and the row stands above the
 * message like the title of any other section.
 */
object ArtistAlbumsViews {
    /** True when the section's own title row shows: whenever the adapter's per-release titles do not. */
    @JvmStatic
    fun showsOwnTitle(state: SectionState): Boolean =
        state != SectionState.DATA && state != SectionState.DATA_WITH_NOTICE && state != SectionState.DATA_SAVED_ONLY

    @JvmStatic
    fun apply(state: SectionState, sector: View, titleRow: View, content: View, notice: android.widget.TextView) {
        SectionViews.apply(state, sector, content, notice)
        val wanted = if (showsOwnTitle(state)) View.VISIBLE else View.GONE
        if (titleRow.visibility != wanted) titleRow.visibility = wanted
    }
}
