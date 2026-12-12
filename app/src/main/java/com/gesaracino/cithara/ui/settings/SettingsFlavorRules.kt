package com.gesaracino.cithara.ui.settings

import androidx.preference.Preference
import androidx.preference.PreferenceGroup

/**
 * What a flavor does not offer on the Settings screen. The same rules apply to every page and to
 * the search, which reads the same tree, so a hidden setting cannot be reached either way.
 */
object SettingsFlavorRules {
    const val FLAVOR_FULL = "full"
    const val FLAVOR_LIBRE = "libre"
    const val FLAVOR_PLAY = "play"

    /** The row on the main list that opens the Android Auto page. */
    const val PAGE_ANDROID_AUTO = "page_android_auto"
    const val PLAY_PURCHASE_SECTION = "play_purchase_section"
    const val PAGE_ABOUT = "page_about"

    /**
     * Whether the page opened with [rootKey] should connect to Google Play. Only the About page does:
     * the main list holds the whole tree, purchase section included, but never shows it.
     */
    @JvmStatic
    fun connectsToBilling(rootKey: String?, hasPurchaseSection: Boolean): Boolean =
        rootKey == PAGE_ABOUT && hasPurchaseSection

    /** Keys of the rows and sections the [flavor] does not have. */
    @JvmStatic
    fun hiddenKeys(flavor: String): Set<String> = buildSet {
        // The libre build has no Android Auto support.
        if (flavor == FLAVOR_LIBRE) add(PAGE_ANDROID_AUTO)
        // Billing and the app-managed trial belong only to the Google Play edition.
        if (flavor != FLAVOR_PLAY) add(PLAY_PURCHASE_SECTION)
    }

    /** Removes what the [flavor] does not have from [root] and everything below it. */
    @JvmStatic
    fun apply(root: PreferenceGroup?, flavor: String) {
        if (root == null) return
        for (key in hiddenKeys(flavor)) {
            val preference = root.findPreference<Preference>(key) ?: continue
            preference.parent?.removePreference(preference)
        }
    }
}
