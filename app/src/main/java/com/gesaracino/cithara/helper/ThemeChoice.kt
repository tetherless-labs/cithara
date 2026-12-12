package com.gesaracino.cithara.helper

import android.os.Build

/**
 * Pure decisions behind the theme editor and the Theme row, kept apart from the views so they can be
 * unit-tested.
 */
object ThemeChoice {
    enum class ColorSource { WALLPAPER, CUSTOM, DEFAULT }

    /** Material's dynamic colour, which every colour choice depends on, needs Android 12. */
    @JvmStatic
    @JvmOverloads
    fun supportsColorChoice(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.S

    /** Which colours the app really uses, following the order [ThemeHelper.enableThemeSwitch] applies them. */
    @JvmStatic
    fun colorSource(dynamic: Boolean, accent: String?): ColorSource = when {
        dynamic -> ColorSource.WALLPAPER
        accent != null && accent.startsWith("HEX:") -> ColorSource.CUSTOM
        else -> ColorSource.DEFAULT
    }

    /** True when tapping a swatch must also turn the dynamic switch off, or the tap would change nothing. */
    @JvmStatic
    fun swatchTurnsDynamicOff(dynamic: Boolean): Boolean = dynamic

    /**
     * "Dark · Custom colour"; the mode alone when the colours cannot be chosen ([sourceLabel] null).
     */
    @JvmStatic
    fun summary(modeTitle: String, sourceLabel: String?, format: String): String =
        if (sourceLabel == null) modeTitle else String.format(format, modeTitle, sourceLabel)

    /** The title of the stored theme mode, or the raw value when it is not a known one. */
    @JvmStatic
    fun modeTitle(mode: String, titles: Array<String>, values: Array<String>): String {
        val index = values.indexOf(mode)
        return if (index in titles.indices) titles[index] else mode
    }

    /**
     * The value of the app language list that matches the application locales in use ("default" when
     * empty, which is the system language). Null when the language is not one the list offers.
     * [appLocaleTags] is what `AppCompatDelegate.getApplicationLocales().toLanguageTags()` returns.
     */
    @JvmStatic
    fun languageValueInUse(appLocaleTags: String, listValues: List<String>): String? {
        val first = appLocaleTags.split(',').firstOrNull { it.isNotBlank() }?.trim() ?: return "default"
        listValues.firstOrNull { it.equals(first, ignoreCase = true) }?.let { return it }
        val language = first.substringBefore('-')
        return listValues.firstOrNull { it != "default" && it.substringBefore('-').equals(language, ignoreCase = true) }
    }
}
