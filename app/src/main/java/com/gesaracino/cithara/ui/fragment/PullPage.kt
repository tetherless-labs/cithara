package com.gesaracino.cithara.ui.fragment

import android.view.View
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.section.ScreenViews
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.viewmodel.PullState

/**
 * What the empty place of a list screen shows of its pull, on top of [ScreenViews], which the screen applies first, when
 * nothing is saved: Retry and what happened, once the app is offline or the last load or pull failed. While a pull runs
 * the spinner is the only sign; after three seconds the page says that the server is taking longer. With something saved
 * it changes nothing.
 */
object PullPage {
    /**
     * @param page the empty state that holds [message] and [retry]
     * @param emptyText and [ownsLoading]: what the screen hands to [ScreenViews]
     * @param loadRunning a load of the list still runs
     * @param nothingSaved by default every state without a list
     * @param ownWords the screen's own line says more than the pull's result, so it stays
     * @return true when the page says what happened: nothing is saved and a pull or its load failed
     */
    @JvmStatic
    @JvmOverloads
    fun apply(
        state: SectionState,
        pull: PullState,
        page: View,
        message: TextView,
        retry: View,
        @StringRes emptyText: Int = 0,
        ownsLoading: Boolean = false,
        loadRunning: Boolean = false,
        nothingSaved: Boolean = state == SectionState.NOTICE_ONLY ||
            state == SectionState.UNAVAILABLE_OFFLINE || state == SectionState.LOADING,
        ownWords: Boolean = false,
    ): Boolean {
        val told = pull.problem.emptyStateText
        val offered = nothingSaved && !pull.running && when (state) {
            // A pull that sent nothing left no outcome behind: the pull's own result says what happened.
            SectionState.LOADING -> told != 0 && !loadRunning
            // Offline the automatic load may not even be tried: the pull behind Retry is the user's and is.
            else -> true
        }
        // The state's own line again, so words of an earlier pull do not stay.
        val own = ScreenViews.plan(state, emptyText, ownsLoading).messageText
        val text = when {
            nothingSaved && pull.running -> if (pull.slow) R.string.pull_slow_title else 0
            offered && told != 0 && !ownWords -> told
            else -> own
        }
        if (text != 0) message.setText(text)
        message.isVisible = text != 0
        page.isVisible = text != 0
        retry.isVisible = offered
        return nothingSaved && told != 0
    }

    /**
     * [apply] for a page of several sections, after the screen drew each of them: when no section shows anything saved,
     * the page's own line and Retry say what happened and the sections say nothing. While a pull runs the spinner is the
     * only sign, so a section that only says it is loading says nothing either.
     *
     * @param notices each section's state, hidden or not yet known included, and its line
     * @return true when the page says what happened
     */
    @JvmStatic
    fun applySections(notices: List<Pair<SectionState?, View>>, pull: PullState?, message: TextView, retry: View): Boolean {
        val states = notices.mapNotNull { it.first }.filter { it != SectionState.HIDDEN }
        val nothingSaved = states.none {
            it == SectionState.DATA || it == SectionState.DATA_WITH_NOTICE || it == SectionState.DATA_SAVED_ONLY
        } && states.any {
            it == SectionState.LOADING || it == SectionState.NOTICE_ONLY || it == SectionState.UNAVAILABLE_OFFLINE
        }
        val running = pull?.running == true
        val text = when {
            !nothingSaved || pull == null -> 0
            running -> if (pull.slow) R.string.pull_slow_title else 0
            else -> pull.problem.emptyStateText
        }
        if (text != 0) message.setText(text)
        message.isVisible = text != 0
        retry.isVisible = text != 0 && !running

        // One thing is said: the page's line, or nothing while the spinner is the sign.
        notices.filter { (state, _) ->
            (nothingSaved && (running || text != 0)) || (running && state == SectionState.LOADING)
        }.forEach { it.second.isVisible = false }
        return text != 0 && !running
    }
}
