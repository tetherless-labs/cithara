package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.album.AlbumListState;
import com.gesaracino.cithara.library.album.AlbumListSynchronizer;
import com.gesaracino.cithara.library.artist.ArtistDetail;
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository;
import com.gesaracino.cithara.library.starred.StarredState;
import com.gesaracino.cithara.library.sync.RefreshResult;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Constants;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The album list page: Home's Most played, Recently played, Recently added and New releases, the
 * starred albums, an artist's albums, a list given in the arguments, and the downloaded albums.
 * It is scoped to its fragment and kept for the next view of it (a rotation, coming back from an
 * album), so every load is tied to the list it was started for (the page counter, and a sequence
 * for the loads of one list): an answer that arrives after the page moved on touches nothing.
 *
 * What the list shows is {@link #getAlbumsSectionState()}, by the screen rule of
 * {@code SectionAvailability}: the albums the page holds (null until a list was delivered), the
 * outcome of the last load (null until one ended, true when it got no usable answer, false when
 * the server answered, also with no albums) and the offline mode.
 *
 * Where the albums come from:
 * <ul>
 *   <li>Most played, Recently played, Recently added: the saved top-20 snapshot that Home shows,
 *   at once; the server's longer list ({@link #maxNumber}) replaces it when it answers and is not
 *   saved; a failure keeps the snapshot.</li>
 *   <li>New releases: the saved list that Home shows (this year's 20 newest albums), at once; this
 *   year's albums from the server, sorted by creation date with the newest first and cut to 20
 *   as Home's list is, replace it when they arrive and are not saved; a failure keeps the
 *   snapshot.</li>
 *   <li>Starred: the saved copy and its sync state, which follow the repository by themselves.</li>
 *   <li>An artist's albums: the saved artist and its state.</li>
 *   <li>A list given in the arguments, and the downloaded albums: no load, so nothing fails, and
 *   being offline says nothing about them.</li>
 * </ul>
 */
public class AlbumListPageViewModel extends AndroidViewModel {
    private final AlbumRepository albumRepository;
    private final Supplier<ArtistLibraryRepository> artistLibrary;
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;
    private final List<Consumer<RefreshResult>> waitingForResult = new ArrayList<>();

    public String title;
    public ArtistID3 artist;
    /** The list given in the arguments, when there is one. */
    public List<AlbumID3> albums;

    public int maxNumber = 500;

    // The albums on screen: null until a list was delivered. A Mediator so that a saved copy can
    // feed it (a source is only followed while the page observes).
    private final MediatorLiveData<List<AlbumID3>> shown = new MediatorLiveData<>();

    // The outcome of the last load: null until it ended, true when it failed, false when the server
    // answered. Starred and artist's albums: the sync state of the saved copy.
    private final MediatorLiveData<Boolean> loadFailed = new MediatorLiveData<>();

    private final SectionStateLiveData albumsBaseState;
    // What the page shows: the base state, except that a saved preview is said to be one (OUX-2.04).
    private final MediatorLiveData<SectionState> albumsSectionState = new MediatorLiveData<>();
    // An artist's albums the page could not load: it shows the saved albums of that artist.
    private final androidx.lifecycle.MutableLiveData<Boolean> savedArtistAlbums = new androidx.lifecycle.MutableLiveData<>(false);

    // Tells when the app left offline mode, so a load that failed is made again.
    private final ReconnectGate reconnectGate;
    private ServerChangeGate serverChangeGate = new ServerChangeGate(null, java.util.Collections.emptyMap());
    private final ServerChangeLoadQueue serverChangeQueue = new ServerChangeLoadQueue();

    // The offline mode as the state sees it: a list that is local (given in the arguments, or the
    // downloaded albums) needs no connection, so being offline says nothing about it.
    private final LiveData<Boolean> offline;
    private final MediatorLiveData<Boolean> offlineForState = new MediatorLiveData<>();
    private boolean localList;

    // The saved copy that feeds the list while the page shows one of them, if any.
    @Nullable
    private LiveData<AlbumListState> snapshotSource;
    @Nullable
    private LiveData<StarredState<AlbumID3>> starredSource;
    @Nullable
    private LiveData<ArtistDetail> artistSource;

    // The list the page was opened for (see listKey), and how many lists were opened. A load that
    // ends after the page moved to another list must not touch the page shown now.
    @Nullable
    private String openKey;
    private int page;

    // Counts the loads of the list (opening, reload after a reconnect): only the newest one may
    // deliver.
    private int sequence;

    // The outcome of the last load of the server's list: null until it ended. Only for the lists
    // the server is asked for.
    @Nullable
    private Boolean listLoadFailed;

    // True once the server answered for the list on screen: the saved snapshot no longer feeds it.
    private boolean answered;

    public AlbumListPageViewModel(@NonNull Application application) {
        this(application, new AlbumRepository(), LibraryGraph::getArtistRepository, NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
        serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
        serverChangeQueue.setActiveServerProvider(ActiveServer::current);
    }

    @VisibleForTesting
    AlbumListPageViewModel(@NonNull Application application, @NonNull AlbumRepository albumRepository,
                           @NonNull Supplier<ArtistLibraryRepository> artistLibrary, @NonNull LiveData<Boolean> offline, long reconnectsAtStart) {
        this(application, albumRepository, artistLibrary, offline, reconnectsAtStart,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a reporting pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    AlbumListPageViewModel(@NonNull Application application, @NonNull AlbumRepository albumRepository,
                           @NonNull Supplier<ArtistLibraryRepository> artistLibrary, @NonNull LiveData<Boolean> offline, long reconnectsAtStart,
                           @NonNull BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.prepare = prepare;

        this.albumRepository = albumRepository;
        this.artistLibrary = artistLibrary;
        this.offline = offline;
        offlineForState.addSource(offline, value -> offlineForState.setValue(Boolean.TRUE.equals(value) && !localList));
        this.albumsBaseState = new SectionStateLiveData(shown, loadFailed, offlineForState);
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        albumsSectionState.addSource(albumsBaseState, s -> updateShownState());
        albumsSectionState.addSource(shown, s -> updateShownState());
        albumsSectionState.addSource(offline, s -> updateShownState());
        albumsSectionState.addSource(savedArtistAlbums, s -> updateShownState());
    }

    /**
     * The albums are a saved preview, not the list: Home's saved top-20 snapshot while the app is
     * offline and the server has not answered for it, or the saved albums of an artist the page
     * could not load. Said so with DATA_SAVED_ONLY ("Showing the albums saved on this phone"); the
     * page then counts no albums.
     */
    private void updateShownState() {
        SectionState base = albumsBaseState.getValue();
        if (base == null) return;
        SectionState wanted = base;
        if (Boolean.TRUE.equals(savedArtistAlbums.getValue()) && hasAlbums()) {
            wanted = SectionState.DATA_SAVED_ONLY;
        } else if (base == SectionState.DATA && isServerList() && !answered && Boolean.TRUE.equals(offline.getValue())) {
            wanted = SectionState.DATA_SAVED_ONLY;
        }
        if (wanted != albumsSectionState.getValue()) albumsSectionState.setValue(wanted);
    }

    /** A local list needs no connection: the state ignores the offline mode for it. */
    private void setLocalList(boolean local) {
        if (localList == local) return;
        localList = local;
        offlineForState.setValue(Boolean.TRUE.equals(offline.getValue()) && !localList);
    }

    /**
     * The albums on screen: null until a list was delivered. It starts no load: {@link #openList()}
     * does.
     */
    public LiveData<List<AlbumID3>> getAlbumList() {
        return shown;
    }

    /**
     * What the list shows, by {@code SectionAvailability}: the albums, with "Couldn't update" over
     * them when the last load got no usable answer and the app is online; offline with nothing
     * saved "You're offline, and nothing is saved on your device yet"; online with no usable answer and nothing saved "Couldn't
     * update"; a list the server answered with no albums EMPTY ("No content"); a load that is
     * running LOADING. Every load ends with an outcome, so it never stays LOADING.
     */
    public LiveData<SectionState> getAlbumsSectionState() {
        return albumsSectionState;
    }

    /**
     * True when the albums on screen are the server's answer and not only the saved snapshot of
     * Home's lists (which holds 20 albums). The page counts its albums only then.
     */
    public boolean hasServerAnswer() {
        return answered;
    }

    /** True for the lists the page asks the server for: Home's four lists. */
    private boolean isServerList() {
        return albums == null && (serverType() != null || Constants.ALBUM_NEW_RELEASES.equals(title));
    }

    /** The {@code getAlbumList2} type of Home's three lists, or null for any other list. */
    @Nullable
    private String serverType() {
        if (albums != null || title == null) return null;
        switch (title) {
            case Constants.ALBUM_RECENTLY_PLAYED:
                return "recent";
            case Constants.ALBUM_MOST_PLAYED:
                return "frequent";
            case Constants.ALBUM_RECENTLY_ADDED:
                return "newest";
            default:
                return null;
        }
    }

    /** The list the fields describe, as an identity: opening the same list again is not a new page. */
    private String listKey() {
        if (albums != null) return "passed|" + (title == null ? "" : title);

        String t = title == null ? "" : title;
        if (Constants.ALBUM_FROM_ARTIST.equals(t)) return t + "|" + (artist == null ? "" : artist.getId());
        return t;
    }

    /**
     * Opens the list the fields describe and loads it, once per view of the page. Another list than
     * the one on screen starts a new page: the albums and the outcome are cleared at once, so the
     * page shows loading (or "You're offline, and nothing is saved on your device yet") and never the albums of the list before. The
     * same list again keeps what it holds while the load runs, and its outcome says whether the
     * answer replaced it.
     */
    public void openList() {
        String key = listKey();
        if (!key.equals(openKey)) {
            page++;
            openKey = key;
            sequence++;
            listLoadFailed = null;
            answered = false;
            savedArtistAlbums.setValue(false);
            detachSources();
            loadFailed.setValue(null); // before the list, so the new page starts loading and not failed
            shown.setValue(null);
        } else if (!hasAlbums()) {
            loadFailed.setValue(null);
        }

        String type = serverType();
        if (albums != null) {
            // Given: no load, nothing can fail.
            setLocalList(true);
            detachSources();
            shown.setValue(new ArrayList<>(albums));
            loadFailed.setValue(false);
        } else if (type != null) {
            setLocalList(false);
            if (!answered) attachSnapshot(type);
            loadList();
        } else if (Constants.ALBUM_STARRED.equals(title)) {
            setLocalList(false);
            attachStarred();
        } else if (Constants.ALBUM_NEW_RELEASES.equals(title)) {
            // Home's New releases: the saved list at once, like the three above, then this year's albums.
            setLocalList(false);
            if (!answered) attachSnapshot(AlbumListSynchronizer.NEW_RELEASES);
            loadList();
        } else if (Constants.ALBUM_FROM_ARTIST.equals(title) && artist != null) {
            setLocalList(false);
            attachArtist(artist.getId());
        } else {
            // The downloaded albums, or a list this page does not load: local only, no albums, and
            // nothing failed.
            setLocalList(true);
            detachSources();
            shown.setValue(new ArrayList<>());
            loadFailed.setValue(false);
        }
    }

    private boolean hasAlbums() {
        List<AlbumID3> current = shown.getValue();
        return current != null && !current.isEmpty();
    }

    // ---- the saved copies

    /** Home's list (the new releases too): the saved snapshot is the list until the server answers. */
    private void attachSnapshot(String type) {
        detachSources();
        LiveData<AlbumListState> source = albumRepository.getSavedAlbumList(type);
        snapshotSource = source;
        // Only the albums: the outcome of this page is the one of its own request. The repository's
        // list is shared with its flow: a copy.
        shown.addSource(source, state -> {
            if (!answered && state.getSettled()) shown.setValue(new ArrayList<>(state.getAlbums()));
        });
    }

    private void attachStarred() {
        detachSources();
        LiveData<StarredState<AlbumID3>> source = albumRepository.getStarredAlbumsState();
        starredSource = source;
        loadFailed.addSource(source, state -> loadFailed.setValue(state.getSettled() ? state.getLoadFailed() : null));
        // The repository's list is shared with its flow and the adapter sorts its own: a copy.
        shown.addSource(source, state -> shown.setValue(state.getSettled() ? new ArrayList<>(state.getItems()) : null));
    }

    private void attachArtist(String artistId) {
        detachSources();
        LiveData<ArtistDetail> source = artistLibrary.get().artistDetailLiveData(artistId);
        artistSource = source;
        shown.addSource(source, detail -> {
            if (detail == null) return;

            // The albums are the artist's only once the artist was fetched; they come in the same
            // value as their state, so the list and its outcome never disagree.
            if (detail.getAlbumsState() != com.gesaracino.cithara.library.artist.AlbumsState.UNAVAILABLE) savedArtistAlbums.setValue(false);
            switch (detail.getAlbumsState()) {
                case AVAILABLE:
                    shown.setValue(new ArrayList<>(detail.getAlbums()));
                    loadFailed.setValue(false);
                    break;
                case UNAVAILABLE:
                    // Never fetched and the last attempt failed: the saved albums of this artist,
                    // if there are any, as what is saved (never as the artist's list, D-3).
                    if (detail.getSavedOnly()) {
                        savedArtistAlbums.setValue(true);
                        shown.setValue(new ArrayList<>(detail.getSavedAlbums()));
                    } else {
                        savedArtistAlbums.setValue(false);
                        shown.setValue(null);
                    }
                    loadFailed.setValue(true);
                    break;
                case REMOVED:
                    // The artist is gone from the server: an answer with no albums.
                    shown.setValue(new ArrayList<>());
                    loadFailed.setValue(false);
                    break;
                default:
                    // The first load has not finished.
                    shown.setValue(null);
                    loadFailed.setValue(null);
                    break;
            }
        });
    }

    private void detachSources() {
        LiveData<AlbumListState> snapshot = snapshotSource;
        if (snapshot != null) shown.removeSource(snapshot);
        snapshotSource = null;

        LiveData<StarredState<AlbumID3>> starredList = starredSource;
        if (starredList != null) {
            loadFailed.removeSource(starredList);
            shown.removeSource(starredList);
        }
        starredSource = null;

        LiveData<ArtistDetail> artistDetail = artistSource;
        if (artistDetail != null) shown.removeSource(artistDetail);
        artistSource = null;
    }

    // ---- the server's list

    /**
     * Starts a load of the list on screen with the repository's reporting overload: the outcome
     * comes with it, after the albums were delivered.
     */
    private void loadList() {
        loadList(false, null);
    }

    /**
     * {@code fromServer} is true for a pull: only an answer of the server counts. {@code onEnded}, when not null,
     * gets whether this load failed, once, even if a newer load superseded it.
     */
    private void loadList(boolean fromServer, @Nullable Consumer<Boolean> onEnded) {
        int startedOn = page;
        int mine = ++sequence;
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token = serverChangeQueue.started();

        Function<Consumer<Boolean>, LiveData<List<AlbumID3>>> start = listCall(fromServer);
        // Set after the call returns: the repository answers later, from a callback.
        LiveData<List<AlbumID3>>[] live = newHolder();
        Boolean[] early = {null};
        Consumer<Boolean> onOutcome = failed -> {
            if (live[0] == null) early[0] = failed; else finishListLoad(startedOn, mine, live[0], failed, token, onEnded);
        };
        live[0] = start.apply(onOutcome);
        if (early[0] != null) finishListLoad(startedOn, mine, live[0], early[0], token, onEnded);
    }

    private void finishListLoad(int startedOn, int mine, LiveData<List<AlbumID3>> live, boolean failed,
                                com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token, @Nullable Consumer<Boolean> onEnded) {
        listEnded(startedOn, mine, live, failed);
        if (onEnded != null) onEnded.accept(failed);
        if (serverChangeQueue.finished(token) && openKey != null && isServerList()) loadList();
    }

    @SuppressWarnings("unchecked")
    private static LiveData<List<AlbumID3>>[] newHolder() {
        return (LiveData<List<AlbumID3>>[]) new LiveData<?>[1];
    }

    private Function<Consumer<Boolean>, LiveData<List<AlbumID3>>> listCall(boolean fromServer) {
        String type = serverType();
        int size = maxNumber;
        if (type != null) return onOutcome -> albumRepository.getAlbums(type, size, null, null, fromServer, onOutcome);

        // New releases: this year's albums.
        int year = Calendar.getInstance().get(Calendar.YEAR);
        return onOutcome -> albumRepository.getAlbums("byYear", size, year, year, fromServer, onOutcome);
    }

    /**
     * Gives the page the outcome of a load, after the albums it carried were delivered (a
     * repository sets the list before it reports). A load for a list the page has left, or an
     * older one than the newest, says nothing. An answer replaces the albums, the saved snapshot
     * included, and a failure keeps them.
     */
    private void listEnded(int startedOn, int mine, LiveData<List<AlbumID3>> live, boolean failed) {
        if (startedOn != page || mine != sequence) return;

        listLoadFailed = failed;
        if (!failed) {
            answered = true;
            // The answer is the list now: the saved snapshot is not followed any more.
            detachSources();
            List<AlbumID3> answer = live.getValue();
            if (answer != null) shown.setValue(prepared(answer));
        }
        loadFailed.setValue(failed);
    }

    /**
     * What the page shows of an answer: a copy, so that the page may sort it. The new releases are
     * the 20 most recently added albums of the year.
     */
    private List<AlbumID3> prepared(List<AlbumID3> answer) {
        List<AlbumID3> copy = new ArrayList<>(answer);
        if (Constants.ALBUM_NEW_RELEASES.equals(title)) {
            copy.sort(Comparator.comparing(AlbumID3::getCreated,
                    Comparator.nullsFirst(Comparator.naturalOrder())).reversed());
            return new ArrayList<>(copy.subList(0, Math.min(20, copy.size())));
        }
        return copy;
    }

    // ---- the user's refresh

    /**
     * The pull that reports: probes first when the server is marked unreachable
     * ({@code ManualRefresh}; nothing is sent without a device network, the result is OFFLINE),
     * then asks the server for the list on screen again and tells {@code onResult}, exactly once,
     * on the main thread: DONE, FAILED, or OFFLINE. The albums on screen stay whatever the result.
     * Home's four lists load again; Starred and an artist's albums force the sync of their saved
     * copy; a list given in the arguments and the downloaded albums have nothing to ask (DONE).
     * A pull that arrives while one runs joins it and gets the same result. Main thread only.
     * Offline, the result is OFFLINE (after the probe, at most 1.5 s, when the server is marked unreachable); if the probe that {@code ManualRefresh}
     * keeps running then finds the server, the same forced load runs once more, quietly: no result
     * is told, and nothing happens if the page on screen has changed or the model is cleared.
     */
    public void refresh(@NonNull Consumer<RefreshResult> onResult) {
        waitingForResult.add(onResult);
        if (waitingForResult.size() > 1) return;
        String pulledOn = openKey;
        prepare.accept(online -> {
            if (!online) {
                finishRefresh(RefreshResult.OFFLINE);
            } else {
                forceList(this::finishRefresh);
            }
        }, () -> {
            if (cleared || pulledOn == null || !pulledOn.equals(openKey)) return;
            forceList(result -> { });
        });
    }

    private void forceList(Consumer<RefreshResult> done) {
        if (openKey == null || albums != null) {
            done.accept(RefreshResult.DONE);
        } else if (isServerList()) {
            loadList(true, failed -> done.accept(failed ? RefreshResult.FAILED : RefreshResult.DONE));
        } else if (Constants.ALBUM_STARRED.equals(title)) {
            albumRepository.reloadStarredAlbums(outcome -> done.accept(RefreshResult.of(outcome)));
        } else if (Constants.ALBUM_FROM_ARTIST.equals(title) && artist != null) {
            artistLibrary.get().refreshArtistForcedAsync(artist.getId(), outcome -> done.accept(RefreshResult.of(outcome)));
        } else {
            done.accept(RefreshResult.DONE);
        }
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }

    private void finishRefresh(RefreshResult result) {
        List<Consumer<RefreshResult>> toTell = new ArrayList<>(waitingForResult);
        waitingForResult.clear();
        for (Consumer<RefreshResult> consumer : toTell) consumer.accept(result);
    }

    // ---- the reconnect

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode and the last load failed, it is made again, for the list on
     * screen, with no message: an answer replaces the albums, a failure keeps them. A load that
     * went well is left alone, and so is one that is still running. Starred and an artist's
     * albums: the saved copy is asked to bring itself up to date. Main thread only.
     */
    public void onServerChanges(java.util.Map<String, Long> counts) {
        onServerChanges(ActiveServer.current(), counts);
    }

    @VisibleForTesting
    void onServerChanges(String serverId, java.util.Map<String, Long> counts) {
        boolean selectionChanged = !java.util.Objects.equals(serverChangeGate.getServer(), serverId);
        serverChangeQueue.select(serverId);
        boolean changed = serverChangeGate.changed(serverId, counts);
        if (!changed && !selectionChanged) return;
        if (openKey == null || !isServerList()) return;
        sequence++;
        if (changed && serverChangeQueue.request()) loadList();
    }

    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects) || openKey == null) return;

        if (Constants.ALBUM_STARRED.equals(title) && albums == null) {
            if (Boolean.TRUE.equals(loadFailed.getValue())) albumRepository.reloadStarredAlbums();
        } else if (Constants.ALBUM_FROM_ARTIST.equals(title) && albums == null) {
            if (Boolean.TRUE.equals(loadFailed.getValue()) && artist != null) {
                artistLibrary.get().refreshArtistForcedAsync(artist.getId(), outcome -> { });
            }
        } else if (isServerList() && Boolean.TRUE.equals(listLoadFailed)) {
            if (!hasAlbums()) loadFailed.setValue(null);
            loadList();
        }
    }
}
