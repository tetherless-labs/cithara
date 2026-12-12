package com.gesaracino.cithara.util

/**
 * The languages of the language list that translate less than 80 % of the app's text. The list
 * shows "(partial)" next to them, and the missing text appears in English.
 *
 * Empty today: every language is complete. The mechanism (the label in the language list and the
 * `settings_language_partial` string) stays for the future. PartialTranslationsTest recomputes the
 * coverage from the resource files and fails when this set no longer matches, so put a tag back
 * here when a translation falls below 80 %.
 *
 * A constant and not a runtime count, because Android cannot tell which strings a locale folder
 * lacks.
 */
object PartialTranslations {
    @JvmField
    val LANGUAGE_TAGS: Set<String> = emptySet()
}
