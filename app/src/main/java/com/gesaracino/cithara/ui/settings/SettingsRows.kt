package com.gesaracino.cithara.ui.settings

import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen

/** How a row of the Settings list is drawn. */
enum class RowKind {
    /** The title of a section: no card. */
    HEADER,

    /** A setting, drawn as part of a rounded card with its neighbours. */
    CARD,

    /** A row with a look of its own (search bar, account, sign out): no card. */
    PLAIN,
}

/** A row that is not drawn as part of a card. */
interface PlainSettingsRow

/** Which corners of a card row are the rounded outer ones. */
class CardCorners(val roundTop: Boolean, val roundBottom: Boolean)

object SettingsGrouping {
    /**
     * Consecutive cards form one group. The first of a group has outer corners on top and the
     * last has them at the bottom; every other corner is the small inner one. Rows that are not
     * cards get no corners.
     */
    @JvmStatic
    fun corners(previous: RowKind?, current: RowKind, next: RowKind?): CardCorners? {
        if (current != RowKind.CARD) return null
        return CardCorners(roundTop = previous != RowKind.CARD, roundBottom = next != RowKind.CARD)
    }
}

object SettingsRows {
    /** How [preference] is drawn. */
    @JvmStatic
    fun kindOf(preference: Preference): RowKind = when (preference) {
        is PreferenceCategory -> RowKind.HEADER
        is PlainSettingsRow -> RowKind.PLAIN
        else -> RowKind.CARD
    }

    /**
     * The rows of a preference list, in order: the visible preferences of [screen], a category
     * followed by its rows. A nested screen is a row of its own, its settings are on its page.
     */
    @JvmStatic
    fun kinds(screen: PreferenceGroup?): List<RowKind> = buildList {
        fun add(group: PreferenceGroup) {
            for (i in 0 until group.preferenceCount) {
                val preference = group.getPreference(i)
                if (!preference.isVisible) continue
                add(kindOf(preference))
                if (preference is PreferenceGroup && preference !is PreferenceScreen) add(preference)
            }
        }
        if (screen != null) add(screen)
    }
}
