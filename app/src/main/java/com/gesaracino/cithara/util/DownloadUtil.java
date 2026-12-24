package com.gesaracino.cithara.util;

import android.app.Notification;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.database.DatabaseProvider;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.NoOpCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.offline.DefaultDownloadIndex;
import androidx.media3.exoplayer.offline.DownloadCursor;
import androidx.media3.exoplayer.offline.DownloadManager;
import androidx.media3.exoplayer.offline.DownloadNotificationHelper;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.diagnostics.ServerLogDataSource;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.library.server.ServerIdentity;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.model.Download;
import com.gesaracino.cithara.repository.DownloadRepository;
import com.gesaracino.cithara.service.DownloaderManager;
import com.gesaracino.cithara.subsonic.media.MediaResponseGuard;
import com.gesaracino.cithara.subsonic.models.Child;

import java.io.File;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Protocol;

@UnstableApi
public final class DownloadUtil {

    public static final String DOWNLOAD_NOTIFICATION_CHANNEL_ID = "download_channel";
    public static final String DOWNLOAD_NOTIFICATION_SUCCESSFUL_GROUP = "com.gesaracino.cithara.SuccessfulDownload";
    public static final String DOWNLOAD_NOTIFICATION_FAILED_GROUP = "com.gesaracino.cithara.FailedDownload";

    private static final String STREAMING_CACHE_CONTENT_DIRECTORY = StreamingCacheStorage.CONTENT_DIRECTORY;
    private static final String DOWNLOAD_CONTENT_DIRECTORY = "downloads";

    private static DataSource.Factory dataSourceFactory;
    private static DataSource.Factory httpDataSourceFactory;
    private static DatabaseProvider databaseProvider;
    private static File streamingCacheDirectory;
    private static File downloadDirectory;
    private static Cache downloadCache;
    private static SimpleCache streamingCache;
    private static DownloadManager downloadManager;
    private static DownloaderManager downloaderManager;
    private static DownloadNotificationHelper downloadNotificationHelper;

    public static boolean useExtensionRenderers() {
        return true;
    }

    public static RenderersFactory buildRenderersFactory(Context context, boolean preferExtensionRenderer) {
        @DefaultRenderersFactory.ExtensionRendererMode int extensionRendererMode =
                useExtensionRenderers()
                        ? (preferExtensionRenderer ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                        : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF;

        return new DefaultRenderersFactory(context.getApplicationContext()).setExtensionRendererMode(extensionRendererMode);
    }

    public static synchronized DataSource.Factory getHttpDataSourceFactory() {
        if (httpDataSourceFactory == null) {
            CookieManager cookieManager = new CookieManager();
            cookieManager.setCookiePolicy(CookiePolicy.ACCEPT_ORIGINAL_SERVER);
            CookieHandler.setDefault(cookieManager);
            // OkHttp, not DefaultHttpDataSource: its network interceptors see every redirect step, so each one is
            // checked (MediaRedirects) and gets the server's headers only at the server. The user agent stays the
            // one HttpURLConnection sent: servers tell players apart by it.
            DataSource.Factory headersFactory = new OkHttpDataSource.Factory(buildMediaHttpClient())
                    .setUserAgent(System.getProperty("http.agent"));
            // The media guard sits above the server log: a Subsonic error sent in place of the audio
            // is refused before any byte reaches the player, the streaming cache or a download.
            // Radio has its own factory below and does not pass through it.
            httpDataSourceFactory = new MediaResponseGuard.Factory(new ServerLogDataSource.Factory(headersFactory));
        }

        return httpDataSourceFactory;
    }

    /**
     * The OkHttp client of songs and downloads, with the same timeouts as {@link DefaultHttpDataSource} and the
     * client certificate, if one is set up.
     *
     * <p>HTTP/1.1 only: over HTTP/2, a reconnect by {@link StallDetectingDataSource} would share the stuck
     * connection.
     */
    @VisibleForTesting
    static OkHttpClient buildMediaHttpClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .connectTimeout(DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .readTimeout(DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                .addNetworkInterceptor(ServerHeaders.createInterceptor())
                .addNetworkInterceptor(MediaRedirects.interceptor);
        if (ClientCertManager.INSTANCE.getSslSocketFactory() != null) {
            builder.sslSocketFactory(ClientCertManager.INSTANCE.getSslSocketFactory(),
                    ClientCertManager.INSTANCE.getTrustManager());
        }
        return builder.build();
    }

    public static synchronized DataSource.Factory getHttpDataSourceFactoryForRadio() {
        CookieManager cookieManager = new CookieManager();
        cookieManager.setCookiePolicy(CookiePolicy.ACCEPT_ORIGINAL_SERVER);
        CookieHandler.setDefault(cookieManager);
        
        // Create a factory with ICY metadata support for radio streams
        Map<String, String> defaultRequestProperties = new HashMap<>();
        defaultRequestProperties.put("Icy-MetaData", "1");
        defaultRequestProperties.put("User-Agent", "Cithara/1.0");
        
        return new DefaultHttpDataSource
                .Factory()
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(defaultRequestProperties);
    }

    public static synchronized DataSource.Factory getUpstreamDataSourceFactory(Context context) {
        DefaultDataSource.Factory upstreamFactory = new DefaultDataSource.Factory(context, getHttpDataSourceFactory());
        dataSourceFactory = buildReadOnlyCacheDataSource(upstreamFactory, getDownloadCache(context));
        return dataSourceFactory;
    }

    public static synchronized DataSource.Factory getUpstreamDataSourceFactoryForRadio(Context context) {
        DefaultDataSource.Factory upstreamFactory = new DefaultDataSource.Factory(context, getHttpDataSourceFactoryForRadio());
        return buildReadOnlyCacheDataSource(upstreamFactory, getDownloadCache(context));
    }

    public static synchronized DataSource.Factory getCacheDataSourceFactory(Context context) {
        // The key of the player's streaming cache is the song's (StreamingCacheKeyFactory), whatever key the read-only
        // download cache around this chain puts on the request (FU-38); with no network at all, a song cached under
        // another quality is found too. The download cache keeps the address as its key.
        SimpleCache streamingCache = getStreamingCache(context);
        Context appContext = context.getApplicationContext();
        CacheDataSource.Factory streamCacheFactory = new CacheDataSource.Factory()
                .setCache(streamingCache)
                .setCacheKeyFactory(new OfflineStreamingCacheKeyFactory(streamingCache, () -> isOffline(appContext)))
                .setUpstreamDataSourceFactory(getUpstreamDataSourceFactory(context));

        ResolvingDataSource.Factory resolvingFactory = new ResolvingDataSource.Factory(
                new StreamingCacheDataSource.Factory(streamCacheFactory),
                dataSpec -> {
                    DataSpec.Builder builder = dataSpec.buildUpon();
                    builder.setFlags(dataSpec.flags & ~DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN);
                    return builder.build();
                }
        );
        dataSourceFactory = buildReadOnlyCacheDataSource(resolvingFactory, getDownloadCache(context));
        return dataSourceFactory;
    }

    /**
     * Writes into the same streaming cache (and with the same keys) the player reads
     * from, but bypasses the download-cache/resolving wrappers of
     * {@link #getCacheDataSourceFactory(Context)}: CacheWriter needs a plain
     * CacheDataSource.
     */
    public static synchronized CacheDataSource.Factory getStreamingCacheWriterFactory(Context context) {
        return new CacheDataSource.Factory()
                .setCache(getStreamingCache(context))
                .setCacheKeyFactory(new StreamingCacheKeyFactory())
                .setUpstreamDataSourceFactory(new DefaultDataSource.Factory(context, getHttpDataSourceFactory()));
    }

    /**
     * True while the app is offline: the device has no network, or the server is marked unreachable
     * ({@code OfflineMode.current()}). Read at each request, so it is never stale.
     */
    private static boolean isOffline(Context context) {
        boolean offline = false;
        try {
            offline = NetworkGraph.getOfflineMode().current();
        } catch (RuntimeException exception) {
            // The state cannot be read: the device's own answer below decides.
        }
        return offline || hasNoNetwork();
    }

    /**
     * True when the device has no usable network (airplane mode, no signal): the connectivity snapshot
     * is null. False when a network is up or it cannot be told (the answer then falls to the offline
     * state, and a download that really cannot connect fails and is retried as before).
     */
    private static boolean hasNoNetwork() {
        try {
            return NetworkGraph.connectivitySnapshot() == null;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    public static synchronized Cache getStreamingCacheForPreload(Context context) {
        return getStreamingCache(context);
    }

    public static synchronized DownloadNotificationHelper getDownloadNotificationHelper(Context context) {
        if (downloadNotificationHelper == null) {
            downloadNotificationHelper = new DownloadNotificationHelper(context, DOWNLOAD_NOTIFICATION_CHANNEL_ID);
        }

        return downloadNotificationHelper;
    }

    public static synchronized DownloadManager getDownloadManager(Context context) {
        ensureDownloadManagerInitialized(context);
        return downloadManager;
    }

    public static synchronized DownloaderManager getDownloadTracker(Context context) {
        ensureDownloadManagerInitialized(context);
        return downloaderManager;
    }

    /** Whether the download manager exists yet; asking builds nothing. */
    public static synchronized boolean isDownloadManagerBuilt() {
        return downloadManager != null;
    }

    /**
     * Sends the active server's failed downloads again ("Retry failed downloads", and the counted
     * reconnect). They are the rows kept after a transport failure (state 0, failed in Media3's
     * index); whether they run now or keep waiting is {@link DownloadGate}'s call. Returns how many
     * were sent. Builds the download manager only when the table has a queued row, so a reconnect
     * with no downloads costs one query.
     */
    public static int retryFailedDownloads(Context context) {
        String server = ActiveServer.current();
        if (server == null || server.isEmpty()) return 0;
        boolean queued = new DownloadRepository().getFailedDownloads().stream()
                .anyMatch(row -> server.equals(row.getServerId()));
        if (!queued) return 0;
        int sent = getDownloadTracker(context).retryFailed(server);
        // Sent again: the scheduled retry has nothing left to do (a new failure schedules it anew).
        if (sent > 0) DownloadRetryWork.cancel(context);
        return sent;
    }

    /**
     * The active server accepted a sign-in: its waiting downloads are rebuilt with the credentials now, the
     * queued ones the gate held and the failed ones; a saved server form goes through
     * {@link #followServerEdit}. Reads the database: call it off the main thread. Returns how many were
     * rebuilt or sent.
     */
    public static int refreshDownloadCredentials(Context context) {
        String server = ActiveServer.current();
        if (server == null || server.isEmpty()) return 0;
        boolean waiting = new DownloadRepository().getFailedDownloads().stream()
                .anyMatch(row -> server.equals(row.getServerId()));
        if (!waiting) return 0;
        int rebuilt = getDownloadTracker(context).refreshQueuedCredentials(server);
        return rebuilt + retryFailedDownloads(context);
    }

    /**
     * The server form saved an edit: the entry's waiting and failed downloads follow, built from the saved entry and
     * not from the session, so also for a server that is not signed in. Only when the edit keeps the library and the
     * entry has a password; otherwise each request stays as it was. An {@code https} request follows to {@code http}
     * only when the person agreed to it. Reads the database: not on the main thread.
     * Returns how many were rebuilt or sent.
     */
    public static int followServerEdit(Context context, Server old, Server edited, @Nullable String redirectOrigin,
                                       boolean sameLibraryConfirmed, boolean plainHttpAllowed) {
        if (edited.getPassword().isEmpty()
                || !ServerIdentity.keepsLibrary(old, edited, redirectOrigin, sameLibraryConfirmed)) return 0;
        String server = edited.getServerId();
        boolean waiting = new DownloadRepository().getFailedDownloads().stream()
                .anyMatch(row -> server.equals(row.getServerId()));
        if (!waiting) return 0;
        int sent = getDownloadTracker(context).followServerEdit(old, edited, plainHttpAllowed);
        if (sent > 0 && server.equals(ActiveServer.current())) DownloadRetryWork.cancel(context);
        return sent;
    }

    /**
     * "Retry failed downloads", the person's own request:{@link #retryFailedDownloads}, and the
     * automatic retries of the server have their runs again ({@link DownloadRetryWork#MAX_RUNS}).
     * Reads the database: call it off the main thread.
     */
    public static int retryFailedDownloadsByUser(Context context) {
        String server = ActiveServer.current();
        if (server != null && !server.isEmpty()) DownloadRetryWork.resetRuns(server);
        return retryFailedDownloads(context);
    }

    /**
     * Whether the active server has a download that failed and is kept for a retry: Media3's failed
     * download and the waiting Room row behind it (a failed download no row backs is not one, it is
     * never sent again). Builds the download manager only when a row is queued.
     */
    public static boolean hasFailedDownloads(Context context) {
        String server = ActiveServer.current();
        if (server == null || server.isEmpty()) return false;
        Set<String> rowIds = new DownloadRepository().getFailedDownloads().stream()
                .filter(row -> server.equals(row.getServerId()))
                .map(Download::getId)
                .collect(Collectors.toSet());
        if (rowIds.isEmpty()) return false;
        getDownloadTracker(context); // loads Media3's downloads into the map the next call reads
        return DownloaderManager.failedSongIds(server).stream().anyMatch(rowIds::contains);
    }

    /**
     * What the app does for its downloads at a counted reconnect (see {@code LibraryRuntime}): the
     * gate is evaluated (the downloads that waited may run, and the folder downloads that backed
     * off are scheduled at once) and the failed Media3 downloads are sent again.
     */
    public static void onReconnect(Context context) {
        // The server is seen reachable again: the outage is over, so the automatic retries of the next one
        // have their runs (E-04; a counted reconnect is the end of an outage, an answering probe alone is not).
        String server = ActiveServer.current();
        if (server != null && !server.isEmpty()) DownloadRetryWork.outageEnded(server);
        DownloadGate.refresh(context);
        retryFailedDownloads(context);
    }

    /** Removes what the download storage holds under this key. */
    public static void removeStoredData(Context context, String key) {
        getDownloadCache(context).removeResource(key);
    }

    private static synchronized Cache getDownloadCache(Context context) {
        if (downloadCache == null) {
            File downloadContentDirectory = new File(getDownloadDirectory(context), DOWNLOAD_CONTENT_DIRECTORY);
            downloadCache = new SimpleCache(downloadContentDirectory, new NoOpCacheEvictor(), getDatabaseProvider(context));
        }

        return downloadCache;
    }

    private static synchronized SimpleCache getStreamingCache(Context context) {
        if (streamingCache == null) {
            File streamingCacheDirectory = new File(getStreamingCacheDirectory(context), STREAMING_CACHE_CONTENT_DIRECTORY);

            streamingCache = new SimpleCache(
                    streamingCacheDirectory,
                    new LeastRecentlyUsedCacheEvictor(StreamingCacheStorage.evictorBytes(Preferences.getStreamingCacheSize())),
                    getDatabaseProvider(context)
            );
        }

        return streamingCache;
    }

    private static synchronized void ensureDownloadManagerInitialized(Context context) {
        if (downloadManager == null) {
            downloadManager = new DownloadManager(
                    context,
                    getDatabaseProvider(context),
                    getDownloadCache(context),
                    getHttpDataSourceFactory(),
                    Executors.newFixedThreadPool(6)
            );

            // No network requirement: Media3's both need a validated network, which a LAN-only Wi-Fi never has
            // (OTH-07). What a download waits for (offline, sign-in needed, Wi-Fi only on a metered network) is
            // decided by DownloadGate, which pauses and resumes the manager. Media3 ignores an equal value.
            downloadManager.setRequirements(DownloadRequirements.NONE);

            downloaderManager = new DownloaderManager(context, getHttpDataSourceFactory(), downloadManager);
        }
    }

    private static synchronized DatabaseProvider getDatabaseProvider(Context context) {
        if (databaseProvider == null) {
            databaseProvider = new StandaloneDatabaseProvider(context);
        }

        return databaseProvider;
    }

    private static synchronized File getStreamingCacheDirectory(Context context) {
        if (streamingCacheDirectory == null) {
            // The card may be missing (taken out, or a null second entry): then the cache is internal,
            // and the stored choice stays as it is, so it holds when the card comes back.
            File[] volumes;
            try {
                volumes = context.getExternalFilesDirs(null);
            } catch (Exception exception) {
                volumes = null;
            }
            streamingCacheDirectory = StreamingCacheStorage.directory(volumes, context.getFilesDir(),
                    Preferences.getStreamingCacheStoragePreference());
        }

        return streamingCacheDirectory;
    }

    private static synchronized File getDownloadDirectory(Context context) {
        if (downloadDirectory == null) {
            downloadDirectory = chooseDownloadDirectory(context.getExternalFilesDirs(null), context.getFilesDir());
        }

        return downloadDirectory;
    }

    /**
     * The folder Cithara keeps its own downloads in, whatever the download storage setting says
     * (a download folder the user picks holds plain music files and is not this one): the app's
     * primary storage, which is the first of {@code externalFilesDirs}. A second volume (an SD
     * card) is never used.
     */
    @VisibleForTesting
    static File chooseDownloadDirectory(File[] externalFilesDirs, File filesDir) {
        File primary = externalFilesDirs != null && externalFilesDirs.length > 0 ? externalFilesDirs[0] : null;
        // workaround for crdroid degoogled android 16 sometimes unable to write to the
        // default external files dir, fall back to internal dir if we can't write
        if (primary == null || !primary.canWrite()) {
            return filesDir;
        }
        return primary;
    }

    /**
     * Forgets every download in Media3's own index, without the download manager or its service and
     * without touching any file. For the one-time removal of downloads kept on an SD card, which
     * runs before the manager is created. Call off the main thread.
     */
    public static synchronized void removeAllDownloadRecords(Context context) throws java.io.IOException {
        DefaultDownloadIndex index = new DefaultDownloadIndex(getDatabaseProvider(context));
        List<String> ids = new ArrayList<>();
        try (DownloadCursor cursor = index.getDownloads()) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getDownload().request.id);
            }
        }
        for (String id : ids) {
            index.removeDownload(id);
        }
    }

    private static CacheDataSource.Factory buildReadOnlyCacheDataSource(DataSource.Factory upstreamFactory, Cache cache) {
        return new CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setCacheWriteDataSinkFactory(null)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    public static synchronized void eraseDownloadFolder(Context context) {
        File directory = getDownloadDirectory(context);

        ArrayList<File> files = listFiles(directory, new ArrayList<>());

        for (File file : files) {
            file.delete();
        }
    }

    private static synchronized ArrayList<File> listFiles(File directory, ArrayList<File> files) {
        if (directory.isDirectory()) {
            File[] list = directory.listFiles();

            if (list != null) {
                for (File file : list) {
                    if (file.isFile() && file.getName().toLowerCase().endsWith(".exo")) {
                        files.add(file);
                    } else if (file.isDirectory()) {
                        listFiles(file, files);
                    }
                }
            }
        }

        return files;
    }

    /**
     * What the streaming cache's files take on disk. Walks the folder and never calls {@link #getStreamingCache},
     * so opening Settings cannot build the cache (with whatever size is stored at that moment). Not on the main thread.
     */
    public static long getStreamingCacheDiskUsage(Context context) {
        return StreamingCacheStorage.folderSize(new File(getStreamingCacheDirectory(context), STREAMING_CACHE_CONTENT_DIRECTORY));
    }

    // Batches the download service could not be started for. Main thread only.
    private static final List<Runnable> deferredBatches = new ArrayList<>();

    /**
     * Queues the batches {@link #downloadMissing} kept because Android refused to start the
     * download service. Call when the app is back on screen. A batch is dropped if every download
     * was removed since it was kept.
     */
    public static void queueDeferredDownloads() {
        if (deferredBatches.isEmpty()) return;

        List<Runnable> batches = new ArrayList<>(deferredBatches);
        deferredBatches.clear();
        batches.forEach(Runnable::run);
    }

    /**
     * What {@link #downloadMissing} reports when downloads are locked after the Play trial. Not 0:
     * callers read 0 as "nothing is missing" and say everything is downloaded. Not -1 either, which
     * {@link StarredSyncOutcome#FAILED} already uses for "could not be loaded".
     */
    public static final int LOCKED = -2;

    /**
     * Queues the tracks neither on the device nor already asked for, and reports on the main thread
     * how many reached the download service, or {@link #LOCKED} when downloads are locked. When Android refuses to start the service, the batch is
     * kept for {@link #queueDeferredDownloads()} and reported then. Call on the main thread.
     */
    public static void downloadMissing(Context context, List<Child> songs, String playlistId, String playlistName, IntConsumer onQueued) {
        // A playlist can list the same track twice.
        Map<String, Child> byId = new LinkedHashMap<>();
        for (Child song : songs) byId.putIfAbsent(song.getId(), song);
        Context appContext = context.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());

        // Locked after the Play trial: nothing is queued, and nothing is parked for later either.
        if (!AppAccess.isDownloadAllowed()) {
            android.util.Log.i("DownloadUtil", "Download refused: the trial has ended");
            onQueued.accept(LOCKED);
            return;
        }

        // The songs belong to the server that is active now. Read once: the folder work below runs
        // on another thread and later, and the rows it writes are for this server whatever happens.
        String server = ActiveServer.current();
        if (server == null || server.isEmpty()) {
            onQueued.accept(0);
            return;
        }

        if (Preferences.getDownloadDirectoryUri() == null) {
            DownloaderManager manager = getDownloadTracker(context);
            List<Child> missing = byId.values().stream()
                    .filter(song -> !manager.isDownloaded(server, song.getId()) && !manager.isRequested(server, song.getId()))
                    .collect(Collectors.toList());
            // Queued right here, while the app is on screen: the download service has to come to the
            // foreground now, and Android refuses that a few seconds after the app leaves the screen.
            int sent = download(context, server, missing, playlistId, playlistName);
            if (sent == 0 && !missing.isEmpty()) {
                // Android refused to start the service, as it does while the app is in the background.
                int generation = DownloaderManager.getRemovalGeneration();
                deferredBatches.add(() -> {
                    // Dropped after a switch of server: these songs are the other server's.
                    if (generation == DownloaderManager.getRemovalGeneration() && server.equals(ActiveServer.current())) {
                        downloadMissing(appContext, songs, playlistId, playlistName, onQueued);
                    }
                });
                return;
            }
            onQueued.accept(sent);
        } else {
            // The folder index only builds off main. While a rebuild runs it is empty and every track reads as
            // missing, and the writer's own size check is what keeps a file already there from being written again.
            new Thread(() -> {
                ExternalAudioReader.ensureCache();
                // One question to WorkManager for the whole list, not one per song.
                Set<String> pending = FolderDownloads.pendingSongIds(appContext, server);
                List<Child> missing = byId.values().stream()
                        .filter(song -> ExternalAudioReader.getUri(song) == null && !pending.contains(song.getId()))
                        .collect(Collectors.toList());
                download(appContext, server, missing, playlistId, playlistName);
                main.post(() -> onQueued.accept(missing.size()));
            }).start();
        }
    }

    /**
     * The one way to start downloads, whatever the download storage is. In the app's own storage
     * the download service takes them, and this has to be called on the main thread; it returns how
     * many it queued, none when Android refused to start the service. With a download folder
     * each song becomes a work of {@link FolderDownloads}, queued on a thread of its own, so it
     * waits for the network "Download only on Wi-Fi" asks for and retries; it returns how many songs
     * it was given. A song whose work is already waiting or running is not queued twice.
     */
    public static int download(Context context, List<Child> songs, String playlistId, String playlistName) {
        String server = ActiveServer.current();
        if (server == null || server.isEmpty()) return 0;
        return download(context, server, songs, playlistId, playlistName);
    }

    /** As {@link #download(Context, List, String, String)}, for the server the caller captured. */
    public static int download(Context context, String serverId, List<Child> songs, String playlistId, String playlistName) {
        if (songs.isEmpty()) return 0;

        // Google Play edition after the trial: no new downloads until the purchase. Songs already
        // on the phone stay. Every download path ends here, folder or app storage.
        if (!AppAccess.isDownloadAllowed()) {
            android.util.Log.i("DownloadUtil", "Download refused: the trial has ended");
            return 0;
        }

        if (Preferences.getDownloadDirectoryUri() == null) {
            return getDownloadTracker(context).download(
                    MappingUtil.mapDownloads(songs),
                    songs.stream().map(child -> {
                        Download toDownload = new Download(child, serverId);
                        toDownload.setPlaylistId(playlistId);
                        toDownload.setPlaylistName(playlistName);
                        return toDownload;
                    }).collect(Collectors.toList())
            );
        }

        return FolderDownloads.enqueue(context, serverId, songs, playlistId, playlistName);
    }

    /**
     * The one way to remove the downloads of songs, whatever the download storage is. It removes
     * the active server's downloads of these songs; another server's download of the same song is
     * left alone. In the download folder it also cancels the songs' waiting works, deletes their
     * files and drops their rows of the download table, which the Downloads screen lists.
     */
    public static void removeDownloads(Context context, List<Child> songs) {
        if (songs.isEmpty()) return;

        String server = ActiveServer.current();
        if (server == null || server.isEmpty()) return;

        if (Preferences.getDownloadDirectoryUri() == null) {
            getDownloadTracker(context).remove(
                    MappingUtil.mapDownloads(songs),
                    songs.stream().map(song -> new Download(song, server)).collect(Collectors.toList())
            );
            return;
        }

        List<String> ids = songs.stream().map(Child::getId).collect(Collectors.toList());
        FolderDownloads.cancel(context, server, ids);
        songs.forEach(ExternalAudioReader::delete);
        new DownloadRepository().delete(server, ids);
    }

    /**
     * Removes every download of this server, whatever the storage is now (see
     * {@link ServerDownloadPurge}). For deleting a server; the other servers' downloads stay.
     * Blocks, so call it off the main thread.
     */
    public static void removeServerDownloads(Context context, String serverId) {
        Context appContext = context.getApplicationContext();
        DownloadRepository repository = new DownloadRepository();
        // The scheduled retry is for the active server's failed rows; a run with none ends by itself.
        if (serverId.equals(ActiveServer.current())) DownloadRetryWork.cancel(appContext);
        DownloadRetryWork.resetRuns(serverId);
        ServerDownloadPurge.purge(serverId, new ServerDownloadPurge.Backend() {
            @Override
            public void cancelFolderWorks(String server) {
                FolderDownloads.cancelServer(appContext, server);
            }

            @Override
            public List<Download> rowsOf(String server) {
                return repository.getEveryDownload(server);
            }

            @Override
            public void removeMedia3(String requestId) {
                getDownloadTracker(appContext).removeRequest(requestId);
            }

            @Override
            public void deleteFolderFile(Download row) {
                ExternalAudioReader.delete(row);
            }

            @Override
            public void deleteRows(String server, List<String> ids) {
                // SQLite before 3.32 refuses more than 999 bound arguments.
                for (int from = 0; from < ids.size(); from += 500) {
                    repository.delete(server, ids.subList(from, Math.min(from + 500, ids.size())));
                }
            }
        });
    }

    public static Notification buildGroupSummaryNotification(Context context, String channelId, String groupId, int icon, String title) {
        return new NotificationCompat.Builder(context, channelId)
                .setContentTitle(title)
                .setSmallIcon(icon)
                .setGroup(groupId)
                .setGroupSummary(true)
                .build();
    }
}
