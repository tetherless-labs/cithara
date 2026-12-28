package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import android.util.Log
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.userstate.UserItemStateDao
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Synchronises the album catalogue (`getAlbumList2`, `alphabeticalByName`) of one server into the
 * library cache.
 *
 * Safety rules:
 * - Rows are only deleted after **every** page of the pass was written, by the generation sweep.
 *   A failed or interrupted pass never deletes anything (AC-5, AC-6).
 * - Each page is written in its own transaction, right after a check that the server row still
 *   exists. The check is outside the transaction (Room forbids blocking DAO calls inside a
 *   suspending one), so a server deleted in between is cleaned up by the purge, which cancels
 *   and joins this job first.
 * - The sweep and the `markSuccess` bookkeeping share one transaction.
 * - Scan status is an optimisation: a failing `getScanStatus` never blocks a sync (D-9), except
 *   for a failure that asks for a sign-in ([RemoteError.signInRequired]), which ends the sync. Any other failure, error 50
 *   included, means "no change token".
 * - A scan seen around the pass prevents the sweep: with a change token, one that runs after the
 *   pages or moved the token; without one, one that was running at the start.
 * - Only an empty page ends the pass, and the next page starts after the entries received (see
 *   [AlbumPages]). An empty first page of a complete pass therefore sweeps the whole catalogue, as
 *   it does for a truly empty library. An answer without a usable list is not an empty page: the
 *   data source reports it as a failure, and nothing is swept.
 * - After an album without an id, on any page, the pass sweeps nothing. Its success is recorded as usual.
 * - A page with nothing new fails the pass. Pages that overlap are written, but nothing is swept
 *   and no success is recorded.
 *
 * Runs single-flight per (server, [SyncResource.ALBUM_CATALOGUE], folder scope) through
 * [coordinator]. Logs contain codes, counts and durations only.
 *
 * @param pageSize albums asked for per page; a server may return fewer
 */
class AlbumCatalogueSynchronizer(
    private val albumDao: LibraryAlbumDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val folderIdFor: (serverId: String) -> String? = { Preferences.getActiveMusicFolderId(it) },
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pageSize: Int = 500,
    private val userItemStateDao: UserItemStateDao? = null,
) {
    /**
     * Brings the catalogue of [serverId] up to date for the currently selected music folder.
     * Unless [force], the sync is skipped while the data is fresh, or inside the failure cooldown.
     * Never throws except for the caller's own cancellation.
     */
    suspend fun sync(serverId: String, force: Boolean): SyncOutcome {
        return sync(serverId, folderIdFor(serverId), force)
    }

    suspend fun sync(serverId: String, folderId: String?, force: Boolean): SyncOutcome {
        val scope = SyncScopes.folder(folderId)
        val key = SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, scope)
        val outcome = coordinator.run(key, force) { runPass(key, folderId, force) }
        return if (outcome == SyncOutcome.Skipped("change-token")) SyncOutcome.Success else outcome
    }

    private suspend fun runPass(key: SyncKey, folderId: String?, force: Boolean): SyncOutcome {
        val serverId = key.serverId
        val listKey = listKey(key.scope)
        val state = stateStore.get(key)
        val startedAt = clock()
        val ratingVersion = RatingConfirmationVersion.current(serverId) // before any request: see recordServerRatings

        if (!force) {
            if (!policy.shouldAttempt(state, startedAt, false)) return skipped("cooldown")
            if (policy.freshness(state, startedAt) == Freshness.FRESH) return skipped("fresh")
        }

        val remote = remoteFactory.forServer(serverId) ?: return skipped("no-server")

        // Step 4: change token. A failing scan status never blocks the sync, except for AUTH.
        var scanning = false
        val token: String? = when (val scan = remote.getScanStatus()) {
            is RemoteResult.Failure -> {
                if (scan.error.signInRequired) {
                    // Record the attempt too, or last_attempt_at stays null and the failure
                    // cool-down never throttles a server with bad credentials.
                    stateStore.beginAttempt(key)
                    return fail(key, scan.error)
                }
                null
            }
            is RemoteResult.Success -> {
                scanning = scan.value.isScanning
                scan.value.lastScan
            }
        }

        // Step 5: nothing changed on the server since the last full pass.
        if (!force && !scanning && policy.canSkipWithChangeToken(state, token, startedAt)) {
            tx.run { stateStore.markSuccess(key, fullPass = false, changeToken = state?.changeToken) }
            Log.d(TAG, "catalogue unchanged (change token), full pass skipped")
            return SyncOutcome.Skipped("change-token")
        }

        // Step 6: page loop. Rows are only added and updated here.
        val generation = stateStore.beginAttempt(key)
        val pages = AlbumPages()
        var whole = true
        var requests = 0
        while (true) {
            val offset = pages.offset
            val page = when (val result = remote.getAlbumListPage(ORDER, pageSize, offset, folderId)) {
                is RemoteResult.Failure -> return fail(key, result.error, result.noAnswer)
                is RemoteResult.Success -> result.value
            }
            requests++
            if (page.isEmpty()) break
            pages.accept(page) ?: return fail(key, RemoteError.Malformed) // no progress
            if (!LibraryRemoteDataSource.allHaveAnId(page) { it.id }) whole = false
            val now = clock()
            val albums = ArrayList<LibraryAlbumEntity>(page.size)
            val entries = ArrayList<LibraryAlbumListEntryEntity>(page.size)
            page.forEachIndexed { index, album ->
                val id = album.id?.takeUnless { it.isBlank() } ?: return@forEachIndexed
                albums += album.toEntity(serverId, now)
                entries += LibraryAlbumListEntryEntity(serverId, listKey, id, offset + index, generation)
            }
            // The server check cannot run inside the transaction: Room rejects blocking DAO calls
            // (ServerDao is a Java DAO) from within a suspending transaction. A server deleted after
            // this check is harmless, because the purge cancels and joins this job before it deletes.
            if (!serverExists(serverId)) return skipped("server-gone")
            tx.run {
                albumDao.upsertPageKeepingStars(serverId, albums, entries)
                // ratingVersion precedes every request of the pass, so a rating confirmed meanwhile is kept.
                userItemStateDao?.recordServerRatings(serverId, RatingItemType.ALBUM.name, page.mapNotNull { a -> a.id?.takeUnless { it.isBlank() }?.let { it to a.userRating } }, ratingVersion)
            }
            currentCoroutineContext().ensureActive()
        }

        // Step 7: scan guard. A scan that started or finished during the pass may have shown us
        // a mix of old and new data, so do not sweep. The unit stays STALE and is retried.
        if (token != null) {
            when (val after = remote.getScanStatus()) {
                is RemoteResult.Failure -> if (after.error.signInRequired) return fail(key, after.error)
                is RemoteResult.Success ->
                    if (after.value.isScanning || after.value.lastScan != token) return skipped("scan-in-progress")
            }
        } else if (scanning) {
            return skipped("scan-in-progress") // a first scan: no token yet, and the list may still be filling
        }
        // A list that changed while it was read may have left an album out: keep what is saved.
        if (pages.overlapped) return skipped("changed-while-reading")

        // Step 8: sweep and bookkeeping together.
        if (!serverExists(serverId)) return skipped("server-gone")
        tx.run {
            // An album without an id may be a saved one: then nothing is removed.
            if (whole) {
                albumDao.deleteEntriesOlderThan(serverId, listKey, generation)
                albumDao.deleteOrphanAlbums(serverId)
            }
            stateStore.markSuccess(key, fullPass = true, changeToken = token)
        }
        Log.d(TAG, "catalogue synced: pages=$requests albums=${pages.offset} ms=${clock() - startedAt}")
        return SyncOutcome.Success
    }

    private suspend fun serverExists(serverId: String): Boolean =
        withContext(dispatchers.io) { serverDao.getById(serverId) != null }

    private suspend fun fail(key: SyncKey, error: RemoteError, noAnswer: FailureCause? = null): SyncOutcome {
        stateStore.markFailure(key, error)
        Log.d(TAG, "catalogue sync failed: ${error.code}")
        return SyncOutcome.Failed(error, noAnswer)
    }

    private fun skipped(reason: String): SyncOutcome {
        Log.d(TAG, "catalogue sync skipped: $reason")
        return SyncOutcome.Skipped(reason)
    }

    companion object {
        private const val TAG = "AlbumCatalogueSync"
        private const val ORDER = "alphabeticalByName"

        /** The `library_album_list_entry.list_key` of the catalogue for a folder [scope]. */
        fun listKey(scope: String): String = "catalogue|$scope"
    }
}
