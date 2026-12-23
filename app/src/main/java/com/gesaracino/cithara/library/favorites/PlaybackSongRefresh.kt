package com.gesaracino.cithara.library.favorites

import androidx.annotation.OptIn
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.util.UnstableApi
import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.awaitResponse
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.function.BooleanSupplier
import kotlin.coroutines.cancellation.CancellationException

/** A playback getSong read, captured for the active server and reconciled with saved favorites. */
@OptIn(UnstableApi::class)
object PlaybackSongRefresh {
    private val requests = ConcurrentHashMap<String, Long>()
    private val sequence = AtomicLong()

    @JvmStatic fun load(id: String, stillCurrent: BooleanSupplier): LiveData<Child> {
        val result = MutableLiveData<Child>()
        val server = ActiveServer.current() ?: return result
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        val key = "$server:$id"
        val request = sequence.incrementAndGet()
        requests[key] = request
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            try {
                val db = LibraryGraph.database
                val ratingVersion = RatingConfirmationVersion.current(server)
                val state = db.librarySyncStateDao().get(server, "STARRED", "all")
                val version = FavoriteMutationVersion.current(server)
                val client = LibraryGraph.remoteFactory.clientForServer(server) ?: return@launch
                val response = client.browsingClient.getSongForPlayback(id).awaitResponse()
                val song = freshSongAnswer(response, id) ?: return@launch
                var applied = false
                val committed = changes.commitIfCurrentSuspending(server, epoch) {
                    db.withTransaction {
                        applied = savePlaybackSong(db, server, id, song, ratingVersion) {
                            val latest = db.librarySyncStateDao().get(server, "STARRED", "all")
                            val newestRequest = requests[key] == request
                            ActiveServer.current() == server && stillCurrent.asBoolean && newestRequest &&
                                mayApplyPlaybackSong(version, FavoriteMutationVersion.current(server), state?.lastSuccessAt, latest?.lastSuccessAt)
                        }
                    }
                }
                if (!committed || !applied) return@launch
                withContext(DefaultDispatcherProvider.main) {
                    changes.deliverIfCurrent(server, epoch) {
                        if (ActiveServer.current() == server && stillCurrent.asBoolean && requests[key] == request) result.value = song
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Saved playback data stays visible on failure; no exception text contains server data.
            } finally {
                requests.remove(key, request)
            }
        }
        return result
    }

    /**
     * One fresh `getSong` for the active server that records only the song's rating (the Rate dialog asks for
     * it when it opens online). It does not touch `starred`, posts nothing, and shares nothing with [load]:
     * the player's own refresh is not superseded. The dialog shows the result through the rating stream.
     */
    @JvmStatic fun refreshRating(id: String) {
        val server = ActiveServer.current() ?: return
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            try {
                val db = LibraryGraph.database
                val ratingVersion = RatingConfirmationVersion.current(server)
                val client = LibraryGraph.remoteFactory.clientForServer(server) ?: return@launch
                val response = client.browsingClient.getSongForPlayback(id).awaitResponse()
                val song = freshSongAnswer(response, id) ?: return@launch
                changes.commitIfCurrentSuspending(server, epoch) {
                    db.withTransaction { saveSongRating(db, server, id, song, ratingVersion) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The saved rating stays visible on failure.
            }
        }
    }
}

/** The song of a `getSong` answer when it is classified Ok, came from the network, not the HTTP cache, and is [id]. */
internal fun freshSongAnswer(response: retrofit2.Response<com.gesaracino.cithara.subsonic.base.ApiResponse>, id: String): Child? {
    if (ApiOutcomeClassifier().classify(response) !is ApiOutcome.Ok || response.raw().networkResponse == null || response.raw().cacheResponse != null) return null
    return response.body()?.subsonicResponse?.song?.takeIf { it.id == id }
}

/** Records the song's rating from a fresh answer, guarded by [ratingVersion]; call inside the caller's transaction. */
@OptIn(UnstableApi::class)
internal suspend fun saveSongRating(db: AppDatabase, server: String, id: String, song: Child, ratingVersion: Long) {
    db.userItemStateDao().recordServerRatings(server, RatingItemType.SONG.name, listOf(id to song.userRating), ratingVersion)
}

/**
 * The write of a playback `getSong` answer, called inside the caller's transaction. The server's rating is
 * recorded first, whenever the caller got this far (answer fresh, server epoch current), even when
 * [mayApplyFavorite] then blocks the starred write. Returns whether the starred write was applied.
 */
@OptIn(UnstableApi::class)
internal suspend fun savePlaybackSong(
    db: AppDatabase,
    server: String,
    id: String,
    song: Child,
    ratingVersion: Long,
    mayApplyFavorite: suspend () -> Boolean,
): Boolean {
    saveSongRating(db, server, id, song, ratingVersion)
    if (!mayApplyFavorite()) return false
    val pending = db.favoriteDao().getPendingForServer(server).lastOrNull { it.songId == id }
    val starred = pending?.let { if (it.toStar) it.timestamp else null } ?: if (pending == null) song.starred?.time else null
    val saved = db.librarySongDao().getSong(server, id)
    if (saved == null) db.librarySongDao().upsertSongs(listOf(song.toSongEntity(server, song.albumId, System.currentTimeMillis()).copy(starred = starred)))
    else db.librarySongDao().setStarred(server, id, starred)
    return true
}

internal fun mayApplyPlaybackSong(beforeVersion: Long, afterVersion: Long, beforeStarred: Long?, afterStarred: Long?): Boolean =
    beforeVersion == afterVersion && beforeStarred == afterStarred
