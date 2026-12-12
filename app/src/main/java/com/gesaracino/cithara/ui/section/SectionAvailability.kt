package com.gesaracino.cithara.ui.section

/**
 * The one offline rule for every section of the Library tab (and, later, Home).
 *
 * | has data | load failed | offline | result |
 * |---|---|---|---|
 * | yes | no | any | [SectionState.DATA] |
 * | yes | yes | no | [SectionState.DATA_WITH_NOTICE] |
 * | yes | yes | yes | [SectionState.DATA] (the "Offline mode" indicator already says it) |
 * | no | any | yes | [SectionState.EMPTY] when the list is known to be empty (its last answer was empty), else [SectionState.UNAVAILABLE_OFFLINE] |
 * | no | yes | no | [SectionState.NOTICE_ONLY] |
 * | no | no | no | [SectionState.EMPTY] (the server answered with an empty list: "No content") |
 *
 * [SectionState.DATA_SAVED_ONLY] is not decided here: a screen that shows part of its content from
 * saved songs chooses it itself.
 *
 * The "not loaded yet" case is not a state of its own: callers show their loading appearance
 * (a hidden section) until a load has finished. See [SectionStateLiveData].
 */
object SectionAvailability {
    /** @param knownEmpty the last answer for this list was an empty one, kept on the phone; an HTTP cache never counts */
    @JvmStatic
    @JvmOverloads
    fun decide(hasData: Boolean, loadFailed: Boolean, isOffline: Boolean, knownEmpty: Boolean = false): SectionState = when {
        hasData -> if (loadFailed && !isOffline) SectionState.DATA_WITH_NOTICE else SectionState.DATA
        isOffline -> if (knownEmpty) SectionState.EMPTY else SectionState.UNAVAILABLE_OFFLINE
        loadFailed -> SectionState.NOTICE_ONLY
        else -> SectionState.EMPTY
    }
}
