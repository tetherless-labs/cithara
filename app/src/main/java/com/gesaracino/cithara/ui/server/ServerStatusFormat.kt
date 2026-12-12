package com.gesaracino.cithara.ui.server

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import com.gesaracino.cithara.R
import com.google.android.material.color.MaterialColors

/** The words and colours of a [ServerStatus], for the cards, the actions sheet and the form. */
object ServerStatusFormat {
    /** The line for [status]; [signingIn] replaces it while a sign-in to the server is going on. */
    @JvmStatic
    fun text(context: Context, status: ServerStatus?, signingIn: Boolean = false): String = when {
        signingIn -> context.getString(R.string.server_status_signing_in)
        status == null || status is ServerStatus.Checking -> context.getString(R.string.server_status_checking)
        status is ServerStatus.PasswordNeeded -> context.getString(R.string.server_status_password_needed)
        status is ServerStatus.Online ->
            if (status.detail == null) context.getString(R.string.server_status_online)
            else context.getString(R.string.server_status_online_detail, status.detail)
        status is ServerStatus.WrongCredentials -> context.getString(R.string.server_status_wrong_credentials)
        status is ServerStatus.MethodRefused -> context.getString(R.string.signin_token_refused)
        status is ServerStatus.Unreachable -> context.getString(
            when (status.reason) {
                ServerStatus.Unreachable.Reason.HOST_NOT_FOUND -> R.string.server_status_host_not_found
                ServerStatus.Unreachable.Reason.REFUSED -> R.string.server_status_refused
                ServerStatus.Unreachable.Reason.TIMEOUT -> R.string.server_status_timeout
                ServerStatus.Unreachable.Reason.OTHER -> R.string.server_status_unreachable
            }
        )
        status is ServerStatus.CertificateRefused -> context.getString(R.string.server_status_certificate)
        status is ServerStatus.DeviceOffline -> context.getString(R.string.server_status_device_offline)
        status is ServerStatus.Failed ->
            status.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.server_status_failed)
        // No text of its own: the server's message, as for any other failure
        status is ServerStatus.AuthConflict ->
            status.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.server_status_failed)
        else -> ""
    }

    /**
     * The words of [hint]: the longer help that replaces the generic detail of a failed sign-in where there is room
     * for it (the form's test result, the message after a sign-in from the server list). Not for the status line of a
     * card, which stays one short line ([text]).
     */
    @JvmStatic
    fun hintText(context: Context, hint: SignInHint): String = context.getString(
        when (hint) {
            SignInHint.LMS_API_KEY -> R.string.signin_hint_lms
            SignInHint.AMPACHE_SUBSONIC_PASSWORD -> R.string.signin_hint_ampache
            SignInHint.NEXTCLOUD_API_PASSWORD -> R.string.signin_hint_nextcloud
            SignInHint.ADDRESS_INCOMPLETE -> R.string.signin_hint_address
        }
    )

    /**
     * What to do about a failed connection: the longer line for [status] when it is a transport failure
     * ([ServerStatus.Unreachable], [ServerStatus.CertificateRefused], [ServerStatus.DeviceOffline]), null for the
     * others (their hint, if any, is [hintText]).
     */
    @JvmStatic
    fun connectionHint(context: Context, status: ServerStatus?): String? = when (status) {
        is ServerStatus.Unreachable -> context.getString(
            when (status.reason) {
                ServerStatus.Unreachable.Reason.HOST_NOT_FOUND -> R.string.server_status_hint_host_not_found
                ServerStatus.Unreachable.Reason.REFUSED -> R.string.server_status_hint_refused
                ServerStatus.Unreachable.Reason.TIMEOUT -> R.string.server_status_hint_timeout
                ServerStatus.Unreachable.Reason.OTHER -> R.string.server_form_test_unreachable_detail
            }
        )
        is ServerStatus.CertificateRefused -> context.getString(R.string.server_status_hint_certificate)
        is ServerStatus.DeviceOffline -> context.getString(R.string.server_status_hint_device_offline)
        else -> null
    }

    /**
     * The sentence after a failed sign-in from the server list: the sign-in hint when the status has one, else the
     * connection hint, else the line of [text]. Never the text of an exception.
     */
    @JvmStatic
    fun message(context: Context, status: ServerStatus): String =
        status.hint?.let { hintText(context, it) } ?: connectionHint(context, status)?.let { context.getString(R.string.server_status_message, text(context, status), it) }
            ?: text(context, status)

    private fun isError(status: ServerStatus?) = status is ServerStatus.WrongCredentials ||
        status is ServerStatus.MethodRefused || status is ServerStatus.AuthConflict ||
        status is ServerStatus.Unreachable || status is ServerStatus.CertificateRefused || status is ServerStatus.Failed

    /** Fills a status line made of a [dot] and its [label]: primary while online, the error colour for an error. */
    @JvmStatic
    fun bind(dot: View, label: TextView, status: ServerStatus?, signingIn: Boolean = false) {
        label.text = text(label.context, status, signingIn)
        val attr = when {
            signingIn -> androidx.appcompat.R.attr.colorPrimary
            status is ServerStatus.Online -> androidx.appcompat.R.attr.colorPrimary
            isError(status) -> androidx.appcompat.R.attr.colorError
            else -> com.google.android.material.R.attr.colorOutline
        }
        val color = MaterialColors.getColor(dot, attr)
        dot.backgroundTintList = ColorStateList.valueOf(color)
        val textAttr = if (attr == com.google.android.material.R.attr.colorOutline) {
            com.google.android.material.R.attr.colorOnSurfaceVariant
        } else attr
        label.setTextColor(MaterialColors.getColor(label, textAttr))
    }
}
