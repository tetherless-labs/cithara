package com.gesaracino.cithara.ui.settings

/**
 * The toolbar title of a Settings page. The title a page was opened with is saved in its arguments, so
 * after a language change (the activity is recreated) it would still be in the old language. The page's
 * own screen title comes from the resources and is always current, so it wins.
 */
object SettingsPageTitle {
    fun resolve(screenTitle: CharSequence?, savedTitle: CharSequence?): CharSequence? =
        screenTitle?.takeIf { it.isNotEmpty() } ?: savedTitle
}
