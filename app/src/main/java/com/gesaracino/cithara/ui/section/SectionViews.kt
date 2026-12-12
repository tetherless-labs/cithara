package com.gesaracino.cithara.ui.section

import android.view.View
import android.widget.TextView
import com.gesaracino.cithara.R

/** Applies a [SectionState] to the three views of a section. Java callers use `SectionViews.apply(...)`. */
object SectionViews {
    /**
     * @param sector the whole section (title row and content); hidden for [SectionState.HIDDEN]
     * @param content the list of the section; hidden when the state has no data to show
     * @param notice the message of the section, always centered: in a placeholder box the size of
     *   a short row when there is no content ("Loading…", "No content", "You're offline…", "Couldn't update"), as one
     *   line above the content when there is ("Couldn't update")
     *
     * The title row, and so "See all", stays in every state in which the sector is visible.
     * Views are only touched when they are not already in the wanted state.
     */
    @JvmStatic
    fun apply(state: SectionState, sector: View, content: View, notice: TextView) {
        when (state) {
            SectionState.HIDDEN -> {
                setVisible(sector, false)
                setVisible(notice, false)
            }
            SectionState.DATA -> show(sector, content, notice, contentVisible = true, noticeText = 0)
            SectionState.DATA_WITH_NOTICE ->
                show(sector, content, notice, contentVisible = true, noticeText = R.string.section_update_failed)
            SectionState.DATA_SAVED_ONLY ->
                show(sector, content, notice, contentVisible = true, noticeText = R.string.section_saved_only)
            SectionState.UNAVAILABLE_OFFLINE ->
                show(sector, content, notice, contentVisible = false, noticeText = R.string.section_offline_nothing_saved)
            SectionState.NOTICE_ONLY ->
                show(sector, content, notice, contentVisible = false, noticeText = R.string.section_update_failed)
            SectionState.EMPTY ->
                show(sector, content, notice, contentVisible = false, noticeText = R.string.section_empty)
            SectionState.LOADING ->
                show(sector, content, notice, contentVisible = false, noticeText = R.string.section_loading)
        }
    }

    private fun show(sector: View, content: View, notice: TextView, contentVisible: Boolean, noticeText: Int) {
        setVisible(sector, true)
        setVisible(content, contentVisible)
        if (noticeText == 0) {
            setVisible(notice, false)
        } else {
            notice.setText(noticeText)
            asPlaceholder(notice, !contentVisible)
            setVisible(notice, true)
        }
    }

    /** The box that stands in for the list, or a plain line above a list that is shown. */
    private fun asPlaceholder(notice: TextView, placeholder: Boolean) {
        if (notice.getTag(R.id.section_notice_placeholder) == placeholder) return
        notice.setTag(R.id.section_notice_placeholder, placeholder)
        if (placeholder) {
            notice.setBackgroundResource(R.drawable.bg_section_placeholder)
            notice.minHeight = notice.resources.getDimensionPixelSize(R.dimen.section_placeholder_min_height)
        } else {
            notice.background = null
            notice.minHeight = 0
        }
    }

    private fun setVisible(view: View, visible: Boolean) {
        val wanted = if (visible) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }
}
