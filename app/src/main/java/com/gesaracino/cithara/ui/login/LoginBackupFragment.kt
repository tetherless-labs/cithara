package com.gesaracino.cithara.ui.login

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.fragment.app.Fragment
import androidx.media3.common.util.UnstableApi
import androidx.preference.PreferenceManager
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.databinding.FragmentLoginBackupBinding
import com.gesaracino.cithara.util.SettingsBackup
import com.gesaracino.cithara.util.SettingsBackup.keys
import com.gesaracino.cithara.util.SettingsRestore
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val ARG_SINGLE_PAGE_MODE = "single_page_mode"

@UnstableApi
class LoginBackupFragment : Fragment() {

    private var singlePageMode: Boolean = false

    private var _binding: FragmentLoginBackupBinding? = null
    private val binding get() = _binding!!

    private val settingsExportLauncher: ActivityResultLauncher<String> = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            writeSettingsToUri(uri)
        }
    }

    private val settingsImportLauncher: ActivityResultLauncher<Array<String>> = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importSettings(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            singlePageMode = it.getBoolean(ARG_SINGLE_PAGE_MODE)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLoginBackupBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnExport.setOnClickListener {
            val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            val defaultFileName = "cithara_settings_$date.json"
            settingsExportLauncher.launch(defaultFileName)
        }

        binding.btnImport.setOnClickListener {
            settingsImportLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun writeSettingsToUri(uri: Uri) {
        val context = requireContext()
        val resolver = context.applicationContext.contentResolver
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = keys(context)
        // The saved servers come from the database, which the main thread may not read.
        Thread {
            val servers = AppDatabase.getInstance().serverDao().allSync
            val json = SettingsBackup.exportSettings(prefs, keys, servers)
            val saved = try {
                resolver.openOutputStream(uri, "wt")?.use { out ->
                    out.write(json.toByteArray(StandardCharsets.UTF_8))
                    true
                } ?: throw IOException("No output stream")
            } catch (e: IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
            Handler(Looper.getMainLooper()).post {
                ActionFeedback.show(activity, if (saved) R.string.settings_exported else R.string.settings_export_failed)
            }
        }.start()
    }

    /** Reads and checks the file, then asks before anything is changed. */
    private fun importSettings(uri: Uri) {
        val context = requireContext()
        val json = readSettingsFile(uri)
        // A file the importer would refuse is reported now, not after a confirmation.
        if (json == null || SettingsBackup.fromJson(json, keys(context)) == null) {
            ActionFeedback.show(activity, R.string.settings_import_invalid)
            return
        }
        MaterialAlertDialogBuilder(context)
            .setMessage(R.string.settings_restore_confirm_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.settings_restore_confirm_action) { _, _ -> restoreSettings(json) }
            .show()
    }

    private fun restoreSettings(json: String) {
        val hostActivity = activity
        // The restore itself keeps going if this screen is left: only the message needs the screen.
        SettingsRestore.apply(
            appContext = requireContext().applicationContext,
            json = json,
            onApplied = { message -> if (isAdded) ActionFeedback.show(hostActivity, message) },
            onInvalid = { if (isAdded) ActionFeedback.show(hostActivity, R.string.settings_import_invalid) },
        )
    }

    private fun readSettingsFile(uri: Uri): String? {
        try {
            requireContext().contentResolver.openInputStream(uri).use { `in` ->
                if (`in` == null) return null
                return SettingsBackup.readLimited(`in`)
            }
        } catch (e: IOException) {
            return null
        } catch (e: SecurityException) {
            return null
        }
    }

    companion object {
        @JvmStatic
        fun newInstance(singlePageMode: Boolean = false): LoginBackupFragment =
            LoginBackupFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_SINGLE_PAGE_MODE, singlePageMode)
                }
            }
    }
}