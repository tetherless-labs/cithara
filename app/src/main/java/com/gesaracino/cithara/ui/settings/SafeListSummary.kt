package com.gesaracino.cithara.ui.settings

import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup

/**
 * The summary of a list setting that never throws. AndroidX's own provider reads
 * `entries[findIndexOfValue(value)]`, which fails with an ArrayIndexOutOfBoundsException when the
 * stored value is one the list does not offer (a leftover from an older version or a backup), and
 * that took the whole Settings page, and the search over it, down.
 */
object SafeListSummary : Preference.SummaryProvider<ListPreference> {
    override fun provideSummary(preference: ListPreference): CharSequence {
        val entries = preference.entries
        val index = preference.findIndexOfValue(preference.value)
        return if (entries != null && index in entries.indices) {
            entries[index]
        } else {
            preference.context.getString(androidx.preference.R.string.not_set)
        }
    }

    /**
     * Gives every list below [group] that uses AndroidX's simple summary this safe one. A list that
     * set its own provider is left alone.
     */
    @JvmStatic
    fun applyTo(group: PreferenceGroup) {
        for (i in 0 until group.preferenceCount) {
            val child = group.getPreference(i)
            if (child is PreferenceGroup) applyTo(child)
            if (child is ListPreference && child.summaryProvider === ListPreference.SimpleSummaryProvider.getInstance()) {
                child.summaryProvider = this
            }
        }
    }
}
