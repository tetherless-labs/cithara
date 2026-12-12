package com.gesaracino.cithara.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import java.util.Locale

/**
 * Gives a service the language the user chose in Settings.
 *
 * On Android 13 and later the system applies the per-app language to every context. On Android 7-12
 * AppCompat applies it to activities only, so text a service builds itself (notification and car
 * button labels, custom command names) came out in the system language. [wrap] closes that gap.
 */
object AppLocale {

    /** The tag the user chose: AppCompat's own value, or the stored setting when AppCompat has none yet (a cold service start has no activity to have loaded it). */
    fun chosenTag(context: Context): String? {
        val requested = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            .split(',').firstOrNull { it.isNotBlank() }
        if (requested != null) return requested
        val stored = PreferenceManager.getDefaultSharedPreferences(context).getString("language", "default")
        return stored?.takeIf { it.isNotBlank() && it != "default" }
    }

    /**
     * [base] configured for [tag], or [base] itself on Android 13+ (the system already did it) and
     * when no language was chosen ("System language").
     */
    // Language splits are disabled in app/build.gradle (bundle { language { enableSplit = false } }); lint does not read that setting.
    @SuppressLint("AppBundleLocaleChanges")
    fun wrap(base: Context, tag: String?, sdk: Int = Build.VERSION.SDK_INT): Context {
        if (sdk >= Build.VERSION_CODES.TIRAMISU || tag.isNullOrBlank()) return base
        // Only the locale is overridden. A full copy of the base configuration would be re-applied on
        // every later change and freeze night mode, orientation and font scale at their start values.
        val override = Configuration()
        // On Android 7 Configuration() defaults fontScale to 1.0 (0 = undefined from Android 8), which would force the default font size.
        override.fontScale = 0f
        override.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(override)
    }

    /**
     * Whether a running service must take its strings from a new language. Only on Android 7-12
     * (13+ pushes the per-app language to the whole process) and only when the language differs
     * from the one the service applied last; null and blank both mean "System language".
     */
    fun shouldReapply(applied: String?, chosen: String?, sdk: Int = Build.VERSION.SDK_INT): Boolean =
        sdk < Build.VERSION_CODES.TIRAMISU && applied.orEmpty() != chosen.orEmpty()

    fun wrapForChosenLanguage(base: Context): Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) base else wrap(base, chosenTag(base))

    private var cachedBase: Context? = null
    private var cachedTag: String? = null
    private var cachedWrapped: Context? = null

    /**
     * The context to read user-visible strings from when all that is at hand is the application
     * context (car browse titles, widget texts, errors raised off the UI): on Android 7-12 that
     * context ignores the language chosen in Settings. Cached per base and tag, so asking for every
     * string does not create a configuration context each time; a language change misses the cache.
     */
    @Synchronized
    fun localized(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val tag = chosenTag(base)
        if (tag.isNullOrBlank()) return base
        val hit = cachedWrapped
        if (hit != null && cachedBase === base && cachedTag == tag) return hit
        val wrapped = wrap(base, tag)
        cachedBase = base
        cachedTag = tag
        cachedWrapped = wrapped
        return wrapped
    }
}
