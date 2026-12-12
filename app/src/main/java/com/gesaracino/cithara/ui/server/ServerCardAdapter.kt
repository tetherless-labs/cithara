package com.gesaracino.cithara.ui.server

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.ItemServerCardBinding
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.ui.settings.AccountFormat
import com.google.android.material.color.MaterialColors

/** One card per saved server, with what the list knows about it. */
class ServerCardAdapter(private val listener: Listener) :
    ListAdapter<ServerCardAdapter.Row, ServerCardAdapter.ViewHolder>(DIFF) {

    interface Listener {
        /** The card was tapped. */
        fun onSignIn(server: Server)

        /** The ⋮ button was tapped. */
        fun onMoreActions(server: Server)
    }

    data class Row(
        val server: Server,
        val lastUsed: Boolean,
        val status: ServerStatus?,
        val signingIn: Boolean,
    )

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = getItem(position).server.serverId.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemServerCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(getItem(position))

    inner class ViewHolder(private val binding: ItemServerCardBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(row: Row) {
            val context = binding.root.context
            val server = row.server

            binding.serverAvatar.text = AccountFormat.initial(server.serverName)
            binding.serverName.text = server.serverName
            binding.serverLastUsed.visibility = if (row.lastUsed) View.VISIBLE else View.GONE
            binding.serverAccountLine.text = AccountFormat.serverLine(server.username, server.address) { user, host ->
                context.getString(R.string.settings_account_server_line, user, host)
            }
            ServerStatusFormat.bind(binding.serverStatusDot, binding.serverStatus, row.status, row.signingIn)
            val method = methodText(context, server, row.status, row.signingIn)
            binding.serverMethod.text = method
            binding.serverMethod.visibility = if (method == null) View.GONE else View.VISIBLE

            // The last used card is outlined, and its avatar takes the primary colour.
            val density = context.resources.displayMetrics.density
            binding.serverCard.strokeWidth = if (row.lastUsed) (2 * density).toInt() else 0
            if (row.lastUsed) {
                binding.serverCard.strokeColor = MaterialColors.getColor(binding.serverCard, androidx.appcompat.R.attr.colorPrimary)
            }
            val avatarTint = if (row.lastUsed) androidx.appcompat.R.attr.colorPrimary
            else com.google.android.material.R.attr.colorSecondaryContainer
            val avatarText = if (row.lastUsed) com.google.android.material.R.attr.colorOnPrimary
            else com.google.android.material.R.attr.colorOnSecondaryContainer
            binding.serverAvatar.backgroundTintList =
                ColorStateList.valueOf(MaterialColors.getColor(binding.serverAvatar, avatarTint))
            binding.serverAvatar.setTextColor(MaterialColors.getColor(binding.serverAvatar, avatarText))

            binding.serverMore.contentDescription = context.getString(R.string.server_card_more_actions, server.serverName)
            binding.serverCardMain.setOnClickListener { listener.onSignIn(server) }
            binding.serverMore.setOnClickListener { listener.onMoreActions(server) }
        }
    }

    companion object {
        /**
         * The sign-in method the card tells about: the one saved for [server] (Legacy is the password
         * method), and only while the server is online, because "signed in with ..." is not true of
         * a server that did not answer. Null otherwise.
         */
        @JvmStatic
        fun methodText(context: Context, server: Server, status: ServerStatus?, signingIn: Boolean): String? {
            if (signingIn || status !is ServerStatus.Online) return null
            return context.getString(
                if (server.isLowSecurity) R.string.signin_method_password else R.string.signin_method_token
            )
        }

        private val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(old: Row, new: Row) = old.server.serverId == new.server.serverId
            override fun areContentsTheSame(old: Row, new: Row) = old == new
        }
    }
}
