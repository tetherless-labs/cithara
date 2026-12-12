package com.gesaracino.cithara.ui.settings

import android.content.ClipData
import android.content.Intent
import android.text.format.DateUtils
import androidx.core.content.FileProvider
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreference
import com.gesaracino.cithara.R
import com.gesaracino.cithara.diagnostics.ServerLog
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.util.Preferences
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/**
 * The "Troubleshooting" rows of Settings › About: "Record server errors" (off by default), and,
 * while it is on, "Export server log" and "Clear server log". Turning the switch off deletes the
 * log, after asking when it has entries. See [ServerLog].
 */
object ServerLogSettings {
    const val EXPORT = "server_log_export"
    const val CLEAR = "server_log_clear"

    /** Export and Clear only show while the log is on. One of the page's visibility rules. */
    @JvmStatic
    fun applyVisibility(fragment: PreferenceFragmentCompat, state: SettingsVisibilityState) {
        fragment.findPreference<Preference>(EXPORT)?.isVisible = SettingsVisibility.isVisible(EXPORT, state)
        fragment.findPreference<Preference>(CLEAR)?.isVisible = SettingsVisibility.isVisible(CLEAR, state)
    }

    /** Wires the rows when the page shows them. [refreshVisibility] re-runs the page's visibility rules. */
    @JvmStatic
    fun bind(fragment: PreferenceFragmentCompat, refreshVisibility: Runnable) {
        val switch = fragment.findPreference<SwitchPreference>(Preferences.SERVER_LOG_ENABLED) ?: return
        refreshExportSummary(fragment)
        // The count follows the log while the page is open; bind runs on every resume, so the
        // observer is replaced, not added again.
        val owner = fragment.viewLifecycleOwner
        ServerLog.changes().removeObservers(owner)
        ServerLog.changes().observe(owner) { refreshExportSummary(fragment) }

        switch.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true) {
                // Posted, so the new value is saved before the rules read it.
                fragment.listView?.post {
                    if (fragment.view != null) {
                        refreshVisibility.run()
                        refreshExportSummary(fragment)
                    }
                }
                true
            } else {
                ServerLog.entries { entries ->
                    if (fragment.view == null) return@entries
                    if (entries.isEmpty()) {
                        turnOff(switch, refreshVisibility)
                    } else {
                        confirmTurnOff(fragment, switch, entries.size, refreshVisibility)
                    }
                }
                false
            }
        }

        fragment.findPreference<Preference>(EXPORT)?.setOnPreferenceClickListener {
            export(fragment)
            true
        }

        fragment.findPreference<Preference>(CLEAR)?.setOnPreferenceClickListener {
            ServerLog.clear()
            ActionFeedback.show(fragment.activity, R.string.settings_server_log_cleared)
            refreshExportSummary(fragment)
            true
        }
    }

    private fun confirmTurnOff(fragment: PreferenceFragmentCompat, switch: SwitchPreference, entries: Int, refreshVisibility: Runnable) {
        val context = fragment.requireContext()
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.settings_server_log_stop_title)
            .setMessage(context.resources.getQuantityString(R.plurals.settings_server_log_stop_message, entries, entries))
            .setNegativeButton(R.string.settings_server_log_stop_cancel, null)
            .setPositiveButton(R.string.settings_server_log_stop_confirm) { _, _ ->
                if (fragment.view != null) turnOff(switch, refreshVisibility)
            }
            .show()
    }

    private fun turnOff(switch: SwitchPreference, refreshVisibility: Runnable) {
        switch.isChecked = false
        ServerLog.clear()
        refreshVisibility.run()
    }

    /** "23 entries since 22 Nov. …", or greyed out with "No errors recorded yet." */
    private fun refreshExportSummary(fragment: PreferenceFragmentCompat) {
        val export = fragment.findPreference<Preference>(EXPORT) ?: return
        if (!Preferences.isServerLogEnabled()) return
        ServerLog.entries { entries ->
            if (fragment.view == null) return@entries
            val context = fragment.requireContext()
            if (entries.isEmpty()) {
                export.isEnabled = false
                export.summary = context.getString(R.string.settings_server_log_export_empty)
            } else {
                val since = DateUtils.formatDateTime(
                    context, entries.first().firstAt,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
                )
                export.isEnabled = true
                export.summary = context.resources.getQuantityString(R.plurals.settings_server_log_export_summary, entries.size, entries.size, since)
            }
        }
    }

    private fun export(fragment: PreferenceFragmentCompat) {
        ServerLog.export { file ->
            val activity = fragment.activity ?: return@export
            if (fragment.view == null) return@export
            if (file == null) {
                ActionFeedback.show(activity, R.string.settings_server_log_export_failed)
                return@export
            }
            activity.startActivity(Intent.createChooser(shareIntent(activity, file), activity.getString(R.string.settings_server_log_export_title)))
        }
    }

    private fun shareIntent(activity: android.app.Activity, file: File): Intent {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
