package com.gesaracino.cithara.library


import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.util.Log
import androidx.preference.PreferenceManager
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumExtrasStore
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.artist.ArtistExtrasStore
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.library.genre.GenreIndexSynchronizer
import com.gesaracino.cithara.library.catalogue.CatalogueRepository
import com.gesaracino.cithara.library.sync.ReconnectRevalidator
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.library.playlist.LegacyPlaylistAssigner
import com.gesaracino.cithara.library.plays.PlayFlushWork
import com.gesaracino.cithara.library.songlist.SavedSongListStore
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.starred.StarredDownloads
import com.gesaracino.cithara.library.starred.StarredRepository
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.BackgroundSyncController
import com.gesaracino.cithara.library.sync.CatchUpRouter
import com.gesaracino.cithara.library.sync.LibrarySyncRunner
import com.gesaracino.cithara.library.sync.PreferencesAppliedSpecStore
import com.gesaracino.cithara.library.sync.SharedPreferencesSyncSettings
import com.gesaracino.cithara.library.sync.SyncScheduler
import com.gesaracino.cithara.library.sync.WorkManagerSyncScheduler
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Manual dependency graph of the offline library (ADR-07). Everything is lazy: nothing is
 * created until first use, and nothing may touch this object before `App.onCreate`. The
 * process-wide collectors are not started here but by [LibraryRuntime.start].
 */
@OptIn(markerClass = [UnstableApi::class])
object LibraryGraph {
    private const val TAG = "LibraryGraph"
    private const val NETWORK_ONLY = "network-only"

    /** What holds back a refresh the user asked for; everything else waits for the offline mode. */
    private val hasNoNetwork: () -> Boolean = { !NetworkGraph.offlineMode.isDeviceConnected() }

    val database: AppDatabase by lazy { AppDatabase.getInstance() }
    val syncPolicy: SyncPolicy by lazy { SyncPolicy() }
    val syncStateStore: SyncStateStore by lazy { SyncStateStore(database.librarySyncStateDao()) }
    val syncCoordinator: SyncCoordinator by lazy {
        SyncCoordinator(
            onRetryableFailure = catchUpRouter::onRetryableFailure,
            onOutcome = signInSignals::onSyncOutcome,
        )
    }

    /** Reports sign-in evidence (sync and outbox answers) to `NetworkGraph.serverReachability`. */
    val signInSignals: com.gesaracino.cithara.core.network.SignInSignals by lazy {
        com.gesaracino.cithara.core.network.SignInSignals()
    }

    /**
     * Resumes changes paused for sign-in when the active server's sign-in flag clears, and once at
     * process start. Run by [LibraryRuntime.start]; see [com.gesaracino.cithara.library.outbox.OutboxAuthResume].
     */
    val outboxAuthResume: com.gesaracino.cithara.library.outbox.OutboxAuthResume by lazy {
        com.gesaracino.cithara.library.outbox.OutboxAuthResume(
            signInCleared = NetworkGraph.serverReachability.signInCleared,
            activeServerId = ActiveServer::current,
            resume = { serverId -> outboxStore.resumeAuthentication(serverId, System.currentTimeMillis()) },
            // Likes and plays have no `auth` state: when the flag clears, request every kind of delivery.
            // requestPlayFlush recovers legacy plays and then calls requestOutboxWork, so that is not repeated.
            requestDelivery = {
                requestFavoriteFlush()
                requestPlayFlush()
            },
        )
    }

    /**
     * Routes a retryable sync failure to the job that catches up (D-3). The controller and the
     * scheduler are resolved when a failure happens, never while the coordinator is built.
     */
    val catchUpRouter: CatchUpRouter by lazy {
        CatchUpRouter(
            activeServerId = ActiveServer::current,
            networkType = { backgroundSyncController.currentNetworkType() },
            requestCatchUp = { serverId, type -> syncScheduler.requestCatchUp(serverId, type) },
            requestFavoriteFlush = { syncScheduler.requestFavoriteFlush() },
            requestPlayFlush = { syncScheduler.requestPlayFlush() },
        )
    }

    /** The WorkManager scheduler of the background work (P6-T2). */
    val syncScheduler: SyncScheduler by lazy { WorkManagerSyncScheduler(App.getContext()) }

    /** Decides which background jobs exist. Started by [LibraryRuntime.start]. */
    val backgroundSyncController: BackgroundSyncController by lazy {
        BackgroundSyncController(
            activeServerId = ActiveServer.serverId,
            settings = SharedPreferencesSyncSettings(PreferenceManager.getDefaultSharedPreferences(App.getContext())),
            appliedSpec = PreferencesAppliedSpecStore,
            scheduler = syncScheduler,
        )
    }
    val remoteFactory: LibraryRemoteDataSourceFactory by lazy { LibraryRemoteDataSourceFactory(database.serverDao()) }
    val transactionRunner: TransactionRunner by lazy { RoomTransactionRunner(database) }
    @Volatile private var albumChanges: AlbumLibraryRepository? = null
    @Volatile private var artistChanges: ArtistLibraryRepository? = null
    @Volatile private var starredChanges: StarredRepository? = null
    @Volatile private var genreCatalogueChanges: CatalogueRepository<Genre>? = null
    @Volatile private var playlistCatalogueChanges: CatalogueRepository<com.gesaracino.cithara.subsonic.models.Playlist>? = null

    @get:JvmStatic
    val serverChangeCounter: ServerChangeCounter by lazy { ServerChangeCounter() }

    /** Feature handlers are registered when their durable write paths are implemented. */
    val outboxStore by lazy {
        com.gesaracino.cithara.library.outbox.OutboxStore(database, serverChangeCounter, onEnqueued = ::requestOutboxWork,
            clientForServer = remoteFactory::clientForServer)
    }
    val ratingOutbox by lazy {
        com.gesaracino.cithara.library.rating.RatingOutbox(database, outboxStore, serverChangeCounter,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory))
    }
    val shareRevocation by lazy {
        com.gesaracino.cithara.library.shares.ShareRevocation(database.outboxDao(), outboxStore, serverChangeCounter,
            remoteFactory, com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory))
    }
    val shareMetadataOutbox by lazy {
        com.gesaracino.cithara.library.shares.ShareMetadataOutbox(database.outboxDao(), outboxStore, remoteFactory, serverChangeCounter,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory))
    }
    val bookmarkDeletion by lazy {
        com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox(database, outboxStore, serverChangeCounter,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory), remoteFactory)
    }
    val bookmarkPosition by lazy {
        com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox(database, serverChangeCounter, bookmarkDeletion,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory), ::requestOutboxWork)
    }
    val playReportOutbox by lazy {
        com.gesaracino.cithara.library.plays.PlayReportOutbox(database, outboxStore, serverChangeCounter,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory),
            { Preferences.isScrobblingEnabled() }, ::requestOutboxWork)
    }
    val playlistMetadataOutbox by lazy {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox(database, serverChangeCounter, playlistRevision,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory), ::requestOutboxWork,
            { server, epoch -> playlistCatalogueGateway.acceptedMutation(server, epoch, null) },
            onAuthenticationRequired = signInSignals::onWriteNeedsAuthentication,
            wakeAfterUndoWindow = { delayMillis ->
                // One timer started by the deletion, not a poll: the pass that was held for the Undo window runs.
                com.gesaracino.cithara.core.coroutines.AppCoroutines.applicationScope.launch {
                    kotlinx.coroutines.delay(delayMillis)
                    requestOutboxWork()
                }
            })
    }
    val queueSnapshotOutbox by lazy {
        com.gesaracino.cithara.library.queue.QueueSnapshotOutbox(database, serverChangeCounter,
            com.gesaracino.cithara.library.queue.QueueSnapshotReader(remoteFactory),
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory), ::requestOutboxWork,
            { Preferences.isSyncronizationEnabled() }, ::sendAfterQueueEdits)
    }
    private var queueEditSend: kotlinx.coroutines.Job? = null

    // One timer for a series of queue edits, restarted by each: not a poll, and the change waits in the outbox already.
    @Synchronized
    private fun sendAfterQueueEdits() {
        queueEditSend?.cancel()
        queueEditSend = AppCoroutines.applicationScope.launch {
            kotlinx.coroutines.delay(QUEUE_EDIT_SEND_DELAY_MILLIS)
            requestOutboxWork()
        }
    }
    val podcastOutbox by lazy {
        com.gesaracino.cithara.library.podcast.PodcastOutbox(database.outboxDao(), outboxStore, remoteFactory,
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory))
    }
    /** The radio cache's write counter, shared by the radio outbox (the bumps) and the station-list reads (OBR-004). */
    val radioRevision by lazy { com.gesaracino.cithara.library.radio.RadioRevision() }
    val radioOutbox by lazy {
        com.gesaracino.cithara.library.radio.RadioOutbox(database, serverChangeCounter,
            com.gesaracino.cithara.library.radio.RadioSnapshotReader(remoteFactory),
            com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory), radioRevision)
    }
    val outboxProcessor by lazy {
        com.gesaracino.cithara.library.outbox.OutboxProcessor(database.outboxDao(), outboxStore, serverChangeCounter,
            listOf(
                ratingOutbox,
                shareRevocation,
                shareMetadataOutbox,
                podcastOutbox,
                bookmarkDeletion,
                bookmarkPosition,
                playReportOutbox,
                queueSnapshotOutbox,
                radioOutbox,
            ),
            onAuthenticationRequired = signInSignals::onWriteNeedsAuthentication,
            onHeldRetry = ::scheduleHeldRetry)
    }

    /**
     * Sets (or, for nothing left, cancels) the one wake-up of the active server's retries (`outbox-held-retry`): the
     * earlier of [at], the outbox's next time (a backed-off row below its attempt limit), and
     * the likes' next delay. Rows that used up their attempts have none, so the wake-ups end by themselves.
     */
    private suspend fun scheduleHeldRetry(at: Long?) {
        if (!LibraryFeatureFlags.BACKGROUND_SYNC) return
        val server = ActiveServer.serverId.value
        // A like whose row is gone (discarded, purged) has no wake-up of its own.
        if (server != null) favoriteOutboxProcessor.forgetRowsWithoutRow(server)
        val likes = server?.let { favoriteOutboxProcessor.nextRetryInMillis(it) }
            ?.coerceAtLeast(com.gesaracino.cithara.library.outbox.OutboxProcessor.MIN_WAKE_UP_DELAY_MILLIS)
        val delay = listOfNotNull(at?.minus(System.currentTimeMillis())?.coerceAtLeast(0L), likes).minOrNull()
        if (delay == null) syncScheduler.cancelHeldRetry()
        else syncScheduler.scheduleHeldRetry(delay)
    }

    /** The likes' flush ended: the shared wake-up is worked out again from the outbox rows and the likes. */
    private fun onLikesFlushed(serverId: String) {
        AppCoroutines.applicationScope.launch { outboxProcessor.announceWakeUp(serverId) }
    }

    private val heldRetryWakeUp by lazy {
        com.gesaracino.cithara.library.outbox.HeldRetryWakeUp(
            activeServer = { ActiveServer.current() },
            probe = {
                NetworkGraph.serverReachability.probeNow(com.gesaracino.cithara.core.network.ProbeProfile.BACKGROUND)
                NetworkGraph.serverReachability.state.value != com.gesaracino.cithara.core.network.Reachability.UNREACHABLE
            },
            requestOutbox = ::requestOutboxWork,
            requestLikes = { favoriteOutboxProcessor.requestFlush() },
            postpone = { server ->
                favoriteOutboxProcessor.postponeUnanswered(server)
                outboxProcessor.postponeUnanswered(server)
            },
        )
    }

    /** One `outbox-held-retry` wake-up (see [com.gesaracino.cithara.library.outbox.HeldRetryWakeUp]). */
    suspend fun runWakeUp() = heldRetryWakeUp.run()

    /** A sign-in to [serverId] was accepted: clears the sign-in flag and resumes its paused changes. */
    @JvmStatic
    fun onOutboxAuthenticated(serverId: String) {
        // The downloads the gate held carry the old token: rebuilt with the new one (started first, off this thread).
        com.gesaracino.cithara.util.DownloadGate.onCredentialsRenewed(App.getContext(), serverId)
        signInSignals.onSignedIn(serverId)
        com.gesaracino.cithara.core.coroutines.AppCoroutines.applicationScope.launch {
            outboxStore.resumeAuthentication(serverId, System.currentTimeMillis())
        }
    }
    private const val QUEUE_EDIT_SEND_DELAY_MILLIS = 3_000L

    fun requestOutboxWork() {
        com.gesaracino.cithara.core.coroutines.AppCoroutines.applicationScope.launch {
            val server = ActiveServer.current()
            if (server != null && playlistMetadataOutbox.hasWork(server) && !NetworkGraph.offlineMode.current() && ActiveServer.current() == server) {
                playlistMetadataOutbox.run(server)
            }
            com.gesaracino.cithara.library.outbox.runOutboxInProcess(
                ActiveServer::current, { NetworkGraph.offlineMode.current() }, outboxProcessor,
            )
        }
        if (!LibraryFeatureFlags.BACKGROUND_SYNC) return
        try { syncScheduler.requestOutboxFlush() }
        catch (e: Exception) { Log.e(TAG, "outbox work not enqueued: ${e.javaClass.simpleName}") }
    }

    val catalogueSynchronizer: AlbumCatalogueSynchronizer by lazy {
        AlbumCatalogueSynchronizer(
            albumDao = database.libraryAlbumDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            policy = syncPolicy,
            coordinator = syncCoordinator,
            remoteFactory = remoteFactory,
            tx = transactionRunner,
            userItemStateDao = database.userItemStateDao(),
        )
    }
    val listSynchronizer: AlbumListSynchronizer by lazy {
        AlbumListSynchronizer(
            albumDao = database.libraryAlbumDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            policy = syncPolicy,
            coordinator = syncCoordinator,
            remoteFactory = remoteFactory,
            tx = transactionRunner,
            userItemStateDao = database.userItemStateDao(),
        )
    }
    val artistIndexSynchronizer: ArtistIndexSynchronizer by lazy {
        ArtistIndexSynchronizer(
            artistDao = database.libraryArtistDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            policy = syncPolicy,
            coordinator = syncCoordinator,
            remoteFactory = remoteFactory,
            tx = transactionRunner,
            changes = serverChangeCounter,
        )
    }
    val starredSynchronizer: StarredSynchronizer by lazy {
        StarredSynchronizer(
            albumDao = database.libraryAlbumDao(),
            artistDao = database.libraryArtistDao(),
            songDao = database.librarySongDao(),
            favoriteDao = database.favoriteDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            policy = syncPolicy,
            coordinator = syncCoordinator,
            remoteFactory = remoteFactory,
            tx = transactionRunner,
            currentServer = ActiveServer::current,
            changes = serverChangeCounter,
            userItemStateDao = database.userItemStateDao(),
        )
    }
    val playlistRevision by lazy { com.gesaracino.cithara.library.playlist.PlaylistRevision() }
    val playlistCatalogueStore by lazy { com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore(database) }
    val playlistCatalogueSynchronizer by lazy {
        com.gesaracino.cithara.library.playlist.PlaylistCatalogueSynchronizer(
            playlistCatalogueStore, syncStateStore, syncPolicy, syncCoordinator, remoteFactory,
            transactionRunner, serverChangeCounter, playlistRevision,
            { NetworkGraph.offlineMode.current() },
            hasNoNetwork = hasNoNetwork,
        )
    }
    @get:JvmStatic
    val playlistCatalogueGateway by lazy {
        com.gesaracino.cithara.library.playlist.PlaylistCatalogueGateway(
            playlistCatalogueSynchronizer, playlistRevision, serverChangeCounter,
            syncStateStore, transactionRunner, remoteFactory,
        )
    }
    val legacyPlaylistAssigner: LegacyPlaylistAssigner by lazy { LegacyPlaylistAssigner(database) }
    val cacheCleaner: LibraryCacheCleaner by lazy {
        LibraryCacheCleaner(
            coordinator = syncCoordinator,
            maintenanceDao = database.libraryMaintenanceDao(),
            serverDao = database.serverDao(),
            onPurged = { serverId -> backgroundSyncController.onServerPurged(serverId) },
            beforePurge = { serverId ->
                if (ActiveServer.current() == serverId) com.gesaracino.cithara.util.FavoriteRegistry.clear()
                albumChanges?.cancelServerChanges(serverId)
                artistChanges?.cancelServerChanges(serverId)
                starredChanges?.cancelServerChanges(serverId)
                (genreCatalogueChanges ?: playlistCatalogueChanges)?.cancelServerChanges(serverId)
            },
            afterPurge = { serverId ->
                if (ActiveServer.current() == serverId) com.gesaracino.cithara.util.FavoriteRegistry.clear()
            },
            beginPurge = serverChangeCounter::beginPurge,
            endPurge = serverChangeCounter::endPurge,
        )
    }

    /**
     * The album repository for Java callers (`LibraryGraph.getAlbumRepository()`). The first access
     * also starts one orphan sweep per process, in the application scope: it purges cached
     * libraries of servers that no longer have a `server` row.
     */
    @get:JvmStatic
    val albumRepository: AlbumLibraryRepository by lazy {
        AppCoroutines.applicationScope.launch {
            try {
                cacheCleaner.sweepOrphans()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "orphan sweep failed: ${e.javaClass.simpleName}")
            }
        }
        AlbumLibraryRepository(
            albumDao = database.libraryAlbumDao(),
            songDao = database.librarySongDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            policy = syncPolicy,
            coordinator = syncCoordinator,
            synchronizer = catalogueSynchronizer,
            listSynchronizer = listSynchronizer,
            remoteFactory = remoteFactory,
            tx = transactionRunner,
            favoriteDao = database.favoriteDao(),
            userItemStateDao = database.userItemStateDao(),
            reconnects = NetworkGraph.offlineMode.reconnects,
            isOffline = { NetworkGraph.offlineMode.current() },
            hasNoNetwork = hasNoNetwork,
            downloadDao = database.downloadDao(),
        ).also { albumChanges = it }
    }

    /**
     * The artist repository for Java callers (`LibraryGraph.getArtistRepository()`). The orphan
     * sweep is started by the first access to [albumRepository] and covers the artist tables too.
     */
    @get:JvmStatic
    val artistRepository: ArtistLibraryRepository by lazy {
        ArtistLibraryRepository(
            artistDao = database.libraryArtistDao(),
            albumDao = database.libraryAlbumDao(),
            songDao = database.librarySongDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            policy = syncPolicy,
            coordinator = syncCoordinator,
            indexSynchronizer = artistIndexSynchronizer,
            remoteFactory = remoteFactory,
            tx = transactionRunner,
            favoriteDao = database.favoriteDao(),
            userItemStateDao = database.userItemStateDao(),
            reconnects = NetworkGraph.offlineMode.reconnects,
            isOffline = { NetworkGraph.offlineMode.current() },
            hasNoNetwork = hasNoNetwork,
        ).also { artistChanges = it }
    }

    /**
     * The saved top songs, similar artists and biography of the artist page, for the artist page's
     * view model (`LibraryGraph.getArtistExtrasStore()`).
     */
    @get:JvmStatic
    val artistExtrasStore: ArtistExtrasStore by lazy {
        ArtistExtrasStore(dao = database.libraryArtistExtrasDao())
    }

    /**
     * The saved notes of the album page, for the album page's view model
     * (`LibraryGraph.getAlbumExtrasStore()`).
     */
    @get:JvmStatic
    val albumExtrasStore: AlbumExtrasStore by lazy {
        AlbumExtrasStore(dao = database.libraryAlbumExtrasDao())
    }

    /**
     * The saved genre rows used by the shared genre catalogue synchronizer.
     */
    @get:JvmStatic
    val genreStore: GenreStore by lazy {
        GenreStore(dao = database.libraryGenreDao())
    }

    private val catalogueReconnect: ReconnectRevalidator by lazy {
        ReconnectRevalidator(
            NetworkGraph.offlineMode.reconnects, AppCoroutines.applicationScope, syncStateStore::get,
            syncCoordinator::isForcedPassRunning,
        )
    }

    val genreIndexSynchronizer: GenreIndexSynchronizer by lazy {
        GenreIndexSynchronizer(genreStore, syncStateStore, syncPolicy, syncCoordinator, remoteFactory,
            transactionRunner, serverChangeCounter, { NetworkGraph.offlineMode.current() },
            hasNoNetwork = hasNoNetwork)
    }

    val bookmarkSynchronizer: com.gesaracino.cithara.library.bookmark.BookmarkSynchronizer by lazy {
        com.gesaracino.cithara.library.bookmark.BookmarkSynchronizer(syncStateStore, syncPolicy, syncCoordinator,
            remoteFactory, transactionRunner, serverChangeCounter, { NetworkGraph.offlineMode.current() },
            hiddenIds = bookmarkDeletion::hiddenBookmarkIds, hasNoNetwork = hasNoNetwork)
    }

    @get:JvmStatic
    val genreCatalogueRepository: CatalogueRepository<Genre> by lazy {
        val dao = database.libraryGenreDao()
        CatalogueRepository(
            SyncResource.GENRE_INDEX, ActiveServer.serverId, ActiveServer::current,
            dao::observe, { id -> dao.getAll(id).map { Genre(it.value, it.songCount, it.albumCount) } },
            syncStateStore, syncCoordinator, transactionRunner, serverChangeCounter,
            catalogueReconnect,
            { NetworkGraph.offlineMode.current() }, genreIndexSynchronizer::sync,
        ).also { genreCatalogueChanges = it }
    }

    @get:JvmStatic
    val playlistCatalogueRepository: CatalogueRepository<com.gesaracino.cithara.subsonic.models.Playlist> by lazy {
        val dao = database.playlistCatalogueDao()
        CatalogueRepository(
            SyncResource.PLAYLIST_CATALOGUE, ActiveServer.serverId, ActiveServer::current,
            { id -> com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection.observeFlow(
                database, id, dao.observe(id), null, null) },
            { id -> com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection.apply(
                dao.getAll(id), database.librarySavedSongListDao().getPlaylistProjections(id), null, null,
                com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection.deletedIds(
                    database.outboxDao().pendingPlaylistDeleteKeys(id))) },
            syncStateStore, syncCoordinator, transactionRunner, serverChangeCounter,
            catalogueReconnect,
            { NetworkGraph.offlineMode.current() }, playlistCatalogueSynchronizer::sync,
        ).also { playlistCatalogueChanges = it }
    }

    /**
     * The saved song lists, for Home's Discovery section (`LibraryGraph.getSavedSongListStore()`):
     * its last random pick.
     */
    @get:JvmStatic
    val savedSongListStore: SavedSongListStore by lazy {
        SavedSongListStore(dao = database.librarySavedSongListDao())
    }

    /**
     * The starred repository for Java callers (`LibraryGraph.getStarredRepository()`): starred
     * albums, artists and songs from the library cache, refreshed by one `getStarred2` per server.
     */
    @get:JvmStatic
    val starredRepository: StarredRepository by lazy {
        StarredRepository(
            albumDao = database.libraryAlbumDao(),
            artistDao = database.libraryArtistDao(),
            songDao = database.librarySongDao(),
            serverDao = database.serverDao(),
            stateStore = syncStateStore,
            coordinator = syncCoordinator,
            synchronizer = starredSynchronizer,
            reconnects = NetworkGraph.offlineMode.reconnects,
        ).also { starredChanges = it }
    }

    /**
     * The song lists for the starred downloads and the Home "songs to download" cards
     * (`LibraryGraph.getStarredDownloads()`): Room after a TTL-aware revalidation, no per-album or
     * per-artist network fan-out.
     */
    @get:JvmStatic
    val starredDownloads: StarredDownloads by lazy {
        StarredDownloads(starred = starredRepository, albums = albumRepository, artists = artistRepository)
    }

    /**
     * Replays the queued stars and unstars (D-5). Creating it only builds the processor. The one
     * collector per process that reacts to `ActiveServer` changes (flush request and legacy
     * playlist assignment) is started by [LibraryRuntime.start] from `App.onCreate` (P6-T1, D-6).
     */
    val favoriteIntentWriter by lazy {
        com.gesaracino.cithara.library.favorites.FavoriteIntentWriter(database, serverChangeCounter, {
            requestFavoriteFlush()
            requestFavoriteFlushWork()
        })
    }
    val favoriteOutboxProcessor: FavoriteOutboxProcessor by lazy {
        FavoriteOutboxProcessor(
            favoriteDao = database.favoriteDao(),
            // No refresh per sent row: onFlushed refreshes the starred data once after the flush.
            sender = FavoriteRepository {},
            coordinator = syncCoordinator,
            onFlushed = { starredRepository.refreshAfterFlush() },
            serverSend = com.gesaracino.cithara.library.favorites.FavoriteWriteSender(
                com.gesaracino.cithara.library.outbox.OutboxWriteClient(remoteFactory), serverChangeCounter)::send,
            changes = serverChangeCounter,
            isOffline = { NetworkGraph.offlineMode.current() },
            onFlushEnded = ::onLikesFlushed,
            refuse = { server, epoch, row, code -> favoriteIntentWriter.refuse(server, epoch, row, code) },
            // Q-8: an album or artist starred offline is downloaded once the server has the star. The switches, the
            // Play lock, Wi-Fi only and Data saver are checked by the same path an online star takes.
            onStarConfirmed = { _, row ->
                val context = App.getContext()
                row.albumId?.let { com.gesaracino.cithara.util.StarredAutoDownload.onAlbumStarConfirmed(context, it) }
                row.artistId?.let { com.gesaracino.cithara.util.StarredAutoDownload.onArtistStarConfirmed(context, it) }
            },
        )
    }

    /** Preserves the existing work trigger for migrating legacy pending-play rows. */
    val playFlushWork: PlayFlushWork by lazy { PlayFlushWork(scheduler = { syncScheduler }) }

    @get:JvmStatic
    val playSubmitter by lazy {
        com.gesaracino.cithara.library.plays.DurablePlaySubmitter(playReportOutbox, serverChangeCounter,
            { Preferences.isScrobblingEnabled() }, ActiveServer::current)
    }

    suspend fun migrateLegacyPlayReports(): SyncOutcome {
        val server = ActiveServer.current() ?: return SyncOutcome.Skipped("no-server")
        val epoch = serverChangeCounter.current(server)
        return if (playReportOutbox.migrateLegacy(server, epoch)) SyncOutcome.Success
        else SyncOutcome.Skipped("server-changed")
    }

    /**
     * The runner of one background sync pass (D-4): flush the outbox, then the starred data, the
     * album catalogue, artist index, playlist catalogue and genre index of the active server, none
     * of them forced. A step whose
     * kill switch is off reports `Skipped("network-only")`, as the repository entry points do.
     */
    val syncRunner: LibrarySyncRunner by lazy {
        LibrarySyncRunner(
            activeServerId = ActiveServer::current,
            serverExists = { serverId -> withContext(DefaultDispatcherProvider.io) { database.serverDao().getById(serverId) != null } },
            flushOutbox = { favoriteOutboxProcessor.flush() },
            syncStarred = { serverId ->
                if (LibraryFeatureFlags.OFFLINE_STARRED) {
                    starredSynchronizer.sync(serverId, force = false)
                } else {
                    SyncOutcome.Skipped(NETWORK_ONLY)
                }
            },
            syncAlbumCatalogue = { serverId ->
                if (LibraryFeatureFlags.OFFLINE_ALBUMS) {
                    catalogueSynchronizer.sync(serverId, force = false)
                } else {
                    SyncOutcome.Skipped(NETWORK_ONLY)
                }
            },
            syncArtistIndex = { serverId ->
                if (LibraryFeatureFlags.OFFLINE_ARTISTS) {
                    artistIndexSynchronizer.sync(serverId, force = false)
                } else {
                    SyncOutcome.Skipped(NETWORK_ONLY)
                }
            },
            syncPlaylistCatalogue = { serverId -> playlistCatalogueSynchronizer.sync(serverId, force = false) },
            syncGenreIndex = { serverId -> genreIndexSynchronizer.sync(serverId, force = false) },
        )
    }

    /** Java entry point: starts a flush of the queued favorite changes and returns at once. */
    @JvmStatic
    fun requestFavoriteFlush() {
        favoriteOutboxProcessor.requestFlush()
    }

    /**
     * Java entry point: enqueues the `favorite-outbox` work, which sends the queued favorites as
     * soon as the network is available, also after the process was killed (D-3). Does nothing when
     * [LibraryFeatureFlags.BACKGROUND_SYNC] is off. Failures are logged: a star that was queued is
     * never lost because WorkManager was not available.
     */
    @JvmStatic
    fun requestFavoriteFlushWork() {
        if (!LibraryFeatureFlags.BACKGROUND_SYNC) return
        try {
            syncScheduler.requestFavoriteFlush()
            Log.i(TAG, "favorite flush work requested")
        } catch (e: Exception) {
            Log.e(TAG, "favorite flush work not enqueued: ${e.javaClass.simpleName}")
        }
    }

    /** Starts a flush of the queued plays and returns at once (SYNC-003). */
    @JvmStatic
    fun requestPlayFlush() {
        AppCoroutines.applicationScope.launch {
            try {
                migrateLegacyPlayReports()
                requestOutboxWork()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "legacy play recovery failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Close the fence before changing a server row and keep it closed through its cache purge. */
    @JvmStatic
    fun mutateServerAndPurge(serverId: String, mutation: java.util.function.BooleanSupplier) {
        kotlinx.coroutines.runBlocking {
            serverChangeCounter.beginPurge(serverId)
            try {
                if (mutation.asBoolean) cacheCleaner.purge(serverId)
            } finally {
                serverChangeCounter.endPurge(serverId)
            }
        }
    }

    /** Java entry point: purges the cached library of [serverId] in the application scope. */
    @JvmStatic
    fun purgeServerCacheAsync(serverId: String) {
        cacheCleaner.purgeAsync(serverId)
    }
}
