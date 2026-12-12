package com.gesaracino.cithara.library.rating

import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.userstate.QueueRating
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import androidx.lifecycle.LiveData
import kotlinx.coroutines.flow.StateFlow

/** Ratings for the local playback queue; an absent key retains the queue's original snapshot. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object QueueRatingProjection {
    @JvmStatic fun observe(): LiveData<Map<String, Int?>> = observe(
        LibraryGraph.database, LibraryGraph.serverChangeCounter, ActiveServer.serverId, ActiveServer::current)

    internal fun observe(db: AppDatabase, changes: ServerChangeCounter, active: StateFlow<String?>,
                         current: () -> String?): LiveData<Map<String, Int?>> =
        serverScopedRatings(changes, active, current) { db.userItemStateDao().observeQueueRatings(it) }

    /** A queue id without a rating row is absent from the map and keeps the queue row's own rating. */
    internal fun project(rows: List<QueueRating>): Map<String, Int?> = rows.associate { it.id to it.rating }
}
