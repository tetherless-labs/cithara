package com.gesaracino.cithara.library.rating

import androidx.lifecycle.LiveData
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.flow.StateFlow

/**
 * The rating of every song the phone has a rating row for (a rating made here, pending or confirmed, or one a
 * server reported above 0), for the active server. Song rows read it so they agree with the player and the queue.
 * A song without a row is absent from the map and keeps the rating of the list it is in; a key with a null value
 * means "no rating".
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object SongRatingProjection {
    @JvmStatic fun observe(): LiveData<Map<String, Int?>> = observe(
        LibraryGraph.database, LibraryGraph.serverChangeCounter, ActiveServer.serverId, ActiveServer::current)

    internal fun observe(db: AppDatabase, changes: ServerChangeCounter, active: StateFlow<String?>,
                         current: () -> String?): LiveData<Map<String, Int?>> =
        serverScopedRatings(changes, active, current) { db.userItemStateDao().observeSongRatings(it) }
}
