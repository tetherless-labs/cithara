package com.gesaracino.cithara.ui.section

import android.view.View
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.gesaracino.cithara.R

/**
 * The Retry of a list only the server has (the podcast lists and the share list), and the words of its empty place.
 * Java callers use `ListRetry.apply(...)`.
 */
object ListRetry {
    /**
     * Call it after [SectionViews] or [ScreenViews] drew the state. With nothing to show while online
     * ([SectionState.NOTICE_ONLY]) Retry is offered, and where the server answered without a list the message says
     * so ([noListText]). Every other state keeps the words of the section.
     */
    @JvmStatic
    fun apply(state: SectionState, message: TextView, retry: View, answeredWithoutList: Boolean, @StringRes noListText: Int) {
        val offered = state == SectionState.NOTICE_ONLY
        if (offered && answeredWithoutList) message.setText(noListText)
        retry.isVisible = offered
    }

    /** What a tap does; TalkBack hears which list it is for ([listTitle]). */
    @JvmStatic
    fun onTap(retry: View, @StringRes listTitle: Int, action: Runnable) {
        retry.contentDescription =
            retry.context.getString(R.string.pending_change_retry_description, retry.context.getString(listTitle))
        retry.setOnClickListener { action.run() }
    }
}
