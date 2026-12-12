package com.gesaracino.cithara.ui.settings

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference

/** The pill at the top of the Settings list. Tapping it opens the search. */
class SearchBarPreference(context: Context, attrs: AttributeSet?) :
    Preference(context, attrs), PlainSettingsRow {
    init {
        isPersistent = false
    }
}
