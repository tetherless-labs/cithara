package com.gesaracino.cithara.ui.section

import android.view.View
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.gesaracino.cithara.R

/**
 * Applies a [SectionState] to a whole list screen (the Artists, Genres and Playlists catalogues),
 * the screen-level twin of [SectionViews]:
 *
 * | state | list | centred message | top notice |
 * |---|---|---|---|
 * | [SectionState.DATA] | shown | - | - |
 * | [SectionState.DATA_WITH_NOTICE] | shown | - | "Couldn't update" |
 * | [SectionState.UNAVAILABLE_OFFLINE] | hidden | "You're offline, and nothing is saved on your device yet" | - |
 * | [SectionState.NOTICE_ONLY] | hidden | "Couldn't update" | - |
 * | [SectionState.EMPTY] with an empty line | hidden | the screen's own line ("No playlists yet…") | - |
 * | [SectionState.DATA_SAVED_ONLY] | shown | - | "Showing what's saved on this phone" |
 * | [SectionState.LOADING] | hidden | "Loading…" | - |
 * | [SectionState.LOADING] on a screen that `ownsLoading` (its own progress view), [SectionState.EMPTY] without a line, [SectionState.HIDDEN] | shown (today's appearance) | - | - |
 *
 * Java callers use `ScreenViews.apply(...)`.
 */
object ScreenViews {
    /** What the three views show; 0 is "not shown". */
    internal data class Plan(val listVisible: Boolean, val messageText: Int, val noticeText: Int)

    internal fun plan(
        state: SectionState,
        @StringRes emptyText: Int = 0,
        ownsLoading: Boolean = false,
        @StringRes savedOnlyText: Int = R.string.section_saved_only,
    ): Plan = when (state) {
        // A screen with a line for an empty answer shows it; any other keeps today's empty list.
        SectionState.EMPTY ->
            if (emptyText != 0) Plan(listVisible = false, messageText = emptyText, noticeText = 0)
            else Plan(listVisible = true, messageText = 0, noticeText = 0)
        // A screen with its own progress view keeps today's appearance; any other says "Loading…".
        SectionState.LOADING ->
            if (ownsLoading) Plan(listVisible = true, messageText = 0, noticeText = 0)
            else Plan(listVisible = false, messageText = R.string.section_loading, noticeText = 0)
        SectionState.DATA, SectionState.HIDDEN ->
            Plan(listVisible = true, messageText = 0, noticeText = 0)
        SectionState.DATA_WITH_NOTICE ->
            Plan(listVisible = true, messageText = 0, noticeText = R.string.section_update_failed)
        SectionState.DATA_SAVED_ONLY ->
            Plan(listVisible = true, messageText = 0, noticeText = savedOnlyText)
        SectionState.UNAVAILABLE_OFFLINE ->
            Plan(listVisible = false, messageText = R.string.section_offline_nothing_saved, noticeText = 0)
        SectionState.NOTICE_ONLY ->
            Plan(listVisible = false, messageText = R.string.section_update_failed, noticeText = 0)
    }

    /**
     * @param list the list of the screen, hidden while the centred message is shown
     * @param message the centred message, for the states without data
     * @param notice the one line at the top of the list, for the data that could not be refreshed
     *
     * Views are only touched when they are not already in the wanted state.
     */
    @JvmStatic
    fun apply(state: SectionState, list: View, message: TextView, notice: TextView) {
        showPlan(plan(state), list, message, notice)
    }

    private fun showPlan(plan: Plan, list: View, message: TextView, notice: TextView) {
        setVisible(list, plan.listVisible)
        show(message, plan.messageText)
        show(notice, plan.noticeText)
    }

    /**
     * The same, for a screen whose message is an empty state: the illustration and the line under
     * it, in [emptyState], which is shown and hidden with the line ([message]).
     *
     * @param emptyText the line for an empty answer ([SectionState.EMPTY]), or 0 to keep the empty list
     * @param ownsLoading true for a screen that shows its own progress while [SectionState.LOADING]
     *   (the Albums catalogue, the playlist page): it keeps the list and shows no "Loading…" line
     * @param savedOnlyText the notice for [SectionState.DATA_SAVED_ONLY]: the screen's own line
     *   ("Showing the songs saved on this phone"), "Showing what's saved on this phone" by default
     */
    @JvmStatic
    @JvmOverloads
    fun apply(
        state: SectionState,
        list: View,
        emptyState: View,
        message: TextView,
        notice: TextView,
        @StringRes emptyText: Int = 0,
        ownsLoading: Boolean = false,
        @StringRes savedOnlyText: Int = R.string.section_saved_only,
    ) {
        showPlan(plan(state, emptyText, ownsLoading, savedOnlyText), list, message, notice)
        setVisible(emptyState, message.isVisible)
    }

    private fun show(view: TextView, text: Int) {
        if (text == 0) {
            setVisible(view, false)
        } else {
            view.setText(text)
            setVisible(view, true)
        }
    }

    private fun setVisible(view: View, visible: Boolean) {
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }
}
