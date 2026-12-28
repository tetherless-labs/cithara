package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.library.favorites.FavoriteMutationVersion
import com.gesaracino.cithara.library.favorites.itemKey
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.userstate.UserItemStateDao
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.ReconnectRevalidator
import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.library.sync.lastAttemptFailed
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import kotlin.random.Random
import kotlin.coroutines.cancellation.CancellationException

/**
 * Album catalogue and album page data for the UI, backed by the Room library cache
 * (stale-while-revalidate).
 *
 * Reads come from Room first. Observing a catalogue or an album page also launches a background
 * revalidation in [scope] (D-1); [SyncPolicy] (TTL, cool-down) and [SyncCoordinator]
 * (single-flight) make repeated triggers cheap, and leaving the screen never cancels a sync.
 * Errors never clear cached data.
 *
 * Without a `server` row, or with [offlineEnabled] false, the repository runs **network-only**
 * (D-6): it reads from the server in memory through [sessionRemote] and persists nothing.
 *
 * Kotlin callers use the `Flow` and `suspend` API. Java callers use [albumDetailLiveData],
 * [refreshAlbumAsync], [catalogueSampleLiveData], [refreshCatalogueAsync], [albumListLiveData], [albumListStateLiveData], [refreshAlbumListAsync], and the read-only fallbacks [cachedAlbumTracksAsync] and [cachedAlbumAsync]. Logs contain codes and counts only, never URLs or credentials.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class AlbumLibraryRepository(
    private val albumDao: LibraryAlbumDao,
    private val songDao: LibrarySongDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val synchronizer: AlbumCatalogueSynchronizer,
    private val listSynchronizer: AlbumListSynchronizer,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val activeServerId: StateFlow<String?> = ActiveServer.serverId,
    private val folderIdFor: (String) -> String? = { Preferences.getActiveMusicFolderId(it) },
    private val sessionRemote: () -> LibraryRemoteDataSource = {
        LibraryRemoteDataSource(SubsonicLibraryApi(App.getSubsonicClientInstance(false)))
    },
    private val currentServerId: () -> String? = { ActiveServer.current() },
    private val offlineEnabled: Boolean = LibraryFeatureFlags.OFFLINE_ALBUMS,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val reconnects: StateFlow<Long> = ReconnectRevalidator.NEVER_RECONNECTS,
    private val isOffline: () -> Boolean = { false },
    /** What holds back a refresh the user asked for ([RefreshOrigin.USER]). */
    private val hasNoNetwork: () -> Boolean = isOffline,
    private val favoriteDao: FavoriteDao? = null,
    private val userItemStateDao: UserItemStateDao? = null,
    /** The phone's downloads: an album that could not be loaded shows the ones of its songs that are saved (OUX-2.04). Null: none. */
    private val downloadDao: DownloadDao? = null,
) : AlbumCatalogueSource {
    /**
     * Refreshes the cached flows that are collected when offline mode ends (P6-T4): failed keys
     * with force, the others TTL-aware. `LibraryGraph` passes the offline-mode
     * reconnect count as [reconnects].
     */
    private val reconnect = ReconnectRevalidator(reconnects, scope, stateStore::get, coordinator::isForcedPassRunning)

    fun onServerChanged(serverId: String) = reconnect.onServerChanged(serverId)

    suspend fun cancelServerChanges(serverId: String) = reconnect.cancelServerChanges(serverId)

    /** `(serverId, albumId)` of albums the server reported as gone (code 70) in this process (D-10). */
    private val removed = MutableStateFlow<Set<Pair<String, String>>>(emptySet())

    /** Types of the album lists whose network-only flow must fetch again (see [refreshAlbumList]). */
    private data class ListRefresh(val serverId: String, val folderId: String?, val type: String)

    /** A fetch of the network-only list [list], and who asked for it. */
    private data class ListTrigger(val list: ListRefresh, val origin: RefreshOrigin = RefreshOrigin.AUTOMATIC)
    private val networkListRefresh = MutableSharedFlow<ListTrigger>(extraBufferCapacity = 8)

    /**
     * One pull of a network-only catalogue, for the flows that show that catalogue while it reads. [answer] is what it
     * read, or null when it ends without delivering anything.
     */
    private class CataloguePull(val serverId: String, val folderId: String?) {
        val answer = CompletableDeferred<RemoteResult<List<AlbumID3>>?>()
    }
    private val cataloguePulls = MutableSharedFlow<CataloguePull>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    // ---------------------------------------------------------------------------------------
    // Catalogue
    // ---------------------------------------------------------------------------------------

    /**
     * The album catalogue of the active server. Re-evaluated whenever the active server changes
     * or [reload] emits (for example after a music folder change); the previous server's flow is
     * cancelled, so rows of another server are never emitted afterwards.
     *
     * - no active server: [CatalogueMode.NO_SESSION]
     * - no `server` row, or [offlineEnabled] false: [CatalogueMode.NETWORK_ONLY]
     * - otherwise [CatalogueMode.CACHED]: Room first, then a background revalidation (D-1).
     *   Table invalidations without a change are dropped (D-2), the first emission is immediate
     *   and later ones are debounced by 300 ms (D-3).
     */
    override fun observeCatalogue(reload: Flow<Unit>): Flow<AlbumCatalogueUiState> =
        combine(activeServerId, reload) { serverId, _ -> serverId }
            .flatMapLatest { serverId -> catalogueFor(serverId) }

    private fun catalogueFor(serverId: String?): Flow<AlbumCatalogueUiState> = flow {
        when {
            serverId == null -> emit(NO_SESSION_STATE)
            !offlineEnabled || !serverExists(serverId) -> emitAll(networkOnlyCatalogue(serverId))
            else -> emitAll(cachedCatalogue(serverId))
        }
    }

    private class CatalogueSnapshot(
        val entities: List<LibraryAlbumEntity>,
        val state: LibrarySyncStateEntity?,
        val running: Boolean,
    )

    private suspend fun cachedCatalogue(serverId: String): Flow<AlbumCatalogueUiState> {
        val folderId = withContext(dispatchers.io) { folderIdFor(serverId) }
        val scopeName = SyncScopes.folder(folderId)
        val key = SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, scopeName)
        val listKey = AlbumCatalogueSynchronizer.listKey(scopeName)

        // D-2: de-duplicate the entity lists (data classes) before they are mapped to AlbumID3.
        val snapshots = combine(
            albumDao.observeList(serverId, listKey).distinctUntilChanged(),
            stateStore.observe(key),
            coordinator.running.map { key in it }.distinctUntilChanged(),
        ) { entities, state, running -> CatalogueSnapshot(entities, state, running) }

        // Per collection, and only touched by the single collector of this flow.
        var upstreamCount = 0
        var mappedFrom: List<LibraryAlbumEntity>? = null
        var mapped: List<AlbumID3> = emptyList()

        return snapshots
            // D-3: the first emission is immediate, later ones are debounced.
            .debounce { if (upstreamCount++ == 0) 0L else CATALOGUE_DEBOUNCE_MS }
            .map { snapshot ->
                // D-4: no extras for list rows. Remap only when the rows changed, not on state changes.
                if (snapshot.entities !== mappedFrom) {
                    mapped = withContext(dispatchers.default) {
                        snapshot.entities.map { it.toAlbumID3(includeExtras = false) }
                    }
                    mappedFrom = snapshot.entities
                }
                AlbumCatalogueUiState(
                    mode = CatalogueMode.CACHED,
                    albums = mapped,
                    isRefreshing = snapshot.running,
                    freshness = policy.freshness(snapshot.state, clock()),
                    lastSuccessAt = snapshot.state?.lastSuccessAt,
                    lastErrorCode = snapshot.state?.lastError,
                )
            }
            .conflate()
            // D-1: observing triggers a revalidation in the application scope.
            .onStart { scope.launch { if (!isOffline()) synchronizer.sync(serverId, folderId, force = false) } }
            .let { reconnect.track(key, it) { force -> if (!isOffline()) synchronizer.sync(serverId, folderId, force) else null } }
    }

    /**
     * The catalogue in memory. A collection reads it for itself when it starts and, if it started offline, after the
     * reconnect. It also shows what a pull reads ([pullCatalogue]) that started while it was collected. The read that
     * started last wins: an older one is cancelled, so its answer never takes the place of a newer one. A read that got
     * no list keeps the albums of the last one.
     */
    private fun networkOnlyCatalogue(serverId: String): Flow<AlbumCatalogueUiState> {
        // Per collection, and only touched by the single collector of this flow.
        var albums = emptyList<AlbumID3>()
        var followed: CataloguePull? = null
        val held = { RefreshOrigin.AUTOMATIC.isHeldBack(hasNoNetwork, isOffline) }
        // A pull to follow, or null for a read of the collection's own.
        val reads = merge(
            cataloguePulls.filter { pull ->
                pull.serverId == serverId && pull.folderId == withContext(dispatchers.io) { folderIdFor(serverId) }
            },
            reconnects.take(if (held()) 2 else 1).drop(1).map<Long, CataloguePull?> { null },
        )
            .filter { pull ->
                if (pull != null) followed = pull
                // A reconnect while the followed pull still reads is left to that pull.
                pull != null || followed?.answer?.isCompleted != false
            }
            .onStart { emit(null) }
        return reads.flatMapLatest { pull ->
            flow {
                // A pull that delivers nothing leaves the read to the collection.
                val result = pull?.answer?.await() ?: run {
                    if (held()) {
                        emit(networkOnlyState(albums, refreshing = false, errorCode = null))
                        return@flow
                    }
                    Log.d(TAG, "catalogue: network-only mode")
                    emit(networkOnlyState(albums, refreshing = true, errorCode = null))
                    fetchAllAlbums(withContext(dispatchers.io) { folderIdFor(serverId) })
                }
                emit(
                    when (result) {
                        is RemoteResult.Success -> {
                            albums = result.value
                            networkOnlyState(albums, refreshing = false, errorCode = null)
                        }
                        is RemoteResult.Failure -> networkOnlyState(albums, refreshing = false, errorCode = result.error.code)
                    },
                )
            }
        }
    }

    override suspend fun pullCatalogue(): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (hasNoNetwork()) return SyncOutcome.Skipped("offline")
        if (offlineEnabled && serverExists(serverId)) return refreshCatalogue(force = true, origin = RefreshOrigin.USER)
        return pullNetworkCatalogue(serverId)
    }

    private suspend fun pullNetworkCatalogue(serverId: String): SyncOutcome {
        val pull = CataloguePull(serverId, withContext(dispatchers.io) { folderIdFor(serverId) })
        cataloguePulls.tryEmit(pull)
        try {
            val result = fetchAllAlbums(pull.folderId)
            if (activeServerId.value != serverId) return SyncOutcome.Skipped("server-changed")
            pull.answer.complete(result)
            return when (result) {
                is RemoteResult.Success -> SyncOutcome.Success
                is RemoteResult.Failure -> SyncOutcome.Failed(result.error, result.noAnswer)
            }
        } finally {
            // Cancelled, another server or an exception: nothing is delivered. A no-op after a delivery.
            pull.answer.complete(null)
        }
    }

    private fun networkOnlyState(albums: List<AlbumID3>, refreshing: Boolean, errorCode: String?) =
        AlbumCatalogueUiState(
            mode = CatalogueMode.NETWORK_ONLY,
            albums = albums,
            isRefreshing = refreshing,
            freshness = if (errorCode == null && !refreshing) Freshness.FRESH else Freshness.NEVER,
            lastSuccessAt = if (errorCode == null && !refreshing) clock() else null,
            lastErrorCode = errorCode,
        )

    /**
     * Pages the whole catalogue into memory, with the page rule of the synchronizer ([AlbumPages]);
     * pages that overlap are not a failure here, each album is listed once. Persists nothing.
     */
    private suspend fun fetchAllAlbums(folderId: String?): RemoteResult<List<AlbumID3>> {
        val remote = openSession() ?: return RemoteResult.Failure(RemoteError.Malformed)
        val albums = ArrayList<AlbumID3>()
        val pages = AlbumPages()
        while (true) {
            val page = when (val result = remote.getAlbumListPage(ORDER, PAGE_SIZE, pages.offset, folderId)) {
                is RemoteResult.Failure -> return result
                is RemoteResult.Success -> result.value
            }
            if (page.isEmpty()) break
            albums += pages.accept(page) ?: return RemoteResult.Failure(RemoteError.Malformed)
        }
        Log.d(TAG, "catalogue: network-only albums=${albums.size}")
        return RemoteResult.Success(albums)
    }

    /**
     * Brings the catalogue of the active server up to date. [force] ignores freshness and the
     * cool-down; [origin] says who asked, and with it what holds the pass back. Returns `Skipped`
     * when there is no active server or the repository is network-only.
     */
    override suspend fun refreshCatalogue(force: Boolean, origin: RefreshOrigin): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (!offlineEnabled) return SyncOutcome.Skipped("network-only")
        return synchronizer.sync(serverId, folderIdFor(serverId), force)
    }

    /**
     * The Albums section of the Library tab: [size] albums picked at random from the catalogue of
     * the active server, plus the outcome of the load. It is [observeCatalogue] underneath, so
     * observing it launches the normal revalidation (D-1), subject to the policy and single-flight,
     * and the network-only mode keeps working (D-6).
     *
     * The pick is a pure function of the album list and [seed]: it does not change when only the
     * sync state does (refreshing, freshness, error), nor when the flow is collected again. It is
     * made again only when the cached list changes. Pass another [seed] to reshuffle.
     *
     * [reload] is passed to [observeCatalogue]: emit to read the music folder again.
     */
    fun observeCatalogueSample(size: Int, seed: Long, reload: Flow<Unit> = flowOf(Unit)): Flow<AlbumSample> = flow {
        // Per collection, and only touched by the single collector of this flow.
        var pickedFrom: List<AlbumID3>? = null
        var picked: List<AlbumID3> = emptyList()
        emitAll(
            observeCatalogue(reload).map { state ->
                if (state.albums !== pickedFrom) {
                    pickedFrom = state.albums
                    picked = withContext(dispatchers.default) { state.albums.shuffled(Random(seed)).take(size) }
                }
                AlbumSample(
                    albums = picked,
                    // A persisted error from an earlier attempt says nothing while a sync is running.
                    loadFailed = state.lastErrorCode != null && !state.isRefreshing,
                    settled = picked.isNotEmpty() ||
                        state.lastErrorCode != null ||
                        state.lastSuccessAt != null ||
                        state.mode == CatalogueMode.NO_SESSION,
                )
            },
        )
    }.distinctUntilChanged()

    /**
     * The oldest and the newest release year of the cached catalogue of the active server and music
     * folder (Flashback's first and last decade), as one aggregate query. Emits again when the
     * catalogue changes, so a catalogue that is still filling gives its years as they arrive.
     *
     * Always emits, also with nothing to show: a [YearRange] without years (no cached album has a
     * year, the catalogue is empty or not synced yet) and, with no active server, no `server` row or
     * [offlineEnabled] false (nothing is cached then), a range without years. It starts no sync.
     * Switching the active server restarts the flow; emit on [reload] to read the music folder again.
     */
    fun observeCatalogueYearRange(reload: Flow<Unit> = flowOf(Unit)): Flow<YearRange> =
        combine(activeServerId, reload) { serverId, _ -> serverId }
            .flatMapLatest { serverId -> yearRangeFor(serverId) }
            .distinctUntilChanged()

    private fun yearRangeFor(serverId: String?): Flow<YearRange> = flow {
        if (serverId == null || !offlineEnabled || !serverExists(serverId)) {
            emit(NO_YEARS)
            return@flow
        }
        val folderId = withContext(dispatchers.io) { folderIdFor(serverId) }
        val listKey = AlbumCatalogueSynchronizer.listKey(SyncScopes.folder(folderId))
        // The wall clock, not `clock`: this is the calendar year, as the requests of Flashback used it.
        val thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        emitAll(albumDao.observeYearRange(serverId, listKey, FIRST_YEAR, thisYear))
    }

    // ---------------------------------------------------------------------------------------
    // Album detail
    // ---------------------------------------------------------------------------------------

    /**
     * The album [albumId] of the active server with its tracks. Like the catalogue, observing it
     * launches a background revalidation (D-1), and switching the active server restarts the flow.
     * See [TracksState] for the rules of `tracksState`.
     */
    fun observeAlbumDetail(albumId: String): Flow<AlbumDetail> =
        activeServerId.flatMapLatest { serverId -> detailFor(serverId, albumId) }

    private fun detailFor(serverId: String?, albumId: String): Flow<AlbumDetail> = flow {
        when {
            serverId == null -> emit(AlbumDetail(null, emptyList(), TracksState.UNAVAILABLE))
            !offlineEnabled || !serverExists(serverId) -> emitAll(networkOnlyDetail(albumId))
            else -> emitAll(cachedDetail(serverId, albumId))
        }
    }

    private fun cachedDetail(serverId: String, albumId: String): Flow<AlbumDetail> {
        val key = SyncKey(serverId, SyncResource.ALBUM_DETAIL, albumId)
        val removedKey = serverId to albumId
        // D-2 again: entity flows are de-duplicated before mapping. Mapping happens once per change.
        val album = albumDao.observeAlbum(serverId, albumId)
            .distinctUntilChanged()
            .map { entity -> withContext(dispatchers.default) { entity?.toAlbumID3(includeExtras = true) } }
        val tracks = songDao.observeAlbumTracks(serverId, albumId)
            .distinctUntilChanged()
            .map { rows -> withContext(dispatchers.default) { rows.map { it.song.toChild(it.rating) } } }
        return combine(
            album,
            tracks,
            stateStore.observe(key),
            coordinator.running.map { key in it }.distinctUntilChanged(),
            removed.map { removedKey in it }.distinctUntilChanged(),
        ) { albumValue, trackValues, state, running, isRemoved ->
            val tracksState = tracksState(state, running, isRemoved)
            // D-3: rows without a successful album fetch are partial (for example starred songs only).
            // A failed refresh with saved tracks: the page shows them with "Couldn't update". While
            // the next attempt runs (it sets last_attempt_at before it ends) it is not failed.
            val refreshFailed = tracksState == TracksState.AVAILABLE && !running && state.lastAttemptFailed()
            // The songs of this album that are on the phone, for a page that cannot load it. Never
            // in [AlbumDetail.tracks]: they are part of the album, not the album (D-3).
            val saved = if (tracksState == TracksState.UNAVAILABLE) savedTracksOf(serverId, albumId) else emptyList()
            AlbumDetail(albumValue, if (tracksState == TracksState.AVAILABLE) trackValues else emptyList(), tracksState, refreshFailed, saved)
        }
            .distinctUntilChanged()
            .onStart { scope.launch { refreshAlbum(albumId, force = false) } }
            .let { reconnect.track(key, it) { force -> coordinator.run(key, force) { runAlbumRefresh(key, force) } } }
    }

    /**
     * The completed downloads of [albumId] on [serverId], in disc and track order; empty without a
     * download DAO, or when the read fails. Per server: another server's downloads never show.
     */
    private suspend fun savedTracksOf(serverId: String, albumId: String): List<Child> {
        val dao = downloadDao ?: return emptyList()
        return try {
            withContext(dispatchers.io) { dao.getCompletedByAlbumSync(serverId, albumId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "saved tracks read failed (${e.javaClass.simpleName})")
            emptyList()
        }
    }

    /**
     * D-3 completeness rule: the tracks are [TracksState.AVAILABLE] only once the album fetch
     * (`ALBUM_DETAIL`) has succeeded. Track rows can exist without it (songs saved because they
     * are starred), and such a partial list is never shown as the album.
     */
    private fun tracksState(
        state: LibrarySyncStateEntity?,
        running: Boolean,
        isRemoved: Boolean,
    ): TracksState = when {
        isRemoved -> TracksState.REMOVED
        state?.lastSuccessAt != null -> TracksState.AVAILABLE
        running || state?.lastAttemptAt == null -> TracksState.LOADING
        else -> TracksState.UNAVAILABLE
    }

    private fun networkOnlyDetail(albumId: String): Flow<AlbumDetail> = flow {
        Log.d(TAG, "album detail: network-only mode")
        emit(AlbumDetail(null, emptyList(), TracksState.LOADING))
        val remote = openSession()
        when (val result = remote?.getAlbum(albumId)) {
            is RemoteResult.Success ->
                emit(AlbumDetail(result.value, result.value.songs.orEmpty(), TracksState.AVAILABLE))
            is RemoteResult.Failure ->
                emit(AlbumDetail(null, emptyList(), if (result.error.isAlbumNotFound()) TracksState.REMOVED else TracksState.UNAVAILABLE))
            null -> emit(AlbumDetail(null, emptyList(), TracksState.UNAVAILABLE))
        }
    }

    /**
     * Fetches the album [albumId] of the active server and stores the album, its tracks and the
     * `ALBUM_DETAIL` bookkeeping in one transaction. Unless [force], it is skipped while fresh
     * (24 h) or inside the failure cool-down.
     *
     * - success: album, tracks and success state are written atomically
     * - Subsonic error 70: the album is deleted from the cache and flagged as removed (D-10)
     * - fewer tracks than the answer's `songCount`, while a complete list is saved and one of its
     *   tracks is missing: a failure, nothing is written
     * - any other failure: the failure is recorded, cached rows are kept
     */
    suspend fun refreshAlbum(albumId: String, force: Boolean): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (!offlineEnabled) return SyncOutcome.Skipped("network-only")
        val key = SyncKey(serverId, SyncResource.ALBUM_DETAIL, albumId)
        return coordinator.run(key, force) { runAlbumRefresh(key, force) }
    }

    private suspend fun runAlbumRefresh(key: SyncKey, force: Boolean): SyncOutcome {
        val serverId = key.serverId
        val albumId = key.scope
        val state = stateStore.get(key)
        val startedAt = clock()
        val ratingVersion = RatingConfirmationVersion.current(serverId) // before any request: see recordServerRatings
        if (!force) {
            if (!policy.shouldAttempt(state, startedAt, false)) return albumSkipped("cooldown")
            if (policy.freshness(state, startedAt) == Freshness.FRESH) return albumSkipped("fresh")
        }
        val favoriteVersion = FavoriteMutationVersion.current(serverId)
        val remote = remoteFactory.forServer(serverId) ?: return albumSkipped("no-server")
        stateStore.beginAttempt(key)

        return when (val result = remote.getAlbum(albumId)) {
            is RemoteResult.Success -> {
                val album = result.value
                album.id = albumId // the requested id is the cache key, whatever the server echoes
                val now = clock()
                val albumEntity = album.toEntity(serverId, now)
                // A list with a song without an id is not whole: its songs are merged into the saved ones.
                val whole = LibraryRemoteDataSource.allHaveAnId(album.songs) { it.id as String? }
                val songs = album.songs.orEmpty().filter { !(it.id as String?).isNullOrBlank() }
                val songEntities = songs.map { it.toSongEntity(serverId, albumId, now) }
                // The existence check cannot run inside the transaction: Room rejects blocking DAO
                // calls (ServerDao is a Java DAO) there. A server deleted after this check is
                // harmless: the purge cancels and joins this job before it deletes.
                if (!serverExists(serverId)) return albumSkipped("server-gone")
                // Fewer tracks than the album's own count says the list is not whole: it proves no
                // deletion, so a saved complete list that would lose a track stays as it is.
                // Tracks are counted by id: a track listed twice is one track.
                val trackIds = songEntities.mapTo(HashSet()) { it.id }
                if (whole && state?.lastSuccessAt != null && trackIds.size < (album.songCount ?: 0) &&
                    !trackIds.containsAll(songDao.getAlbumTrackIds(serverId, albumId))
                ) {
                    stateStore.markFailure(key, RemoteError.Malformed)
                    Log.d(TAG, "album sync failed: incomplete track list")
                    return SyncOutcome.Failed(RemoteError.Malformed)
                }
                val committed = tx.run {
                    if (FavoriteMutationVersion.current(serverId) != favoriteVersion) return@run false
                    albumDao.upsertAlbums(listOf(albumEntity))
                    if (whole) songDao.replaceAlbumTracks(serverId, albumId, songEntities) else songDao.upsertSongs(songEntities)
                    // ratingVersion precedes the request, so a rating confirmed meanwhile keeps its value.
                    userItemStateDao?.recordServerRatings(serverId, RatingItemType.ALBUM.name, listOf(albumId to album.userRating), ratingVersion)
                    userItemStateDao?.recordServerRatings(serverId, RatingItemType.SONG.name, songs.map { it.id to it.userRating }, ratingVersion)
                    favoriteDao?.getPendingForServer(serverId)?.groupBy { it.itemKey() }?.values?.forEach { rows ->
                        val row = rows.maxBy { it.timestamp }
                        val value = if (row.toStar) row.timestamp else null
                        if (row.albumId == albumId) albumDao.setStarred(serverId, albumId, value)
                        row.songId?.let { songDao.setStarred(serverId, it, value) }
                    }
                    stateStore.markSuccess(key, fullPass = true, changeToken = null)
                    true
                }
                if (!committed) return albumSkipped("favorite-changed")
                removed.update { it - (serverId to albumId) }
                Log.d(TAG, "album synced: tracks=${songEntities.size} ms=${clock() - startedAt}")
                SyncOutcome.Success
            }
            is RemoteResult.Failure -> {
                if (result.error.isAlbumNotFound()) {
                    // Flag first so observers go straight to REMOVED, then drop the cached rows.
                    removed.update { it + (serverId to albumId) }
                    albumDao.deleteAlbumCascade(serverId, albumId)
                    Log.d(TAG, "album removed on the server (code 70)")
                } else {
                    stateStore.markFailure(key, result.error)
                    Log.d(TAG, "album sync failed: ${result.error.code}")
                }
                SyncOutcome.Failed(result.error, result.noAnswer)
            }
        }
    }

    private fun albumSkipped(reason: String): SyncOutcome {
        Log.d(TAG, "album sync skipped: $reason")
        return SyncOutcome.Skipped(reason)
    }

    // ---------------------------------------------------------------------------------------
    // Album lists (Home sections)
    // ---------------------------------------------------------------------------------------

    /**
     * The album list [type] (`newest`, `recent` or `frequent`, 20 entries, as the server ranked
     * it, or [AlbumListSynchronizer.NEW_RELEASES], this year's 20 newest albums) of the active
     * server for the currently selected music folder. Switching the active
     * server restarts the flow. The music folder is read when collection starts, so a caller that
     * wants to follow a folder change must collect again (the Home view model does).
     *
     * - no active server: one empty list
     * - no `server` row, or [offlineEnabled] false: network-only (D-6), one request, nothing
     *   persisted, an empty list when it fails (that is what the screen did before the cache)
     * - otherwise Room first, then a background revalidation (D-1). The last snapshot is kept
     *   when a revalidation fails, so an error never empties a list that has data.
     *
     * Entity lists are de-duplicated before they are mapped (D-2). Rows are mapped without extras
     * (D-4). The emitted lists are shared with adapters: do not mutate them.
     */
    fun observeAlbumList(type: String): Flow<List<AlbumID3>> =
        activeServerId.flatMapLatest { serverId -> albumListFor(serverId, type) }

    private fun albumListFor(serverId: String?, type: String): Flow<List<AlbumID3>> = flow {
        when {
            serverId == null -> emit(emptyList())
            !offlineEnabled || !serverExists(serverId) -> emitAll(networkOnlyAlbumList(serverId, type, folderIdFor(serverId)))
            else -> emitAll(cachedAlbumList(serverId, type))
        }
    }

    private suspend fun cachedAlbumList(serverId: String, type: String): Flow<List<AlbumID3>> {
        val folderId = withContext(dispatchers.io) { folderIdFor(serverId) }
        val listKey = listSynchronizer.listKeyFor(type, SyncScopes.folder(folderId))
        val key = SyncKey(serverId, SyncResource.ALBUM_LIST, listKey)
        return albumDao.observeList(serverId, listKey)
            .distinctUntilChanged() // D-2
            .map { rows -> withContext(dispatchers.default) { rows.map { it.toAlbumID3(includeExtras = false) } } } // D-4
            .onStart { scope.launch { if (!isOffline()) listSynchronizer.sync(serverId, type, folderId, force = false) } } // D-1
            .let { reconnect.track(key, it) { force -> if (!isOffline()) listSynchronizer.sync(serverId, type, folderId, force) else null } }
    }

    private fun networkOnlyAlbumList(serverId: String, type: String, folderId: String?): Flow<List<AlbumID3>> =
        reconnects.take(if (isOffline()) 2 else 1).flatMapLatest {
            networkListRefresh
            .filter { it.list == ListRefresh(serverId, folderId, type) }
            .onStart { emit(ListTrigger(ListRefresh(serverId, folderId, type))) }
            .mapLatest { trigger ->
                if (trigger.origin.isHeldBack(hasNoNetwork, isOffline)) return@mapLatest emptyList()
                Log.d(TAG, "album list: network-only mode")
                val remote = openSession()
                when (val result = remote?.let { AlbumListSynchronizer.fetchList(it, type, listSynchronizer.yearFor(type), folderId) }) {
                    is RemoteResult.Success -> result.value.filter { it.id != null }
                    is RemoteResult.Failure -> emptyList()
                    null -> emptyList()
                }
            }
        }

    /**
     * The network-only list with its outcome: one request per trigger (collection start, or
     * [refreshAlbumList]). When a new attempt starts, the failure of the one before is stale, so
     * it is cleared first (the albums of the last answer stay).
     */
    private fun networkOnlyAlbumListState(serverId: String, type: String, folderId: String?): Flow<AlbumListState> {
        var last: AlbumListState? = null // per collection; the transform runs one attempt at a time
        return reconnects.take(if (isOffline()) 2 else 1).flatMapLatest {
            networkListRefresh
            .filter { it.list == ListRefresh(serverId, folderId, type) }
            .onStart { emit(ListTrigger(ListRefresh(serverId, folderId, type))) }
            .transformLatest { trigger ->
                if (trigger.origin.isHeldBack(hasNoNetwork, isOffline)) {
                    emit(last ?: AlbumListState(emptyList(), loadFailed = false, settled = false))
                    return@transformLatest
                }
                last?.takeIf { it.loadFailed }?.let { emit(it.copy(loadFailed = false)) }
                Log.d(TAG, "album list: network-only mode")
                val remote = openSession()
                val state = when (val result = remote?.let { AlbumListSynchronizer.fetchList(it, type, listSynchronizer.yearFor(type), folderId) }) {
                    is RemoteResult.Success -> AlbumListState(result.value.filter { it.id != null }, loadFailed = false, settled = true)
                    // A failed request and a session that cannot be built both mean "could not load".
                    is RemoteResult.Failure -> AlbumListState(emptyList(), loadFailed = true, settled = true)
                    null -> AlbumListState(emptyList(), loadFailed = true, settled = true)
                }
                last = state
                emit(state)
            }
        }
    }

    /**
     * Brings the album list [type] of the active server up to date. [force] ignores freshness and
     * the cool-down. In network-only mode there is no cache to update, so it makes the running
     * network-only flows of [type] fetch again and returns `Skipped`. Also `Skipped` without an
     * active server. [origin] says who asked, and with it what holds the refresh back.
     */
    suspend fun refreshAlbumList(type: String, force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (!offlineEnabled || !serverExists(serverId)) {
            networkListRefresh.tryEmit(ListTrigger(ListRefresh(serverId, folderIdFor(serverId), type), origin))
            return SyncOutcome.Skipped("network-only")
        }
        return listSynchronizer.sync(serverId, type, force)
    }

    /**
     * [observeAlbumList] with the outcome of the load, for the Home sections: the same sources
     * and the same revalidation (D-1), the same network-only mode (D-6), and the same re-collection
     * rules (the music folder is read when collection starts).
     *
     * - no active server: one settled, empty state without failure
     * - cached: the list, the list's sync state and whether a sync of it is running (the failure
     *   of an earlier attempt says nothing while one runs). Table or state changes without a
     *   change of the result are dropped.
     * - network-only: see [networkOnlyAlbumListState]
     */
    fun observeAlbumListState(type: String): Flow<AlbumListState> =
        activeServerId.flatMapLatest { serverId -> albumListStateFor(serverId, type) }

    private fun albumListStateFor(serverId: String?, type: String): Flow<AlbumListState> = flow {
        when {
            serverId == null -> emit(AlbumListState(emptyList(), loadFailed = false, settled = true))
            !offlineEnabled || !serverExists(serverId) -> emitAll(networkOnlyAlbumListState(serverId, type, folderIdFor(serverId)))
            else -> emitAll(cachedAlbumListState(serverId, type))
        }
    }

    private suspend fun cachedAlbumListState(serverId: String, type: String): Flow<AlbumListState> {
        val folderId = withContext(dispatchers.io) { folderIdFor(serverId) }
        val scopeName = SyncScopes.folder(folderId)
        val key = SyncKey(serverId, SyncResource.ALBUM_LIST, listSynchronizer.listKeyFor(type, scopeName))

        // Per collection, and only touched by the single collector of this flow (D-2, D-4).
        var mappedFrom: List<LibraryAlbumEntity>? = null
        var mapped: List<AlbumID3> = emptyList()

        return combine(
            albumDao.observeList(serverId, key.scope).distinctUntilChanged(), // D-2
            stateStore.observe(key),
            coordinator.running.map { key in it }.distinctUntilChanged(),
        ) { entities, state, running -> Triple(entities, state, running) }
            .map { (entities, state, running) ->
                if (entities !== mappedFrom) {
                    mapped = withContext(dispatchers.default) { entities.map { it.toAlbumID3(includeExtras = false) } } // D-4
                    mappedFrom = entities
                }
                AlbumListState(
                    albums = mapped,
                    // A persisted error from an earlier attempt says nothing while a sync is running.
                    loadFailed = state?.lastError != null && !running,
                    settled = mapped.isNotEmpty() || state?.lastError != null || state?.lastSuccessAt != null,
                )
            }
            .distinctUntilChanged()
            .onStart { scope.launch { if (!isOffline()) listSynchronizer.sync(serverId, type, folderId, force = false) } } // D-1
            .let { reconnect.track(key, it) { force -> if (!isOffline()) listSynchronizer.sync(serverId, type, folderId, force) else null } }
    }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /** Java bridge: [observeCatalogueSample] as a [LiveData]. A new call starts a new subscription, which reads the music folder again. */
    fun catalogueSampleLiveData(size: Int, seed: Long): LiveData<AlbumSample> =
        observeCatalogueSample(size, seed).asLiveData()

    /** Java bridge: [observeCatalogueYearRange] as a [LiveData]. A new call starts a new subscription, which reads the music folder again. */
    fun catalogueYearRangeLiveData(): LiveData<YearRange> = observeCatalogueYearRange().asLiveData()

    /** Java bridge: launches [refreshCatalogue] in the repository scope and returns at once. */
    fun refreshCatalogueAsync(force: Boolean) {
        val serverId = activeServerId.value ?: return
        val folderId = folderIdFor(serverId)
        if (!isOffline() && offlineEnabled) scope.launch { synchronizer.sync(serverId, folderId, force) }
    }

    /**
     * Java bridge for a pass with a result: runs [refreshCatalogue] in the repository scope and
     * delivers the outcome to [callback] on the main thread, exactly once. [origin] says who
     * asked: a pull is held back only without a device network (`Skipped("offline")`). An
     * unexpected exception is reported as `Failed(Malformed)`.
     */
    fun refreshCatalogueAsync(force: Boolean, origin: RefreshOrigin, callback: Consumer<SyncOutcome>) {
        scope.launch {
            val outcome = try {
                refreshCatalogue(force, origin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "forced catalogue refresh failed (${e.javaClass.simpleName})")
                SyncOutcome.Failed(RemoteError.Malformed)
            }
            withContext(dispatchers.main) { callback.accept(outcome) }
        }
    }

    /** Java bridge: [observeAlbumDetail] as a [LiveData]. */
    fun albumDetailLiveData(albumId: String): LiveData<AlbumDetail> = observeAlbumDetail(albumId).asLiveData()

    /** Java bridge: [observeAlbumList] as a [LiveData]. */
    fun albumListLiveData(type: String): LiveData<List<AlbumID3>> = observeAlbumList(type).asLiveData()

    /** Java bridge: [observeAlbumListState] as a [LiveData]. */
    fun albumListStateLiveData(type: String): LiveData<AlbumListState> = observeAlbumListState(type).asLiveData()

    /** Java bridge: launches [refreshAlbumList] in the repository scope and returns at once. */
    fun refreshAlbumListAsync(type: String, force: Boolean) {
        val serverId = activeServerId.value ?: return
        val folderId = folderIdFor(serverId)
        if (isOffline()) return
        scope.launch {
            if (!offlineEnabled || !serverExists(serverId)) networkListRefresh.tryEmit(ListTrigger(ListRefresh(serverId, folderId, type)))
            else listSynchronizer.sync(serverId, type, folderId, force)
        }
    }

    /**
     * Java bridge for a pass with a result: runs [refreshAlbumList] and delivers the outcome to
     * [callback] on the main thread, exactly once (see [refreshCatalogueAsync]).
     */
    fun refreshAlbumListAsync(type: String, force: Boolean, origin: RefreshOrigin, callback: Consumer<SyncOutcome>) {
        scope.launch {
            val outcome = try {
                refreshAlbumList(type, force, origin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "forced album list refresh failed (${e.javaClass.simpleName})")
                SyncOutcome.Failed(RemoteError.Malformed)
            }
            withContext(dispatchers.main) { callback.accept(outcome) }
        }
    }

    /** Folder switches already rebind network-only flows, so only cached flows need a force. */
    fun refreshAlbumListCachedAsync(type: String) {
        val serverId = activeServerId.value ?: return
        val folderId = folderIdFor(serverId)
        if (isOffline() || !offlineEnabled) return
        scope.launch {
            if (serverExists(serverId)) listSynchronizer.sync(serverId, type, folderId, force = true)
        }
    }

    /** Java bridge: launches [refreshAlbum] (`force = false`) in the repository scope and returns at once. */
    fun refreshAlbumAsync(albumId: String) {
        scope.launch { refreshAlbum(albumId, force = false) }
    }

    /**
     * Java bridge for the user's pull-to-refresh: runs [refreshAlbum] with `force = true` (it
     * ignores freshness and the failure cool-down) in the repository scope and delivers the
     * outcome to [callback] on the main thread, exactly once. An unexpected exception is reported
     * as `Failed(Malformed)`, as [SyncCoordinator] does, so the caller's spinner always ends.
     */
    fun refreshAlbumForcedAsync(albumId: String, callback: Consumer<SyncOutcome>) {
        scope.launch {
            val outcome = try {
                refreshAlbum(albumId, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "forced album refresh failed (${e.javaClass.simpleName})")
                SyncOutcome.Failed(RemoteError.Malformed)
            }
            withContext(dispatchers.main) { callback.accept(outcome) }
        }
    }

    /**
     * Java bridge, read-only (D-5): the cached tracks of [albumId] for the active server, delivered
     * to [callback] on the main thread. It is the offline fallback of the online album calls.
     *
     * The callback gets an empty list, never null, when there is no active server, [offlineEnabled]
     * is false, Room has no tracks, or the album's own fetch (`ALBUM_DETAIL`) never succeeded (D-3,
     * DV-3): track rows can exist without it, for example songs saved because they are starred,
     * and those are not the album. The list is new on every call, so callers may reorder it. A
     * read failure is reported as empty. Nothing is written and no revalidation is started.
     */
    fun cachedAlbumTracksAsync(albumId: String, callback: Consumer<List<Child>>) {
        scope.launch {
            val tracks = cachedAlbumTracks(albumId)
            withContext(dispatchers.main) { callback.accept(tracks) }
        }
    }

    /**
     * The suspending form of [cachedAlbumTracksAsync], with the same rules (D-3, DV-3), for Kotlin
     * callers such as the starred downloads. Read-only, and never throws except for the caller's
     * own cancellation. The list is new on every call.
     */
    suspend fun cachedAlbumTracks(albumId: String): List<Child> =
        readCached(emptyList()) { serverId ->
            val detail = stateStore.get(SyncKey(serverId, SyncResource.ALBUM_DETAIL, albumId))
            if (detail?.lastSuccessAt == null) return@readCached emptyList()
            // One-shot read: the first emission of the flow, no long-lived observer.
            val rows = songDao.observeAlbumTracks(serverId, albumId).first()
            withContext(dispatchers.default) { rows.map { it.song.toChild(it.rating) } }
        }

    /**
     * Java bridge, read-only (D-5): the cached album [albumId] of the active server, with extras and
     * without tracks, delivered to [callback] on the main thread. The callback gets null when there
     * is no active server, [offlineEnabled] is false, Room has no such album, or the read fails.
     * Nothing is written and no revalidation is started.
     */
    fun cachedAlbumAsync(albumId: String, callback: Consumer<AlbumID3?>) {
        scope.launch {
            val album = readCached<AlbumID3?>(null) { serverId ->
                val entity = albumDao.getAlbum(serverId, albumId)
                withContext(dispatchers.default) { entity?.toAlbumID3(includeExtras = true) }
            }
            withContext(dispatchers.main) { callback.accept(album) }
        }
    }

    /** Runs [read] for the active server, or returns [none] without a server, with the kill switch off, or on failure. */
    private suspend fun <T> readCached(none: T, read: suspend (serverId: String) -> T): T {
        if (!offlineEnabled) return none
        return try {
            val serverId = withContext(dispatchers.io) { currentServerId() } ?: return none
            read(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "cached read failed (${e.javaClass.simpleName})")
            none
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    /** Existence check on IO, outside any transaction: [ServerDao] is a blocking Java DAO. */
    private suspend fun serverExists(serverId: String): Boolean =
        withContext(dispatchers.io) { serverDao.getById(serverId) != null }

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

    private fun RemoteError.isAlbumNotFound(): Boolean = this is RemoteError.Subsonic && subsonicCode == NOT_FOUND

    private companion object {
        const val TAG = "AlbumLibraryRepo"
        const val ORDER = "alphabeticalByName"
        const val PAGE_SIZE = 500
        const val CATALOGUE_DEBOUNCE_MS = 300L
        const val NOT_FOUND = 70

        /** The first year Flashback looks at, as before (its two requests started at 1900). */
        const val FIRST_YEAR = 1900

        val NO_YEARS = YearRange(null, null)

        val NO_SESSION_STATE = AlbumCatalogueUiState(
            mode = CatalogueMode.NO_SESSION,
            albums = emptyList(),
            isRefreshing = false,
            freshness = Freshness.NEVER,
            lastSuccessAt = null,
            lastErrorCode = null,
        )
    }
}
