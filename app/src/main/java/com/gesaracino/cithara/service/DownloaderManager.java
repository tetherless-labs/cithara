package com.gesaracino.cithara.service;

import static androidx.media3.common.util.Assertions.checkNotNull;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.RenderersFactory;
import androidx.media3.exoplayer.offline.Download;
import androidx.media3.exoplayer.offline.DownloadCursor;
import androidx.media3.exoplayer.offline.DownloadHelper;
import androidx.media3.exoplayer.offline.DownloadIndex;
import androidx.media3.exoplayer.offline.DownloadManager;
import androidx.media3.exoplayer.offline.DownloadRequest;
import androidx.media3.exoplayer.offline.DownloadService;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.library.server.ServerIdentity;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.repository.DownloadRepository;
import com.gesaracino.cithara.repository.ServerRepository;
import com.gesaracino.cithara.subsonic.SubsonicApiException;
import com.gesaracino.cithara.subsonic.media.MediaAnswerCheck;
import com.gesaracino.cithara.subsonic.media.MediaAnswerException;
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;
import com.gesaracino.cithara.util.DownloadArtwork;
import com.gesaracino.cithara.util.DownloadIds;
import com.gesaracino.cithara.util.DownloadRetryWork;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.MusicUtil;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

@UnstableApi
public class DownloaderManager {
    private static final String TAG = "DownloaderManager";

    private final Context context;
    private final DataSource.Factory dataSourceFactory;
    private final DownloadIndex downloadIndex;
    private final DownloadManager downloadManager;

    // The downloads Media3 knows, by request id: completed ones, and failed ones kept for a retry (state FAILED).
    private static Map<String, Download> downloads = new ConcurrentHashMap<>();
    // Handed to the service and not yet finished, the map above only learns of a download once it completes.
    private static final Set<String> requested = ConcurrentHashMap.newKeySet();
    private static final AtomicInteger removalGeneration = new AtomicInteger();
    // Counts every change of which downloads are failed, for the Downloads screen (the rows themselves do not change).
    private static final AtomicInteger failedVersion = new AtomicInteger();
    private static final MutableLiveData<Integer> failedChanges = new MutableLiveData<>(0);

    public DownloaderManager(Context context, DataSource.Factory dataSourceFactory, DownloadManager downloadManager) {
        this.context = context.getApplicationContext();
        this.dataSourceFactory = dataSourceFactory;

        downloads = new ConcurrentHashMap<>();
        this.downloadManager = downloadManager;
        downloadIndex = downloadManager.getDownloadIndex();

        loadDownloads();
        // Attached here, with the manager, and not in the download service: a manager built in a process
        // the service never started in (the retry work's, in the background) must record its completions
        // too, or its songs finish in Media3 and stay "Waiting" in the table for good (P3-D-04).
        downloadManager.addListener(new Recorder());
    }

    /**
     * Records what happens to the downloads: the completion reaches the Room row, a failure keeps
     * or drops it, a restart is no longer a failure, a removal drops the row. The service's own
     * listener only does the notifications.
     */
    private static final class Recorder implements DownloadManager.Listener {
        @Override
        public void onDownloadChanged(DownloadManager downloadManager, Download download, @Nullable Exception finalException) {
            switch (download.state) {
                case Download.STATE_QUEUED:
                case Download.STATE_DOWNLOADING:
                    restartedRequestDownload(download);
                    break;
                case Download.STATE_COMPLETED:
                    updateRequestDownload(download);
                    break;
                case Download.STATE_FAILED:
                    failRequestDownload(download, finalException);
                    break;
                default:
                    break;
            }
        }

        @Override
        public void onDownloadRemoved(DownloadManager downloadManager, Download download) {
            removeRequestDownload(download);
        }
    }

    /** Tells the sign-in state that the server refused the credentials. Replaced in tests. */
    @VisibleForTesting
    static Consumer<String> authRefusalReporter = serverId ->
            LibraryGraph.INSTANCE.getSignInSignals().onWriteNeedsAuthentication(serverId);

    /** Gives an address the credentials of the session now. Replaced in tests. */
    @VisibleForTesting
    static UnaryOperator<Uri> credentialRefresher = MusicUtil::withCurrentCredentials;

    /**
     * Builds the request without a renderers factory: every download here is a progressive file,
     * which needs no track selection, while a factory made the helper build a whole renderer set
     * (FFmpeg included) for each song.
     */
    /**
     * The request id is the server and the song ({@link DownloadIds}), so the same song downloaded
     * from two servers is two downloads in Media3's index.
     */
    private DownloadRequest buildDownloadRequest(MediaItem mediaItem, String serverId) {
        DownloadHelper helper = DownloadHelper.forMediaItem(context, mediaItem, (RenderersFactory) null, dataSourceFactory);
        try {
            return helper
                    .getDownloadRequest(Util.getUtf8Bytes(checkNotNull(mediaItem.mediaId)))
                    .copyWithId(DownloadIds.requestId(serverId, mediaItem.mediaId));
        } finally {
            helper.release();
        }
    }

    /** Whether the active server has this song downloaded. */
    public boolean isDownloaded(String mediaId) {
        String server = ActiveServer.current();
        return server != null && isDownloaded(server, mediaId);
    }

    public boolean isDownloaded(String serverId, String mediaId) {
        @Nullable Download download = downloads.get(DownloadIds.requestId(serverId, mediaId));
        return download != null && download.state != Download.STATE_FAILED;
    }

    public boolean isDownloaded(MediaItem mediaItem) {
        return isDownloaded(mediaItem.mediaId);
    }

    public boolean areDownloaded(List<MediaItem> mediaItems) {
        return mediaItems.stream().anyMatch(this::isDownloaded);
    }

    public boolean areDownloaded(String serverId, List<MediaItem> mediaItems) {
        return mediaItems.stream().anyMatch(mediaItem -> isDownloaded(serverId, mediaItem.mediaId));
    }

    /** Whether the active server's download of this song was handed to the service and has not finished. */
    public boolean isRequested(String mediaId) {
        String server = ActiveServer.current();
        return server != null && isRequested(server, mediaId);
    }

    public boolean isRequested(String serverId, String mediaId) {
        return requested.contains(DownloadIds.requestId(serverId, mediaId));
    }

    private DownloadRequest prepare(MediaItem mediaItem, com.gesaracino.cithara.model.Download download) {
        MusicUtil.applyTranscodedDownloadMetadata(download);
        download.setDownloadUri(mediaItem.requestMetadata.mediaUri.toString());
        // Marked before the send so a completion racing this call cannot leave the id behind.
        // The address of a waiting download's row is kept as the key of its file, but may hold an earlier secret.
        DownloadRequest request = withFreshCredentials(buildDownloadRequest(mediaItem, download.getServerId()));
        requested.add(request.id);
        insertDatabase(download);
        return request;
    }

    /**
     * Starts the service in the foreground right away. Android refuses that from the background
     * unless the app is exempt (for instance with battery optimization off), and the refusal then
     * comes here, where it is caught. Started in the background, the service promoted itself to the
     * foreground later, where the same refusal crashed the app.
     */
    public boolean download(MediaItem mediaItem, com.gesaracino.cithara.model.Download download) {
        List<Download> unfinished = unfinished();
        DownloadRequest request = start(mediaItem, download);
        if (request == null) return false;
        dropReplacedData(Collections.singletonList(request), unfinished);
        return true;
    }

    /** Prepares the download and hands it to the service; null when the service could not be started. */
    @Nullable
    private DownloadRequest start(MediaItem mediaItem, com.gesaracino.cithara.model.Download download) {
        DownloadRequest request = prepare(mediaItem, download);
        try {
            DownloadService.sendAddDownload(context, DownloaderService.class, request, true);
        } catch (IllegalStateException e) {
            requested.remove(request.id);
            deleteDatabase(download.getServerId(), mediaItem.mediaId);
            Log.w(TAG, "Download service not started for " + mediaItem.mediaId, e);
            return null;
        }
        return request;
    }

    /** The downloads that are not completed or being removed, as they are before new requests reach the manager. */
    private List<Download> unfinished() {
        List<Download> found = indexed(Download.STATE_QUEUED, Download.STATE_STOPPED, Download.STATE_DOWNLOADING,
                Download.STATE_FAILED, Download.STATE_RESTARTING);
        return found != null ? found : Collections.emptyList();
    }

    /** The downloads of the index in one of {@code states}, all of them without any; null when not read whole. */
    @Nullable
    private List<Download> indexed(@Download.State int... states) {
        List<Download> found = new ArrayList<>();
        try (DownloadCursor cursor = downloadIndex.getDownloads(states)) {
            while (cursor.moveToNext()) found.add(cursor.getDownload());
        } catch (IOException e) {
            Log.w(TAG, "Earlier downloads not read", e);
            return null;
        }
        return found;
    }

    /**
     * A song asked for again whose request is stored under another key than its {@code unfinished} one (another
     * address or user, say): what was stored of it under the earlier key would stay for good, so it is removed. A
     * completed download is left as it is, also one of another entry that has the same key.
     */
    private void dropReplacedData(List<DownloadRequest> requests, List<Download> unfinished) {
        Map<String, String> keys = new java.util.HashMap<>();
        for (DownloadRequest request : requests) keys.put(request.id, cacheKey(request));
        Map<String, String> replaced = new java.util.HashMap<>(); // request id, its earlier key
        for (Download earlier : unfinished) {
            String key = keys.get(earlier.request.id);
            String earlierKey = cacheKey(earlier.request);
            if (key != null && !key.equals(earlierKey)) replaced.put(earlier.request.id, earlierKey);
        }
        if (replaced.isEmpty()) return;
        // The index can hold thousands: it is read whole only now, once for all the songs.
        List<Download> every = indexed();
        if (every == null) return;
        // Two entries of one account can build the same address, and then their downloads share what is stored.
        Map<String, Set<String>> holders = new java.util.HashMap<>();
        for (Download download : every) {
            holders.computeIfAbsent(cacheKey(download.request), key -> new HashSet<>()).add(download.request.id);
        }
        replaced.forEach((id, earlierKey) -> {
            // Asked by id: the manager may hold the new request of this song already, or still the earlier one.
            Set<String> others = new HashSet<>(holders.getOrDefault(earlierKey, Collections.emptySet()));
            others.remove(id);
            if (others.isEmpty()) DownloadUtil.removeStoredData(context, earlierKey);
        });
    }

    private static String cacheKey(DownloadRequest request) {
        return request.customCacheKey != null ? request.customCacheKey : request.uri.toString();
    }

    /**
     * Queues a batch with a single service start. The first song goes through the service, which
     * starts it if needed; the rest go straight to the DownloadManager the service hands them to
     * anyway. A start intent per song meant one onStartCommand per song on the main thread. Returns
     * how many were queued, or none when the service could not be started. A song that cannot be
     * prepared is left out without stopping the others.
     */
    public int download(List<MediaItem> mediaItems, List<com.gesaracino.cithara.model.Download> downloads) {
        if (mediaItems.isEmpty()) return 0;

        List<Download> unfinished = unfinished();
        DownloadRequest first = start(mediaItems.get(0), downloads.get(0));
        if (first == null) return 0;

        List<DownloadRequest> requests = new ArrayList<>();
        for (int counter = 1; counter < mediaItems.size(); counter++) {
            MediaItem mediaItem = mediaItems.get(counter);
            try {
                requests.add(prepare(mediaItem, downloads.get(counter)));
            } catch (RuntimeException e) {
                requested.remove(DownloadIds.requestId(downloads.get(counter).getServerId(), mediaItem.mediaId));
                Log.w(TAG, "Download not queued for " + mediaItem.mediaId, e);
            }
        }

        List<DownloadRequest> all = new ArrayList<>(requests);
        all.add(first);
        dropReplacedData(all, unfinished);

        if (!requests.isEmpty()) {
            // DownloadManager is only safe to call on its application thread.
            DownloadManager downloadManager = DownloadUtil.getDownloadManager(context);
            Runnable addAll = () -> {
                for (DownloadRequest request : requests) downloadManager.addDownload(request);
            };
            if (Looper.myLooper() == downloadManager.getApplicationLooper()) {
                addAll.run();
            } else {
                new Handler(downloadManager.getApplicationLooper()).post(addAll);
            }
        }

        return 1 + requests.size();
    }

    /** Removes the download of the server the row is for. */
    public void remove(MediaItem mediaItem, com.gesaracino.cithara.model.Download download) {
        String requestId = DownloadIds.requestId(download.getServerId(), download.getId());
        DownloadService.sendRemoveDownload(context, DownloaderService.class, requestId, false);
        deleteDatabase(download.getServerId(), download.getId());
        downloads.remove(requestId);
    }

    /**
     * Removes one Media3 download by its request id and forgets it here, without touching Room
     * (the caller deletes the rows). Used when a server is deleted. If Android refuses to start the
     * service (app in the background), the manager is told directly on its own thread.
     */
    public void removeRequest(String requestId) {
        try {
            DownloadService.sendRemoveDownload(context, DownloaderService.class, requestId, false);
        } catch (IllegalStateException e) {
            DownloadManager downloadManager = DownloadUtil.getDownloadManager(context);
            new Handler(downloadManager.getApplicationLooper()).post(() -> downloadManager.removeDownload(requestId));
        }
        downloads.remove(requestId);
        requested.remove(requestId);
    }

    public void remove(List<MediaItem> mediaItems, List<com.gesaracino.cithara.model.Download> downloads) {
        for (int counter = 0; counter < mediaItems.size(); counter++) {
            remove(mediaItems.get(counter), downloads.get(counter));
        }
    }

    /**
     * Changes every time every download is removed. A caller that waits on the server before
     * queueing reads it first and queues nothing if it changed meanwhile, so a sync started before
     * "Delete saved items" cannot download everything again after it.
     */
    public static int getRemovalGeneration() {
        return removalGeneration.get();
    }

    /**
     * Counts a removal of every download that did not go through {@link #removeAll()}: "Delete
     * saved items" with a download folder, where the downloads are not the download manager's.
     */
    public static void markAllRemoved() {
        removalGeneration.incrementAndGet();
    }

    public void removeAll() {
        markAllRemoved();
        requested.clear();
        DownloadService.sendRemoveAllDownloads(context, DownloaderService.class, false);
        deleteAllDatabase();
        DownloadUtil.eraseDownloadFolder(context);
    }

    private void loadDownloads() {
        try (DownloadCursor loadedDownloads = downloadIndex.getDownloads()) {
            while (loadedDownloads.moveToNext()) {
                Download download = loadedDownloads.getDownload();
                downloads.put(download.request.id, download);
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to query downloads", e);
            return;
        }

        // Failed rows of every server: one no download backs is dropped whichever server it is for.
        for (com.gesaracino.cithara.model.Download orphan : getDownloadRepository().getFailedDownloads()) {
            String requestId = DownloadIds.requestId(orphan.getServerId(), orphan.getId());
            if (!downloads.containsKey(requestId) && !requested.contains(requestId)) {
                getDownloadRepository().deleteFailed(orphan.getServerId(), orphan.getId());
            }
        }
    }

    /** The title of the song a request id names, for the progress notification; null for an old-format id. */
    public static String getDownloadNotificationMessage(String requestId) {
        DownloadIds.Parsed parsed = DownloadIds.parse(requestId);
        if (parsed == null) return null;
        com.gesaracino.cithara.model.Download download = getDownloadRepository().getDownload(parsed.getServerId(), parsed.getSongId());
        return download != null ? download.getTitle() : null;
    }

    // The three below reach the Room row of the request id's own server and song. An id in the old
    // format (no server) has no row to reach: it was never migrated, so only Media3's side is kept.

    public static void updateRequestDownload(Download download) {
        DownloadIds.Parsed parsed = DownloadIds.parse(download.request.id);
        if (parsed != null) {
            // Once the row says completed: the queue of the player maps from it (OUX-3.02).
            String serverId = parsed.getServerId();
            String songId = parsed.getSongId();
            // A download succeeded: the automatic retries of this server have their runs again (P3-D-01).
            DownloadRetryWork.resetRuns(serverId);
            DownloadRepository repository = getDownloadRepository();
            repository.update(serverId, songId, () -> {
                QueueRemapSignals.downloadCompleted(serverId);
                keepCovers(repository, serverId, songId);
            });
        }
        downloads.put(download.request.id, download);
        requested.remove(download.request.id);
    }

    /** The covers of a song that has just been downloaded stay in the cache for the player (SCR-18); see {@link DownloadArtwork}. */
    private static void keepCovers(DownloadRepository repository, String serverId, String songId) {
        try {
            com.gesaracino.cithara.model.Download row = repository.getDownload(serverId, songId);
            if (row != null) DownloadArtwork.prefetch(App.getContext(), serverId, row);
        } catch (RuntimeException e) {
            Log.w(TAG, "Covers not kept for " + songId, e);
        }
    }

    public static void removeRequestDownload(Download download) {
        DownloadIds.Parsed parsed = DownloadIds.parse(download.request.id);
        if (parsed != null) deleteDatabase(parsed.getServerId(), parsed.getSongId());
        downloads.remove(download.request.id);
        requested.remove(download.request.id);
    }

    /** {@link #failRequestDownload(Download, Throwable)} for a failure with no known cause: a transport failure. */
    public static void failRequestDownload(Download download) {
        failRequestDownload(download, null);
    }

    /**
     * A download failed after Media3's own retries. A transport failure (no connection, a timeout, a
     * server that did not answer) keeps the row (state 0, so it is not downloaded and not playable)
     * and Media3's failed download, so the song waits in the Downloads screen and is sent again at
     * the next reconnect or by "Retry failed downloads" (OTH-09). The row of a download the server
     * refused with an error in place of the audio, which asking again will not change (a missing
     * song, a refusal; see {@link MediaAnswerCheck#isFinal}), is deleted as before. An HTTP 403 that
     * gives no reason keeps the row too, but asks for no sign-in and schedules no retry of its own.
     */
    public static void failRequestDownload(Download download, @Nullable Throwable cause) {
        if (download == null) return;
        DownloadIds.Parsed parsed = DownloadIds.parse(download.request.id);
        if (parsed != null && isAuthRefusal(cause)) {
            // The credentials were refused (an HTTP 401, or a Subsonic error 40, 41, 42 or 44): not
            // final, the song waits. The sign-in state learns of it, as it does from a read, so "Sign in needed" shows and
            // the gate holds the downloads; the sign-in sends them again with the credentials then (P3-D-03). No retry
            // of its own: asking again with the same credentials cannot work.
            downloads.put(download.request.id, download);
            reportAuthRefusalOfTheSavedAccount(parsed.getServerId(), download.request.uri);
        } else if (isRefusedAnswer(cause)) {
            if (parsed != null) getDownloadRepository().deleteFailed(parsed.getServerId(), parsed.getSongId());
            downloads.remove(download.request.id);
        } else if (parsed != null) {
            // Kept in the map with its failed state: isDownloaded says no, and the request is what is sent again.
            downloads.put(download.request.id, download);
            // Nothing else may notice the outage and its end: a retry of its own, bounded (see DownloadRetryWork).
            // Not for a 403: the server was reached and refused, so asking again on a timer cannot help. A counted
            // reconnect and "Retry failed downloads" still send it.
            if (!isForbidden(answerOf(cause)) && parsed.getServerId().equals(ActiveServer.current())) {
                DownloadRetryWork.schedule(App.getContext(), parsed.getServerId());
            }
        } else {
            // An id in the old format has no row to keep.
            downloads.remove(download.request.id);
        }
        requested.remove(download.request.id);
        failedChanged();
    }

    /**
     * What the server's answer behind a failed download means: the media-response guard's, or that of an HTTP
     * error status; null when there was no answer (a transport failure). Media3 hands over the body of an HTTP
     * error: it is read for a 403, where a Subsonic code says why, and for no other status.
     */
    @Nullable
    private static ApiOutcome answerOf(@Nullable Throwable cause) {
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof HttpDataSource.InvalidResponseCodeException) {
                HttpDataSource.InvalidResponseCodeException error = (HttpDataSource.InvalidResponseCodeException) current;
                return error.responseCode == 403
                        ? ApiOutcomeClassifier.Companion.getDEFAULT().classifyMedia(403, null, error.responseBody)
                        : new ApiOutcome.Http(error.responseCode);
            }
            if (current instanceof MediaAnswerException) return ((MediaAnswerException) current).getOutcome();
            if (current.getCause() == current) break;
        }
        return null;
    }

    /** An HTTP 403 whose body gives no reason. */
    private static boolean isForbidden(@Nullable ApiOutcome answer) {
        return answer instanceof ApiOutcome.Http && ((ApiOutcome.Http) answer).getStatus() == 403;
    }

    /**
     * True when the failure is the server refusing the credentials in place of the audio: an HTTP 401,
     * or Subsonic error 40, 41, 42 or 44, in an error body of the media-response guard or of a 403. Not
     * a refusal of this song (error 50, missing song) or of the request (error 43): that is
     * {@link #isRefusedAnswer}.
     */
    @VisibleForTesting
    static boolean isAuthRefusal(@Nullable Throwable cause) {
        ApiOutcome answer = answerOf(cause);
        if (answer instanceof ApiOutcome.AuthConflict) {
            return ((ApiOutcome.AuthConflict) answer).getCode() != SubsonicApiException.MULTIPLE_METHODS;
        }
        return answer instanceof ApiOutcome.WrongCredentials || answer instanceof ApiOutcome.MethodRefused
                || answer instanceof ApiOutcome.Http && ((ApiOutcome.Http) answer).getStatus() == 401;
    }

    /**
     * Tells the sign-in state of a refusal of a request of the saved entry. One of an earlier address or user of the
     * entry, or of an entry that cannot be read, is not told: signing in to the account in use would not change it, and
     * would be asked for again at each try.
     */
    private static void reportAuthRefusalOfTheSavedAccount(String serverId, Uri address) {
        ServerRepository servers = new ServerRepository();
        // Off the main thread, after a save of the form that is still running.
        ServerRepository.afterSaves(() -> {
            if (isOfEntry(savedEntry(servers, serverId), address)) reportAuthRefusal(serverId);
        });
    }

    /** The saved entry of this server; null when there is none or it cannot be read. */
    @Nullable
    private static Server savedEntry(ServerRepository servers, String serverId) {
        try {
            return servers.getSavedEntry(serverId);
        } catch (RuntimeException e) {
            Log.w(TAG, "Saved server not read: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * True only when the request is of the saved entry's address and user. With no entry to compare with, whose it is
     * cannot be established, and it is treated as not the entry's (ADR-004 004-5).
     */
    private static boolean isOfEntry(@Nullable Server entry, Uri address) {
        return entry != null && ServerIdentity.isMediaAddressOf(address.toString(), entry.getAddress(), entry.getUsername());
    }

    private static void reportAuthRefusal(String serverId) {
        try {
            authRefusalReporter.accept(serverId);
        } catch (RuntimeException e) {
            Log.w(TAG, "Sign-in state not told of the refusal", e);
        }
    }

    /** True when the failure carries a refusal that will not change by asking again: the media-response guard's final answers. */
    static boolean isRefusedAnswer(@Nullable Throwable cause) {
        ApiOutcome answer = answerOf(cause);
        return answer != null && MediaAnswerCheck.isFinal(answer);
    }

    /** Whether this song's download of this server failed and is kept for a retry. */
    public static boolean isFailed(String serverId, String songId) {
        Download download = downloads.get(DownloadIds.requestId(serverId, songId));
        return download != null && download.state == Download.STATE_FAILED;
    }

    /** The ids of this server's songs whose download failed and is kept for a retry. */
    public static Set<String> failedSongIds(String serverId) {
        Set<String> ids = new HashSet<>();
        for (Download download : downloads.values()) {
            if (download.state != Download.STATE_FAILED) continue;
            DownloadIds.Parsed parsed = DownloadIds.parse(download.request.id);
            if (parsed != null && parsed.getServerId().equals(serverId)) ids.add(parsed.getSongId());
        }
        return ids;
    }

    /** Changes (counts up) whenever a download becomes failed, or stops being. The Downloads screen redraws on it. */
    public static LiveData<Integer> failedChanges() {
        return failedChanges;
    }

    private static void failedChanged() {
        failedChanges.postValue(failedVersion.incrementAndGet());
    }

    /**
     * A download that was failed started again (a retry, or the song was asked for once more): it
     * is no longer failed, and counts as requested until it finishes. Called from the listener for
     * the queued and downloading states, so it must be cheap for every other download.
     */
    public static void restartedRequestDownload(Download download) {
        Download known = downloads.get(download.request.id);
        if (known == null || known.state != Download.STATE_FAILED) return;
        downloads.put(download.request.id, download);
        requested.add(download.request.id);
        failedChanged();
    }

    /**
     * Sends this server's failed downloads again: each one's own request, with its
     * {@code <serverId>|<songId>} id, which Media3 takes as a restart of the failed download. The
     * first goes through the service, which starts it if needed; the rest go to the manager at once.
     * One of an earlier address or user of the entry, or of an entry that cannot be read, stays failed: it is not sent
     * again by itself.
     * Returns how many were sent. The download gate decides whether they run now or keep waiting
     * (offline, sign-in needed, Wi-Fi only on a metered network).
     */
    public int retryFailed(String serverId) {
        // Only a song the table still waits for is sent again (P3-D-02). A failed entry with no row at
        // all (a failure from before rows were kept, a refused song) is dropped from Media3's index, so
        // nothing is downloaded behind the person's back; one whose row is no longer state 0 is left alone.
        // Reads the table: never on the main thread.
        Map<String, Integer> rowStates = rowStates(serverId);
        Server entry = savedEntry(new ServerRepository(), serverId);
        List<DownloadRequest> requests = new ArrayList<>();
        List<String> orphans = new ArrayList<>();
        for (Download download : failedDownloads(serverId)) {
            Integer rowState = rowStates.get(DownloadIds.parse(download.request.id).getSongId());
            if (rowState == null) {
                if (!requested.contains(download.request.id)) orphans.add(download.request.id);
                continue;
            }
            if (rowState != 0 || !isOfEntry(entry, download.request.uri)) continue;
            // Already sent again (by the reconnect hook, say): not twice.
            if (requested.contains(download.request.id)) continue;
            requests.add(withFreshCredentials(download.request));
        }
        dropOrphans(orphans);
        send(requests);
        return requests.size();
    }

    /**
     * After an edit of a server that keeps its library: the waiting and failed downloads of the old entry go to the
     * saved entry's address with its sign-in data, whether or not that server is signed in. Each keeps its id and the
     * cache key of its file; a running one ends where it was sent. Reads the index and the table: not on the main
     * thread. Returns how many were rebuilt or sent.
     */
    public int followServerEdit(Server old, Server edited, boolean plainHttpAllowed) {
        Map<String, String> params = App.getSubsonicClientInstance(edited).getParams();
        UnaryOperator<Uri> toEntry = uri -> {
            String moved = ServerIdentity.movedMediaAddress(uri.toString(), old, edited, plainHttpAllowed);
            return moved == null ? uri : Uri.parse(MediaUrlFactory.withCredentials(moved, params));
        };
        String serverId = edited.getServerId();
        List<DownloadRequest> queued = rebuiltQueued(serverId, toEntry);
        add(queued);

        Map<String, Integer> rowStates = rowStates(serverId);
        List<DownloadRequest> failed = new ArrayList<>();
        for (Download download : failedDownloads(serverId)) {
            Integer rowState = rowStates.get(DownloadIds.parse(download.request.id).getSongId());
            if (rowState == null || rowState != 0) continue;
            if (ServerIdentity.movedMediaAddress(download.request.uri.toString(), old, edited, plainHttpAllowed) == null) continue;
            // Also one already sent again: this request replaces it.
            failed.add(withAddress(download.request, toEntry));
        }
        send(failed);
        return queued.size() + failed.size();
    }

    private static Map<String, Integer> rowStates(String serverId) {
        Map<String, Integer> rowStates = new java.util.HashMap<>();
        for (com.gesaracino.cithara.model.Download row : getDownloadRepository().getEveryDownload(serverId)) {
            rowStates.put(row.getId(), row.getDownloadState());
        }
        return rowStates;
    }

    private static List<Download> failedDownloads(String serverId) {
        List<Download> failed = new ArrayList<>();
        for (Download download : downloads.values()) {
            if (download.state != Download.STATE_FAILED) continue;
            DownloadIds.Parsed parsed = DownloadIds.parse(download.request.id);
            if (parsed != null && parsed.getServerId().equals(serverId)) failed.add(download);
        }
        return failed;
    }

    /** Restarts failed downloads: the first through the service, which starts it if needed, the rest at once. */
    private void send(List<DownloadRequest> requests) {
        if (requests.isEmpty()) return;
        List<DownloadRequest> viaManager = requests;
        try {
            DownloadService.sendAddDownload(context, DownloaderService.class, requests.get(0), true);
            viaManager = requests.subList(1, requests.size());
        } catch (IllegalStateException e) {
            // Android refuses to start the service from the background: the manager takes them all.
            Log.w(TAG, "Download service not started for the retry", e);
        }
        for (DownloadRequest request : requests) requested.add(request.id);
        add(new ArrayList<>(viaManager));
    }

    /** Hands requests to the manager, on its own thread. */
    private void add(List<DownloadRequest> requests) {
        if (requests.isEmpty()) return;
        Runnable addAll = () -> {
            // A queued download has no stop reason (Media3 forbids one), so the plain add keeps its state.
            for (DownloadRequest request : requests) downloadManager.addDownload(request);
        };
        Looper looper = downloadManager.getApplicationLooper();
        if (looper == null || Looper.myLooper() == looper) {
            addAll.run();
        } else {
            new Handler(looper).post(addAll);
        }
    }

    /**
     * Rebuilds the queued downloads of [serverId] whose address carries stale credentials (E-03): a gate-held
     * download keeps the token it was built with, which a changed password or a new sign-in makes useless.
     * Each one goes back to the manager with the same id and the cache key it had, through the same path as
     * {@link #retryFailed} ({@link #withFreshCredentials}); one whose address is already current is left alone,
     * so it is idempotent. Failed downloads are {@link #retryFailed}'s. Reads the index: not on the main thread.
     * Returns how many were rebuilt.
     */
    public int refreshQueuedCredentials(String serverId) {
        List<DownloadRequest> requests = rebuiltQueued(serverId, credentialRefresher);
        add(requests);
        return requests.size();
    }

    /** The queued requests of this server that {@code address} changes, rebuilt. */
    private List<DownloadRequest> rebuiltQueued(String serverId, UnaryOperator<Uri> address) {
        List<DownloadRequest> requests = new ArrayList<>();
        try (DownloadCursor queued = downloadIndex.getDownloads(Download.STATE_QUEUED)) {
            while (queued.moveToNext()) {
                Download download = queued.getDownload();
                DownloadIds.Parsed parsed = DownloadIds.parse(download.request.id);
                if (parsed == null || !parsed.getServerId().equals(serverId)) continue;
                DownloadRequest fresh = withAddress(download.request, address);
                if (fresh == download.request) continue;
                requests.add(fresh);
            }
        } catch (IOException e) {
            Log.w(TAG, "Queued downloads not read for the credentials", e);
        }
        return requests;
    }

    /** The request with the credentials of the session now, when it is of the session's server and user. */
    private static DownloadRequest withFreshCredentials(DownloadRequest request) {
        return withAddress(request, credentialRefresher);
    }

    /**
     * The request sent to another address. The queued request carries the token it was built with, which a changed
     * password or a new sign-in makes useless, and Media3 keeps the address of a failed download when the same id is
     * added again, unless the new request has another. The address is the cache key of the stored file (the player
     * finds a downloaded song by it), so the request keeps the key it had: the first address, whatever the address
     * and token it is sent to now.
     */
    private static DownloadRequest withAddress(DownloadRequest request, UnaryOperator<Uri> address) {
        try {
            Uri fresh = address.apply(request.uri);
            if (fresh == null || fresh.equals(request.uri)) return request;
            return new DownloadRequest.Builder(request.id, fresh)
                    .setMimeType(request.mimeType)
                    .setStreamKeys(request.streamKeys)
                    .setKeySetId(request.keySetId)
                    .setCustomCacheKey(request.customCacheKey != null ? request.customCacheKey : request.uri.toString())
                    .setData(request.data)
                    .build();
        } catch (RuntimeException e) {
            Log.w(TAG, "Credentials not refreshed for a retry", e);
            return request;
        }
    }

    /** Takes failed downloads that no row backs out of Media3's index and out of the map. */
    private void dropOrphans(List<String> requestIds) {
        if (requestIds.isEmpty()) return;
        for (String id : requestIds) downloads.remove(id);
        Runnable removeAll = () -> {
            for (String id : requestIds) downloadManager.removeDownload(id);
        };
        Looper looper = downloadManager.getApplicationLooper();
        if (looper == null || Looper.myLooper() == looper) {
            removeAll.run();
        } else {
            new Handler(looper).post(removeAll);
        }
        failedChanged();
    }

    public static void forgetRequest(Download download) {
        requested.remove(download.request.id);
    }

    private static DownloadRepository getDownloadRepository() {
        return new DownloadRepository();
    }

    private static void insertDatabase(com.gesaracino.cithara.model.Download download) {
        getDownloadRepository().insert(download);
    }

    private static void deleteDatabase(String serverId, String id) {
        getDownloadRepository().delete(serverId, id);
    }

    private static void deleteAllDatabase() {
        getDownloadRepository().deleteAll();
    }
}