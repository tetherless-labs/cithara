package com.gesaracino.cithara.ui.settings

import android.content.res.Resources
import androidx.annotation.ArrayRes
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.media.TranscodeFormats

/**
 * MEDIA-006: the three transcoding format lists of the Settings (Wi-Fi, mobile data, downloads) offer only the formats
 * the active server produces ([TranscodeFormats.offered]), in the order of `arrays.xml`.
 *
 * Only what the list shows changes. The stored value is never rewritten (so a settings backup exports and imports it
 * unchanged, and the choice is back when the server, or the installation of the server, offers it again). A stored value
 * the list no longer offers is what the app does not use: the summary shows what is used, the original file (the
 * "Original" entry, whose value is `raw`), and the dialog, which marks the entry of the stored value, marks none.
 */
object TranscodeFormatLists {
    private class Spec(val key: String, @ArrayRes val titles: Int, @ArrayRes val values: Int, val bitrateKey: String)

    private val SPECS = listOf(
        Spec("audio_transcode_format_wifi", R.array.audio_transcode_format_wifi_list_titles, R.array.audio_transcode_format_wifi_list_values, "max_bitrate_wifi"),
        Spec("audio_transcode_format_mobile", R.array.audio_transcode_format_mobile_list_titles, R.array.audio_transcode_format_mobile_list_values, "max_bitrate_mobile"),
        Spec("audio_transcode_format_download", R.array.audio_transcode_format_download_list_titles, R.array.audio_transcode_format_download_list_values, "max_bitrate_download"),
    )

    /**
     * F-033: the bitrate ceiling is not used when the format is "Original" (`raw`), which is also what a stored format
     * the server does not produce resolves to ([TranscodeFormats.effective]). The row says so and is disabled; a format
     * change puts it back. The stored bitrate is never touched.
     */
    private fun showBitrateUse(bitrate: ListPreference, formatValue: String?, offered: Set<String>) {
        val usedFormat = if (formatValue != null && formatValue in offered) formatValue else TranscodeFormats.RAW
        val unused = usedFormat == TranscodeFormats.RAW
        bitrate.isEnabled = !unused
        bitrate.summaryProvider = Preference.SummaryProvider<ListPreference> { list ->
            if (unused) {
                list.context.getString(R.string.settings_bitrate_not_used_with_original)
            } else {
                list.entry ?: list.context.getString(androidx.preference.R.string.not_set)
            }
        }
    }

    /** The preference keys of the three lists. */
    @JvmStatic
    fun keys(): List<String> = SPECS.map { it.key }

    /**
     * The entries and the values of a list that offers [offered]: the positions of [values] that are offered, in order.
     * The titles and the values of a list have the same length; extra titles are dropped.
     */
    @JvmStatic
    fun filter(titles: Array<CharSequence>, values: Array<CharSequence>, offered: Set<String>): Pair<List<CharSequence>, List<CharSequence>> {
        val entries = ArrayList<CharSequence>()
        val entryValues = ArrayList<CharSequence>()
        for (i in values.indices) {
            if (values[i].toString() !in offered || i >= titles.size) continue
            entries += titles[i]
            entryValues += values[i]
        }
        return entries to entryValues
    }

    /**
     * Restricts the three lists found in [root] (a page, or the main list with its pages) to [offered]. Safe to call
     * again, for another server: the lists are rebuilt from the resources, not from what they show.
     */
    @JvmStatic
    fun apply(root: PreferenceGroup?, offered: Set<String>) {
        if (root == null) return
        val resources: Resources = root.context.resources
        val restricted = !offered.containsAll(TranscodeFormats.ALL)
        for (spec in SPECS) {
            val preference = root.findPreference<ListPreference>(spec.key) ?: continue
            val titles = resources.getTextArray(spec.titles)
            val values = resources.getTextArray(spec.values)
            val (entries, entryValues) = filter(titles, values, offered)
            preference.entries = entries.toTypedArray()
            preference.entryValues = entryValues.toTypedArray()
            // The entry of "raw", for a stored value this server does not produce.
            val rawIndex = values.indexOfFirst { it.toString() == TranscodeFormats.RAW }
            val rawEntry = if (rawIndex in titles.indices) titles[rawIndex] else null
            preference.summaryProvider = Preference.SummaryProvider<ListPreference> { list ->
                list.entry
                    ?: (if (restricted) rawEntry else null)
                    ?: list.context.getString(androidx.preference.R.string.not_set)
            }
            val bitrate = root.findPreference<ListPreference>(spec.bitrateKey) ?: continue
            showBitrateUse(bitrate, preference.value, offered)
            preference.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, newValue ->
                showBitrateUse(bitrate, newValue as? String, offered)
                true
            }
        }
    }
}
