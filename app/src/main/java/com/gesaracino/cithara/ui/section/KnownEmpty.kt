package com.gesaracino.cithara.ui.section

import com.gesaracino.cithara.library.album.AlbumListState
import com.gesaracino.cithara.library.starred.StarredState

/**
 * When a list is "known empty": its last answer was an empty one, so offline it still says
 * "No content" and not "nothing is saved" (see [SectionAvailability.decide]).
 *
 * Both states are derived from the persisted sync state, so the answer survives a restart.
 * An HTTP cache answer never counts: only a settled state of the library.
 */
object KnownEmpty {
    /** A settled starred list with no items whose last load did not fail. */
    @JvmStatic
    fun of(state: StarredState<*>?): Boolean = state != null && state.settled && !state.loadFailed && state.items.isEmpty()

    /** A settled album list with no albums whose last load did not fail. */
    @JvmStatic
    fun of(state: AlbumListState?): Boolean = state != null && state.settled && !state.loadFailed && state.albums.isEmpty()
}
