package com.gesaracino.cithara.ui.section

import android.view.View
import android.widget.TextView
import com.gesaracino.cithara.R

/** Helpers for the title rows of the tabs' sections. Java callers use `SectionHeaders.labelSeeAll(...)`. */
object SectionHeaders {
    /**
     * Names the icon-only "see all" button of a section after the section's title: "See all Starred
     * albums". The title is a localized string, so the label follows the language.
     */
    @JvmStatic
    fun labelSeeAll(button: View, title: TextView) {
        button.contentDescription = button.context.getString(R.string.section_see_all_description, title.text)
    }
}
