package com.gesaracino.cithara.core.search

/**
 * Decides when the results page goes back to a saved scroll position: for the first results a NEW
 * VIEW draws (back from an album page, rotation), not after the user changed the page.
 *
 * The fragment instance outlives its views, so this has to be armed again for every view
 * ([newView]); a flag set once when the fragment is built is spent by the first search.
 */
class ScrollRestore {
    private var pending = true

    /** A view was created: its first results come back to the saved position. */
    fun newView() {
        pending = true
    }

    /** A new search or a chip changed the page: the saved position no longer belongs to it. */
    fun pageChanged() {
        pending = false
    }

    /**
     * Called after the page is drawn for a state. Returns the position to scroll to, or null when
     * the page stays where it is (the state is not a list of results, the page was changed by the
     * user, the position is the top, or it was already restored for this view).
     */
    fun onRender(hasResults: Boolean, savedY: Int): Int? {
        if (!hasResults) {
            pending = false
            return null
        }
        if (!pending) return null
        pending = false
        return if (savedY > 0) savedY else null
    }
}
