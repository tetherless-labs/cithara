package com.gesaracino.cithara.library.artist

import kotlinx.coroutines.flow.drop;
import kotlinx.coroutines.flow.filter;
import kotlinx.coroutines.flow.merge;
import kotlinx.coroutines.flow.MutableSharedFlow;
import kotlinx.coroutines.channels.BufferOverflow;
import kotlinx.coroutines.CompletableDeferred;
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
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.dao.LibrarySongWithRating
import com.gesaracino.cithara.database.userstate.UserItemStateDao
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.album.CatalogueMode
import com.gesaracino.cithara.library.album.toAlbumID3
import com.gesaracino.cithara.library.album.toChild
import com.gesaracino.cithara.library.album.toEntity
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
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import kotlin.random.Random

/**
 * Artist catalogue and artist page data for the UI, backed by the Room library cache
 * (stale-while-revalidate). It is the artist twin of
 * [com.gesaracino.cithara.library.album.AlbumLibraryRepository] and follows the same rules.
 *
 * Reads come from Room first. Observing the artist index or an artist page also launches a
 * background revalidation in [scope] (D-1); [SyncPolicy] (TTL, cool-down) and [SyncCoordinator]
 * (single-flight) make repeated triggers cheap, and leaving the screen never cancels a sync.
 * Errors never clear cached data.
 *
 * Without a `server` row, or with [offlineEnabled] false, the repository runs **network-only**
 * (D-6): it reads from the server in memory through [sessionRemote] and persists nothing.
 *
 * The albums of an artist are stored as album list entries with the list key
 * [albumsListKey]; they are not folder-scoped (D-2). Those entries also keep the albums out of the
 * album catalogue's orphan sweep (F-9).
 *
 * Kotlin callers use the `Flow` and `suspend` API. Java callers use [artistDetailLiveData],
 * [refreshArtistAsync], [indexSampleLiveData], [refreshArtistIndexAsync] and the read-only
 * fallbacks [cachedArtistAsync] and [cachedArtistSongsAsync]. Logs contain codes
 * and counts only, never URLs or credentials.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class ArtistLibraryRepository(
    private val artistDao: LibraryArtistDao,
    private val albumDao: LibraryAlbumDao,
    private val songDao: LibrarySongDao,
    private val serverDao: ServerDao,
    private val stateStore: SyncStateStore,
    private val policy: SyncPolicy,
    private val coordinator: SyncCoordinator,
    private val indexSynchronizer: ArtistIndexSynchronizer,
    private val remoteFactory: LibraryRemoteProvider,
    private val tx: TransactionRunner,
    private val activeServerId: StateFlow<String?> = ActiveServer.serverId,
    private val folderIdFor: (String) -> String? = { Preferences.getActiveMusicFolderId(it) },
    private val sessionRemote: () -> LibraryRemoteDataSource = {
        LibraryRemoteDataSource(SubsonicLibraryApi(App.getSubsonicClientInstance(false)))
    },
    private val offlineEnabled: Boolean = LibraryFeatureFlags.OFFLINE_ARTISTS,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val reconnects: StateFlow<Long> = ReconnectRevalidator.NEVER_RECONNECTS,
    private val isOffline: () -> Boolean = { false },
    /** What holds back a refresh the user asked for ([RefreshOrigin.USER]). */
    private val hasNoNetwork: () -> Boolean = isOffline,
    private val favoriteDao: FavoriteDao? = null,
    private val userItemStateDao: UserItemStateDao? = null,
) : ArtistCatalogueSource {
    /**
     * Refreshes the cached flows that are collected when offline mode ends (P6-T4): failed keys
     * with force, the others TTL-aware. `LibraryGraph` passes the offline-mode
     * reconnect count as [reconnects].
     */
    private val reconnect = ReconnectRevalidator(reconnects, scope, stateStore::get, coordinator::isForcedPassRunning)

    fun onServerChanged(serverId: String) = reconnect.onServerChanged(serverId)

    suspend fun cancelServerChanges(serverId: String) = reconnect.cancelServerChanges(serverId)

    /** `(serverId, artistId)` of artists the server reported as gone (code 70) in this process (D-8). */
    private val removed = MutableStateFlow<Set<Pair<String, String>>>(emptySet())

    // ---------------------------------------------------------------------------------------
    // Artist index (catalogue)
    // ---------------------------------------------------------------------------------------

    /**
     * The artist index of the active server. Re-evaluated whenever the active server changes or
     * [reload] emits (for example after a music folder change); the previous server's flow is
     * cancelled, so rows of another server are never emitted afterwards.
     *
     * - no active server: [CatalogueMode.NO_SESSION]
     * - no `server` row, or [offlineEnabled] false: [CatalogueMode.NETWORK_ONLY]
     * - otherwise [CatalogueMode.CACHED]: Room first, then a background revalidation (D-1).
     *   Table invalidations without a change are dropped (D-2), the first emission is immediate
     *   and later ones are debounced by 300 ms.
     */
    override fun observeArtistIndex(reload: Flow<Unit>): Flow<ArtistCatalogueUiState> =
        combine(activeServerId, reload) { serverId, _ -> serverId }
            .flatMapLatest { serverId -> indexFor(serverId) }

    /** One pull of a network-only index, and its answer for the collections that show it: null when it delivers none. */
    private class IndexPull(val serverId: String, val folderId: String?) {
        val answer = CompletableDeferred<RemoteResult<List<ArtistID3>>?>()
    }
    private val indexPulls = MutableSharedFlow<IndexPull>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private fun indexFor(serverId: String?): Flow<ArtistCatalogueUiState> = flow {
        when {
            serverId == null -> emit(NO_SESSION_STATE)
            !offlineEnabled || !serverExists(serverId) -> emitAll(networkOnlyIndex(serverId))
            else -> emitAll(cachedIndex(serverId))
        }
    }

    private class IndexSnapshot(
        val entities: List<LibraryArtistEntity>,
        val state: LibrarySyncStateEntity?,
        val running: Boolean,
    )

    private suspend fun cachedIndex(serverId: String): Flow<ArtistCatalogueUiState> {
        val folderId = withContext(dispatchers.io) { folderIdFor(serverId) }
        val scopeName = SyncScopes.folder(folderId)
        val key = SyncKey(serverId, SyncResource.ARTIST_INDEX, scopeName)
        val listKey = ArtistIndexSynchronizer.listKey(scopeName)

        // D-2: de-duplicate the entity lists (data classes) before they are mapped to ArtistID3.
        val snapshots = combine(
            artistDao.observeList(serverId, listKey).distinctUntilChanged(),
            stateStore.observe(key),
            coordinator.running.map { key in it }.distinctUntilChanged(),
        ) { entities, state, running -> IndexSnapshot(entities, state, running) }

        // Per collection, and only touched by the single collector of this flow.
        var upstreamCount = 0
        var mappedFrom: List<LibraryArtistEntity>? = null
        var mapped: List<ArtistID3> = emptyList()

        return snapshots
            // The first emission is immediate, later ones are debounced.
            .debounce { if (upstreamCount++ == 0) 0L else INDEX_DEBOUNCE_MS }
            .map { snapshot ->
                // Remap only when the rows changed, not on state changes.
                if (snapshot.entities !== mappedFrom) {
                    mapped = withContext(dispatchers.default) { snapshot.entities.map { it.toArtistID3() } }
                    mappedFrom = snapshot.entities
                }
                ArtistCatalogueUiState(
                    mode = CatalogueMode.CACHED,
                    artists = mapped,
                    isRefreshing = snapshot.running,
                    freshness = policy.freshness(snapshot.state, clock()),
                    lastSuccessAt = snapshot.state?.lastSuccessAt,
                    lastErrorCode = snapshot.state?.lastError,
                )
            }
            .conflate()
            // D-1: observing triggers a revalidation in the application scope.
            .onStart { scope.launch { if (!isOffline()) indexSynchronizer.sync(serverId, folderId, force = false) } }
            .let { reconnect.track(key, it) { force -> if (!isOffline()) indexSynchronizer.sync(serverId, folderId, force) else null } }
    }

    /**
     * The index in memory. A collection reads it for itself when it starts and, if it started offline, after the
     * reconnect. It also shows what a pull reads ([pullArtistIndex]) that started while it was collected. The read that
     * started last wins: an older one is cancelled, so its answer never takes the place of a newer one. A read that got
     * no list keeps the artists of the last one.
     */
    private fun networkOnlyIndex(serverId: String): Flow<ArtistCatalogueUiState> {
        // Per collection, and only touched by the single collector of this flow.
        var artists = emptyList<ArtistID3>()
        var followed: IndexPull? = null
        val held = { RefreshOrigin.AUTOMATIC.isHeldBack(hasNoNetwork, isOffline) }
        // A pull to follow, or null for a read of the collection's own.
        val reads = merge(
            indexPulls.filter { pull ->
                pull.serverId == serverId && pull.folderId == withContext(dispatchers.io) { folderIdFor(serverId) }
            },
            reconnects.take(if (held()) 2 else 1).drop(1).map<Long, IndexPull?> { null },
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
                        emit(networkOnlyState(artists, refreshing = false, errorCode = null))
                        return@flow
                    }
                    Log.d(TAG, "artist index: network-only mode")
                    emit(networkOnlyState(artists, refreshing = true, errorCode = null))
                    fetchIndex(withContext(dispatchers.io) { folderIdFor(serverId) })
                }
                emit(
                    when (result) {
                        is RemoteResult.Success -> {
                            artists = result.value
                            Log.d(TAG, "artist index: network-only artists=${artists.size}")
                            networkOnlyState(artists, refreshing = false, errorCode = null)
                        }
                        is RemoteResult.Failure -> networkOnlyState(artists, refreshing = false, errorCode = result.error.code)
                    },
                )
            }
        }
    }

    private suspend fun fetchIndex(folderId: String?): RemoteResult<List<ArtistID3>> {
        val remote = openSession() ?: return RemoteResult.Failure(RemoteError.Malformed)
        return when (val result = remote.getArtistIndex(folderId)) {
            is RemoteResult.Success -> RemoteResult.Success(result.value.artists)
            is RemoteResult.Failure -> result
        }
    }

    private fun networkOnlyState(artists: List<ArtistID3>, refreshing: Boolean, errorCode: String?) =
        ArtistCatalogueUiState(
            mode = CatalogueMode.NETWORK_ONLY,
            artists = artists,
            isRefreshing = refreshing,
            freshness = if (errorCode == null && !refreshing) Freshness.FRESH else Freshness.NEVER,
            lastSuccessAt = if (errorCode == null && !refreshing) clock() else null,
            lastErrorCode = errorCode,
        )

    override suspend fun pullArtistIndex(): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (hasNoNetwork()) return SyncOutcome.Skipped("offline")
        if (offlineEnabled && serverExists(serverId)) return refreshArtistIndex(force = true, origin = RefreshOrigin.USER)
        val pull = IndexPull(serverId, withContext(dispatchers.io) { folderIdFor(serverId) })
        indexPulls.tryEmit(pull)
        try {
            val result = fetchIndex(pull.folderId)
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

    /**
     * Brings the artist index of the active server up to date. [force] ignores freshness, the
     * cool-down and the change token; [origin] says who asked, and with it what holds the pass
     * back. Returns `Skipped` when there is no active server or the repository is network-only.
     */
    override suspend fun refreshArtistIndex(force: Boolean, origin: RefreshOrigin): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (origin.isHeldBack(hasNoNetwork, isOffline)) return SyncOutcome.Skipped("offline")
        if (!offlineEnabled) return SyncOutcome.Skipped("network-only")
        return indexSynchronizer.sync(serverId, folderIdFor(serverId), force)
    }

    /**
     * The Artists section of the Library tab: [size] artists picked at random from the index of
     * the active server, plus the outcome of the load. It is [observeArtistIndex] underneath, so
     * observing it launches the normal revalidation (D-1), subject to the policy and single-flight,
     * and the network-only mode keeps working (D-6).
     *
     * The pick is a pure function of the artist list and [seed]: it does not change when only the
     * sync state does (refreshing, freshness, error), nor when the flow is collected again. It is
     * made again only when the cached list changes. Pass another [seed] to reshuffle.
     *
     * [reload] is passed to [observeArtistIndex]: emit to read the music folder again.
     */
    fun observeIndexSample(size: Int, seed: Long, reload: Flow<Unit> = flowOf(Unit)): Flow<ArtistSample> = flow {
        // Per collection, and only touched by the single collector of this flow.
        var pickedFrom: List<ArtistID3>? = null
        var picked: List<ArtistID3> = emptyList()
        emitAll(
            observeArtistIndex(reload).map { state ->
                if (state.artists !== pickedFrom) {
                    pickedFrom = state.artists
                    picked = withContext(dispatchers.default) { state.artists.shuffled(Random(seed)).take(size) }
                }
                ArtistSample(
                    artists = picked,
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

    // ---------------------------------------------------------------------------------------
    // Artist detail
    // ---------------------------------------------------------------------------------------

    /**
     * The artist [artistId] of the active server with its albums. Like the index, observing it
     * launches a background revalidation (D-1), and switching the active server restarts the flow.
     * See [AlbumsState] for the rules of `albumsState`. The albums are mapped with extras (D-7).
     */
    fun observeArtistDetail(artistId: String): Flow<ArtistDetail> =
        activeServerId.flatMapLatest { serverId -> detailFor(serverId, artistId) }

    private fun detailFor(serverId: String?, artistId: String): Flow<ArtistDetail> = flow {
        when {
            serverId == null -> emit(ArtistDetail(null, emptyList(), AlbumsState.UNAVAILABLE))
            !offlineEnabled || !serverExists(serverId) -> emitAll(networkOnlyDetail(artistId))
            else -> emitAll(cachedDetail(serverId, artistId))
        }
    }

    private fun cachedDetail(serverId: String, artistId: String): Flow<ArtistDetail> {
        val key = SyncKey(serverId, SyncResource.ARTIST_DETAIL, artistId)
        val removedKey = serverId to artistId
        // D-2 again: entity flows are de-duplicated before mapping. Mapping happens once per change.
        val artist = artistDao.observeArtist(serverId, artistId)
            .distinctUntilChanged()
            .map { entity -> withContext(dispatchers.default) { entity?.toArtistID3() } }
        val albums = albumDao.observeList(serverId, albumsListKey(artistId))
            .distinctUntilChanged()
            .map { rows -> withContext(dispatchers.default) { rows.map { it.toAlbumID3(includeExtras = true) } } } // D-7
        return combine(
            artist,
            albums,
            stateStore.observe(key),
            coordinator.running.map { key in it }.distinctUntilChanged(),
            removed.map { removedKey in it }.distinctUntilChanged(),
        ) { artistValue, albumValues, state, running, isRemoved ->
            val albumsState = albumsState(state, running, isRemoved)
            // D-3: album rows without a successful artist fetch are partial (for example starred albums only).
            // The saved albums of this artist, for a page that cannot load it: never in [ArtistDetail.albums] (D-3).
            val saved = if (albumsState == AlbumsState.UNAVAILABLE) savedAlbumsOf(serverId, artistId) else emptyList()
            ArtistDetail(artistValue, if (albumsState == AlbumsState.AVAILABLE) albumValues else emptyList(), albumsState, saved)
        }
            .distinctUntilChanged()
            .onStart { scope.launch { refreshArtist(artistId, force = false) } }
            .let { reconnect.track(key, it) { force -> coordinator.run(key, force) { runArtistRefresh(key, force) } } }
    }

    /** The saved albums whose artist is [artistId] on [serverId]; empty when the read fails. */
    private suspend fun savedAlbumsOf(serverId: String, artistId: String): List<AlbumID3> =
        try {
            val rows = withContext(dispatchers.io) { albumDao.getAlbumsOfArtist(serverId, artistId) }
            withContext(dispatchers.default) { rows.map { it.toAlbumID3(includeExtras = true) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "saved albums read failed (${e.javaClass.simpleName})")
            emptyList()
        }

    /**
     * D-3 completeness rule: the albums are [AlbumsState.AVAILABLE] only once the artist fetch
     * (`ARTIST_DETAIL`) has succeeded. Album rows can exist without it (albums saved because they
     * are starred or listed elsewhere), and such a partial list is never shown as the artist's.
     */
    private fun albumsState(
        state: LibrarySyncStateEntity?,
        running: Boolean,
        isRemoved: Boolean,
    ): AlbumsState = when {
        isRemoved -> AlbumsState.REMOVED
        state?.lastSuccessAt != null -> AlbumsState.AVAILABLE
        running || state?.lastAttemptAt == null -> AlbumsState.LOADING
        else -> AlbumsState.UNAVAILABLE
    }

    private fun networkOnlyDetail(artistId: String): Flow<ArtistDetail> = flow {
        Log.d(TAG, "artist detail: network-only mode")
        emit(ArtistDetail(null, emptyList(), AlbumsState.LOADING))
        val remote = openSession()
        when (val result = remote?.getArtist(artistId)) {
            is RemoteResult.Success ->
                emit(ArtistDetail(result.value, result.value.albums.orEmpty().filter { it.id != null }, AlbumsState.AVAILABLE))
            is RemoteResult.Failure ->
                emit(ArtistDetail(null, emptyList(), if (result.error.isArtistNotFound()) AlbumsState.REMOVED else AlbumsState.UNAVAILABLE))
            null -> emit(ArtistDetail(null, emptyList(), AlbumsState.UNAVAILABLE))
        }
    }

    /**
     * Fetches the artist [artistId] of the active server and stores the artist, its albums, the
     * album list entries [albumsListKey] and the `ARTIST_DETAIL` bookkeeping in one transaction.
     * Unless [force], it is skipped while fresh (24 h) or inside the failure cool-down.
     *
     * - success: artist, albums, entries and success state are written atomically
     * - Subsonic error 70: the artist is deleted from the cache and flagged as removed (D-8); its
     *   albums are kept, because other lists may reference them
     * - any other failure: the failure is recorded, cached rows are kept
     */
    suspend fun refreshArtist(artistId: String, force: Boolean): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped("no-session")
        if (!offlineEnabled) return SyncOutcome.Skipped("network-only")
        val key = SyncKey(serverId, SyncResource.ARTIST_DETAIL, artistId)
        return coordinator.run(key, force) { runArtistRefresh(key, force) }
    }

    private suspend fun runArtistRefresh(key: SyncKey, force: Boolean): SyncOutcome {
        val serverId = key.serverId
        val artistId = key.scope
        val state = stateStore.get(key)
        val startedAt = clock()
        val ratingVersion = RatingConfirmationVersion.current(serverId) // before any request: see recordServerRatings
        if (!force) {
            if (!policy.shouldAttempt(state, startedAt, false)) return artistSkipped("cooldown")
            if (policy.freshness(state, startedAt) == Freshness.FRESH) return artistSkipped("fresh")
        }
        val favoriteVersion = FavoriteMutationVersion.current(serverId)
        val remote = remoteFactory.forServer(serverId) ?: return artistSkipped("no-server")
        stateStore.beginAttempt(key)

        return when (val result = remote.getArtist(artistId)) {
            is RemoteResult.Success -> {
                val artist = result.value
                artist.id = artistId // the requested id is the cache key, whatever the server echoes
                val now = clock()
                val listKey = albumsListKey(artistId)
                val artistEntity = artist.toEntity(serverId, now)
                // With an album without an id the list is not whole: the saved albums it does not name stay, after it.
                val whole = LibraryRemoteDataSource.allHaveAnId(artist.albums) { it.id }
                val albums = artist.albums.orEmpty().filter { !it.id.isNullOrBlank() }
                val albumEntities = albums.map { it.toEntity(serverId, now) }
                val named = albums.map { it.id!! }
                val kept = if (whole) emptyList() else albumDao.observeList(serverId, listKey).first().map { it.id } - named.toSet()
                val entries = (named + kept).mapIndexed { index, id ->
                    LibraryAlbumListEntryEntity(serverId, listKey, id, index, 0L)
                }
                // The existence check cannot run inside the transaction: Room rejects blocking DAO
                // calls (ServerDao is a Java DAO) there. A server deleted after this check is
                // harmless: the purge cancels and joins this job before it deletes.
                if (!serverExists(serverId)) return artistSkipped("server-gone")
                val committed = tx.run {
                    if (FavoriteMutationVersion.current(serverId) != favoriteVersion) return@run false
                    artistDao.upsertArtists(listOf(artistEntity))
                    albumDao.upsertAlbums(albumEntities)
                    userItemStateDao?.recordServerRatings(serverId, RatingItemType.ALBUM.name, albums.map { it.id!! to it.userRating }, ratingVersion)
                    artistDao.replaceArtistAlbums(serverId, listKey, entries)
                    favoriteDao?.getPendingForServer(serverId)?.groupBy { it.itemKey() }?.values?.forEach { rows ->
                        val row = rows.maxBy { it.timestamp }
                        val value = if (row.toStar) row.timestamp else null
                        if (row.artistId == artistId) artistDao.setStarred(serverId, artistId, value)
                        row.albumId?.let { albumDao.setStarred(serverId, it, value) }
                    }
                    stateStore.markSuccess(key, fullPass = true, changeToken = null)
                    true
                }
                if (!committed) return artistSkipped("favorite-changed")
                removed.update { it - (serverId to artistId) }
                Log.d(TAG, "artist synced: albums=${albumEntities.size} ms=${clock() - startedAt}")
                SyncOutcome.Success
            }
            is RemoteResult.Failure -> {
                if (result.error.isArtistNotFound()) {
                    // Flag first so observers go straight to REMOVED, then drop the cached rows.
                    // The albums stay: other lists may reference them, and the next album sweep
                    // removes the true orphans.
                    removed.update { it + (serverId to artistId) }
                    artistDao.deleteArtistCascade(serverId, artistId, albumsListKey(artistId))
                    Log.d(TAG, "artist removed on the server (code 70)")
                } else {
                    stateStore.markFailure(key, result.error)
                    Log.d(TAG, "artist sync failed: ${result.error.code}")
                }
                SyncOutcome.Failed(result.error, result.noAnswer)
            }
        }
    }

    private fun artistSkipped(reason: String): SyncOutcome {
        Log.d(TAG, "artist sync skipped: $reason")
        return SyncOutcome.Skipped(reason)
    }

    // ---------------------------------------------------------------------------------------
    // Java bridges
    // ---------------------------------------------------------------------------------------

    /** Java bridge: [observeIndexSample] as a [LiveData]. A new call starts a new subscription, which reads the music folder again. */
    fun indexSampleLiveData(size: Int, seed: Long): LiveData<ArtistSample> =
        observeIndexSample(size, seed).asLiveData()

    /** Java bridge: launches [refreshArtistIndex] in the repository scope and returns at once. */
    fun refreshArtistIndexAsync(force: Boolean) {
        val serverId = activeServerId.value ?: return
        val folderId = folderIdFor(serverId)
        if (!isOffline() && offlineEnabled) scope.launch { indexSynchronizer.sync(serverId, folderId, force) }
    }

    /**
     * Java bridge for a pass with a result: runs [refreshArtistIndex] in the repository scope and
     * delivers the outcome to [callback] on the main thread, exactly once. [origin] says who
     * asked: a pull is held back only without a device network (`Skipped("offline")`). An
     * unexpected exception is reported as `Failed(Malformed)`.
     */
    fun refreshArtistIndexAsync(force: Boolean, origin: RefreshOrigin, callback: Consumer<SyncOutcome>) {
        scope.launch {
            val outcome = try {
                refreshArtistIndex(force, origin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "forced artist index refresh failed (${e.javaClass.simpleName})")
                SyncOutcome.Failed(RemoteError.Malformed)
            }
            withContext(dispatchers.main) { callback.accept(outcome) }
        }
    }

    /** Java bridge: [observeArtistDetail] as a [LiveData]. */
    fun artistDetailLiveData(artistId: String): LiveData<ArtistDetail> = observeArtistDetail(artistId).asLiveData()

    /** Java bridge: launches [refreshArtist] (`force = false`) in the repository scope and returns at once. */
    fun refreshArtistAsync(artistId: String) {
        scope.launch { refreshArtist(artistId, force = false) }
    }

    /**
     * Java bridge for the user's pull-to-refresh: runs [refreshArtist] with `force = true` (it
     * ignores freshness and the failure cool-down) in the repository scope and delivers the
     * outcome to [callback] on the main thread, exactly once. An unexpected exception is reported
     * as `Failed(Malformed)`, as `SyncCoordinator` does, so the caller's spinner always ends.
     */
    fun refreshArtistForcedAsync(artistId: String, callback: Consumer<SyncOutcome>) {
        scope.launch {
            val outcome = try {
                refreshArtist(artistId, force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "forced artist refresh failed (${e.javaClass.simpleName})")
                SyncOutcome.Failed(RemoteError.Malformed)
            }
            withContext(dispatchers.main) { callback.accept(outcome) }
        }
    }

    /**
     * Java bridge, read-only (D-5): the saved artist [artistId] of the active server, mapped as the
     * artist page maps it ([toArtistID3]: id, name, cover, album count, star; no albums), delivered
     * to [callback] on the main thread. It is what a link to an artist opens the page with when the
     * server cannot answer. The callback gets null when there is no active server, [offlineEnabled]
     * is false, Room has no such artist for the active server, or the read fails. Nothing is
     * written and no revalidation is started.
     */
    fun cachedArtistAsync(artistId: String, callback: Consumer<ArtistID3?>) {
        scope.launch {
            val artist = readCached<ArtistID3?>(null) { serverId ->
                val entity = artistDao.getArtist(serverId, artistId)
                withContext(dispatchers.default) { entity?.toArtistID3() }
            }
            withContext(dispatchers.main) { callback.accept(artist) }
        }
    }

    /**
     * Java bridge, read-only (D-5): the cached songs of the artist [artistId] for the active
     * server, delivered to [callback] on the main thread. It is the offline fallback of the online
     * artist song calls (artist shuffle, "all songs" of an artist).
     *
     * The songs are those cached for the albums of the album list [albumsListKey] (written by the
     * artist page refresh), filtered by [ArtistSongFilter] against [artistId] and [artistName]
     * (when [artistName] is null, the cached artist's name is used). With [limit] > 0 the result is
     * shuffled and cut to [limit]; otherwise it holds every song, in album list order and then
     * track order. Only albums whose own fetch (`ALBUM_DETAIL`) succeeded (their album page was
     * opened online) contribute songs (D-3, DV-3): track rows can exist without it, for example
     * songs saved because they are starred, and those do not make up the artist's songs.
     *
     * The callback gets an empty list, never null, when there is no active server, [offlineEnabled]
     * is false, or Room has nothing for the artist. The list is new on every call, so callers may
     * reorder it. A read failure is reported as empty. Nothing is written and no revalidation is
     * started.
     */
    fun cachedArtistSongsAsync(artistId: String, artistName: String?, limit: Int, callback: Consumer<List<Child>>) {
        scope.launch {
            val songs = cachedArtistSongs(artistId, artistName, limit)
            withContext(dispatchers.main) { callback.accept(songs) }
        }
    }

    /**
     * The suspending form of [cachedArtistSongsAsync], with the same rules (D-3, DV-3, the
     * compilation filter, [limit]), for Kotlin callers such as the starred downloads. Read-only,
     * and never throws except for the caller's own cancellation. The list is new on every call.
     */
    suspend fun cachedArtistSongs(artistId: String, artistName: String?, limit: Int): List<Child> =
        readCached(emptyList()) { serverId ->
            // One-shot reads: the first emission of each flow, no long-lived observer.
            val albums = albumDao.observeList(serverId, albumsListKey(artistId)).first()
            val rows = ArrayList<LibrarySongWithRating>()
            for (album in albums) {
                val detail = stateStore.get(SyncKey(serverId, SyncResource.ALBUM_DETAIL, album.id))
                if (detail?.lastSuccessAt != null) rows += songDao.observeAlbumTracks(serverId, album.id).first()
            }
            val targetName = artistName ?: artistDao.getArtist(serverId, artistId)?.name
            withContext(dispatchers.default) {
                val kept = rows.map { it.song.toChild(it.rating) }
                    .filter { ArtistSongFilter.keep(it, artistId, targetName) }
                if (limit > 0) kept.shuffled().take(limit) else kept
            }
        }

    /**
     * The ids of the albums stored for [artistId] by [refreshArtist], in the server's order. Read-only,
     * empty without an active server, with the kill switch off, or when nothing is stored. Used to
     * refresh each album before [cachedArtistSongs] reads them.
     */
    suspend fun cachedArtistAlbumIds(artistId: String): List<String> =
        readCached(emptyList()) { serverId ->
            albumDao.observeList(serverId, albumsListKey(artistId)).first().map { it.id }
        }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    /** Runs [read] for the active server, or returns [none] without a server, with the kill switch off, or on failure. */
    private suspend fun <T> readCached(none: T, read: suspend (serverId: String) -> T): T {
        if (!offlineEnabled) return none
        return try {
            val serverId = activeServerId.value ?: return none
            read(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "cached read failed (${e.javaClass.simpleName})")
            none
        }
    }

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

    private fun RemoteError.isArtistNotFound(): Boolean = this is RemoteError.Subsonic && subsonicCode == NOT_FOUND

    companion object {
        private const val TAG = "ArtistLibraryRepo"
        private const val INDEX_DEBOUNCE_MS = 300L
        private const val NOT_FOUND = 70

        /** The `library_album_list_entry.list_key` of the albums of [artistId] (D-2). */
        fun albumsListKey(artistId: String): String = "artist|$artistId"

        private val NO_SESSION_STATE = ArtistCatalogueUiState(
            mode = CatalogueMode.NO_SESSION,
            artists = emptyList(),
            isRefreshing = false,
            freshness = Freshness.NEVER,
            lastSuccessAt = null,
            lastErrorCode = null,
        )
    }
}
