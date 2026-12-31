package com.gesaracino.cithara.util

import android.content.SharedPreferences

/**
 * Forgets a stored sign-in that cannot be used: a password or a token without its user name or its server address. A
 * process that ended while the sign-in was being cleared one value at a time could leave one behind, and a client built
 * from it ends the app at every start. Only the sign-in is cleared ([Preferences.clearSignIn]).
 */
object IncompleteSignInRepair {
    /** Clears an incomplete sign-in and says whether it did. Writes only then. */
    @JvmStatic
    fun repair(prefs: SharedPreferences): Boolean {
        val secret = prefs.getString(Preferences.PASSWORD, null) != null || prefs.getString(Preferences.TOKEN, null) != null
        val incomplete = secret &&
            (prefs.getString(Preferences.USER, null).isNullOrBlank() || prefs.getString(Preferences.SERVER, null).isNullOrBlank())
        if (incomplete) Preferences.clearSignIn(prefs)
        return incomplete
    }

    /** Call at start-up, before anything builds a client from the stored sign-in. */
    @JvmStatic
    fun runIfNeeded(prefs: SharedPreferences) {
        repair(prefs)
    }
}
