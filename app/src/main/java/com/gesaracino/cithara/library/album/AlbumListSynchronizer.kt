package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.core.network.FailureCause;
import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import android.util.Log
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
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
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Date

/**
 * Synchronises one album list (`getAlbumList2` with type `newest`, `recent` or `frequent`, as the
 * server ranks it, or the [NEW_RELEASES] of the year, [LIST_SIZE] entries each) into the library
 * cache, as a snapshot per (server, type, music folder). It feeds the Home sections.
 *
 * The new releases are this year's albums (`byYear`, the current year to the current year, up to
 * [YEAR_REQUEST_SIZE]), sorted by `created`, newest first, with the first [LIST_SIZE] kept. Their
 * key holds the year ([listKey]), so a new year starts a list of its own and the last year's rows
 * are left as they are (a folder's old list is left the same way).
 *
 * Safety rules:
 * - One request per sync. The albums, the new list entries, the removal of the entries of older
 *   generations and the `markSuccess` bookkeeping are written in **one** transaction, so a reader
 *   sees the old snapshot or the new one, never a mix.
 * - An answer with an album without an id removes nothing: the albums it names come first, then the
 *   saved ones it does not name, up to [LIST_SIZE] entries.
 * - A failed request records the failure and keeps every row (the last snapshot stays visible).
 * - Albums are never swept here. The catalogue sync owns the orphan sweep, and it keeps every
 *   album that any list entry references (see `LibraryAlbumDao.deleteOrphanAlbums`).
 * - The server-exists check is outside the transaction (Room forbids blocking DAO calls inside a
 *   suspending one). A server deleted after it is cleaned up by the purge, which cancels and
 *   joins this job first.
 *
 * Runs single-flight per `(server, ALBUM_LIST, "<type>|<folder scope>")` through [coordinator].
 * Logs contain codes, counts and durations only.
 */
class AlbumListSynchronizer(
    private val albumDao: LibraryAlbumDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val folderIdFor: (serverId: String) -> String? = { Preferences.getActiveMusicFolderId(it) },
    private val currentYear: () -> Int = { Calendar.getInstance().get(Calendar.YEAR) },
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val userItemStateDao: UserItemStateDao? = null,
) {
    /**
     * Brings the list [type] of [serverId] up to date for the currently selected music folder.
     * Unless [force], the sync is skipped while the snapshot is fresh (1 h), or inside the failure
     * cool-down. Never throws except for the caller's own cancellation.
     */
    suspend fun sync(serverId: String, type: String, force: Boolean): SyncOutcome {
        return sync(serverId, type, folderIdFor(serverId), force)
    }

    suspend fun sync(serverId: String, type: String, folderId: String?, force: Boolean): SyncOutcome {
        if (type !in TYPES) return skipped("unsupported-type")
        val year = yearFor(type)
        val key = SyncKey(serverId, SyncResource.ALBUM_LIST, listKey(type, SyncScopes.folder(folderId), year))
        return coordinator.run(key, force) { runPass(key, type, folderId, year, force) }
    }

    /** The year the list [type] is of now: the current year for [NEW_RELEASES], else null. */
    fun yearFor(type: String): Int? = if (type == NEW_RELEASES) currentYear() else null

    /**
     * Both the `library_sync_state.scope` and the `library_album_list_entry.list_key` of the list
     * [type] for a folder [scope] as of now: [listKey] with the current year for the new releases.
     * Readers use it, so they follow the same list the sync writes.
     */
    fun listKeyFor(type: String, scope: String): String = listKey(type, scope, yearFor(type))

    private suspend fun runPass(key: SyncKey, type: String, folderId: String?, year: Int?, force: Boolean): SyncOutcome {
        val serverId = key.serverId
        val state = stateStore.get(key)
        val startedAt = clock()
        val ratingVersion = RatingConfirmationVersion.current(serverId) // before any request: see recordServerRatings

        if (!force) {
            if (!policy.shouldAttempt(state, startedAt, false)) return skipped("cooldown")
            if (policy.freshness(state, startedAt) == Freshness.FRESH) return skipped("fresh")
        }

        val remote = remoteFactory.forServer(serverId) ?: return skipped("no-server")
        val generation = stateStore.beginAttempt(key)

        var whole = true
        val page = when (val result = fetchList(remote, type, year, folderId) { whole = it }) {
            is RemoteResult.Failure -> return fail(key, result.error, result.noAnswer)
            is RemoteResult.Success -> result.value
        }

        val now = clock()
        val albums = ArrayList<LibraryAlbumEntity>(page.size)
        val entries = ArrayList<LibraryAlbumListEntryEntity>(page.size)
        val seen = HashSet<String>()
        for (album in page) {
            val id = album.id?.takeUnless { it.isBlank() } ?: continue
            if (!seen.add(id)) continue // the entry key is (server, list, album): keep the first position
            albums += album.toEntity(serverId, now)
            entries += LibraryAlbumListEntryEntity(serverId, key.scope, id, entries.size, generation)
        }

        if (!whole) {
            val saved = albumDao.observeList(serverId, key.scope).first().map { it.id }
            saved.filterNot(seen::contains).take((LIST_SIZE - entries.size).coerceAtLeast(0)).forEach { id ->
                entries += LibraryAlbumListEntryEntity(serverId, key.scope, id, entries.size, generation)
            }
        }

        if (!serverExists(serverId)) return skipped("server-gone")
        tx.run {
            albumDao.upsertPageKeepingStars(serverId, albums, entries)
            userItemStateDao?.recordServerRatings(serverId, RatingItemType.ALBUM.name, page.mapNotNull { a -> a.id?.takeUnless { it.isBlank() }?.let { it to a.userRating } }, ratingVersion)
            albumDao.deleteEntriesOlderThan(serverId, key.scope, generation)
            stateStore.markSuccess(key, fullPass = true, changeToken = null)
        }
        Log.d(TAG, "album list synced: type=$type albums=${entries.size} ms=${clock() - startedAt}")
        return SyncOutcome.Success
    }

    private suspend fun serverExists(serverId: String): Boolean =
        withContext(dispatchers.io) { serverDao.getById(serverId) != null }

    private suspend fun fail(key: SyncKey, error: RemoteError, noAnswer: FailureCause?): SyncOutcome {
        stateStore.markFailure(key, error)
        Log.d(TAG, "album list sync failed: ${error.code}")
        return SyncOutcome.Failed(error, noAnswer)
    }

    private fun skipped(reason: String): SyncOutcome {
        Log.d(TAG, "album list sync skipped: $reason")
        return SyncOutcome.Skipped(reason)
    }

    companion object {
        private const val TAG = "AlbumListSync"

        /** Albums in a list: what the Home sections show. */
        const val LIST_SIZE = 20

        /** The list of this year's albums, newest first: Home's New releases. It is not a `getAlbumList2` type. */
        const val NEW_RELEASES = "newReleases"

        /** Albums asked of the server for [NEW_RELEASES], of which the newest [LIST_SIZE] are kept. */
        const val YEAR_REQUEST_SIZE = 500

        /** The lists that are cached: three `getAlbumList2` types, and [NEW_RELEASES]. */
        val TYPES: Set<String> = setOf("newest", "recent", "frequent", NEW_RELEASES)

        /**
         * Both the `library_sync_state.scope` and the `library_album_list_entry.list_key` of the
         * list [type] for a folder [scope] (see [SyncScopes.folder]): `<type>|<scope>`, and for
         * [NEW_RELEASES] `newReleases|<year>|<scope>` ([year] is required for it, and ignored
         * for the other lists).
         */
        fun listKey(type: String, scope: String, year: Int? = null): String =
            if (type == NEW_RELEASES) "$type|${requireNotNull(year) { "the new releases need a year" }}|$scope" else "$type|$scope"

        /**
         * Asks the server for the list [type] (for [NEW_RELEASES] this year's albums, [year], sorted
         * and cut by [newestOfYear]) of the music folder [folderId]. Nothing is saved here. [onAnswer] hears
         * whether every album the server listed had an id.
         */
        suspend fun fetchList(
            remote: LibraryRemoteDataSource,
            type: String,
            year: Int?,
            folderId: String?,
            onAnswer: (whole: Boolean) -> Unit = {},
        ): RemoteResult<List<AlbumID3>> {
            if (type != NEW_RELEASES) {
                return remote.getAlbumListPage(type, LIST_SIZE, 0, folderId)
                    .also { if (it is RemoteResult.Success) onAnswer(allHaveAnId(it.value)) }
            }

            val thisYear = requireNotNull(year) { "the new releases need a year" }
            return when (val result = remote.getAlbumListByYear(thisYear, thisYear, YEAR_REQUEST_SIZE, folderId)) {
                is RemoteResult.Success -> {
                    onAnswer(allHaveAnId(result.value))
                    RemoteResult.Success(newestOfYear(result.value))
                }
                is RemoteResult.Failure -> result
            }
        }

        private fun allHaveAnId(albums: List<AlbumID3>) = LibraryRemoteDataSource.allHaveAnId(albums) { it.id }

        /**
         * The new releases of a `byYear` answer: the albums with an id, once each, sorted by `created`
         * with the newest first (an album with no date last), and the first [LIST_SIZE] kept.
         */
        fun newestOfYear(albums: List<AlbumID3>): List<AlbumID3> {
            val byCreated = nullsFirst(naturalOrder<Date>())
            return albums
                .filter { !it.id.isNullOrBlank() }
                .distinctBy { it.id }
                .sortedWith { a, b -> byCreated.compare(b.created, a.created) }
                .take(LIST_SIZE)
        }
    }
}
