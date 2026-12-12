package com.gesaracino.cithara.ui.section

import android.view.View
import android.widget.TextView

/**
 * Applies a [SectionState] to the Radio tab: [ScreenViews] for the list, the message ("You're offline, and nothing is saved on your device yet",
 * "Couldn't update") and the notice over the list, plus what is the tab's own, the title row and the empty
 * state of the tab (illustration, "No stations yet" and the Hide tab button), which [ScreenViews] cannot show:
 *
 * | state | title row | list | tab's empty state |
 * |---|---|---|---|
 * | [SectionState.DATA], [SectionState.DATA_WITH_NOTICE], [SectionState.DATA_SAVED_ONLY] | shown | shown | - |
 * | [SectionState.EMPTY] (the server answered with no station, and none is on the device) | - | - | shown |
 * | any other | - | as [ScreenViews] says | - |
 *
 * The "Add station" button is not part of it: it stays in every state, so a station of the device can be
 * added offline. Java callers use `RadioTabViews.apply(...)`.
 */
object RadioTabViews {
    /**
     * @param titleRow the title of the list, shown only with stations
     * @param list the stations
     * @param emptyStations the tab's own empty state, shown for [SectionState.EMPTY]
     * @param messageState the illustration and the line of the message states, and the line itself ([message])
     * @param notice the line over the list for stations that could not be refreshed
     */
    @JvmStatic
    fun apply(
        state: SectionState,
        titleRow: View,
        list: View,
        emptyStations: View,
        messageState: View,
        message: TextView,
        notice: TextView,
    ) {
        ScreenViews.apply(state, list, messageState, message, notice)

        val empty = state == SectionState.EMPTY
        // ScreenViews keeps the (empty) list for an empty answer: here the tab's empty state takes its place.
        if (empty) setVisible(list, false)
        setVisible(emptyStations, empty)
        setVisible(
            titleRow,
            state == SectionState.DATA || state == SectionState.DATA_WITH_NOTICE || state == SectionState.DATA_SAVED_ONLY,
        )
    }

    private fun setVisible(view: View, visible: Boolean) {
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }
}
