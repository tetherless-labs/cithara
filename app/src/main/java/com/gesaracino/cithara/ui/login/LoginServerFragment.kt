package com.gesaracino.cithara.ui.login

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.security.KeyChain
import android.graphics.Rect
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.DialogServerOptionBinding
import com.gesaracino.cithara.databinding.FragmentLoginServerBinding
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.ui.server.EditedServerSession
import com.gesaracino.cithara.ui.server.LocalNetworkHint
import com.gesaracino.cithara.ui.server.LocalNetworkPermission
import com.gesaracino.cithara.ui.server.ServerAddress
import com.gesaracino.cithara.ui.server.ServerForm
import com.gesaracino.cithara.ui.server.ServerFormErrors
import com.gesaracino.cithara.ui.server.ServerFormInput
import com.gesaracino.cithara.ui.server.ServerFormViewModel
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.ServerStatusFormat
import com.gesaracino.cithara.util.CustomHeaders
import com.gesaracino.cithara.viewmodel.ServerViewModel
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.launch

private const val ARG_SINGLE_PAGE_MODE = "single_page_mode"
private const val ARG_MODE = "mode"
private const val ARG_SERVER_ID = "server_id"
private const val ARG_FOR_RESULT = "for_result"
private const val ARG_FOCUS_PASSWORD = "focus_password"
private const val ARG_REDIRECT_ORIGIN = "redirect_origin"

/**
 * Adds a server, or edits or duplicates a saved one (see [LoginActivity.EXTRA_SERVER_MODE]).
 *
 * It saves through [ServerViewModel], as the editor always did. Opened by the server list, it
 * answers with the saved server, and the list signs in to it if the user asked to; opened any
 * other way, it saves and closes.
 */
class LoginServerFragment : Fragment() {
    private var singlePageMode: Boolean = false
    private var mode: String = LoginActivity.SERVER_MODE_ADD
    private var serverId: String? = null
    private var forResult: Boolean = false
    private var focusPassword: Boolean = false

    // `scheme://host` a write was redirected to, when this edit was opened from the redirect sheet (COR-34).
    private var redirectOrigin: String? = null

    private var _binding: FragmentLoginServerBinding? = null // memory-leak safe
    private val binding // only valid between onCreateView and onDestroyView.
        get() = _binding!!
    private lateinit var serverViewModel: ServerViewModel
    private lateinit var formViewModel: ServerFormViewModel

    // Fields are being set by the code, or restored: not something the user typed.
    private var typedByUser = false
    private var saving = false

    // The question about a save that is on screen: it goes with the view, unanswered.
    private var question: AlertDialog? = null
    private val editCounts = ServerEditCounts.Source()

    // The "Allow access" hint is on screen, so coming back to the form can run the test again.
    private var localNetworkHintShown = false

    // Created with the fragment, as a launcher must be.
    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            onLocalNetworkPermissionResult(granted)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            singlePageMode = it.getBoolean(ARG_SINGLE_PAGE_MODE)
            mode = it.getString(ARG_MODE) ?: LoginActivity.SERVER_MODE_ADD
            serverId = it.getString(ARG_SERVER_ID)
            forResult = it.getBoolean(ARG_FOR_RESULT)
            focusPassword = it.getBoolean(ARG_FOCUS_PASSWORD)
            redirectOrigin = it.getString(ARG_REDIRECT_ORIGIN)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLoginServerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        serverViewModel = ViewModelProvider(this)[ServerViewModel::class.java]
        formViewModel = ViewModelProvider(this)[ServerFormViewModel::class.java]

        initHeader()
        initFields()
        initAdvanced()
        initTest()
        initSaveButtons()
        loadServerToEdit()
        render()
        // A server with no password (one restored from a backup): the password is what is missing. Once, not after a rotation.
        if (focusPassword && savedInstanceState == null) focusPasswordField()
    }

    private fun focusPasswordField() {
        val field = binding.serverPasswordField
        field.requestFocus()
        field.post {
            field.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // From here on a change of a field is the user typing.
        typedByUser = true
        render()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // A question left open goes with its screen, unanswered: nothing is written.
        question?.setOnDismissListener(null)
        question?.dismiss()
        question = null
        saving = false
        typedByUser = false
        _binding = null // release from memory
    }

    // ---- Header

    private fun initHeader() {
        binding.serverFormTitle.setText(
            if (mode == LoginActivity.SERVER_MODE_EDIT) R.string.server_form_title_edit else R.string.server_form_title_add
        )
        binding.serverFormHeader.visibility = if (singlePageMode) View.VISIBLE else View.GONE
        binding.serverFormClose.setOnClickListener { requireActivity().finish() }
    }

    // ---- Fields

    private fun currentInput() = ServerFormInput(
        address = binding.serverPublicUrlField.text.toString(),
        username = binding.serverUserField.text.toString(),
        password = binding.serverPasswordField.text.toString(),
        name = binding.serverNameField.text.toString(),
        legacySignIn = binding.serverPlaintextPassowrd.isChecked,
        clientCert = formViewModel.clientCert,
        customHeaders = formViewModel.customHeaders,
    )

    private fun applyInput(input: ServerFormInput) {
        val typed = typedByUser
        typedByUser = false
        binding.serverPublicUrlField.setText(input.address)
        binding.serverUserField.setText(input.username)
        binding.serverPasswordField.setText(input.password)
        binding.serverNameField.setText(input.name)
        binding.serverPlaintextPassowrd.isChecked = input.legacySignIn
        formViewModel.clientCert = input.clientCert
        formViewModel.customHeaders = input.customHeaders
        typedByUser = typed
    }

    private fun initFields() {
        binding.serverPublicUrlField.doAfterTextChanged {
            clearErrorWhenTyped(binding.serverPublicUrlFieldContainer)
            dropStalePasswordError()
            renderAddressHelper()
            changedByUser()
        }
        binding.serverUserField.doAfterTextChanged {
            clearErrorWhenTyped(binding.serverUserFieldContainer)
            dropStalePasswordError()
            changedByUser()
        }
        binding.serverPasswordField.doAfterTextChanged {
            clearErrorWhenTyped(binding.serverPasswordFieldContainer)
            changedByUser()
        }
        binding.serverNameField.doAfterTextChanged { changedByUser() }
        binding.serverPlaintextPassowrd.setOnCheckedChangeListener { _, _ ->
            renderAdvanced()
            changedByUser()
        }
    }

    // A restored field keeps the error it had.
    private fun clearErrorWhenTyped(layout: TextInputLayout) {
        if (typedByUser) layout.error = null
    }

    /** "Wrong username or password" was the answer for the old address and user name. */
    private fun dropStalePasswordError() {
        if (!typedByUser) return
        val layout = binding.serverPasswordFieldContainer
        layout.error = PasswordFieldError.afterAddressOrUserEdit(layout.error, getString(R.string.server_status_wrong_credentials))
    }

    /** What the test said was about the old values. */
    private fun changedByUser() {
        if (typedByUser) formViewModel.resetTest()
    }

    private fun renderAddressHelper() {
        val typed = binding.serverPublicUrlField.text.toString()
        val savedAs = ServerAddress.savedAs(typed)
        binding.serverPublicUrlFieldContainer.helperText =
            if (savedAs != null) getString(R.string.server_form_address_saved_as, savedAs)
            else getString(R.string.server_form_address_helper)
        // What the name becomes when it is left empty.
        binding.serverNameFieldContainer.placeholderText =
            typed.takeIf { ServerAddress.isValid(it) }?.let { ServerAddress.defaultName(it) }
    }

    private fun showErrors(errors: ServerFormErrors) {
        fun addressMessage(error: ServerFormErrors.AddressError) = getString(
            if (error == ServerFormErrors.AddressError.REQUIRED) R.string.la_server_field_server_empty_error
            else R.string.la_server_field_server_url_error
        )
        val empty = getString(R.string.la_server_field_server_empty_error)
        binding.serverPublicUrlFieldContainer.error = errors.address?.let(::addressMessage)
        binding.serverUserFieldContainer.error = if (errors.username) empty else null
        binding.serverPasswordFieldContainer.error = if (errors.password) empty else null
        renderHeadersError(errors.invalidHeaderLine)

        if (errors.invalidHeaderLine != null) setAdvancedOpen(true)

        // Take the user to the first thing to fix.
        val first: View? = when {
            errors.address != null -> binding.serverPublicUrlField
            errors.username -> binding.serverUserField
            errors.password -> binding.serverPasswordField
            errors.invalidHeaderLine != null -> binding.serverHeadersButton
            else -> null
        }
        first?.requestFocus()
    }

    private fun renderHeadersError(line: Int?) {
        binding.serverHeadersError.visibility = if (line == null) View.GONE else View.VISIBLE
        if (line != null) binding.serverHeadersError.text = getString(R.string.error_custom_headers_invalid, line.toString())
    }

    // ---- Editing a saved server

    private fun loadServerToEdit() {
        if (mode == LoginActivity.SERVER_MODE_ADD) return

        serverViewModel.allServers.observe(viewLifecycleOwner) { servers ->
            if (formViewModel.prefilled || servers == null) return@observe
            val source = servers.firstOrNull { it.serverId == serverId }
            if (source == null) {
                // It was deleted meanwhile.
                requireActivity().finish()
                return@observe
            }

            val input = if (mode == LoginActivity.SERVER_MODE_EDIT) {
                formViewModel.original = source
                val saved = ServerFormInput.from(source)
                // From the redirect sheet: the address that the server redirects to, with the saved path.
                val atOrigin = redirectOrigin?.let { ServerIdentity.addressAtOrigin(saved.address, it) }
                if (atOrigin != null) saved.copy(address = atOrigin) else saved
            } else {
                ServerForm.duplicate(source) { getString(R.string.server_form_copy_of, it) }
            }
            applyInput(input)
            formViewModel.prefilled = true
            if (formViewModel.advancedOpen == null) {
                formViewModel.advancedOpen = ServerForm.advancedOptionsInUse(input).isNotEmpty()
            }
            render()
        }
    }

    // ---- Advanced options

    private fun initAdvanced() {
        binding.serverAdvancedHeader.setOnClickListener {
            setAdvancedOpen(formViewModel.advancedOpen != true)
        }
        binding.serverCertButton.setOnClickListener { chooseClientCert() }
        binding.serverCertRemoveButton.setOnClickListener {
            formViewModel.clientCert = ""
            renderAdvanced()
        }
        binding.serverHeadersButton.setOnClickListener { editHeaders() }
    }

    private fun setAdvancedOpen(open: Boolean) {
        formViewModel.advancedOpen = open
        renderAdvanced()
    }

    private fun renderAdvanced() {
        val open = formViewModel.advancedOpen == true
        binding.serverAdvancedBody.visibility = if (open) View.VISIBLE else View.GONE
        binding.serverAdvancedSummary.visibility = if (open) View.GONE else View.VISIBLE
        binding.serverAdvancedArrow.rotation = if (open) 180f else 0f

        // One line for the closed section: the options the server uses, or what the section holds.
        val used = ServerForm.advancedOptionsInUse(currentInput())
        val listed = used.ifEmpty { ServerForm.AdvancedOption.entries }
        binding.serverAdvancedSummary.text = listed
            .joinToString(", ") { getString(optionName(it)) }
            .replaceFirstChar { it.uppercase() }

        val cert = formViewModel.clientCert
        binding.serverCertNote.text = getString(
            R.string.server_form_cert_summary,
            cert.ifEmpty { getString(R.string.server_form_cert_none) }
        )
        binding.serverCertButton.setText(if (cert.isEmpty()) R.string.server_form_choose else R.string.server_form_change)
        binding.serverCertRemoveButton.visibility = if (cert.isEmpty()) View.GONE else View.VISIBLE

        val count = ServerForm.headerCount(formViewModel.customHeaders)
        binding.serverHeadersNote.text = getString(
            R.string.server_form_headers_note,
            if (count == 0) getString(R.string.server_form_headers_none)
            else resources.getQuantityString(R.plurals.server_form_headers_count, count, count)
        )
        binding.serverHeadersButton.setText(if (formViewModel.customHeaders.isBlank()) R.string.server_form_add else R.string.server_form_edit)
    }

    @StringRes
    private fun optionName(option: ServerForm.AdvancedOption): Int = when (option) {
        ServerForm.AdvancedOption.CLIENT_CERTIFICATE -> R.string.server_form_option_cert
        ServerForm.AdvancedOption.CUSTOM_HEADERS -> R.string.server_form_option_headers
        ServerForm.AdvancedOption.LEGACY_SIGN_IN -> R.string.server_form_option_legacy
    }

    /**
     * The certificate is kept by its alias, as it always was: the alias can be typed, or taken from
     * the certificates the system lists.
     */
    private fun chooseClientCert() {
        val dialogBinding = DialogServerOptionBinding.inflate(layoutInflater)
        dialogBinding.optionInputContainer.hint = getString(R.string.server_form_cert_alias)
        dialogBinding.optionInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        dialogBinding.optionInput.setText(formViewModel.clientCert)

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.server_form_cert_title)
            .setView(dialogBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.server_form_cert_pick, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                formViewModel.clientCert = dialogBinding.optionInput.text.toString().trim()
                if (_binding != null) renderAdvanced()
            }
            .show()
        // Picking keeps the dialog open: the alias lands in the field and the user confirms.
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
            val activity = requireActivity()
            KeyChain.choosePrivateKeyAlias(activity, { alias ->
                activity.runOnUiThread {
                    if (alias != null && dialog.isShowing) dialogBinding.optionInput.setText(alias)
                }
            }, null, null, null, formViewModel.clientCert.ifEmpty { null })
        }
    }

    /** The headers as today's editor took them: one `Name: Value` per line, checked before they are kept. */
    private fun editHeaders() {
        val dialogBinding = DialogServerOptionBinding.inflate(layoutInflater)
        dialogBinding.optionNote.setText(R.string.server_form_headers_dialog_note_address)
        dialogBinding.optionNote.visibility = View.VISIBLE
        dialogBinding.optionInputContainer.hint = getString(R.string.la_server_field_server_headers)
        dialogBinding.optionInput.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        dialogBinding.optionInput.minLines = 3
        dialogBinding.optionInput.setText(formViewModel.customHeaders)

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.server_form_headers_title)
            .setView(dialogBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val text = dialogBinding.optionInput.text.toString()
            val invalid = CustomHeaders.invalidLineNumbers(text)
            if (invalid.isNotEmpty()) {
                dialogBinding.optionInputContainer.error =
                    getString(R.string.error_custom_headers_invalid, invalid.first().toString())
                return@setOnClickListener
            }
            formViewModel.customHeaders = text.trim()
            if (_binding != null) {
                renderHeadersError(null)
                renderAdvanced()
            }
            dialog.dismiss()
        }
    }

    // ---- Test

    private fun initTest() {
        binding.serverTestButton.setOnClickListener {
            // The keyboard covers the part of the form where the result shows
            hideKeyboard()
            startTest()
        }
        binding.serverTestResultAction.setOnClickListener { onLocalNetworkAction() }
        formViewModel.test.observe(viewLifecycleOwner) { renderTest(it) }
    }

    /**
     * Checks the form, and tests the server with what is typed. On Android 17 or later a local
     * address first asks for "Nearby devices" ([askPermission]), and the test runs whatever the
     * answer is, so a denial ends in the hint that explains it.
     */
    private fun startTest(askPermission: Boolean = true) {
        val input = currentInput()
        val errors = ServerForm.validate(input)
        if (!errors.isEmpty) {
            showErrors(errors)
            return
        }
        if (askPermission && !formViewModel.testWaitsForPermission &&
            LocalNetworkPermission.needsRequest(requireContext(), listOf(input.address))
        ) {
            formViewModel.testWaitsForPermission = true
            localNetworkPermission.launch(LocalNetworkPermission.PERMISSION)
            return
        }
        formViewModel.runTest(ServerForm.toServer(input, formViewModel.original?.serverId.orEmpty(), System.currentTimeMillis()))
    }

    override fun onResume() {
        super.onResume()
        // Back from the system settings with "Nearby devices" allowed there.
        if (_binding != null && localNetworkHintShown && localNetworkGranted()) startTest(askPermission = false)
    }

    private fun localNetworkGranted() = LocalNetworkPermission.isGranted(requireContext())

    private fun onLocalNetworkAction() {
        if (formViewModel.localNetworkNeedsSettings) {
            try {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${requireContext().packageName}".toUri())
                )
            } catch (e: ActivityNotFoundException) {
                // A device with no settings screen for the app: nothing more can be offered.
            }
        } else if (Build.VERSION.SDK_INT >= LocalNetworkHint.FIRST_SDK) {
            localNetworkPermission.launch(LocalNetworkPermission.PERMISSION)
        }
    }

    private fun onLocalNetworkPermissionResult(granted: Boolean) {
        if (_binding == null) return
        // The tap on "Test connection" asked: the test goes on, whatever the answer was.
        val testWaited = formViewModel.testWaitsForPermission
        formViewModel.testWaitsForPermission = false
        if (granted) {
            formViewModel.localNetworkNeedsSettings = false
            startTest(askPermission = false)
        } else if (Build.VERSION.SDK_INT >= LocalNetworkHint.FIRST_SDK &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK)
        ) {
            // The system will not ask again: the only way left is the app's settings.
            formViewModel.localNetworkNeedsSettings = true
            formViewModel.test.value?.let { renderTest(it) }
        }
        if (testWaited && !granted) startTest(askPermission = false)
    }

    private fun renderTest(test: ServerFormViewModel.Test) {
        localNetworkHintShown = false
        binding.serverTestResultAction.visibility = View.GONE
        val running = test is ServerFormViewModel.Test.Running
        binding.serverTestButton.isEnabled = !running
        binding.serverTestButton.setText(
            when {
                running -> R.string.server_form_testing
                test is ServerFormViewModel.Test.Done -> R.string.server_form_test_again
                else -> R.string.server_form_test
            }
        )
        if (test !is ServerFormViewModel.Test.Done) {
            binding.serverTestResult.visibility = View.GONE
            return
        }

        val status = test.status
        // The password error is the latest test's: set by a refused sign-in, gone after any other result (RT-02)
        binding.serverPasswordFieldContainer.error =
            PasswordFieldError.afterTest(status, getString(R.string.server_status_wrong_credentials))
        val ok = status is ServerStatus.Online
        val title: String
        val detail: String?
        val localNetworkHint = LocalNetworkHint.shouldShow(
            status, Build.VERSION.SDK_INT, localNetworkGranted(), currentInput().address
        )
        when (status) {
            is ServerStatus.Online -> {
                title = getString(R.string.server_form_test_ok)
                detail = status.detail
            }
            is ServerStatus.WrongCredentials -> {
                title = getString(R.string.server_form_test_signin_failed)
                // Which secret this server expects, when it is one that refuses the account password
                detail = status.hint?.let { ServerStatusFormat.hintText(requireContext(), it) }
                    ?: getString(R.string.server_form_test_signin_failed_detail)
            }
            is ServerStatus.MethodRefused -> {
                title = getString(R.string.server_form_test_signin_failed)
                detail = getString(R.string.signin_token_refused)
            }
            is ServerStatus.AuthConflict -> {
                title = getString(R.string.server_form_test_signin_failed)
                detail = status.message?.takeIf { it.isNotBlank() } ?: getString(R.string.server_form_test_signin_failed_other)
            }
            is ServerStatus.Unreachable -> if (localNetworkHint) {
                title = getString(R.string.server_form_test_local_network)
                detail = getString(R.string.server_form_test_local_network_detail)
            } else {
                title = ServerStatusFormat.text(requireContext(), status)
                detail = ServerStatusFormat.connectionHint(requireContext(), status)
            }
            is ServerStatus.CertificateRefused, is ServerStatus.DeviceOffline -> {
                title = ServerStatusFormat.text(requireContext(), status)
                detail = ServerStatusFormat.connectionHint(requireContext(), status)
            }
            is ServerStatus.Failed -> {
                title = getString(R.string.server_form_test_signin_failed)
                // An answer that is no Subsonic answer (a web page, a 404): the address hint, not "404"
                detail = status.hint?.let { ServerStatusFormat.hintText(requireContext(), it) }
                    ?: status.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.server_form_test_signin_failed_other)
            }
            else -> return
        }

        val container = binding.serverTestResult
        container.setBackgroundResource(if (ok) R.drawable.bg_server_result_ok else R.drawable.bg_server_result_error)
        val onColor = MaterialColors.getColor(
            container,
            if (ok) com.google.android.material.R.attr.colorOnPrimaryContainer
            else com.google.android.material.R.attr.colorOnErrorContainer
        )
        binding.serverTestResultIcon.setImageResource(if (ok) R.drawable.ic_server_check else R.drawable.ic_server_error)
        binding.serverTestResultIcon.imageTintList = ColorStateList.valueOf(
            MaterialColors.getColor(
                container,
                if (ok) androidx.appcompat.R.attr.colorPrimary else androidx.appcompat.R.attr.colorError
            )
        )
        setResultText(binding.serverTestResultTitle, title, onColor)
        setResultText(binding.serverTestResultDetail, detail, onColor)
        localNetworkHintShown = localNetworkHint
        if (localNetworkHint) {
            binding.serverTestResultAction.setText(
                if (formViewModel.localNetworkNeedsSettings) R.string.server_form_test_local_network_settings
                else R.string.server_form_test_local_network_allow
            )
            binding.serverTestResultAction.visibility = View.VISIBLE
        }
        container.visibility = View.VISIBLE
        showResultBox(container)
    }

    private fun hideKeyboard() {
        val manager = requireContext().getSystemService(InputMethodManager::class.java)
        manager?.hideSoftInputFromWindow(binding.root.windowToken, 0)
    }

    /**
     * Scrolls the form so the whole result box is in view: the form is often scrolled to the field that was last
     * typed in, and the box shows below the button, out of sight. It waits for the box to be laid out with its new
     * text, and goes at once (no animation: the box must be seen when the result is, and an accessibility service
     * only reads what is on screen).
     */
    private fun showResultBox(container: View) {
        fun scrollToIt() {
            if (_binding == null || container.visibility != View.VISIBLE) return
            container.requestRectangleOnScreen(Rect(0, 0, container.width, container.height), true)
        }
        if (container.isLaidOut && !container.isLayoutRequested) scrollToIt() else container.doOnNextLayout { scrollToIt() }
    }

    private fun setResultText(view: TextView, text: String?, color: Int) {
        view.text = text
        view.setTextColor(color)
        view.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    // ---- Save

    private fun initSaveButtons() {
        binding.serverSaveSignInButton.setOnClickListener { save(signIn = true) }
        binding.serverSaveButton.setOnClickListener { save(signIn = false) }
    }

    private fun save(signIn: Boolean) {
        if (saving) return
        val input = currentInput()
        val errors = ServerForm.validate(input)
        if (!errors.isEmpty) {
            showErrors(errors)
            return
        }
        saving = true
        binding.serverSaveSignInButton.isEnabled = false
        binding.serverSaveButton.isEnabled = false

        val editing = mode == LoginActivity.SERVER_MODE_EDIT
        // A new server gets a random id, so it can never collide with or overwrite an existing row.
        // An edited one keeps its original primary key, whatever it is set to.
        val id = if (editing) formViewModel.original?.serverId ?: serverId.orEmpty() else formViewModel.idForNewServer()
        val server = ServerForm.toServer(input, id, System.currentTimeMillis())
        if (editing) saveEdit(server, signIn) else commit(server, signIn, editing = false)
    }

    /** Nothing is written before what the edit could mix or delete is counted and, where there is something, asked about. */
    private fun saveEdit(server: Server, signIn: Boolean) {
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            // The entry as saved now, which may not be the one the form was filled from.
            val stored = serverViewModel.savedServers()?.firstOrNull { it.serverId == server.serverId }
                ?: formViewModel.original
            if (stored == null) {
                commit(server, signIn, editing = true)
                return@launch
            }
            val counts = editCounts.count(context, server.serverId)
            val decision = ServerEditConfirmation.decide(stored, server, redirectOrigin, counts.downloads, counts.unsent)
            if (decision.asks) ask(decision, counts.unsent, stored, server, signIn)
            else commit(server, signIn, editing = true, stored = stored)
        }
    }

    /** One dialog for what the save would do. Every way out of it but a button that saves returns to the form. */
    private fun ask(
        decision: ServerEditConfirmation.Decision,
        unsent: Int?,
        stored: Server,
        server: Server,
        signIn: Boolean,
    ) {
        var answered = false
        fun answer(action: () -> Unit) {
            if (answered) return
            answered = true
            action()
        }
        val keep = { sameLibrary: Boolean ->
            answer {
                commit(server, signIn, editing = true, stored, sameLibrary = sameLibrary, plainHttp = decision.unencrypted)
            }
        }
        val addNew = { answer { addAsNew(server, signIn) } }

        val builder = MaterialAlertDialogBuilder(requireContext()).setNegativeButton(android.R.string.cancel, null)
        val text = when (decision.question) {
            ServerEditConfirmation.Question.NONE -> {
                builder.setTitle(R.string.server_edit_unencrypted_title)
                    .setPositiveButton(R.string.server_edit_save) { _, _ -> keep(false) }
                null
            }
            ServerEditConfirmation.Question.SAME_LIBRARY -> {
                builder.setTitle(R.string.server_edit_same_library_title)
                    .setPositiveButton(R.string.server_edit_same_library_confirm) { _, _ -> keep(true) }
                    .setNeutralButton(R.string.server_edit_another_library) { _, _ -> addNew() }
                listOfNotNull(
                    getString(R.string.server_edit_same_library_message),
                    when {
                        unsent == null -> getString(R.string.server_edit_same_library_unsent_unknown)
                        unsent > 0 -> resources.getQuantityString(R.plurals.server_edit_same_library_unsent, unsent, unsent)
                        else -> null
                    },
                ).joinToString("\n\n")
            }
            ServerEditConfirmation.Question.OTHER_ACCOUNT -> {
                builder.setTitle(R.string.server_edit_other_account_title)
                    .setPositiveButton(R.string.server_edit_save_as_new) { _, _ -> addNew() }
                getString(R.string.server_edit_other_account_message)
            }
            ServerEditConfirmation.Question.DISCARD -> {
                builder.setTitle(R.string.server_edit_discard_title)
                    .setPositiveButton(R.string.server_edit_discard_confirm) { _, _ -> keep(false) }
                if (unsent == null) getString(R.string.server_edit_discard_unknown)
                else resources.getQuantityString(R.plurals.unsent_changes_discarded, unsent, unsent)
            }
        }
        val unencrypted = getString(R.string.server_edit_unencrypted).takeIf { decision.unencrypted }
        question = builder
            .setMessage(listOfNotNull(unencrypted, text).joinToString("\n\n"))
            .setOnDismissListener { if (!answered) releaseSave() }
            .show()
    }

    /** "Another library", or another account: a new entry. The edited one and all that is saved for it stay as they are. */
    private fun addAsNew(edited: Server, signIn: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val entry = edited.copy(serverId = formViewModel.idForNewServer())
            val existing = serverViewModel.savedServers()
                ?.firstOrNull { it.serverId != edited.serverId && ServerIdentity.isSameLibrary(it, entry) }
            if (existing != null) {
                releaseSave()
                question = MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.server_edit_exists_title)
                    .setMessage(getString(R.string.server_edit_exists_message, existing.serverName))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            // The list that opened the form signs in to the entry it is answered with; opened from the app in use,
            // the main screen has to leave the server in use first.
            if (signIn && !forResult) PendingServerSignIn.request(entry.serverId)
            commit(entry, signIn, editing = false)
        }
    }

    private fun releaseSave() {
        saving = false
        _binding?.serverSaveSignInButton?.isEnabled = true
        _binding?.serverSaveButton?.isEnabled = true
    }

    private fun commit(
        server: Server,
        signIn: Boolean,
        editing: Boolean,
        stored: Server? = null,
        sameLibrary: Boolean = false,
        plainHttp: Boolean = false,
    ) {
        if (editing) {
            // Another account or library in the server in use: nothing of it may meet what is playing or listed now.
            if (stored != null && !ServerIdentity.keepsLibrary(stored, server, redirectOrigin, sameLibrary)) {
                leaveChangedServer(server.serverId)
            }
            serverViewModel.updateServer(server, redirectOrigin, sameLibrary, plainHttp)
            // The server in use is read from the preferences, so they follow the edit. What was recorded about the old
            // address (a redirect, a gateway error) says nothing about the new one.
            if (EditedServerSession.applyIfSignedIn(server)) {
                NetworkGraph.serverReachability.clearServerProblem()
            }
        } else {
            serverViewModel.insertServer(server)
        }
        ActionFeedback.show(
            activity,
            getString(if (editing) R.string.la_server_toast_updated else R.string.la_server_toast_created)
        )

        finishWith(server, signIn)
    }

    private fun leaveChangedServer(id: String) {
        if (!EditedServerSession.leaveIfSignedIn(requireContext().applicationContext, id)) return
        NetworkGraph.serverReachability.clearServerProblem()
        // The main screen ends its part and the list signs in again. Opened by the list, the list does that itself.
        if (!forResult) PendingServerSignIn.request(id)
    }

    @OptIn(UnstableApi::class)
    private fun finishWith(server: Server, signIn: Boolean) {
        val activity = requireActivity()
        if (forResult) {
            // The server list signs in to it, if the user asked to.
            // Only its id: the activity is not exported, but the password stays out of the Intent anyway.
            activity.setResult(Activity.RESULT_OK, LoginActivity.serverResult(server.serverId, signIn))
            activity.finish()
            return
        }

        // Opened without a caller waiting: back to the server list, which was behind it, or the
        // app was not running and this page is all there is.
        val nothingBehind = activity.isTaskRoot
        activity.finish()
        if (nothingBehind) {
            startActivity(Intent(activity, MainActivity::class.java).apply {
                putExtra("LOGIN_ACTIVITY_INTENT", "open_legacy_login_fragment")
            })
        }
    }

    // ---- Everything that depends on the state

    private fun render() {
        renderAddressHelper()
        renderAdvanced()
    }

    companion object {
        @JvmStatic
        fun newInstance(
            singlePageMode: Boolean = false,
            mode: String = LoginActivity.SERVER_MODE_ADD,
            serverId: String? = null,
            forResult: Boolean = false,
            focusPassword: Boolean = false,
            redirectOrigin: String? = null,
        ): LoginServerFragment =
            LoginServerFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_SINGLE_PAGE_MODE, singlePageMode)
                    putString(ARG_MODE, mode)
                    putString(ARG_SERVER_ID, serverId)
                    putBoolean(ARG_FOR_RESULT, forResult)
                    putBoolean(ARG_FOCUS_PASSWORD, focusPassword)
                    putString(ARG_REDIRECT_ORIGIN, redirectOrigin)
                }
            }
    }
}
