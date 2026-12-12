package com.gesaracino.cithara.util

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The cover size used to be one setting, `image_size`, for lists, pages and the player. It is now
 * three ([Preferences.IMAGE_SIZE_LIST], [Preferences.IMAGE_SIZE_PAGE], [Preferences.IMAGE_SIZE_PLAYER]).
 *
 * The old setting's default was "-1" (the original size), and the Settings screen stored that
 * default the first time it was opened, so a stored "-1" cannot be told from a choice of "High".
 * It counts as not chosen: the new settings keep their own defaults. A stored "500" or "300" can
 * only be a choice, as no default produced it, so it becomes the value of each new setting that
 * holds nothing yet. The old key is removed afterwards, so this runs once.
 */
object ImageSizeMigration {
    /** The only values of the old setting that were a choice (Medium and Low). */
    private val CHOICES = setOf("500", "300")

    val NEW_KEYS = listOf(Preferences.IMAGE_SIZE_LIST, Preferences.IMAGE_SIZE_PAGE, Preferences.IMAGE_SIZE_PLAYER)

    /** Returns the new keys that were set from the old setting. Never throws on a stored value it does not know. */
    @JvmStatic
    fun migrate(prefs: SharedPreferences): List<String> {
        if (!prefs.contains(Preferences.LEGACY_IMAGE_SIZE)) return emptyList()
        // Whatever was stored, a string or not, goes: the key is not read anywhere else.
        val old = prefs.all[Preferences.LEGACY_IMAGE_SIZE] as? String
        val copied = if (old in CHOICES) NEW_KEYS.filterNot { prefs.contains(it) } else emptyList()
        prefs.edit {
            for (key in copied) putString(key, old)
            remove(Preferences.LEGACY_IMAGE_SIZE)
        }
        return copied
    }

    /** Call at start-up, before anything reads a cover size. */
    @JvmStatic
    fun runIfNeeded(prefs: SharedPreferences) {
        migrate(prefs)
    }
}
