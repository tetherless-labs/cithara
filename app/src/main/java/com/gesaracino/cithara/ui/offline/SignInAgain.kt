package com.gesaracino.cithara.ui.offline

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.gesaracino.cithara.ui.login.LoginActivity
import com.gesaracino.cithara.util.Preferences

/**
 * "Sign in again": the server form of the server in use, in edit mode, with the cursor in the
 * password field. Saving it with the same address and username keeps the saved library (only a
 * different address or user purges it). The form updates the preferences, and the next answer of
 * the server clears the sign-in flag, which resumes the paused changes.
 */
object SignInAgain {
    /** The intent that opens the server form of [serverId] for a new password. Pure. */
    @JvmStatic
    fun intent(context: Context, serverId: String?): Intent = editIntent(context, serverId)
        .putExtra(LoginActivity.EXTRA_FOCUS_PASSWORD, true)

    /**
     * The intent that opens the server form of [serverId] in edit mode, without a field in focus ("Edit server"). Pure.
     * [redirectOrigin] (`scheme://host`, from the redirect problem) opens the form with that origin in the address and
     * lets the save keep the unsent changes when the address points at it. It lives only as long as this intent.
     */
    @JvmStatic
    @JvmOverloads
    fun editIntent(context: Context, serverId: String?, redirectOrigin: String? = null): Intent =
        Intent(context, LoginActivity::class.java)
            .putExtra("HIDE_TOPAPPBAR_LAYOUT", true)
            .putExtra(LoginActivity.EXTRA_SELECT_FRAGMENT, LoginActivity.SERVERS_FRAGMENT)
            .putExtra(LoginActivity.EXTRA_SERVER_MODE, LoginActivity.SERVER_MODE_EDIT)
            .putExtra(LoginActivity.EXTRA_SERVER_ID, serverId)
            .apply { if (redirectOrigin != null) putExtra(LoginActivity.EXTRA_REDIRECT_ORIGIN, redirectOrigin) }

    /** Opens the form of the server in use from [activity], to fix its saved address. */
    @JvmStatic
    @JvmOverloads
    fun openToEdit(activity: Activity, redirectOrigin: String? = null) {
        activity.startActivity(editIntent(activity, Preferences.getServerId(), redirectOrigin))
    }

    /** Opens the form of the server in use from [activity]. */
    @JvmStatic
    fun open(activity: Activity) {
        activity.startActivity(intent(activity, Preferences.getServerId()))
    }
}
