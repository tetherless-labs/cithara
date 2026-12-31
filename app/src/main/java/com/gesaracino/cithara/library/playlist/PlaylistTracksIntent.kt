package com.gesaracino.cithara.library.playlist

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.models.Child

/** Ordered occurrences, including duplicates. A null base is explicitly unknown, never an empty list. */
@Keep
data class PlaylistTracksIntent(
    val playlistId: String,
    val action: String,
    val base: List<Child>?,
    val desired: List<Child>?,
    val additions: List<Child> = emptyList(),
    val removeIndex: Int? = null,
    val requestedIndices: List<Int> = emptyList(),
    val makePublic: Boolean = false,
    val allowDuplicates: Boolean = true,
    /** W when the user's choice replaced the one of the switch ([makePublic]); null in rows without a choice. */
    val namedVisibility: Boolean? = null,
    /** B of an addition with the switch; null when the phone did not know it, and in rows of earlier versions. */
    val baseVisibility: Boolean? = null,
    val consent: PlaylistConsent? = null,
    /** While the row waits for the user: the visibility shown (null: not known) and the server's policy. */
    val shownVisibility: Boolean? = null,
    val shownPolicy: String? = null,
) {
    /** W: the visibility this change of the songs names itself. */
    val named: Boolean? get() = namedVisibility ?: true.takeIf { makePublic }
}

/** Reapply a removal only when the fresh list still begins with the entire observed base. */
internal fun PlaylistTracksIntent.rebaseRemoval(current: List<Child>): PlaylistTracksIntent? {
    val original = base ?: return null
    val target = desired ?: return null
    if (current.size <= original.size || current.take(original.size).map { it.id } != original.map { it.id }) return null
    val removed = when (action) {
        "remove" -> {
            val indices = if (requestedIndices.isNotEmpty()) requestedIndices else listOfNotNull(removeIndex)
            if (indices.isEmpty() || indices.distinct().size != indices.size || indices.any { it !in original.indices } ||
                original.filterIndexed { i, _ -> i !in indices }.map { it.id } != target.map { it.id }) return null
            indices
        }
        "replace" -> {
            if (target.size >= original.size) return null
            // Earliest and latest subsequence matches must identify the same occurrences.
            val earliest = mutableListOf<Int>()
            var next = 0
            for (song in target) {
                while (next < original.size && original[next].id != song.id) next++
                if (next == original.size) return null
                earliest.add(next++)
            }
            val latest = mutableListOf<Int>()
            next = original.lastIndex
            for (song in target.asReversed()) {
                while (next >= 0 && original[next].id != song.id) next--
                if (next < 0) return null
                latest.add(next--)
            }
            if (earliest != latest.asReversed()) return null
            original.indices.filter { it !in earliest }
        }
        else -> return null
    }
    return copy(action = "remove", base = current.toList(), desired = current.filterIndexed { i, _ -> i !in removed },
        removeIndex = null, requestedIndices = removed)
}
