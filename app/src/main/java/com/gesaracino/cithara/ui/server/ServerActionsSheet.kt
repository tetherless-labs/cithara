package com.gesaracino.cithara.ui.server

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.lifecycle.ViewModelProvider
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.BottomSheetServerActionsBinding
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.settings.AccountFormat
import com.gesaracino.cithara.viewmodel.LoginViewModel
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/** What the server list does when the user picks an action of the sheet. */
interface ServerActionsHost {
    fun onSignInAction(server: Server)
    fun onEditAction(server: Server)
    fun onDuplicateAction(server: Server)
    fun onDeleteAction(server: Server)
}

/**
 * The actions for one server of the list. It is a child of the server list, which does the work:
 * the sheet only shows the server and its status and tells the list what was picked.
 */
class ServerActionsSheet : BottomSheetDialogFragment() {
    private var _binding: BottomSheetServerActionsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = BottomSheetServerActionsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val serverId = requireArguments().getString(ARG_SERVER_ID)
        val host = parentFragment as? ServerActionsHost
        if (serverId == null || host == null) {
            dismissAllowingStateLoss()
            return
        }
        val listViewModel = ViewModelProvider(requireParentFragment())[ServerListViewModel::class.java]
        val loginViewModel = ViewModelProvider(requireActivity())[LoginViewModel::class.java]

        var server: Server? = null
        fun bindServer(saved: Server) {
            server = saved
            binding.sheetAvatar.text = AccountFormat.initial(saved.serverName)
            binding.sheetName.text = saved.serverName
            binding.sheetAccountLine.text = AccountFormat.serverLine(saved.username, saved.address) { user, address ->
                getString(R.string.settings_account_server_line, user, address)
            }
        }

        // The server can be edited or deleted while the sheet is open.
        loginViewModel.serverList.observe(viewLifecycleOwner) { servers ->
            val saved = servers.firstOrNull { it.serverId == serverId }
            if (saved == null) dismissAllowingStateLoss() else bindServer(saved)
        }
        listViewModel.statuses.observe(viewLifecycleOwner) { statuses ->
            ServerStatusFormat.bind(binding.sheetStatusDot, binding.sheetStatus, statuses[serverId])
        }

        fun act(action: (Server) -> Unit): View.OnClickListener = View.OnClickListener {
            server?.let { saved ->
                dismissAllowingStateLoss()
                action(saved)
            }
        }
        binding.actionSignIn.setOnClickListener(act(host::onSignInAction))
        binding.actionEdit.setOnClickListener(act(host::onEditAction))
        binding.actionDuplicate.setOnClickListener(act(host::onDuplicateAction))
        binding.actionDelete.setOnClickListener(act(host::onDeleteAction))
        // The result shows in the header, so the sheet stays open.
        binding.actionTest.setOnClickListener { server?.let(listViewModel::recheck) }
    }

    override fun onStart() {
        super.onStart()
        // Open at full height: it is a short list, and a phone on its side has little room.
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "ServerActionsSheet"
        private const val ARG_SERVER_ID = "server_id"

        @JvmStatic
        fun newInstance(serverId: String) = ServerActionsSheet().apply {
            arguments = bundleOf(ARG_SERVER_ID to serverId)
        }
    }
}
