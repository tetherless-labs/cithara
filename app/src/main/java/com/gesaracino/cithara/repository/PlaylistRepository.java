package com.gesaracino.cithara.repository;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.PlaylistDao;
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao;
import com.gesaracino.cithara.database.dao.PlaylistSongDao;
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.sync.AnswerOrder;
import com.gesaracino.cithara.model.PinnedPlaylist;
import com.gesaracino.cithara.model.PlaylistSong;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.util.DownloadRepair;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

@UnstableApi
public class PlaylistRepository {
    private final com.gesaracino.cithara.library.sync.ServerChangeCounter changes;
    /** The rule of the links to a playlist, see {@link SavedLinkLookup}. */
    private final SavedLinkLookup<Playlist> linkLookup;

    public PlaylistRepository() {
        this(LibraryGraph.INSTANCE.getServerChangeCounter());
    }

    @VisibleForTesting
    PlaylistRepository(com.gesaracino.cithara.library.sync.ServerChangeCounter changes) {
        this.changes = changes;
        // Resolved when used: nothing touches the database or the network state while the repository is built.
        this.linkLookup = new SavedLinkLookup<>(com.gesaracino.cithara.ui.feedback.OfflineNotice::isOffline,
                this::askServerForPlaylist, this::readSavedPlaylist);
    }

    /** For tests: the rule of the links to a playlist, with its collaborators given. */
    @VisibleForTesting
    public PlaylistRepository(@NonNull SavedLinkLookup<Playlist> linkLookup) {
        this.changes = new com.gesaracino.cithara.library.sync.ServerChangeCounter();
        this.linkLookup = linkLookup;
    }

    private long changeCount(@Nullable String id) {
        return id == null ? 0L : changes.current(id);
    }

    private boolean current(@Nullable String id, long count) {
        return sameServer(id) && changeCount(id) == count;
    }

    private boolean commit(@Nullable String id, long count, Runnable work) {
        String key = id == null ? "" : id;
        java.util.concurrent.atomic.AtomicBoolean ran = new java.util.concurrent.atomic.AtomicBoolean();
        return changes.deliverIfCurrent(key, count, () -> {
            if (sameServer(id)) { ran.set(true); work.run(); }
        }) && ran.get();
    }

    private boolean commitWrite(String id, long count, Runnable work) {
        return changes.commitIfCurrent(id, count, () -> { if (sameServer(id)) work.run(); });
    }

    private static final MutableLiveData<Boolean> playlistUpdateTrigger = new MutableLiveData<>();

    public LiveData<Boolean> getPlaylistUpdateTrigger() {
        return playlistUpdateTrigger;
    }

    // The id of the playlist the server just deleted, for the lists on screen that hold their own
    // copy of the playlists. Sticky: an observer that arrives later gets the last id, which is
    // harmless, removing an id that is not in its list changes nothing.
    private static final MutableLiveData<String> playlistDeleted = new MutableLiveData<>();

    public LiveData<String> getPlaylistDeleted() {
        return playlistDeleted;
    }

    public void notifyPlaylistChanged() {
        String serverId = Preferences.getServerId();
        notifyPlaylistChanged(serverId, changeCount(serverId), null);
    }

    private void notifyPlaylistChanged(@Nullable String serverId, long epoch, @Nullable Runnable localChange) {
        commit(serverId, epoch, () -> playlistUpdateTrigger.postValue(true));
        if (serverId != null) catalogueGateway().acceptedMutation(serverId, epoch, localChange);
    }

    /**
     * The playlists are cached per server, and keyed by the active server id, which is what
     * {@link Preferences#getServerId()} returns. A request captures it when it is sent: the session
     * client follows the active server, so a response that arrives after a switch may belong to the
     * other server and must not be written or shown (D-10).
     */
    private static boolean sameServer(@Nullable String sentFor) {
        return Objects.equals(sentFor, Preferences.getServerId());
    }

    private static <T> LiveData<T> emptyOf(T empty) {
        return new MutableLiveData<>(empty);
    }

    /**
     * The server id a {@code local-playlist:} alias points to, or null while it is unresolved.
     * Blocks: off the main thread.
     */
    @Nullable
    private static String resolvedAlias(String server, String id) {
        var row = AppDatabase.getInstance().librarySavedSongListDao().getSync(server,
                com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.Companion.aliasKey(id));
        if (row == null) return null;
        String actual = null;
        try { actual = com.gesaracino.cithara.library.album.LibraryJson.INSTANCE.getGson().fromJson(row.getSongsJson(), String.class); }
        catch (RuntimeException ignored) { }
        return actual == null || actual.isBlank() || actual.startsWith("local-playlist:") ? null : actual;
    }

    /** A provisional identity is never sent over REST; once mapped, resolve it on the cache executor. */
    private <T> MutableLiveData<T> temporaryRead(String id, java.util.function.Function<String, LiveData<T>> remote,
                                                 java.util.function.Function<String, T> local,
                                                 @Nullable java.util.function.Consumer<T> localAnswered) {
        androidx.lifecycle.MediatorLiveData<T> result = new androidx.lifecycle.MediatorLiveData<>();
        String server = ActiveServer.current();
        long epoch = changeCount(server);
        executeCacheWrite(() -> {
            String actual = null;
            T saved = null;
            if (server != null) {
                actual = resolvedAlias(server, id);
                if (actual == null) saved = local.apply(server);
            }
            String resolved = actual;
            T snapshot = saved;
            runOnMain(() -> commit(server, epoch, () -> {
                if (resolved != null && !resolved.isBlank() && !resolved.startsWith("local-playlist:")) {
                    LiveData<T> source = remote.apply(resolved);
                    result.addSource(source, result::setValue);
                } else {
                    if (localAnswered != null) localAnswered.accept(snapshot);
                    result.setValue(snapshot);
                }
            }));
        });
        return result;
    }

    private void handleMissingPlaylist(String serverId, String id, Runnable onMissing, long count) {
        catalogueGateway().acceptedMutation(serverId, count, () -> {
            var db = AppDatabase.getInstance();
            String key = "playlist:" + id;
            if (db.outboxDao().hasPlaylistEditsSync(serverId, key)) {
                db.outboxDao().markMissingPlaylistConflictSync(serverId, key);
                // The page's card then says the playlist was deleted on the server and offers "Discard changes".
                db.librarySavedSongListDao().saveSync(new com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                        serverId, com.gesaracino.cithara.library.playlist.PlaylistDetailStore.missingKey(id), "true", System.currentTimeMillis()));
                return;
            }
            db.librarySavedSongListDao().deleteSync(serverId, com.gesaracino.cithara.library.playlist.PlaylistDetailStore.snapshotKey(id));
            db.librarySavedSongListDao().deleteSync(serverId, com.gesaracino.cithara.library.playlist.PlaylistDetailStore.projectionKey(id));
            playlistSongDao.deleteForPlaylist(serverId, id);
            pinnedPlaylistDao.unpin(serverId, id);
            syncedPlaylistDao.remove(id, serverId);
            playlistDao.deleteById(serverId, id);
            if (onMissing != null) runOnMain(() -> commit(serverId, count, onMissing));
        });
    }

    @androidx.media3.common.util.UnstableApi
    private final PinnedPlaylistDao pinnedPlaylistDao = AppDatabase.getInstance().pinnedPlaylistDao();
    private final PlaylistDao playlistDao = AppDatabase.getInstance().playlistDao();
    private final PlaylistSongDao playlistSongDao = AppDatabase.getInstance().playlistSongDao();
    private final SyncedPlaylistDao syncedPlaylistDao = AppDatabase.getInstance().syncedPlaylistDao();
    /** Reads the saved playlist behind a link, off the main thread. */
    private static final java.util.concurrent.ExecutorService LINK_READS = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.ExecutorService SYNCED_WRITES = java.util.concurrent.Executors.newSingleThreadExecutor();
    private static volatile String keptSyncRanFor;

    public void refreshAllPlaylists() {
        String serverId = Preferences.getServerId();
        if (serverId != null) catalogueGateway().prime(serverId);
    }

    @VisibleForTesting
    com.gesaracino.cithara.library.playlist.PlaylistCatalogueGateway catalogueGateway() {
        return LibraryGraph.getPlaylistCatalogueGateway();
    }

    /** Runs a read or write of the local tables. A seam for the tests, which run it on their own thread. */
    @VisibleForTesting
    void executeCacheWrite(Runnable work) {
        new Thread(work).start();
    }

    /**
     * The saved playlists of the active server, read from the local database. Blocks: call it off
     * the main thread. Empty when no server is active.
     */
    @androidx.annotation.WorkerThread
    public List<Playlist> cachedPlaylistsSync() {
        String serverId = Preferences.getServerId();
        if (serverId == null) return Collections.emptyList();
        List<Playlist> cached = playlistDao.getAllSync(serverId);
        if (cached == null) return Collections.<Playlist>emptyList();
        // A playlist whose deletion is waiting is hidden from every list, and from the search too.
        return com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection.withoutPendingDeletes(cached,
                AppDatabase.getInstance().outboxDao().pendingPlaylistDeleteKeysSync(serverId));
    }

    @androidx.media3.common.util.UnstableApi
    public LiveData<List<Playlist>> getSortedPlaylists(String sortOrder) {
        android.util.Log.d("CitharaLog", "Repo reaching DAO with: " + sortOrder);
        // Follows the active server (D-11): a screen that outlives a server switch changes partition.
        return Transformations.switchMap(ActiveServer.serverIdLiveData(),
                id -> id == null ? emptyOf(Collections.<Playlist>emptyList()) : com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection.observe(AppDatabase.getInstance(), id, () -> playlistDao.getSortedPlaylists(id, sortOrder), sortOrder, null));
    }

    /**
     * Every saved playlist of the active server, in no particular order: the data of the Library
     * tab's Playlist section, which picks its sample from it. It follows a server switch, like the
     * sorted lists (D-11), and emits again whenever the table changes.
     */
    public LiveData<List<Playlist>> getSavedPlaylists() {
        return Transformations.switchMap(ActiveServer.serverIdLiveData(),
                id -> id == null ? emptyOf(Collections.<Playlist>emptyList()) : playlistDao.getAll(id));
    }

    public LiveData<List<Playlist>> getSortedPlaylistsPreview(String sortOrder, int limit) {
        return Transformations.switchMap(ActiveServer.serverIdLiveData(),
                id -> id == null ? emptyOf(Collections.<Playlist>emptyList()) : com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection.observe(AppDatabase.getInstance(), id, () -> playlistDao.getSortedPlaylists(id, sortOrder), sortOrder, limit));
    }

    public MutableLiveData<List<Child>> getPlaylistSongs(String id) {
        return getPlaylistSongs(id, true);
    }

    /**
     * @param allowCache whether a locally cached copy may stand in when the server cannot be
     *                   reached. A caller that writes the list back must pass false, the cache is a
     *                   snapshot, and saving it would delete whatever has been added since it was
     *                   written.
     */
    public MutableLiveData<List<Child>> getPlaylistSongs(String id, boolean allowCache) {
        return getPlaylistSongs(id, allowCache, null);
    }

    /**
     * @param onMissing run on the main thread when the server says the playlist does not exist,
     *                  after its local rows are gone; that case publishes null as well, before
     *                  the runnable runs. With allowCache, every other failure (transport failure,
     *                  HTTP error, a Subsonic error other than 70, a reply without the playlist)
     *                  publishes the cached list, see {@link PlaylistCacheFallback}. When there is
     *                  none, a transport failure publishes nothing and the other failures publish
     *                  null. Without allowCache every failure publishes null. A response that
     *                  arrives after the active server changed publishes null and is not cached
     *                  (D-10).
     */
    /** The editor must show a durable pending projection before any older server answer. */
    public MutableLiveData<List<Child>> getPlaylistSongsForEditing(String id) {
        MutableLiveData<List<Child>> result = new MutableLiveData<>();
        String server = ActiveServer.current();
        long epoch = changeCount(server);
        executeCacheWrite(() -> {
            List<Child> projection = server == null ? null : com.gesaracino.cithara.library.playlist.PlaylistDetailStore.readProjection(AppDatabase.getInstance(), server, id);
            List<Child> saved = server == null ? null : com.gesaracino.cithara.library.playlist.PlaylistDetailStore.readSnapshot(AppDatabase.getInstance(), server, id);
            runOnMain(() -> {
                if (!current(server, epoch)) { result.setValue(null); return; }
                if (projection != null) { result.setValue(new ArrayList<>(projection)); return; }
                if (saved != null && com.gesaracino.cithara.core.network.NetworkGraph.getOfflineMode().current()) {
                    result.setValue(new ArrayList<>(saved)); return;
                }
                LiveData<List<Child>> fresh = getPlaylistSongs(id, true);
                fresh.observeForever(new androidx.lifecycle.Observer<List<Child>>() {
                    @Override public void onChanged(List<Child> value) {
                        fresh.removeObserver(this);
                        if (current(server, epoch)) result.setValue(value);
                    }
                });
            });
        });
        return result;
    }

    /**
     * Whether the track editor has something to open for this playlist without the server: a
     * pending projection, a saved snapshot, or saved track rows of the active server. Reports once
     * on the main thread.
     */
    public void hasSavedOrPendingTracks(String id, @NonNull java.util.function.Consumer<Boolean> onResult) {
        String server = ActiveServer.current();
        executeCacheWrite(() -> {
            boolean has = server != null && (
                    com.gesaracino.cithara.library.playlist.PlaylistDetailStore.readProjection(AppDatabase.getInstance(), server, id) != null
                            || com.gesaracino.cithara.library.playlist.PlaylistDetailStore.readSnapshot(AppDatabase.getInstance(), server, id) != null
                            || !savedSongs(server, id).isEmpty());
            runOnMain(() -> onResult.accept(has));
        });
    }

    public MutableLiveData<List<Child>> getPlaylistSongs(String id, boolean allowCache, Runnable onMissing) {
        if (id.startsWith("local-playlist:")) return temporaryRead(id,
                resolved -> getPlaylistSongs(resolved, allowCache, onMissing), server -> savedSongs(server, id), null);
        MutableLiveData<List<Child>> listLivePlaylistSongs = new MutableLiveData<>();
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);
        long revisionAtStart = sentFor == null ? 0L : catalogueGateway().detailRevision(sentFor);
        DetailRead detailRead = DetailRead.send(sentFor, id);

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!commit(sentFor, countAtStart, () -> {
                        if (!current(sentFor, countAtStart)) {
                            listLivePlaylistSongs.setValue(null);
                        } else if (PlaylistCacheFallback.shouldFallBack(response, null)) {
                            if (allowCache) {
                                fetchCachedPlaylistSongs(sentFor, id, listLivePlaylistSongs, true, countAtStart);
                            } else {
                                listLivePlaylistSongs.setValue(null);
                            }
                        } else {
                            SubsonicResponse sr = response.body().getSubsonicResponse();
                            if (sr.getPlaylist() != null) {
                                List<Child> songs = sr.getPlaylist().getEntries();
                                if (songs == null) {
                                    songs = new ArrayList<>();
                                }
                                listLivePlaylistSongs.setValue(songs);
                                // The cache thread iterates its list while the editor may be
                                // removing from the one just published, so it gets a copy.
                                if (sentFor != null && isFreshDetail(response, id))
                                    cachePlaylistSongs(sentFor, sr.getPlaylist(), new ArrayList<>(songs), countAtStart, revisionAtStart, detailRead);
                            } else {
                                // Subsonic Standard Error Code 70: The requested data was not found.
                                if (sentFor != null) handleMissingPlaylist(sentFor, id, onMissing, countAtStart);
                                listLivePlaylistSongs.setValue(null);
                            }
                        }
                        })) { listLivePlaylistSongs.setValue(null); }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        if (!current(sentFor, countAtStart)) {
                            listLivePlaylistSongs.setValue(null);
                        } else if (allowCache) {
                            fetchCachedPlaylistSongs(sentFor, id, listLivePlaylistSongs, false, countAtStart);
                        } else {
                            listLivePlaylistSongs.setValue(null);
                        }
                    }
                });

        return listLivePlaylistSongs;
    }

    /**
     * Reporting mode, for a pull-to-refresh: asks the server for the playlist and never serves the
     * saved copy, so the caller can tell a server answer from a failure and keeps the list it has
     * when there is none. It follows the failure signal of the other reporting overloads.
     * <ul>
     *   <li>A failed call (transport failure, non-2xx, no body, no envelope, a Subsonic error other
     *       than 70, a reply without the playlist, or an answer that arrives after the active
     *       server changed) posts nothing, leaves the local tables alone and reports {@code true}.</li>
     *   <li>A playlist answer posts its songs (an empty list when it has none), caches them as
     *       {@link #getPlaylistSongs(String, boolean, Runnable)} does, and reports {@code false}.
     *       {@code onAnswered} gets the playlist the answer carries (name, song count, duration)
     *       just before the songs are posted.</li>
     *   <li>Subsonic error 70 (the playlist is gone) deletes the local rows, runs {@code onMissing}
     *       on the main thread, posts null and reports {@code false}: the server answered.</li>
     * </ul>
     *
     * @param onAnswered called on the main thread for a playlist answer, before the songs are
     *                   posted. May be null.
     * @param onOutcome  called once on the main thread when the call ends, after the songs were
     *                   posted: true if it failed, false if the server answered. May be null.
     */
    public MutableLiveData<List<Child>> getPlaylistSongs(String id, @Nullable Runnable onMissing,
                                                         @Nullable Consumer<Playlist> onAnswered,
                                                         @Nullable Consumer<Boolean> onOutcome) {
        if (id.startsWith("local-playlist:")) return temporaryRead(id,
                resolved -> getPlaylistSongs(resolved, onMissing, onAnswered, onOutcome), server -> savedSongs(server, id),
                songs -> ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.Void.INSTANCE));
        MutableLiveData<List<Child>> listLivePlaylistSongs = new MutableLiveData<>();
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);
        long revisionAtStart = sentFor == null ? 0L : catalogueGateway().detailRevision(sentFor);
        DetailRead detailRead = DetailRead.send(sentFor, id);

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylistForRefresh(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!commit(sentFor, countAtStart, () -> {
                        if (!current(sentFor, countAtStart)) {
                            ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.Void.INSTANCE);
                            return;
                        }
                        if (response.raw().networkResponse() == null) {
                            ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
                            return;
                        }
                        if (PlaylistCacheFallback.shouldFallBack(response, null) ||
                                (response.body().getSubsonicResponse().getPlaylist() != null && !isFreshDetail(response, id))) {
                            ListOutcome.report(onOutcome, ListAnswer.NO_LIST);
                            return;
                        }
                        SubsonicResponse sr = response.body().getSubsonicResponse();
                        if (sr.getPlaylist() != null) {
                            List<Child> songs = sr.getPlaylist().getEntries();
                            if (songs == null) {
                                songs = new ArrayList<>();
                            }
                            if (onAnswered != null) onAnswered.accept(sr.getPlaylist());
                            listLivePlaylistSongs.setValue(songs);
                            if (sentFor != null) cachePlaylistSongs(sentFor, sr.getPlaylist(), new ArrayList<>(songs), countAtStart, revisionAtStart, detailRead);
                        } else {
                            // Subsonic Standard Error Code 70: The requested data was not found.
                            if (sentFor != null) handleMissingPlaylist(sentFor, id, onMissing, countAtStart);
                            listLivePlaylistSongs.setValue(null);
                        }
                        if (onOutcome != null) onOutcome.accept(false);
                        })) { ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.Void.INSTANCE); }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.of(t));
                    }
                });

        return listLivePlaylistSongs;
    }

    /**
     * Opening mode, for the playlist page (stale-while-revalidate): the saved songs are read while the
     * request to the server is out, and handed to {@code onSaved} as soon as they are read, so the
     * page shows them at once; the server's answer, when it comes, replaces them. The call reports
     * how the load ended, which the plain call cannot tell. It never posts null for a failure, so a
     * caller can tell "gone" from "no answer". The order of what the caller sees is always: the
     * saved songs (when there are any and no answer came first), then the answer, then the outcome.
     * <ul>
     *   <li>The server answered with the playlist: its songs are posted (an empty list when it has
     *       none), cached, and {@code false} is reported. A saved copy that was not read yet is
     *       dropped, it is older than the answer.</li>
     *   <li>Subsonic error 70 (the playlist is gone): the local rows are deleted, {@code onMissing}
     *       runs on the main thread, null is posted and {@code false} is reported: the server
     *       answered. This is the only case that runs {@code onMissing}. A saved copy that was not
     *       read yet is dropped.</li>
     *   <li>No usable answer (transport failure, non-2xx, which includes the synthetic 504 of the
     *       offline cache, no body, no envelope, another Subsonic error, a reply without the
     *       playlist, or an answer that arrives after the active server changed, see
     *       {@link PlaylistCacheFallback}): nothing is posted, nothing is deleted, and {@code true}
     *       is reported, after the saved songs were handed over if they are still to come. A
     *       response of another server is not an answer: the saved copy is not handed over then
     *       (D-10).</li>
     * </ul>
     *
     * @param onSaved   called once at most, on the main thread, with the saved songs of the playlist
     *                  (never empty) read from the partition of the server the request was sent for,
     *                  unless an answer came first or the active server changed. May be null.
     * @param onOutcome called once, on the main thread, when the load ends and after the songs it
     *                  posts: true if there was no usable answer, false if the server answered. May
     *                  be null.
     */
    public MutableLiveData<List<Child>> getPlaylistSongsOrSaved(String id, @Nullable Runnable onMissing,
                                                                @Nullable Consumer<List<Child>> onSaved,
                                                                @Nullable Consumer<Boolean> onOutcome) {
        return getPlaylistSongsOrSaved(id, onMissing, onSaved, null, onOutcome);
    }

    public MutableLiveData<List<Child>> getPlaylistSongsOrSaved(String id, @Nullable Runnable onMissing,
                                                                @Nullable Consumer<List<Child>> onSaved,
                                                                @Nullable Consumer<Playlist> onAnswered,
                                                                @Nullable Consumer<Boolean> onOutcome) {
        if (id.startsWith("local-playlist:")) return temporaryRead(id,
                resolved -> getPlaylistSongsOrSaved(resolved, onMissing, onSaved, onAnswered, onOutcome), server -> savedSongs(server, id),
                songs -> { if (onSaved != null && songs != null && !songs.isEmpty()) onSaved.accept(songs); if (onOutcome != null) onOutcome.accept(true); });
        MutableLiveData<List<Child>> listLivePlaylistSongs = new MutableLiveData<>();
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);
        long revisionAtStart = sentFor == null ? 0L : catalogueGateway().detailRevision(sentFor);
        DetailRead detailRead = DetailRead.send(sentFor, id);
        OpeningLoad load = new OpeningLoad();

        executeCacheWrite(() -> {
            List<Child> read = Collections.emptyList();
            try {
                read = savedSongs(sentFor, id);
            } finally {
                List<Child> songs = read;
                runOnMain(() -> deliverSavedSongs(load, sentFor, countAtStart, songs, onSaved));
            }
        });

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylistForRefresh(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!commit(sentFor, countAtStart, () -> {
                        if (!current(sentFor, countAtStart)) {
                            load.closed = true;
                            LoadOutcome.report(onOutcome, true);
                        } else if (response.raw().networkResponse() == null ||
                                PlaylistCacheFallback.shouldFallBack(response, null) ||
                                (response.body().getSubsonicResponse().getPlaylist() != null && !isFreshDetail(response, id))) {
                            reportFailedOpening(load, onOutcome);
                        } else {
                            load.closed = true;
                            SubsonicResponse sr = response.body().getSubsonicResponse();
                            if (sr.getPlaylist() != null) {
                                List<Child> songs = sr.getPlaylist().getEntries();
                                if (songs == null) {
                                    songs = new ArrayList<>();
                                }
                                if (onAnswered != null) onAnswered.accept(sr.getPlaylist());
                                listLivePlaylistSongs.setValue(songs);
                                if (sentFor != null) cachePlaylistSongs(sentFor, sr.getPlaylist(), new ArrayList<>(songs), countAtStart, revisionAtStart, detailRead);
                            } else {
                                // Subsonic Standard Error Code 70: The requested data was not found.
                                if (sentFor != null) handleMissingPlaylist(sentFor, id, onMissing, countAtStart);
                                listLivePlaylistSongs.setValue(null);
                            }
                            LoadOutcome.report(onOutcome, false);
                        }
                        })) { load.closed = true; LoadOutcome.report(onOutcome, true); }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        if (!current(sentFor, countAtStart)) {
                            load.closed = true;
                            LoadOutcome.report(onOutcome, true);
                        } else {
                            reportFailedOpening(load, onOutcome);
                        }
                    }
                });

        return listLivePlaylistSongs;
    }

    /**
     * What an opening load (getPlaylistSongsOrSaved) shares between its saved-copy read and its
     * request. Both reach it on the main thread, so it needs no lock.
     */
    private static final class OpeningLoad {
        /** The saved copy was read and handed over (or dropped): a failure can be reported now. */
        boolean savedRead;
        /** The load has its answer, or the answer of another server: a saved copy is no longer handed over. */
        boolean closed;
        /** The failure report that waits for the saved copy, when the request failed first. */
        @Nullable Runnable afterSaved;
    }

    /**
     * Hands the saved songs to {@code onSaved}, unless an answer came first, there are none, or the
     * active server changed since the request was sent, and then reports the failure that was
     * waiting for them. Main thread.
     */
    private void deliverSavedSongs(OpeningLoad load, @Nullable String sentFor, long count, List<Child> songs,
                                   @Nullable Consumer<List<Child>> onSaved) {
        load.savedRead = true;
        if (!load.closed && onSaved != null && !songs.isEmpty()) commit(sentFor, count, () -> onSaved.accept(songs));
        Runnable waiting = load.afterSaved;
        load.afterSaved = null;
        if (waiting != null) waiting.run();
    }

    /**
     * Reports a load with no usable answer on the main thread, after the saved songs were handed
     * over, so a caller sees them before the outcome.
     */
    private void reportFailedOpening(OpeningLoad load, @Nullable Consumer<Boolean> onOutcome) {
        Runnable report = () -> LoadOutcome.report(onOutcome, true);
        if (load.savedRead) {
            report.run();
        } else {
            load.afterSaved = report;
        }
    }

    /** Runs {@code work} on the main thread. A seam for the tests, which run it on their own thread. */
    @VisibleForTesting
    void runOnMain(Runnable work) {
        new Handler(Looper.getMainLooper()).post(work);
    }

    /** Only fresh, successful answers for the requested playlist may update durable data. */
    private static boolean isFreshDetail(Response<ApiResponse> response, String id) {
        if (!isAccepted(response) || response.raw().networkResponse() == null) return false;
        com.gesaracino.cithara.subsonic.models.PlaylistWithSongs playlist = response.body().getSubsonicResponse().getPlaylist();
        if (playlist == null || !Objects.equals(id, playlist.getId())
                || playlist.getSongCount() < 0 || playlist.getDuration() < 0
                || playlist.leavesEmptinessUnsaid()) return false;
        List<Child> entries = playlist.getEntries();
        if (entries == null) return playlist.getSongCount() == 0;
        return entries.size() == playlist.getSongCount()
                && entries.stream().allMatch(song -> song != null && song.getId() != null && !song.getId().isBlank());
    }

    /** A read of one playlist whose answer may be saved: its number among the reads of that playlist. */
    private static final class DetailRead {
        private final AnswerOrder order;
        private final long number;

        private DetailRead(AnswerOrder order) {
            this.order = order;
            this.number = order.send();
        }

        /** Null with no active server: nothing is saved then. */
        @Nullable
        static DetailRead send(@Nullable String serverId, String playlistId) {
            return serverId == null ? null : new DetailRead(LibraryGraph.INSTANCE.getPlaylistRevision().order(serverId, playlistId));
        }
    }

    private void cachePlaylistSongs(String serverId, Playlist playlist, List<Child> songs, long count, long revision, DetailRead read) {
        executeCacheWrite(() -> commitWrite(serverId, count, () ->
                catalogueGateway().commitDetailBlocking(serverId, revision, () ->
                        saveUnlessOvertaken(read, serverId, playlist, songs))));
    }

    /** Called inside the fences of the write: the list of a read sent later, already saved, is not written over. */
    private void saveUnlessOvertaken(DetailRead read, String serverId, Playlist playlist, List<Child> songs) {
        if (read.order.use(read.number)) savePlaylistDetail(serverId, playlist, songs);
    }

    /** Moves with every change of a playlist of the active server, also one still waiting to be sent. */
    public long playlistRevision() {
        String serverId = Preferences.getServerId();
        return serverId == null ? 0L : catalogueGateway().detailRevision(serverId);
    }

    @VisibleForTesting
    void savePlaylistDetail(String serverId, Playlist playlist, List<Child> songs) {
        new com.gesaracino.cithara.library.playlist.PlaylistDetailStore(AppDatabase.getInstance())
                .save(serverId, playlist, songs);
    }

    /**
     * Publishes the cached songs of the playlist, read from the partition of {@code serverId}.
     *
     * @param nullWhenEmpty what to do when there are none: publish null (the server answered, so the
     *                      caller must not wait for more) or publish nothing (the legacy outcome of
     *                      a transport failure)
     */
    private void fetchCachedPlaylistSongs(String serverId, String playlistId, MutableLiveData<List<Child>> liveData, boolean nullWhenEmpty, long count) {
        executeCacheWrite(() -> {
            List<Child> songs = savedSongs(serverId, playlistId);
            runOnMain(() -> {
                if (!commit(serverId, count, () -> {
                    if (songs.isEmpty()) { if (nullWhenEmpty) liveData.setValue(null); }
                    else liveData.setValue(songs);
                })) liveData.setValue(null);
            });
        });
    }

    /**
     * The phone's copy of the playlist's songs, with no request: {@code onSongs} with them, or
     * {@code onNone} when none are saved or the active server changed meanwhile. The same read as
     * the saved copy of {@link #getPlaylistSongsOrSaved}. One of them runs once, on the main thread.
     */
    public void getSavedPlaylistSongs(String id, Consumer<List<Child>> onSongs, Runnable onNone) {
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);
        executeCacheWrite(() -> {
            List<Child> read = Collections.emptyList();
            try {
                String readId = id;
                if (sentFor != null && id.startsWith("local-playlist:")) {
                    String resolved = resolvedAlias(sentFor, id);
                    if (resolved != null) readId = resolved;
                }
                read = savedSongs(sentFor, readId);
            } catch (RuntimeException ignored) {
                // none saved that can be read
            } finally {
                List<Child> songs = read;
                runOnMain(() -> {
                    if (songs.isEmpty() || !commit(sentFor, countAtStart, () -> onSongs.accept(songs))) onNone.run();
                });
            }
        });
    }

    /** The saved songs of the playlist in the partition of {@code serverId}, empty when there are none. Blocks: off the main thread. */
    private List<Child> savedSongs(@Nullable String serverId, String playlistId) {
        List<Child> projection = serverId == null ? null : com.gesaracino.cithara.library.playlist.PlaylistDetailStore.readProjection(AppDatabase.getInstance(), serverId, playlistId);
        if (projection != null) return new ArrayList<>(projection);
        List<Child> snapshot = serverId == null ? null : com.gesaracino.cithara.library.playlist.PlaylistDetailStore.readSnapshot(AppDatabase.getInstance(), serverId, playlistId);
        if (snapshot != null) return new ArrayList<>(snapshot);
        List<PlaylistSong> cached = serverId == null ? null : playlistSongDao.getSongsForPlaylistSync(serverId, playlistId);
        List<Child> songs = new ArrayList<>();
        if (cached == null) return songs;
        for (PlaylistSong ps : cached) {
            Child child = new Child(ps.getId());
            child.setTitle(ps.getTitle());
            child.setArtist(ps.getArtist());
            child.setAlbum(ps.getAlbum());
            child.setTrack(ps.getTrack());
            child.setCoverArtId(ps.getCoverArtId());
            child.setDuration(ps.getDuration());
            child.setAlbumId(ps.getAlbumId());
            child.setArtistId(ps.getArtistId());
            songs.add(child);
        }
        return songs;
    }

    public MutableLiveData<Playlist> getPlaylist(String id) {
        if (id.startsWith("local-playlist:")) return temporaryRead(id, this::getPlaylist,
                server -> playlistDao.getAllSync(server).stream().filter(p -> id.equals(p.getId())).findFirst().orElse(null), null);
        MutableLiveData<Playlist> playlistLiveData = new MutableLiveData<>();
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!commit(sentFor, countAtStart, () -> {
                        if (!current(sentFor, countAtStart)) {
                            // Another server's answer (D-10): neither shown nor acted on.
                            playlistLiveData.setValue(null);
                        } else if (response.isSuccessful() && response.body() != null) {
                            SubsonicResponse sr = response.body().getSubsonicResponse();
                            if (sr.getPlaylist() != null) {
                                playlistLiveData.setValue(sr.getPlaylist());
                            } else if (sr.getError() != null && sr.getError().getCode() != null && sr.getError().getCode() == 70) {
                                // Subsonic Standard Error Code 70: The requested data was not found.
                                if (sentFor != null) handleMissingPlaylist(sentFor, id, null, countAtStart);
                                playlistLiveData.setValue(null);
                            } else {
                                playlistLiveData.setValue(null);
                            }
                        } else {
                            playlistLiveData.setValue(null);
                        }
                        })) { playlistLiveData.setValue(null); }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        playlistLiveData.setValue(null);
                    }
                });

        return playlistLiveData;
    }

    /**
     * For the asset link navigator: tells "the server says it is gone" from "could not check",
     * which {@link #getPlaylist} cannot (it posts null for both). Gone also clears the stale
     * cached copy, as {@link #getPlaylist} does. An answer that arrives after the active server
     * changed is another server's and counts as UNREACHABLE.
     */
    public MutableLiveData<AssetLookup<Playlist>> lookupPlaylist(String id) {
        if (id.startsWith("local-playlist:")) return temporaryRead(id, this::lookupPlaylist,
                server -> AssetLookup.unreachable(), null);
        MutableLiveData<AssetLookup<Playlist>> result = new MutableLiveData<>();
        linkLookup.lookup(id, result::setValue);
        return result;
    }

    /** The saved half of {@link #lookupPlaylist}: the playlist of the active server that is saved and not pending deletion, or null. */
    private void readSavedPlaylist(String id, Consumer<Playlist> deliver) {
        final String readFor = com.gesaracino.cithara.library.server.ActiveServer.current();
        LINK_READS.execute(() -> {
            Playlist saved = null;
            try {
                for (Playlist playlist : cachedPlaylistsSync()) {
                    if (id.equals(playlist.getId())) {
                        saved = playlist;
                        break;
                    }
                }
            } catch (RuntimeException e) {
                android.util.Log.d("PlaylistRepository", "Saved playlist read failed (" + e.getClass().getSimpleName() + ")");
            }
            Playlist found = savedReadStillCurrent(readFor,
                    com.gesaracino.cithara.library.server.ActiveServer.current()) ? saved : null;
            runOnMain(() -> deliver.accept(found));
        });
    }

    /** A saved read belongs to the server it started for: when the active server changed meanwhile, its result is dropped. */
    @VisibleForTesting
    static boolean savedReadStillCurrent(@Nullable String readFor, @Nullable String activeNow) {
        return Objects.equals(readFor, activeNow);
    }

    /**
     * The server half of {@link #lookupPlaylist}: one request, always one classified answer. An answer
     * of another server is UNREACHABLE, and a playlist the server says is gone is dropped from the saved ones.
     */
    private void askServerForPlaylist(String id, Consumer<AssetLookup<Playlist>> deliver) {
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);

        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!commit(sentFor, countAtStart, () -> {
                        if (!current(sentFor, countAtStart)) {
                            deliver.accept(AssetLookup.unreachable());
                            return;
                        }
                        AssetLookup<Playlist> lookup = AssetLookup.classify(response, null, sr -> sr.getPlaylist());
                        if (lookup.status == AssetLookup.Status.NOT_FOUND && sentFor != null) {
                            handleMissingPlaylist(sentFor, id, null, countAtStart);
                        }
                        deliver.accept(lookup);
                        })) { deliver.accept(AssetLookup.unreachable()); }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        deliver.accept(AssetLookup.unreachable());
                    }
                });
    }

    @Nullable
    private com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient writeClient(@Nullable String serverId, long epoch) {
        if (serverId == null || changeCount(serverId) != epoch) return null;
        try {
            com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient client = catalogueGateway().writeClientBlocking(serverId);
            return changeCount(serverId) == epoch ? client : null;
        } catch (RuntimeException e) {
            android.util.Log.w("PlaylistRepository", "Could not resolve playlist write client (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    public interface AddToPlaylistCallback {
        void onSuccess();
        void onFailure();
        void onAllSkipped();

        /** The change is saved locally and awaits confirmation. */
        default void onQueued() { }

        /**
         * The change is saved, but only {@code added} of the {@code asked} songs were queued: the
         * others were already in the playlist and duplicates are off. Callers that do not tell the
         * two apart see a plain queued change.
         */
        default void onPartlySkipped(int added, int asked) { onQueued(); }

        /**
         * The change is saved and awaits confirmation, but the playlist could not be read first (no answer in time or
         * a failed read), so songs it already holds were not checked: the processor skips them later. Callers that do
         * not tell the two apart see a plain queued change.
         */
        default void onQueuedUnchecked() { onQueued(); }

        /**
         * The write was not sent: the list it works from is the saved copy and the server has not
         * given its own, so an index from it could name another song. Nothing changed. Callers that
         * can tell the user override it, the others see a failure.
         */
        default void onListNotConfirmed() {
            onFailure();
        }
    }

    /**
     * @param playlistVisibilityIsPublic true when the user marked the playlist public with the
     *                                   chooser switch. Anything else falls back to the playlist's
     *                                   cached visibility. The switch marks a playlist public and
     *                                   never sends false, because false is not a safe value to
     *                                   send.
     */
    public void addSongToPlaylist(String playlistId, ArrayList<String> songsId, Boolean playlistVisibilityIsPublic, AddToPlaylistCallback callback) {
        if (songsId == null || songsId.isEmpty()) { if (callback != null) callback.onAllSkipped(); return; }
        List<Child> additions = new ArrayList<>();
        for (String id : songsId) additions.add(new Child(id));
        addSongsToPlaylistModels(playlistId, additions, playlistVisibilityIsPublic, callback);
    }

    public void addSongsToPlaylistModels(String playlistId, List<Child> additions, Boolean playlistVisibilityIsPublic, AddToPlaylistCallback callback) {
        if (additions == null || additions.isEmpty()) { if (callback != null) callback.onAllSkipped(); return; }
        boolean allowDuplicates = Preferences.allowPlaylistDuplicates();
        boolean online = AddToPlaylistRead.canSendNow();
        // The cheap checks first; the outbox is asked only when they leave a reason to read.
        if (!AddToPlaylistRead.shouldReadFirst(allowDuplicates, playlistId, false, online)) {
            enqueueAdd(playlistId, additions, playlistVisibilityIsPublic, callback, false);
            return;
        }
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.hasBase(playlistId, hasBase -> {
            if (AddToPlaylistRead.shouldReadFirst(allowDuplicates, playlistId, hasBase, online))
                readThenEnqueue(playlistId, additions, playlistVisibilityIsPublic, callback);
            else enqueueAdd(playlistId, additions, playlistVisibilityIsPublic, callback, false);
        });
    }

    private void enqueueAdd(String playlistId, List<Child> additions, Boolean playlistVisibilityIsPublic,
                            AddToPlaylistCallback callback, boolean unchecked) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueueTracks(playlistId, "append", null, null,
                additions, null, Collections.emptyList(), Boolean.TRUE.equals(playlistVisibilityIsPublic), Preferences.allowPlaylistDuplicates(),
                (saved, queued) -> deliverAdd(callback, saved, queued, additions.size(), unchecked));
    }

    /**
     * The phone holds no copy of the playlist: asks the server for it (one call, at most
     * {@link AddToPlaylistRead#WAIT_MILLIS}), saves the answer, and only then queues the add, so the outbox can drop the
     * songs the playlist already holds and the message is true. With no usable answer the add is queued as before and
     * reported as unchecked; error 70 queues nothing. A late answer is still cached, and never queues a second time.
     */
    private void readThenEnqueue(String playlistId, List<Child> additions, Boolean playlistVisibilityIsPublic,
                                 AddToPlaylistCallback callback) {
        String sentFor = Preferences.getServerId();
        long countAtStart = changeCount(sentFor);
        long revisionAtStart = sentFor == null ? 0L : catalogueGateway().detailRevision(sentFor);
        DetailRead detailRead = DetailRead.send(sentFor, playlistId);
        AddToPlaylistRead.Decision decision = new AddToPlaylistRead.Decision();
        Consumer<AddToPlaylistRead.Next> proceed = next -> {
            if (next == null) return;
            switch (next) {
                case ENQUEUE: enqueueAdd(playlistId, additions, playlistVisibilityIsPublic, callback, false); break;
                case ENQUEUE_UNCHECKED: enqueueAdd(playlistId, additions, playlistVisibilityIsPublic, callback, true); break;
                default: if (callback != null) callback.onFailure();
            }
        };
        postDelayedOnMain(() -> proceed.accept(decision.onTimeout()), AddToPlaylistRead.WAIT_MILLIS);
        App.getSubsonicClientInstance(false)
                .getPlaylistClient()
                .getPlaylistFresh(playlistId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        AddToPlaylistRead.Fetch fetch = classifyRead(response, playlistId,
                                sentFor != null && current(sentFor, countAtStart));
                        if (fetch == AddToPlaylistRead.Fetch.ANSWER) {
                            SubsonicResponse sr = response.body().getSubsonicResponse();
                            List<Child> songs = sr.getPlaylist().getEntries() == null
                                    ? new ArrayList<>() : new ArrayList<>(sr.getPlaylist().getEntries());
                            // Saved first, then queued: the add reads the copy this writes.
                            executeCacheWrite(() -> {
                                java.util.concurrent.atomic.AtomicBoolean saved = new java.util.concurrent.atomic.AtomicBoolean();
                                commitWrite(sentFor, countAtStart, () -> saved.set(catalogueGateway().commitDetailBlocking(
                                        sentFor, revisionAtStart, () -> saveUnlessOvertaken(detailRead, sentFor, sr.getPlaylist(), songs))));
                                runOnMain(() -> proceed.accept(decision.onFetch(
                                        saved.get() ? AddToPlaylistRead.Fetch.ANSWER : AddToPlaylistRead.Fetch.FAILURE)));
                            });
                            return;
                        }
                        AddToPlaylistRead.Next next = decision.onFetch(fetch);
                        if (next == AddToPlaylistRead.Next.MISSING && sentFor != null)
                            handleMissingPlaylist(sentFor, playlistId, null, countAtStart);
                        proceed.accept(next);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        proceed.accept(decision.onFetch(AddToPlaylistRead.Fetch.FAILURE));
                    }
                });
    }

    /**
     * How a read of the playlist ended: a fresh answer for the playlist asked about, while the server and its change
     * count are still the ones the call was sent for ({@code stillCurrent}); error 70; or a failure of any other kind.
     */
    @VisibleForTesting
    static AddToPlaylistRead.Fetch classifyRead(@Nullable Response<ApiResponse> response, String id, boolean stillCurrent) {
        if (!stillCurrent || response == null || response.raw().networkResponse() == null
                || PlaylistCacheFallback.shouldFallBack(response, null)) return AddToPlaylistRead.Fetch.FAILURE;
        if (response.body().getSubsonicResponse().getPlaylist() == null) return AddToPlaylistRead.Fetch.NOT_FOUND;
        return isFreshDetail(response, id) ? AddToPlaylistRead.Fetch.ANSWER : AddToPlaylistRead.Fetch.FAILURE;
    }

    /** Runs {@code work} on the main thread after {@code delayMillis}. A seam for the tests. */
    @VisibleForTesting
    void postDelayedOnMain(Runnable work, long delayMillis) {
        new Handler(Looper.getMainLooper()).postDelayed(work, delayMillis);
    }

    /**
     * Tells the caller what an add did. With duplicates off the outbox drops the songs the playlist
     * already holds, so "saved" alone no longer means every song was queued.
     */
    @VisibleForTesting
    static void deliverAdd(AddToPlaylistCallback callback, boolean saved, int queued, int asked) {
        deliverAdd(callback, saved, queued, asked, false);
    }

    /** As above; {@code unchecked} when the playlist could not be read first, so a full queue is "not checked". */
    @VisibleForTesting
    static void deliverAdd(AddToPlaylistCallback callback, boolean saved, int queued, int asked, boolean unchecked) {
        if (callback == null) return;
        if (!saved) callback.onFailure();
        else if (asked > 0 && queued <= 0) callback.onAllSkipped();
        else if (queued < asked) callback.onPartlySkipped(queued, asked);
        else if (unchecked) callback.onQueuedUnchecked();
        else callback.onQueued();
    }

    /** Captures the exact displayed occurrences so an index cannot silently name a different song. */
    public void enqueueRemovePlaylistTrack(String playlistId, List<Child> observed, int index, AddToPlaylistCallback callback) {
        if (observed == null || index < 0 || index >= observed.size()) { callback.onFailure(); return; }
        List<Child> desired = new ArrayList<>(observed);
        desired.remove(index);
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueueTracks(playlistId, "remove", observed, desired,
                Collections.emptyList(), index, Collections.singletonList(index), false, true,
                saved -> { if (saved) callback.onQueued(); else callback.onFailure(); });
    }

    /**
     * The visibility to send with a write, or null to send none at all. True only when the server
     * has said this playlist is public.
     * <p>
     * Servers split two ways on an absent public parameter. One group reads the parameter's value,
     * so leaving it out leaves the visibility alone. The other never acts on what the value says,
     * making the playlist public whenever the parameter arrives and private when it does not. So
     * false is never sent, and true is sent whenever the playlist is known to be public, since on
     * the second group leaving it out would make that playlist private. A literal true published
     * every private playlist that was edited, which is what this exists to stop.
     * <p>
     * The value is the one the server last reported, held in the cached playlist row, which the
     * full playlist list refreshes on every load. Reading it here keeps the screens out of it and
     * costs no extra request. It touches the database, so callers have to be off the main thread.
     */
    private Boolean visibilityToSend(String serverId, String playlistId) {
        if (serverId == null) return null;
        return Boolean.TRUE.equals(playlistDao.isPlaylistPublic(serverId, playlistId)) ? Boolean.TRUE : null;
    }

    public void removeSongFromPlaylist(String playlistId, int index, AddToPlaylistCallback callback) {
        ArrayList<Integer> indexes = new ArrayList<>();
        indexes.add(index);
        removeSongsFromPlaylist(playlistId, indexes, callback);
    }

    /**
     * Removes the songs at {@code indexes} (0-based, as the server lists them) in one request.
     * <p>
     * Where the server drops every parameter whose value is 0 (the Ampache rule
     * {@link PlaylistServerRules#zeroIndexIsDropped()}, F-11), {@code songIndexToRemove=0} is
     * answered ok and removes nothing, so a removal that includes index 0 is done as a replace: the
     * playlist's entries are read from the server (never from the cache), the requested indexes are
     * dropped and the rest is sent under the same playlist id. An index the fresh list does not have
     * fails the removal instead of removing another song. Removals without index 0, and every other
     * server, keep {@code songIndexToRemove}.
     */
    public void removeSongsFromPlaylist(String playlistId, List<Integer> indexes, AddToPlaylistCallback callback) {
        if (indexes == null || indexes.isEmpty()) { if (callback != null) callback.onAllSkipped(); return; }
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueueTracks(playlistId, "remove", null, null,
                Collections.emptyList(), null, new ArrayList<>(indexes), false, true,
                saved -> { if (callback != null) { if (saved) callback.onQueued(); else callback.onFailure(); } });
    }

    /** Retained compatibility implementation; replay now uses the durable outbox. */
    private void removeSongsLegacy(String playlistId, List<Integer> indexes, AddToPlaylistCallback callback) {
        if (indexes == null || indexes.isEmpty()) {
            if (callback != null) callback.onAllSkipped();
            return;
        }
        String sentFor = Preferences.getServerId();
        long epoch = changeCount(sentFor);
        ArrayList<Integer> toRemove = new ArrayList<>(indexes);
        if (toRemove.contains(0) && zeroIndexIsDropped()) {
            removeByReplace(sentFor, epoch, playlistId, toRemove, callback);
            return;
        }
        new Thread(() -> {
            com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient client = writeClient(sentFor, epoch);
            if (client == null) { if (callback != null) runOnMain(callback::onFailure); return; }
            client.updatePlaylist(playlistId, null, visibilityToSend(sentFor, playlistId), null, toRemove)
                    .enqueue(new Callback<ApiResponse>() {
                        @Override
                        public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                            if (isAccepted(response)) notifyPlaylistChanged(sentFor, epoch, null);
                            if (callback != null) {
                                if (isAccepted(response)) callback.onSuccess();
                                else callback.onFailure();
                            }
                        }

                        @Override
                        public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                            if (callback != null) callback.onFailure();
                        }
                    });
        }).start();
    }

    /** The Ampache rule of F-11, as a seam for the tests: asked of the active server's profile. */
    @VisibleForTesting
    boolean zeroIndexIsDropped() {
        return PlaylistServerRules.zeroIndexIsDropped();
    }

    /** The Ampache rule of F-18, as a seam for the tests: asked of the active server's profile. */
    @VisibleForTesting
    boolean createRefillsExistingPlaylist() {
        return PlaylistServerRules.createRefillsExistingPlaylist();
    }

    /**
     * The removal of {@code indexes} (which include 0) as a replace, for a server that drops index 0.
     * <p>
     * The replace makes the playlist public on Ampache (F-18, recorded as
     * {@code createPlaylist/quirk-replace-by-id}), so a playlist the app has cached as private is made
     * private again with a follow-up write that sends no visibility (on Ampache an absent
     * {@code public} means private); a playlist whose visibility is not known is left as the replace
     * made it, the same as the Edit songs save. The follow-up is best effort: the songs are already
     * removed, so its failure does not fail the removal. An empty rest is sent as an empty replace,
     * which Ampache reads as "clear the playlist".
     */
    private void removeByReplace(String sentFor, long epoch, String playlistId, ArrayList<Integer> indexes, AddToPlaylistCallback callback) {
        // The cached visibility is read here, off the main thread, and before the replace changes it
        // on the server; the callbacks below then run on the thread Retrofit calls back on, as the
        // other writes' do, and touch no table.
        new Thread(() -> {
            com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient client = writeClient(sentFor, epoch);
            if (client == null) { if (callback != null) runOnMain(callback::onFailure); return; }
            readThenReplace(sentFor, epoch, client, playlistId, indexes, wasCachedAsPrivate(sentFor, playlistId), callback);
        }).start();
    }

    /** True when the cached row says the server last reported this playlist as private (not when it is unknown). Reads the table. */
    @VisibleForTesting
    boolean wasCachedAsPrivate(String serverId, String playlistId) {
        return serverId != null && Boolean.FALSE.equals(playlistDao.isPlaylistPublic(serverId, playlistId));
    }

    private void readThenReplace(String sentFor, long epoch, com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient client, String playlistId, ArrayList<Integer> indexes, boolean wasPrivate, AddToPlaylistCallback callback) {
        client.getPlaylist(playlistId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!current(sentFor, epoch) || !isAccepted(response)) {
                            if (callback != null) callback.onFailure();
                            return;
                        }
                        com.gesaracino.cithara.subsonic.models.PlaylistWithSongs current = response.body().getSubsonicResponse().getPlaylist();
                        if (current == null) {
                            if (callback != null) callback.onFailure();
                            return;
                        }
                        List<Child> entries = current.getEntries() != null ? current.getEntries() : new ArrayList<>();
                        Set<Integer> drop = new HashSet<>(indexes);
                        for (Integer index : drop) {
                            if (index == null || index < 0 || index >= entries.size()) {
                                // The page is showing a list the server no longer has: removing by
                                // position would take another song.
                                if (callback != null) callback.onFailure();
                                return;
                            }
                        }
                        ArrayList<String> rest = new ArrayList<>();
                        for (int i = 0; i < entries.size(); i++) {
                            if (!drop.contains(i)) rest.add(entries.get(i).getId());
                        }
                        client.createPlaylist(playlistId, null, rest)
                                .enqueue(new Callback<ApiResponse>() {
                                    @Override
                                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> replaced) {
                                        if (!isAccepted(replaced)) {
                                            if (callback != null) callback.onFailure();
                                            return;
                                        }
                                        if (!wasPrivate) {
                                            replaceDone(sentFor, epoch, callback);
                                            return;
                                        }
                                        // The replace published the playlist: make it private again, and
                                        // report the removal whatever that answers, the songs are gone.
                                        client.updatePlaylist(playlistId, null, null, null, null)
                                                .enqueue(new Callback<ApiResponse>() {
                                                    @Override
                                                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> restored) {
                                                        replaceDone(sentFor, epoch, callback);
                                                    }

                                                    @Override
                                                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                                                        replaceDone(sentFor, epoch, callback);
                                                    }
                                                });
                                    }

                                    @Override
                                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                                        if (callback != null) callback.onFailure();
                                    }
                                });
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        if (callback != null) callback.onFailure();
                    }
                });
    }

    private void replaceDone(String sentFor, long epoch, AddToPlaylistCallback callback) {
        notifyPlaylistChanged(sentFor, epoch, null);
        if (callback != null) callback.onSuccess();
    }

    /**
     * Asks whether creating a playlist named {@code name} would hit one of the signed-in user's own
     * public playlists that the server reuses and refills (the Ampache rule of F-18). Calls
     * {@code callback} once, on a worker thread, with that playlist or null.
     * <p>
     * Null at once, with no read, where the rule is not active. Otherwise the answer comes from the
     * playlists known to the app (the cached list, which every refresh keeps current and which reads
     * offline too); if that list is empty it has not been loaded yet, so the server is asked for it
     * once and a failure of that read counts as "no clash known" (null), so creating a playlist
     * never waits on or fails because of this check.
     */
    public void findPlaylistTheServerWouldReuse(String name, Consumer<Playlist> callback) {
        if (!createRefillsExistingPlaylist()) {
            callback.accept(null);
            return;
        }
        String sentFor = Preferences.getServerId();
        String username = Preferences.getUser();
        long requestCount = changeCount(sentFor);
        executeCacheWrite(() -> {
            Playlist reused = null;
            try {
                List<Playlist> known = sentFor == null ? Collections.emptyList() : playlistDao.getAllSync(sentFor);
                if (sentFor != null && current(sentFor, requestCount)) {
                    List<Playlist> loaded = catalogueGateway().freshReadBlocking(sentFor);
                    if (loaded != null && current(sentFor, requestCount)) known = loaded;
                }
                reused = PlaylistServerRules.existing(name, known, username, true);
            } catch (RuntimeException e) {
                android.util.Log.w("PlaylistRepository", "Could not check a new playlist name against the playlists", e);
            }
            Playlist result = reused;
            if (!commit(sentFor, requestCount, () -> callback.accept(result))) callback.accept(null);
        });
    }

    public void addSongToPlaylist(String playlistId, ArrayList<String> songsId, Boolean playlistVisibilityIsPublic) {
        addSongToPlaylist(playlistId, songsId, playlistVisibilityIsPublic, null);
    }

    public void createPlaylist(String playlistId, String name, ArrayList<String> songsId, PlaylistActionCallback callback) {
        if (playlistId != null) {
            replaceOnlyPlaylistTracks(playlistId, songsId, callback);
            return;
        }
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.create(name, songsId,
                saved -> { if (callback != null) { if (saved) callback.onQueued(); else callback.onFailure(); } });
    }

    public void updatePlaylist(String playlistId, String name, ArrayList<String> songsId, PlaylistActionCallback callback) {
        enqueueMetadata(playlistId, name, songsId,
                saved -> { if (callback != null) { if (saved) callback.onQueued(); else callback.onFailure(); } });
    }

    @VisibleForTesting
    void enqueueMetadata(String playlistId, String name, ArrayList<String> songsId, Consumer<Boolean> callback) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueue(playlistId, name, null, songsId, callback);
    }

    /** Saves tracks without re-sending a potentially stale playlist name. */
    public void replaceOnlyPlaylistTracks(String playlistId, ArrayList<String> songsId, PlaylistActionCallback callback) {
        List<Child> desired = new ArrayList<>();
        for (String id : songsId) desired.add(new Child(id));
        enqueueTrackReplacement(playlistId, null, desired, "replace", callback);
    }

    public void enqueueTrackReplacement(String playlistId, List<Child> observed, List<Child> desired, String action, PlaylistActionCallback callback) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueueTracks(playlistId, action, observed, desired,
                Collections.emptyList(), null, Collections.emptyList(), false, true,
                saved -> { if (callback != null) { if (saved) callback.onQueued(); else callback.onFailure(); } });
    }

    /**
     * Subsonic reports a refusal as HTTP 200 carrying a failed status, so the status line on its own
     * reads a refusal as a success.
     */
    static boolean isAccepted(Response<ApiResponse> response) {
        if (!response.isSuccessful() || response.body() == null) return false;

        SubsonicResponse subsonicResponse = response.body().getSubsonicResponse();

        return subsonicResponse != null && ResponseStatus.OK.equals(subsonicResponse.getStatus());
    }

    private Callback<ApiResponse> resultHandler(String sentFor, long epoch, PlaylistActionCallback callback) {
        return new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (isAccepted(response)) {
                    notifyPlaylistChanged(sentFor, epoch, null);
                    if (callback != null) callback.onSuccess();
                } else {
                    if (callback != null) callback.onFailure();
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                if (callback != null) callback.onFailure();
            }
        };
    }

    /**
     * Known limitation: the rename runs first and is not undone when the contents fail, so such a
     * save leaves the playlist renamed while reporting failure. The rename also writes the new
     * name to the local database, so the app's own playlist lists show the new name while the
     * open page still shows the old one.
     *
     * The failure path deliberately does not refresh, a reload through the server that just failed
     * can itself come back as an HTTP error, which this app reports as the playlist being gone and
     * closes the page. The success paths do refresh.
     */
    private void replacePlaylistSongs(String sentFor, long epoch, com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient client, String playlistId, ArrayList<String> songsId, PlaylistActionCallback callback) {
        if (songsId == null || songsId.isEmpty()) {
            commit(sentFor, epoch, () -> playlistUpdateTrigger.postValue(true));
            if (callback != null) callback.onSuccess();
            return;
        }

        client.createPlaylist(playlistId, null, songsId).enqueue(resultHandler(sentFor, epoch, callback));
    }

    @OptIn(markerClass = UnstableApi.class)
    private void updateLocalPlaylistName(String serverId, String id, String newName) {
        new Thread(() -> {
            playlistDao.updateName(serverId, id, newName);
        }).start();
    }

    @OptIn(markerClass = UnstableApi.class)
    public void updateLastPlayed(String playlistId) {
        String serverId = Preferences.getServerId();
        if (serverId == null) return;
        new Thread(() -> {
            playlistDao.updateLastPlayed(serverId, playlistId, System.currentTimeMillis());
        }).start();
    }

    @OptIn(markerClass = UnstableApi.class)
    public void pin(String id) {
        String serverId = Preferences.getServerId();
        if (serverId == null) return;
        new Thread(() -> {
            pinnedPlaylistDao.pin(serverId, id);
        }).start();
    }

    @OptIn(markerClass = UnstableApi.class)
    public void unpin(String id) {
        String serverId = Preferences.getServerId();
        if (serverId == null) return;
        new Thread(() -> {
            pinnedPlaylistDao.unpin(serverId, id);
        }).start();
    }

    // Keyed by the active server id, like the rest of the playlist tables (v28 remapped the URLs the flags held).
    public LiveData<Boolean> isKeptSynced(String id) {
        return Transformations.switchMap(ActiveServer.serverIdLiveData(),
                server -> server == null ? emptyOf(false) : syncedPlaylistDao.isSynced(id, server));
    }

    /** Returns false, and writes nothing, when there is no active server to key the flag by. */
    public boolean setKeptSynced(String id, boolean kept) {
        String server = Preferences.getServerId();
        if (server == null) {
            android.util.Log.w("PlaylistRepository", "No active server, keep synced not saved for " + id);
            return false;
        }
        // One writer thread keeps a fast on then off in order.
        SYNCED_WRITES.execute(() -> {
            if (kept) {
                syncedPlaylistDao.add(id, server);
            } else {
                syncedPlaylistDao.remove(id, server);
            }
        });
        return true;
    }

    // Never from the cache, a stale copy would miss exactly the tracks this exists to catch, so offline this does nothing.
    @OptIn(markerClass = UnstableApi.class)
    public void syncKeptPlaylists(Context context) {
        String server = Preferences.getServerId();
        if (server == null || !DownloadRepair.isUserAuthenticated()) return;
        // Once per server per app open, and a failed fetch hands the gate back so an offline open does not spend it.
        if (server.equals(keptSyncRanFor)) return;
        keptSyncRanFor = server;
        new Thread(() -> {
            List<Playlist> kept = syncedPlaylistDao.getAllSynced(server);
            if (kept.isEmpty()) return;

            new Handler(Looper.getMainLooper()).post(() -> {
                for (Playlist playlist : kept) {
                    LiveData<List<Child>> songs = getPlaylistSongs(playlist.getId(), false);
                    songs.observeForever(new androidx.lifecycle.Observer<List<Child>>() {
                        @Override
                        public void onChanged(List<Child> children) {
                            songs.removeObserver(this);
                            if (children == null) {
                                keptSyncRanFor = null;
                                return;
                            }
                            DownloadUtil.downloadMissing(context, children, playlist.getId(), playlist.getName(), sent -> {});
                        }
                    });
                }
            });
        }).start();
    }

    public static void resetKeptSync() {
        keptSyncRanFor = null;
    }

    public interface PlaylistActionCallback {
        void onSuccess();
        void onFailure();

        default void onQueued() { }

        default void onEmptied() {
            onFailure();
        }
    }

    public void deletePlaylist(String playlistId, PlaylistActionCallback callback) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.delete(playlistId,
                saved -> { if (callback != null) { if (saved) callback.onQueued(); else callback.onFailure(); } });
    }
    @androidx.media3.common.util.UnstableApi
    public LiveData<List<PinnedPlaylist>> getPinnedPlaylists() {
        return Transformations.switchMap(ActiveServer.serverIdLiveData(),
                id -> id == null ? emptyOf(Collections.<PinnedPlaylist>emptyList()) : pinnedPlaylistDao.getAllPinnedIds(id));
    }

    @androidx.media3.common.util.UnstableApi
    public void insertIfAbsent(Playlist playlist) {
        String serverId = Preferences.getServerId();
        if (serverId == null) return;
        InsertIfAbsentThreadSafe insert = new InsertIfAbsentThreadSafe(playlistDao, serverId, playlist);
        Thread thread = new Thread(insert);
        thread.start();
    }

    @androidx.media3.common.util.UnstableApi
    public void delete(Playlist playlist) {
        String serverId = Preferences.getServerId();
        if (serverId == null) return;
        DeleteThreadSafe delete = new DeleteThreadSafe(playlistDao, serverId, playlist);
        Thread thread = new Thread(delete);
        thread.start();
    }

    /**
     * Makes sure a playlist has a cached row without touching one that is already there. A replace
     * would overwrite every column of an existing row, and pinning has no business rewriting a row
     * it did not fetch.
     */
    private static class InsertIfAbsentThreadSafe implements Runnable {
        private final PlaylistDao playlistDao;
        private final String serverId;
        private final Playlist playlist;

        public InsertIfAbsentThreadSafe(PlaylistDao playlistDao, String serverId, Playlist playlist) {
            this.playlistDao = playlistDao;
            this.serverId = serverId;
            this.playlist = playlist;
        }

        @Override
        public void run() {
            playlistDao.insertIfAbsentFor(serverId, playlist);
        }
    }

    private static class DeleteThreadSafe implements Runnable {
        private final PlaylistDao playlistDao;
        private final String serverId;
        private final Playlist playlist;

        public DeleteThreadSafe(PlaylistDao playlistDao, String serverId, Playlist playlist) {
            this.playlistDao = playlistDao;
            this.serverId = serverId;
            this.playlist = playlist;
        }

        @Override
        public void run() {
            // By key: a playlist that came from a response or a Parcel carries no server id.
            playlistDao.deleteById(serverId, playlist.getId());
        }
    }
}
