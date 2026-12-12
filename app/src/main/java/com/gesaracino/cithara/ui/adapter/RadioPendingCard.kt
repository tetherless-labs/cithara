package com.gesaracino.cithara.ui.adapter

/**
 * Which card, if any, a radio station row shows for its pending state. Both cards offer Discard: a conflict
 * keeps the saved edit for review, a refused change (edit, add or delete) was not accepted by the server.
 * Every other state shows its subtitle only.
 */
enum class RadioPendingCard {
    CONFLICT,
    REFUSED;

    companion object {
        @JvmStatic
        fun of(pendingState: String?): RadioPendingCard? = when (pendingState) {
            "conflict" -> CONFLICT
            "refused", "delete:refused" -> REFUSED
            else -> null
        }
    }
}
