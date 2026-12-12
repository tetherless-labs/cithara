package com.gesaracino.cithara.util

import java.text.Normalizer
import java.util.Locale

/**
 * The letter Android Auto shows as a header over a run of items in a long list
 * (`MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE`).
 */
object CarGroupTitle {
    /** Header for everything that does not start with a letter A to Z: digits, symbols, empty names. */
    const val OTHER = "#"

    /**
     * Leading articles Navidrome ignores when it sorts by name (its default `IgnoredArticles`).
     * The server's order and the headers must agree, or a "The Game" among the G's gets a stray "T" header.
     */
    val IGNORED_ARTICLES = listOf("The", "El", "La", "Los", "Las", "Le", "Les", "Os", "As", "O", "A")

    @JvmStatic
    fun of(name: String?): String {
        val first = name?.trim()?.firstOrNull() ?: return OTHER
        // "É" is the letter E plus a combining accent: decompose, then the first character is the base letter
        val letter = Normalizer.normalize(first.toString(), Normalizer.Form.NFD)
            .uppercase(Locale.ROOT)
            .firstOrNull()
            ?: return OTHER
        return if (letter in 'A'..'Z') letter.toString() else OTHER
    }

    /**
     * The name without one leading ignored article. The article only counts when a space and more
     * text follow it: "The Game" becomes "Game", while "The", "A" and "Theatre" are left alone.
     */
    @JvmStatic
    fun withoutLeadingArticle(name: String?): String {
        val trimmed = name?.trim() ?: return ""
        for (article in IGNORED_ARTICLES) {
            if (trimmed.length > article.length + 1 &&
                trimmed.startsWith(article, ignoreCase = true) &&
                trimmed[article.length] == ' '
            ) {
                val rest = trimmed.substring(article.length + 1).trim()
                if (rest.isNotEmpty()) return rest
            }
        }
        return trimmed
    }

    /**
     * The header for a name the server sorts ignoring articles: the server's sort name when it
     * has one, else the name with its leading article removed.
     */
    @JvmStatic
    fun ofSortable(name: String?, sortName: String?): String =
        of(if (sortName.isNullOrBlank()) withoutLeadingArticle(name) else sortName)
}
