package com.gesaracino.cithara.ui.login

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.provider.Settings
import android.widget.Button
import androidx.annotation.VisibleForTesting
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentLoginPermissionBinding

private const val ARG_SINGLE_PAGE_MODE = "single_page_mode"

// The names, not the Manifest fields: the permissions only exist on newer versions of Android, and
// the fields would be flagged on every use even where the code checks the version first.
private const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
private const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

class LoginPermissionFragment : Fragment() {
    private var singlePageMode: Boolean = false

    private var _binding: FragmentLoginPermissionBinding? = null
    private val binding get() = _binding!!

    /** The permission the last request was for, to tell which row the answer belongs to. */
    private var requested: String? = null

    /**
     * The permissions the system will not ask for again: their row sends the user to the app's
     * system page. Kept in memory only; a granted permission drops out on the next update.
     */
    private val needsSettings = mutableSetOf<String>()

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        requested?.let { onPermissionResult(it, granted) }
        requested = null
        if (_binding != null) updatePermissionStates()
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
        _binding = FragmentLoginPermissionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Notification Permission (API 33+)
        binding.btnRequestNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                request(POST_NOTIFICATIONS)
            }
        }

        // Local Network Permission (API 37+)
        binding.btnRequestLocalNetwork.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 37) {
                request(ACCESS_LOCAL_NETWORK)
            }
        }

        updatePermissionStates()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStates()
    }

    private fun updatePermissionStates() {
        updateNotificationState()
        updateLocalNetworkState()
    }

    /** Asks for [permission], or, once the system will not ask again, opens the app's settings page. */
    private fun request(permission: String) {
        if (permission in needsSettings) {
            openAppSettings()
            return
        }
        requested = permission
        requestPermissionLauncher.launch(permission)
    }

    /**
     * Notes an answer. A refusal the system will not show a prompt for again, which is a refusal
     * without a rationale to show, sends the next tap to the settings page.
     */
    @VisibleForTesting
    internal fun onPermissionResult(permission: String, granted: Boolean) {
        if (granted) {
            needsSettings.remove(permission)
        } else if (!shouldShowRequestPermissionRationale(permission)) {
            needsSettings.add(permission)
        }
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", requireContext().packageName, null))
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // A device with no settings screen for the app: nothing more can be offered.
        }
    }

    private fun showRequestButton(button: Button, permission: String) {
        button.setText(
            if (permission in needsSettings) R.string.server_form_test_local_network_settings
            else R.string.la_perms_status_not_provided
        )
    }

    private fun updateNotificationState() {
        val hasNotification = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(requireContext(), POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        binding.tvNotificationProvided.visibility = if (hasNotification) View.VISIBLE else View.GONE
        binding.btnRequestNotification.visibility = if (hasNotification) View.GONE else View.VISIBLE
        if (hasNotification) needsSettings.remove(POST_NOTIFICATIONS)
        showRequestButton(binding.btnRequestNotification, POST_NOTIFICATIONS)
    }

    private fun updateLocalNetworkState() {
        val hasLocalNetwork = Build.VERSION.SDK_INT < 37 ||
                ContextCompat.checkSelfPermission(requireContext(), ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

        binding.tvLocalNetworkProvided.visibility = if (hasLocalNetwork) View.VISIBLE else View.GONE
        binding.btnRequestLocalNetwork.visibility = if (hasLocalNetwork) View.GONE else View.VISIBLE
        if (hasLocalNetwork) needsSettings.remove(ACCESS_LOCAL_NETWORK)
        showRequestButton(binding.btnRequestLocalNetwork, ACCESS_LOCAL_NETWORK)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        @JvmStatic
        fun newInstance(singlePageMode: Boolean = false): LoginPermissionFragment =
            LoginPermissionFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_SINGLE_PAGE_MODE, singlePageMode)
                }
            }
    }
}