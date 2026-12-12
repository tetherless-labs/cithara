package com.gesaracino.cithara.util

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Puts a stored setting back to its default when it holds a value the Settings screen can no longer
 * show. Such a value can come from an older version, a backup (including one in the legacy format)
 * or a list that used to offer more choices; left alone, it makes the row's summary throw.
 *
 * It is a table: add a [Rule] to [RULES] to cover another key. The same table repairs what is
 * stored at start-up ([runIfNeeded]) and what a backup import is about to store ([importedValue]),
 * so a bad value is never written in the first place.
 */
object StoredValueRepair {
    /**
     * A string setting that may only hold one of [allowed]; anything else becomes [default]. [default]
     * is the key's `defaultValue` in global_preferences.xml and must be one of [allowed].
     */
    class Rule(
        val key: String,
        val default: String,
        val allowed: Set<String>,
        /**
         * Old spellings of an allowed value, mapped to it. A value found here is converted instead of
         * reset, so the user's choice survives (e.g. ReplayGain stored in Turkish by an old translation).
         */
        val aliases: Map<String, String> = emptyMap(),
    ) {
        /** What to store instead of [value]: itself, its alias target, or the default. */
        fun fix(value: String): String = when {
            value in allowed -> value
            else -> aliases[value] ?: default
        }
    }

    /**
     * The values `aa_tab_values` offers (a test keeps this equal to the XML array): -1 is "none",
     * then one value per entry of `aa_tab_titles`.
     */
    private val AA_TAB_VALUES: Set<String> = (-1..13).map { it.toString() }.toSet()

    private val RULES = listOf(
        Rule("androidauto_first_tab", "0", AA_TAB_VALUES),
        Rule("androidauto_second_tab", "1", AA_TAB_VALUES),
        Rule("androidauto_third_tab", "2", AA_TAB_VALUES),
        Rule("androidauto_fourth_tab", "3", AA_TAB_VALUES),
        // "5 minutes" once stored 600, which the player reads as seconds (ten minutes of buffer).
        Rule("song_preload_buffer", "60", setOf("5", "30", "60", "180", "300"), aliases = mapOf("600" to "300")),
        // The Turkish and Polish translations once stored the translated words as the values.
        Rule(
            "replay_gain_mode", "disabled", setOf("disabled", "track", "album", "auto"),
            aliases = mapOf(
                "kapalı" to "disabled", "parça" to "track", "albüm" to "album", "otomatik" to "auto",
                "wyłączony" to "disabled", "utwór" to "track",
            ),
        ),
    )

    private val BY_KEY = RULES.associateBy { it.key }

    /**
     * Repairs every stored value a rule rejects and returns the keys it changed. A key that is not
     * stored is left alone (the XML default applies); a stored value that is not a string is
     * replaced too, as the getters read a string. Writes only when something needs repair.
     */
    @JvmStatic
    fun repair(prefs: SharedPreferences): List<String> {
        val all = prefs.all
        val bad = RULES.filter { rule -> all.containsKey(rule.key) && all[rule.key].let { it !is String || it !in rule.allowed } }
        if (bad.isEmpty()) return emptyList()
        prefs.edit {
            for (rule in bad) putString(rule.key, (all[rule.key] as? String)?.let(rule::fix) ?: rule.default)
        }
        return bad.map { it.key }
    }

    /** Call at start-up, before anything reads one of these settings. */
    @JvmStatic
    fun runIfNeeded(prefs: SharedPreferences) {
        repair(prefs)
    }

    /**
     * The value to store for [key] when a backup holds [value]: [value] itself, its alias target, or
     * the key's default when the key has a rule that rejects it. Keys without a rule come back unchanged.
     */
    @JvmStatic
    fun importedValue(key: String, value: String): String {
        val rule = BY_KEY[key] ?: return value
        return rule.fix(value)
    }
}
