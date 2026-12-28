package com.gesaracino.cithara.library.starred

import com.gesaracino.cithara.core.network.FailureCause;
import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import android.util.Log
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.library.favorites.itemKey
import com.gesaracino.cithara.library.favorites.FavoriteMutationVersion
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.userstate.UserItemStateDao
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.artist.toEntity
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.util.FavoriteRegistry
import kotlinx.coroutines.withContext

/**
 * Synchronises the starred albums, artists and songs of one server (`getStarred2`) into the starred
 * columns of the library tables (D-1, D-2).
 *
 * One request is one complete pass, applied in **one** transaction:
 * 1. clear `starred` in the three tables for the server
 * 2. upsert the starred albums, artists and songs of the response
 * 3. re-apply the newest pending outbox row per item (a change that is queued but not sent yet
 *    wins over the server's answer): a queued star sets `starred` to the row's timestamp, a queued
 *    unstar clears it. Only rows that exist are touched, nothing is created for an item the server
 *    did not send.
 * 4. `markSuccess`
 *
 * A list with an item without an id is not whole: it removes no star and takes no heart on screen away, its
 * items are added and updated, the other lists are applied as usual, and so is the success.
 *
 * A failed request records the attempt and the error and changes nothing else. A server answer
 * without `album`, `artist` or `song` keys (nothing starred) is a valid, complete pass.
 *
 * The server existence check runs on the IO dispatcher. Pending rows are read on the Room
 * transaction thread alongside the cache update, so an enqueue cannot be overwritten by a
 * stale pending snapshot. The purge cancels and joins this job before deleting server data.
 *
 * Runs single-flight per (server, [SyncResource.STARRED], `all`) through [coordinator]. Logs
 * contain codes, counts and durations only.
 */
class StarredSynchronizer(
    private val albumDao: LibraryAlbumDao,
    private val artistDao: LibraryArtistDao,
    private val songDao: LibrarySongDao,
    private val favoriteDao: FavoriteDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val currentServer: () -> String? = { null },
    private val changes: ServerChangeCounter? = null,
    private val userItemStateDao: UserItemStateDao? = null,
) {
    /**
     * Brings the starred data of [serverId] up to date. Unless [force], the sync is skipped while
     * the data is fresh or inside the failure cool-down. Never throws except for the caller's own
     * cancellation.
     */
    suspend fun sync(serverId: String, force: Boolean): SyncOutcome {
        val key = key(serverId)
        return coordinator.run(key, force) { runPass(key, force) }
    }

    private suspend fun runPass(key: SyncKey, force: Boolean): SyncOutcome {
        val serverId = key.serverId
        val state = stateStore.get(key)
        val startedAt = clock()
        val ratingVersion = RatingConfirmationVersion.current(serverId) // before any request: see recordServerRatings

        if (!force) {
            if (!policy.shouldAttempt(state, startedAt, false)) return skipped("cooldown")
            if (policy.freshness(state, startedAt) == Freshness.FRESH) return skipped("fresh")
        }

        val epoch = changes?.current(serverId)
        val favoriteVersion = FavoriteMutationVersion.current(serverId)
        val registrySnapshot = FavoriteRegistry.snapshot()
        val remote = remoteFactory.forServer(serverId) ?: return skipped("no-server")

        val starred = when (val result = remote.getStarred2()) {
            is RemoteResult.Failure -> {
                // Record the attempt too, or last_attempt_at stays null and the failure cooldown
                // never throttles a server that keeps failing (markFailure does not set it).
                stateStore.beginAttempt(key)
                return fail(key, result.error, result.noAnswer)
            }
            is RemoteResult.Success -> result.value
        }
        stateStore.beginAttempt(key)

        val now = clock()
        val albums = starred.albums.orEmpty()
            .filter { !it.id.isNullOrBlank() }
            .distinctBy { it.id }
            .map { it.toEntity(serverId, now) }
        val artists = starred.artists.orEmpty()
            .filter { !it.id.isNullOrBlank() }
            .distinctBy { it.id }
            .map { it.toEntity(serverId, now) }
        val songs = starred.songs.orEmpty()
            .filter { child -> !(child.id as String?).isNullOrBlank() }
            .distinctBy { it.id }
            .map { it.toSongEntity(serverId, it.albumId, now) }

        val albumsWhole = LibraryRemoteDataSource.allHaveAnId(starred.albums) { it.id }
        val artistsWhole = LibraryRemoteDataSource.allHaveAnId(starred.artists) { it.id }
        val songsWhole = LibraryRemoteDataSource.allHaveAnId(starred.songs) { it.id as String? }

        if (!serverExists(serverId)) return skipped("server-gone")
        var pendingCount = 0
        val committed = tx.run {
            if (FavoriteMutationVersion.current(serverId) != favoriteVersion) return@run false
            // Read the pending decisions in the same transaction as the projection. An enqueue
            // committed during a network refresh must not be overwritten by its stale snapshot.
            val newest = newestPerItem(favoriteDao.getPendingForServer(serverId))
            pendingCount = newest.size
            if (albumsWhole) albumDao.clearStarred(serverId)
            if (artistsWhole) artistDao.clearStarred(serverId)
            if (songsWhole) songDao.clearStarred(serverId)
            if (albums.isNotEmpty()) albumDao.upsertAlbums(albums)
            if (artists.isNotEmpty()) artistDao.upsertArtists(artists)
            if (songs.isNotEmpty()) songDao.upsertSongs(songs)
            userItemStateDao?.let { dao ->
                dao.recordServerRatings(serverId, RatingItemType.ALBUM.name, starred.albums.orEmpty().mapNotNull { a -> a.id?.takeUnless { it.isBlank() }?.let { it to a.userRating } }, ratingVersion)
                dao.recordServerRatings(serverId, RatingItemType.SONG.name, starred.songs.orEmpty().mapNotNull { s -> (s.id as String?)?.takeUnless { it.isBlank() }?.let { it to s.userRating } }, ratingVersion)
            }
            for (row in newest) {
                val starredAt = if (row.toStar) row.timestamp else null
                val song = row.songId
                val album = row.albumId
                val artist = row.artistId
                when {
                    song != null -> songDao.setStarred(serverId, song, starredAt)
                    album != null -> albumDao.setStarred(serverId, album, starredAt)
                    artist != null -> artistDao.setStarred(serverId, artist, starredAt)
                }
            }
            stateStore.markSuccess(key, fullPass = true, changeToken = null)
            true
        }
        if (!committed) return skipped("favorite-changed")
        // Hearts follow the lists that are whole: an item missing from another one may still be starred.
        if (epoch != null) changes?.deliverIfCurrent(serverId, epoch) {
            if (currentServer() == serverId && FavoriteMutationVersion.current(serverId) == favoriteVersion) {
                FavoriteRegistry.reconcile(registrySnapshot,
                    songs.map { it.id }.toSet().takeIf { songsWhole },
                    albums.map { it.id }.toSet().takeIf { albumsWhole },
                    artists.map { it.id }.toSet().takeIf { artistsWhole })
            }
        }
        Log.d(
            TAG,
            "starred synced: albums=${albums.size} artists=${artists.size} songs=${songs.size} " +
                "pending=$pendingCount ms=${clock() - startedAt}",
        )
        return SyncOutcome.Success
    }

    /**
     * The newest row of each item (items are told apart by [Favorite.toString], as in
     * `FavoriteOutboxProcessor`). Ties go to the row that comes first.
     */
    private fun newestPerItem(rows: List<Favorite>): List<Favorite> {
        val newest = LinkedHashMap<String, Favorite>()
        for (row in rows) {
            val itemKey = row.itemKey()
            val current = newest[itemKey]
            if (current == null || row.timestamp > current.timestamp) newest[itemKey] = row
        }
        return newest.values.sortedBy { it.timestamp }
    }

    private suspend fun serverExists(serverId: String): Boolean =
        withContext(dispatchers.io) { serverDao.getById(serverId) != null }

    private suspend fun fail(key: SyncKey, error: RemoteError, noAnswer: FailureCause? = null): SyncOutcome {
        stateStore.markFailure(key, error)
        Log.d(TAG, "starred sync failed: ${error.code}")
        return SyncOutcome.Failed(error, noAnswer)
    }

    private fun skipped(reason: String): SyncOutcome {
        Log.d(TAG, "starred sync skipped: $reason")
        return SyncOutcome.Skipped(reason)
    }

    companion object {
        private const val TAG = "StarredSync"

        /** The single-flight and freshness key of [serverId]. */
        fun key(serverId: String): SyncKey = SyncKey(serverId, SyncResource.STARRED, SyncScopes.ALL)
    }
}
