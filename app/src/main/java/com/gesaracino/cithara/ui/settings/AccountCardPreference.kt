package com.gesaracino.cithara.ui.settings

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.color.MaterialColors
import com.gesaracino.cithara.R

/**
 * The signed-in account at the top of the Settings list: avatar, user name, server, whether the
 * app is online, and the Sign out button, which goes back to the server list where another server
 * can be picked. It shows what it is given and keeps nothing.
 */
class AccountCardPreference(context: Context, attrs: AttributeSet?) :
    Preference(context, attrs), PlainSettingsRow {
    private var username: String? = null
    private var serverLine: String = ""
    private var offline = false
    private var serverName: String? = null
    private var onSignOut: Runnable? = null
    private var waiting = 0
    private var onWaiting: Runnable? = null

    init {
        isPersistent = false
        isSelectable = false
    }

    fun setAccount(username: String?, serverName: String?, serverAddress: String?) {
        this.username = username
        this.serverName = serverName
        this.serverLine = AccountFormat.serverLine(serverName, serverAddress) { name, host ->
            context.getString(R.string.settings_account_server_line, name, host)
        }
        notifyChanged()
    }

    fun setOffline(offline: Boolean) {
        if (this.offline == offline) return
        this.offline = offline
        notifyChanged()
    }

    fun setOnSignOutListener(listener: Runnable?) {
        onSignOut = listener
    }

    /** How many changes wait to sync: the "Changes waiting to sync (N)" row shows only above 0. */
    fun setWaitingChanges(count: Int) {
        if (waiting == count) return
        waiting = count
        notifyChanged()
    }

    fun setOnWaitingChangesListener(listener: Runnable?) {
        onWaiting = listener
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        (holder.findViewById(R.id.account_avatar) as? TextView)?.text = AccountFormat.initial(username)
        (holder.findViewById(R.id.account_username) as? TextView)?.text = username.orEmpty()
        (holder.findViewById(R.id.account_server) as? TextView)?.apply {
            text = serverLine
            visibility = if (serverLine.isEmpty()) View.GONE else View.VISIBLE
        }
        (holder.findViewById(R.id.account_status) as? TextView)?.setText(
            if (offline) R.string.settings_account_offline else R.string.settings_account_online
        )
        holder.findViewById(R.id.account_status_dot)?.let { dot ->
            // The primary colour while online, a muted one while offline.
            val attr = if (offline) com.google.android.material.R.attr.colorOutline
            else androidx.appcompat.R.attr.colorPrimary
            dot.backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(dot, attr))
        }
        (holder.findViewById(R.id.account_waiting_changes) as? TextView)?.apply {
            visibility = if (waiting > 0) View.VISIBLE else View.GONE
            if (waiting > 0) text = context.resources.getQuantityString(R.plurals.pending_changes_count, waiting, waiting)
            setOnClickListener { onWaiting?.run() }
        }
        holder.findViewById(R.id.account_sign_out)?.apply {
            setOnClickListener { onSignOut?.run() }
            // Read out as "Sign out of LocalA" when the server's name is known.
            contentDescription = serverName?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { context.getString(R.string.settings_sign_out_of, it) }
                ?: context.getString(R.string.settings_sign_out)
        }
    }
}
