package com.gesaracino.cithara.library.starred

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.album.toAlbumID3
import com.gesaracino.cithara.library.album.toChild
import com.gesaracino.cithara.library.artist.toArtistID3
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ReconnectRevalidator
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Starred2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/**
 * Starred albums, artists and songs for the UI, backed by the starred columns of the Room library
 * cache (stale-while-revalidate, D-1). It is the starred twin of
 * [com.gesaracino.cithara.library.album.AlbumLibraryRepository] and follows the same rules.
 *
 * Reads come from Room first. Collecting any of the flows also launches a background revalidation
 * of the active server in [scope] (`SyncResource.STARRED`, one `getStarred2` for the three kinds);
 * [com.gesaracino.cithara.library.sync.SyncPolicy] (TTL, cool-down) and [SyncCoordinator]
 * (single-flight) make repeated triggers cheap. Errors never clear cached data.
 *
 * Without a `server` row, or with [offlineEnabled] false, the repository runs **network-only**
 * (D-14): it reads `getStarred2` from the server in memory through [sessionRemote] and persists
 * nothing. Concurrent network-only readers share one request.
 *
 * Every kind comes in three shapes:
 * - a list ([observeStarredAlbums], [observeStarredArtists], [observeStarredSongs]), newest star first
 * - a list with the outcome of its load ([StarredState], for the Home sections)
 * - a random sample of that list with the same outcome ("Sample" functions). The sample is a
 *   function of the **set of starred ids** and the seed only: it is picked again only when that set
 *   changes, not when a row is rewritten or when the sync state changes. Pass another seed to
 *   reshuffle.
 *
 * Kotlin callers use the `Flow` and `suspend` API. Java callers use the `*LiveData` bridges and
 * [refreshAsync]. The emitted lists are shared with adapters and with the flow's de-duplication: do
 * not mutate them. Logs contain codes and counts only, never URLs or credentials.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StarredRepository(
    private val albumDao: LibraryAlbumDao,
    private val artistDao: LibraryArtistDao,
    private val songDao: LibrarySongDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val coordinator: SyncCoordinator,
    private val synchronizer: StarredSynchronizer,
    private val activeServerId: StateFlow<String?> = ActiveServer.serverId,
    private val sessionRemote: () -> LibraryRemoteDataSource = {
        LibraryRemoteDataSource(SubsonicLibraryApi(App.getSubsonicClientInstance(false)))
    },
    private val offlineEnabled: Boolean = LibraryFeatureFlags.OFFLINE_STARRED,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    reconnects: StateFlow<Long> = ReconnectRevalidator.NEVER_RECONNECTS,
) {
    /**
     * Refreshes the cached flows that are collected when offline mode ends (P6-T4): a failed
     * starred key with force, otherwise TTL-aware. `LibraryGraph` passes the offline-mode
     * reconnect count as [reconnects].
     */
    private val reconnect = ReconnectRevalidator(reconnects, scope, stateStore::get, coordinator::isForcedPassRunning)

    fun onServerChanged(serverId: String) = reconnect.onServerChanged(serverId)

    suspend fun cancelServerChanges(serverId: String) = reconnect.cancelServerChanges(serverId)

    /** One kind of starred item: where its rows come from, how a row maps to the model, and where the network answer keeps it. */
    private class Kind<E : Any, T : Any>(
        val observe: (serverId: String) -> Flow<List<E>>,
        val toModel: (E) -> T,
        val idOf: (T) -> String?,
        val fromRemote: (Starred2) -> List<T>,
    )

    // D-4: list rows are mapped without extras.
    private val albums = Kind(
        observe = albumDao::observeStarred,
        toModel = { it.toAlbumID3(includeExtras = false) },
        idOf = AlbumID3::id,
        fromRemote = { it.albums.orEmpty().filter { album -> album.id != null } },
    )
    private val artists = Kind(
        observe = artistDao::observeStarred,
        toModel = { it.toArtistID3() },
        idOf = ArtistID3::id,
        fromRemote = { it.artists.orEmpty().filter { artist -> artist.id != null } },
    )
    private val songs = Kind(
        observe = songDao::observeStarred,
        toModel = { it.song.toChild(it.rating) },
        idOf = { child -> child.id },
        fromRemote = { it.songs.orEmpty() },
    )

    /** Makes the running network-only flows fetch again (see [refresh]). */
    private val networkRefresh = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    private val networkLock = Any()
    private var networkInFlight: Deferred<RemoteResult<Starred2>>? = null

    // ---------------------------------------------------------------------------------------
    // Lists
    // ---------------------------------------------------------------------------------------

    /**
     * The starred albums of the active server, newest star first. Switching the active server
     * restarts the flow, and the previous server's rows are never emitted afterwards.
     *
     * - no active server: one empty list
     * - no `server` row, or [offlineEnabled] false: network-only, an empty list when it fails
     * - otherwise Room first, then a background revalidation. Entity lists are de-duplicated
     *   before they are mapped (D-2).
     */
    fun observeStarredAlbums(): Flow<List<AlbumID3>> = items(albums)

    /** The starred artists of the active server, newest star first. See [observeStarredAlbums]. */
    fun observeStarredArtists(): Flow<List<ArtistID3>> = items(artists)

    /** The starred songs of the active server, newest star first. See [observeStarredAlbums]. */
    fun observeStarredSongs(): Flow<List<Child>> = items(songs)

    private fun <E : Any, T : Any> items(kind: Kind<E, T>): Flow<List<T>> =
        activeServerId.flatMapLatest { serverId ->
            flow {
                when {
                    serverId == null -> emit(emptyList())
                    !offlineEnabled || !serverExists(serverId) -> emitAll(networkItems(kind))
                    else -> emitAll(cachedItems(serverId, kind))
                }
            }
        }

    private fun <E : Any, T : Any> cachedItems(serverId: String, kind: Kind<E, T>): Flow<List<T>> =
        kind.observe(serverId)
            .distinctUntilChanged() // D-2
            .map { rows -> withContext(dispatchers.default) { rows.map(kind.toModel) } }
            .onStart { scope.launch { synchronizer.sync(serverId, force = false) } } // D-1
            .let { reconnect.track(StarredSynchronizer.key(serverId), it) { force -> synchronizer.sync(serverId, force) } }

    private fun <E : Any, T : Any> networkItems(kind: Kind<E, T>): Flow<List<T>> =
        networkRefresh
            .onStart { emit(Unit) }
            .mapLatest {
                Log.d(TAG, "starred: network-only mode")
                when (val result = fetchNetwork()) {
                    is RemoteResult.Success -> kind.fromRemote(result.value)
                    is RemoteResult.Failure -> emptyList()
                }
            }

    // ---------------------------------------------------------------------------------------
    // Lists with the outcome of the load (Home sections)
    // ---------------------------------------------------------------------------------------

    /**
     * [observeStarredAlbums] with the outcome of the load: the same sources, the same revalidation
     * and the same network-only mode.
     *
     * - no active server: one settled, empty state without failure
     * - cached: the list, the starred sync state and whether a sync is running (the failure of an
     *   earlier attempt says nothing while one runs). Table or state changes without a change of
     *   the result are dropped.
     * - network-only: one request per trigger (collection start, or [refresh]). When a new attempt
     *   starts, the failure of the one before is stale, so it is cleared first (the items of the
     *   last answer stay).
     */
    fun observeStarredAlbumsState(): Flow<StarredState<AlbumID3>> = state(albums)

    /** See [observeStarredAlbumsState]. */
    fun observeStarredArtistsState(): Flow<StarredState<ArtistID3>> = state(artists)

    /** See [observeStarredAlbumsState]. */
    fun observeStarredSongsState(): Flow<StarredState<Child>> = state(songs)

    private fun <E : Any, T : Any> state(kind: Kind<E, T>): Flow<StarredState<T>> =
        activeServerId.flatMapLatest { serverId ->
            flow {
                when {
                    serverId == null -> emit(StarredState(emptyList(), loadFailed = false, settled = true))
                    !offlineEnabled || !serverExists(serverId) -> emitAll(networkState(kind))
                    else -> emitAll(cachedState(serverId, kind))
                }
            }
        }

    private fun <E : Any, T : Any> cachedState(serverId: String, kind: Kind<E, T>): Flow<StarredState<T>> {
        val key = StarredSynchronizer.key(serverId)

        // Per collection, and only touched by the single collector of this flow (D-2, D-4).
        var mappedFrom: List<E>? = null
        var mapped: List<T> = emptyList()

        return combine(
            kind.observe(serverId).distinctUntilChanged(), // D-2
            stateStore.observe(key),
            coordinator.running.map { key in it }.distinctUntilChanged(),
        ) { entities, syncState, running -> Triple(entities, syncState, running) }
            .map { (entities, syncState, running) ->
                if (entities !== mappedFrom) {
                    mapped = withContext(dispatchers.default) { entities.map(kind.toModel) }
                    mappedFrom = entities
                }
                StarredState(
                    items = mapped,
                    // A persisted error from an earlier attempt says nothing while a sync is running.
                    loadFailed = syncState?.lastError != null && !running,
                    // While a sync runs, the failure of an earlier one settles nothing: an empty list is then not known.
                    settled = mapped.isNotEmpty() || (syncState?.lastError != null && !running) || syncState?.lastSuccessAt != null,
                )
            }
            .distinctUntilChanged()
            .onStart { scope.launch { synchronizer.sync(serverId, force = false) } } // D-1
            .let { reconnect.track(key, it) { force -> synchronizer.sync(serverId, force) } }
    }

    private fun <E : Any, T : Any> networkState(kind: Kind<E, T>): Flow<StarredState<T>> {
        var last: StarredState<T>? = null // per collection; the transform runs one attempt at a time
        return networkRefresh
            .onStart { emit(Unit) }
            .transformLatest {
                last?.takeIf { it.loadFailed }?.let { emit(it.copy(loadFailed = false)) }
                Log.d(TAG, "starred: network-only mode")
                val state = when (val result = fetchNetwork()) {
                    is RemoteResult.Success -> StarredState(kind.fromRemote(result.value), loadFailed = false, settled = true)
                    // A failed request and a session that cannot be built both mean "could not load".
                    is RemoteResult.Failure -> StarredState(emptyList(), loadFailed = true, settled = true)
                }
                last = state
                emit(state)
            }
    }

    // ---------------------------------------------------------------------------------------
    // Random samples (Home sections)
    // ---------------------------------------------------------------------------------------

    /**
     * [size] starred albums picked at random, with the outcome of the load. The pick is a pure
     * function of the **set of starred ids** and [seed]: ids are sorted, shuffled with
     * `Random(seed)` and cut to [size]. It is made again only when that set changes, so rewriting
     * a row (a rename, a refreshed cover) or a change of the sync state does not reshuffle the
     * section, nor does collecting the flow again. The items are always the current rows of the
     * picked ids; an id that is no longer starred leaves the sample on the next pick.
     */
    fun observeStarredAlbumsSample(size: Int, seed: Long): Flow<StarredState<AlbumID3>> = sample(albums, size, seed)

    /** See [observeStarredAlbumsSample]. */
    fun observeStarredArtistsSample(size: Int, seed: Long): Flow<StarredState<ArtistID3>> = sample(artists, size, seed)

    /** See [observeStarredAlbumsSample]. */
    fun observeStarredSongsSample(size: Int, seed: Long): Flow<StarredState<Child>> = sample(songs, size, seed)

    private fun <E : Any, T : Any> sample(kind: Kind<E, T>, size: Int, seed: Long): Flow<StarredState<T>> = flow {
        // Per collection, and only touched by the single collector of this flow.
        var pickedFrom: Set<String>? = null
        var pickedIds: List<String> = emptyList()
        emitAll(
            state(kind).map { state ->
                val byId = LinkedHashMap<String, T>(state.items.size * 2)
                for (item in state.items) kind.idOf(item)?.let { byId.putIfAbsent(it, item) }
                val ids = byId.keys
                if (pickedFrom != ids) {
                    pickedFrom = HashSet(ids)
                    pickedIds = withContext(dispatchers.default) {
                        ids.sorted().shuffled(Random(seed)).take(size.coerceAtLeast(0))
                    }
                }
                state.copy(items = pickedIds.mapNotNull { byId[it] })
            },
        )
    }.distinctUntilChanged()

    // ---------------------------------------------------------------------------------------
    // Refresh
    // ---------------------------------------------------------------------------------------

    /**
     * Brings the starred data of the active server up to date. [force] ignores freshness and the
     * cool-down. In network-only mode there is no cache to update, so it makes the running
     * network-only flows fetch again and returns `Skipped`. Also `Skipped` without an active server.
     */
    suspend fun refresh(force: Boolean): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (!offlineEnabled || !serverExists(serverId)) {
            networkRefresh.tryEmit(Unit)
            return SyncOutcome.Skipped("network-only")
        }
        return synchronizer.sync(serverId, force)
    }

    /**
     * Refreshes the starred data after a star or unstar reached the server, and returns at once:
     * after a favorite flush sent something (D-5), and after the server accepted a change made
     * online (`FavoriteRepository`, the player's heart).
     *
     * A plain forced [refresh] is single-flight: while a `STARRED` pass is already running (for
     * example the one Home started at app start) it joins that pass, whose `getStarred2` may have
     * been sent **before** the star reached the server, and no new request is made. So this first
     * waits, in [scope], until no `STARRED` pass of the active server is running, and then runs
     * `refresh(force = true)`. A pass that starts in between did start after the flush, so joining
     * it is fine.
     *
     * It is tied to the server that was active when it was called: if the active server changes
     * while it waits it does nothing (the new server gets its own flush and refresh). Cancelling
     * [scope] cancels the wait. Without an active server it does nothing.
     */
    fun refreshAfterFlush() {
        val serverId = activeServerId.value ?: return
        val key = StarredSynchronizer.key(serverId)
        scope.launch {
            combine(activeServerId, coordinator.running) { active, running -> active != serverId || key !in running }
                .first { it }
            if (activeServerId.value != serverId) return@launch
            refresh(force = true)
        }
    }

    // ---------------------------------------------------------------------------------------
    // One-shot reads after a revalidation (starred downloads)
    // ---------------------------------------------------------------------------------------

    /**
     * The starred albums of the active server, read once after a `STARRED` revalidation, for a
     * one-off job such as the starred downloads. See [revalidatedItems].
     */
    suspend fun revalidatedStarredAlbums(force: Boolean, requireSuccess: Boolean): List<AlbumID3>? =
        revalidatedItems(albums, force, requireSuccess)

    /** The starred artists, read once after a revalidation. See [revalidatedItems]. */
    suspend fun revalidatedStarredArtists(force: Boolean, requireSuccess: Boolean): List<ArtistID3>? =
        revalidatedItems(artists, force, requireSuccess)

    /** The starred songs, read once after a revalidation. See [revalidatedItems]. */
    suspend fun revalidatedStarredSongs(force: Boolean, requireSuccess: Boolean): List<Child>? =
        revalidatedItems(songs, force, requireSuccess)

    /**
     * Revalidates `STARRED` for the active server (single-flight, so a pass already running is
     * joined and one `getStarred2` serves every caller), then reads the list from Room once, newest
     * star first. Nothing observes: there is no long-lived collector and no extra trigger.
     *
     * - [force] ignores freshness and the cool-down, otherwise the TTL decides
     * - [requireSuccess]: when the revalidation did not end in `Success` (a failure, a skip, a
     *   joined pass that was cancelled) the result is null. Otherwise the list is whatever Room
     *   has, whatever the outcome.
     * - network-only mode (no `server` row, or [offlineEnabled] false): the shared in-memory
     *   `getStarred2` of [fetchNetwork], null when it fails. It never calls [refresh], which would
     *   re-trigger the network-only flows of Home.
     * - null also without an active server, when the active server changed during the call, or
     *   when the read fails (never throws except for the caller's own cancellation)
     *
     * The list is new on every call.
     */
    private suspend fun <E : Any, T : Any> revalidatedItems(kind: Kind<E, T>, force: Boolean, requireSuccess: Boolean): List<T>? {
        val serverId = activeServerId.value ?: return null
        return try {
            if (!offlineEnabled || !serverExists(serverId)) {
                Log.d(TAG, "starred: network-only mode (one-shot)")
                return when (val result = fetchNetwork()) {
                    is RemoteResult.Success -> kind.fromRemote(result.value)
                    is RemoteResult.Failure -> null
                }
            }
            val outcome = synchronizer.sync(serverId, force)
            if (requireSuccess && outcome !is SyncOutcome.Success) return null
            val rows = kind.observe(serverId).first()
            // The server may have changed while the pass ran: its rows are not the active server's.
            if (activeServerId.value != serverId) return null
            withContext(dispatchers.default) { rows.map(kind.toModel) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "starred one-shot read failed (${e.javaClass.simpleName})")
            null
        }
    }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /** Java bridge: [observeStarredAlbums] as a [LiveData]. */
    fun starredAlbumsLiveData(): LiveData<List<AlbumID3>> = observeStarredAlbums().asLiveData()

    /** Java bridge: [observeStarredArtists] as a [LiveData]. */
    fun starredArtistsLiveData(): LiveData<List<ArtistID3>> = observeStarredArtists().asLiveData()

    /** Java bridge: [observeStarredSongs] as a [LiveData]. */
    fun starredSongsLiveData(): LiveData<List<Child>> = observeStarredSongs().asLiveData()

    /** Java bridge: [observeStarredAlbumsState] as a [LiveData]. */
    fun starredAlbumsStateLiveData(): LiveData<StarredState<AlbumID3>> = observeStarredAlbumsState().asLiveData()

    /** Java bridge: [observeStarredArtistsState] as a [LiveData]. */
    fun starredArtistsStateLiveData(): LiveData<StarredState<ArtistID3>> = observeStarredArtistsState().asLiveData()

    /** Java bridge: [observeStarredSongsState] as a [LiveData]. */
    fun starredSongsStateLiveData(): LiveData<StarredState<Child>> = observeStarredSongsState().asLiveData()

    /** Java bridge: [observeStarredAlbumsSample] as a [LiveData]. */
    fun starredAlbumsSampleLiveData(size: Int, seed: Long): LiveData<StarredState<AlbumID3>> =
        observeStarredAlbumsSample(size, seed).asLiveData()

    /** Java bridge: [observeStarredArtistsSample] as a [LiveData]. */
    fun starredArtistsSampleLiveData(size: Int, seed: Long): LiveData<StarredState<ArtistID3>> =
        observeStarredArtistsSample(size, seed).asLiveData()

    /** Java bridge: [observeStarredSongsSample] as a [LiveData]. */
    fun starredSongsSampleLiveData(size: Int, seed: Long): LiveData<StarredState<Child>> =
        observeStarredSongsSample(size, seed).asLiveData()

    /** Java bridge: launches [refresh] in the repository scope and returns at once. */
    fun refreshAsync(force: Boolean) {
        scope.launch { refresh(force) }
    }

    /**
     * Java bridge for the user's pull-to-refresh of a starred list: runs [refresh] with
     * `force = true` in the repository scope and delivers the outcome to [callback] on the main
     * thread, exactly once. An unexpected exception is reported as `Failed(Malformed)`, so the
     * caller's spinner always ends. The lists observe the result themselves.
     */
    fun refreshForcedAsync(callback: java.util.function.Consumer<SyncOutcome>) {
        scope.launch {
            val outcome = try {
                refresh(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "forced starred refresh failed (${e.javaClass.simpleName})")
                SyncOutcome.Failed(RemoteError.Malformed)
            }
            withContext(dispatchers.main) { callback.accept(outcome) }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    /** Existence check on IO, outside any transaction: [ServerDao] is a blocking Java DAO. */
    private suspend fun serverExists(serverId: String): Boolean =
        withContext(dispatchers.io) { serverDao.getById(serverId) != null }

    /**
     * One network-only `getStarred2`. A request that is already in flight is joined instead of
     * started again, so the readers of the three kinds of one screen share it. The request runs in
     * [scope], so a collector that goes away does not cancel it for the others.
     */
    private suspend fun fetchNetwork(): RemoteResult<Starred2> {
        val request = synchronized(networkLock) {
            networkInFlight ?: scope.async(start = CoroutineStart.LAZY) {
                openSession()?.getStarred2() ?: RemoteResult.Failure(RemoteError.Malformed)
            }.also { created ->
                networkInFlight = created
                created.invokeOnCompletion {
                    synchronized(networkLock) { if (networkInFlight === created) networkInFlight = null }
                }
                created.start()
            }
        }
        return request.await()
    }

    /** The in-memory session remote, or null if the session client cannot be built. */
    private suspend fun openSession(): LibraryRemoteDataSource? =
        try {
            withContext(dispatchers.io) { sessionRemote() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "session remote unavailable (${e.javaClass.simpleName})")
            null
        }

    private companion object {
        const val TAG = "StarredRepo"
    }
}
