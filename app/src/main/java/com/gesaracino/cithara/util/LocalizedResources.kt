package com.gesaracino.cithara.util

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources

/**
 * Gives an [android.app.Application] or a [android.app.Service] the language chosen in Settings
 * for everything it reads through itself (strings, notification and button labels).
 *
 * On Android 7-12 AppCompat applies that language to activities only, so a service and the
 * application context (which WorkManager workers, toasts and notifications use) came out in the
 * system language. The owner calls [attach] from `attachBaseContext`, returns [resourcesOr] from
 * `getResources`, and calls [start] and [stop] around its life. A no-op on Android 13+ (the system
 * applies the language to the whole process) and when the language is "System language".
 */
class LocalizedResources {
    private var raw: Context? = null
    private var applied: String? = null

    // Null until the first language change; before that the attach-time wrap already is right.
    private var localized: Context? = null
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** The base context to hand to `super.attachBaseContext`. */
    fun attach(newBase: Context): Context {
        raw = newBase
        applied = AppLocale.chosenTag(newBase)
        return AppLocale.wrapForChosenLanguage(newBase)
    }

    /** What `getResources()` returns: the resources of the context localized after a change, else [fallback]. */
    fun resourcesOr(fallback: () -> Resources): Resources = localized?.resources ?: fallback()

    /**
     * Takes a language chosen at runtime into account. True when the strings now come from a new
     * language (always false on Android 13+ and when the language did not change).
     */
    fun reapply(): Boolean {
        val base = raw ?: return false
        val chosen = AppLocale.chosenTag(base)
        if (!AppLocale.shouldReapply(applied, chosen)) return false
        applied = chosen
        localized = AppLocale.wrap(base, chosen)
        return true
    }

    /**
     * Follows the `language` setting while the owner lives. [onLanguageSetting] runs on every write
     * of that key, with whether the strings changed.
     */
    fun start(preferences: SharedPreferences, onLanguageSetting: (changed: Boolean) -> Unit = {}) {
        stop(preferences)
        // Kept in a field: SharedPreferences holds its listeners weakly.
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "language") onLanguageSetting(reapply())
        }
        listener = l
        preferences.registerOnSharedPreferenceChangeListener(l)
    }

    fun stop(preferences: SharedPreferences) {
        listener?.let { preferences.unregisterOnSharedPreferenceChangeListener(it) }
        listener = null
    }
}
