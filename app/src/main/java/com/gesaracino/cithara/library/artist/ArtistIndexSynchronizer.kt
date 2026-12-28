package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.core.network.FailureCause
import android.util.Log
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.library.remote.ArtistIndex
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.withContext

/**
 * Synchronises the artist index (`getArtists`) of one server into the library cache (D-5).
 *
 * The index is a single request, so every successful response is a complete pass: the upsert,
 * the generation sweep, the orphan sweep and the `markSuccess` bookkeeping share **one**
 * transaction. A failed request writes nothing and deletes nothing (AC-5, AC-6).
 *
 * An index that is not [com.gesaracino.cithara.library.remote.ArtistIndex.whole] sweeps nothing: its artists
 * are added and updated. Its success is recorded as usual.
 *
 * The server check runs right before the transaction, never inside it (Room forbids blocking DAO
 * calls such as `ServerDao.getById` inside a suspending transaction). A server deleted after the
 * check is harmless: the purge cancels and joins this job before it deletes.
 *
 * An index the app only inferred to be empty ([com.gesaracino.cithara.library.remote.ArtistIndex.emptinessInferred])
 * clears the saved artists of the folder only if the server entry has not been edited or removed
 * since the pass began: that transaction runs inside the server's change fence ([changes]), and
 * outside it nothing is written.
 *
 * The server's `lastModified` is the change token. When it equals the stored token and a recent
 * full pass exists, the artist tables are not touched at all.
 *
 * If the server sends the same artist id twice, the **first** occurrence is kept, so positions
 * stay contiguous (0 until n-1) and deterministic.
 *
 * Runs single-flight per (server, [SyncResource.ARTIST_INDEX], folder scope) through
 * [coordinator]. Logs contain codes, counts and durations only.
 */
class ArtistIndexSynchronizer(
    private val artistDao: LibraryArtistDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val changes: ServerChangeCounter,
    private val folderIdFor: (serverId: String) -> String? = { Preferences.getActiveMusicFolderId(it) },
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Brings the artist index of [serverId] up to date for the currently selected music folder.
     * Unless [force], the sync is skipped while the data is fresh, inside the failure cooldown,
     * or when the server's change token did not move. Never throws except for the caller's own
     * cancellation.
     */
    suspend fun sync(serverId: String, force: Boolean): SyncOutcome {
        return sync(serverId, folderIdFor(serverId), force)
    }

    suspend fun sync(serverId: String, folderId: String?, force: Boolean): SyncOutcome {
        val scope = SyncScopes.folder(folderId)
        val key = SyncKey(serverId, SyncResource.ARTIST_INDEX, scope)
        val outcome = coordinator.run(key, force) { runPass(key, folderId, force) }
        return if (outcome == SyncOutcome.Skipped("change-token")) SyncOutcome.Success else outcome
    }

    private suspend fun runPass(key: SyncKey, folderId: String?, force: Boolean): SyncOutcome {
        val serverId = key.serverId
        val state = stateStore.get(key)
        val startedAt = clock()

        if (!force) {
            if (!policy.shouldAttempt(state, startedAt, false)) return skipped("cooldown")
            if (policy.freshness(state, startedAt) == Freshness.FRESH) return skipped("fresh")
        }

        val epoch = changes.current(serverId) // before the client exists: see commitIfCurrentSuspending below
        val remote = remoteFactory.forServer(serverId) ?: return skipped("no-server")

        val index = when (val result = remote.getArtistIndex(folderId)) {
            is RemoteResult.Failure -> {
                // Record the attempt too, or last_attempt_at stays null and the failure cooldown
                // never throttles a server that keeps failing (markFailure does not set it).
                stateStore.beginAttempt(key)
                return fail(key, result.error, result.noAnswer)
            }
            is RemoteResult.Success -> result.value
        }

        // Nothing changed on the server since the last full pass: no writes to the artist tables.
        val token = index.lastModified?.toString()
        if (!force && policy.canSkipWithChangeToken(state, token, startedAt)) {
            tx.run { stateStore.markSuccess(key, fullPass = false, changeToken = state?.changeToken) }
            Log.d(TAG, "artist index unchanged (change token), full pass skipped")
            return SyncOutcome.Skipped("change-token")
        }

        if (!index.emptinessInferred) return writeFullPass(key, index, token, startedAt)

        var outcome: SyncOutcome = SyncOutcome.Skipped("server-changed")
        if (!changes.commitIfCurrentSuspending(serverId, epoch) { outcome = writeFullPass(key, index, token, startedAt) }) {
            return skipped("server-changed")
        }
        return outcome
    }

    /** Writes a full pass: the answer's artists, the sweep of the others and the success, in one transaction. */
    private suspend fun writeFullPass(key: SyncKey, index: ArtistIndex, token: String?, startedAt: Long): SyncOutcome {
        val serverId = key.serverId
        val listKey = listKey(key.scope)
        val generation = stateStore.beginAttempt(key)
        val now = clock()
        val seen = HashSet<String>(index.artists.size * 2)
        val artists = ArrayList<LibraryArtistEntity>(index.artists.size)
        val entries = ArrayList<LibraryArtistListEntryEntity>(index.artists.size)
        for (artist in index.artists) {
            val id = artist.id ?: continue
            if (!seen.add(id)) continue // duplicate id: the first occurrence wins
            entries += LibraryArtistListEntryEntity(serverId, listKey, id, artists.size, generation)
            artists += artist.toEntity(serverId, now)
        }

        // Outside the transaction: ServerDao is a blocking Java DAO (see the class KDoc).
        if (!serverExists(serverId)) return skipped("server-gone")
        tx.run {
            artistDao.upsertPageKeepingStars(serverId, artists, entries)
            if (index.whole) {
                artistDao.deleteEntriesOlderThan(serverId, listKey, generation)
                artistDao.deleteOrphanArtists(serverId)
            }
            stateStore.markSuccess(key, fullPass = true, changeToken = token)
        }
        Log.d(TAG, "artist index synced: artists=${artists.size} ms=${clock() - startedAt}")
        return SyncOutcome.Success
    }

    private suspend fun serverExists(serverId: String): Boolean =
        withContext(dispatchers.io) { serverDao.getById(serverId) != null }

    private suspend fun fail(key: SyncKey, error: RemoteError, noAnswer: FailureCause? = null): SyncOutcome {
        stateStore.markFailure(key, error)
        Log.d(TAG, "artist index sync failed: ${error.code}")
        return SyncOutcome.Failed(error, noAnswer)
    }

    private fun skipped(reason: String): SyncOutcome {
        Log.d(TAG, "artist index sync skipped: $reason")
        return SyncOutcome.Skipped(reason)
    }

    companion object {
        private const val TAG = "ArtistIndexSync"

        /** The `library_artist_list_entry.list_key` of the artist index for a folder [scope]. */
        fun listKey(scope: String): String = "artist_index|$scope"
    }
}
