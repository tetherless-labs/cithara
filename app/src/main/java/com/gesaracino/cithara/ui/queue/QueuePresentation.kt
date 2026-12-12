package com.gesaracino.cithara.ui.queue

import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Constants

internal fun isQueueMusic(song: Child): Boolean =
    !song.isVideo && song.type !in setOf(Constants.MEDIA_TYPE_PODCAST, "podcastepisode",
        Constants.MEDIA_TYPE_RADIO, Constants.MEDIA_TYPE_VIDEO, Constants.MEDIA_TYPE_AUDIOBOOK)

/** Refresh metadata without undoing an unconfirmed reorder or removal. */
internal fun mergeQueueMetadata(displayed: List<Child>, fresh: List<Child>): List<Child> {
    val byId = fresh.groupBy { it.id }.mapValues { ArrayDeque(it.value) }
    return displayed.map { old -> byId[old.id]?.removeFirstOrNull() ?: old }
}
