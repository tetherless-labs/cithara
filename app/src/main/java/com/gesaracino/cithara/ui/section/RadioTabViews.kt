package com.gesaracino.cithara.ui.section

import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.viewmodel.PullMessage;
import com.gesaracino.cithara.ui.fragment.PullPage;
import android.view.View
import android.widget.TextView
import com.gesaracino.cithara.R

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
 * A list that could not be loaded while the app is online is not an error here: [SectionState.DATA_WITH_NOTICE] shows the saved stations with
 * "This server's radio stations aren't available right now. Showing the stations saved on this phone." and [SectionState.NOTICE_ONLY] (nothing
 * saved) the message "This server's radio stations aren't available right now.", never "Couldn't update". The tab remembers nothing: the
 * next visit or pull asks the server again. Offline, the offline states speak as before.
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
        // The calm presentation of a failed list load: the saved-only notice, or the centred message, with the radio's own lines.
        val shown = when (state) {
            SectionState.DATA_WITH_NOTICE -> SectionState.DATA_SAVED_ONLY
            SectionState.NOTICE_ONLY -> SectionState.EMPTY
            else -> state
        }
        ScreenViews.apply(
            shown, list, messageState, message, notice,
            emptyText = if (state == SectionState.NOTICE_ONLY) R.string.radio_list_unavailable_nothing_saved else 0,
            savedOnlyText = if (state == SectionState.DATA_WITH_NOTICE) R.string.radio_list_unavailable_saved_only else R.string.section_saved_only,
        )

        val empty = state == SectionState.EMPTY
        // ScreenViews keeps the (empty) list for an empty answer: here the tab's empty state takes its place.
        if (empty) setVisible(list, false)
        setVisible(emptyStations, empty)
        setVisible(
            titleRow,
            state == SectionState.DATA || state == SectionState.DATA_WITH_NOTICE || state == SectionState.DATA_SAVED_ONLY,
        )
    }

    /**
     * [PullPage] for the tab's message place, after [apply]: with no station to show and nothing saved. A server that
     * answered without its list keeps the radio's own line.
     *
     * @return true when the tab says what happened
     */
    @JvmStatic
    fun applyPull(state: SectionState, pull: PullState, messageState: View, message: TextView, retry: View): Boolean =
        PullPage.apply(
            // The state [apply] draws for a list that could not be had.
            if (state == SectionState.NOTICE_ONLY) SectionState.EMPTY else state, pull, messageState, message, retry,
            emptyText = if (state == SectionState.NOTICE_ONLY) R.string.radio_list_unavailable_nothing_saved else 0,
            nothingSaved = state == SectionState.NOTICE_ONLY || state == SectionState.UNAVAILABLE_OFFLINE ||
                state == SectionState.LOADING,
            ownWords = state == SectionState.NOTICE_ONLY && pull.problem == PullMessage.FAILED,
        )

    private fun setVisible(view: View, visible: Boolean) {
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }
}
