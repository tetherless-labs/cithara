package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.album.AlbumDetail;
import com.gesaracino.cithara.library.album.AlbumExtrasStore;
import com.gesaracino.cithara.library.album.AlbumLibraryRepository;
import com.gesaracino.cithara.library.album.TracksState;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.AssetLookup;
import com.gesaracino.cithara.repository.FavoriteRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.AlbumInfo;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionAvailability;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.gesaracino.cithara.util.MusicUtil;

import java.util.Date;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class AlbumPageViewModel extends AndroidViewModel {
    private final AlbumRepository albumRepository;
    private final ArtistRepository artistRepository;
    private final FavoriteRepository favoriteRepository;
    // The library repository, read when needed: it is not ready before the app has started.
    private final Supplier<AlbumLibraryRepository> libraryRepository;
    private String albumId;
    private String artistId;
    private final MutableLiveData<AlbumID3> album = new MutableLiveData<>(null);
    private LiveData<List<Child>> albumSongLiveList;
    private LiveData<TracksState> tracksState;

    // The track list by the screen rule (SectionAvailability), for the shown album. Its data is the
    // saved or answered tracks (null while there is nothing to show), its outcome follows the
    // album's detail: LOADING null, AVAILABLE false (true when the last refresh failed), UNAVAILABLE true.
    private LiveData<SectionState> tracksSectionState;
    private MutableLiveData<List<Child>> tracksData;
    private MutableLiveData<Boolean> tracksFailed;
    // The album could not be loaded and the page shows the songs of it that are saved on this phone
    // (OUX-2.04): their number, null otherwise. They are part of the album, never the album (D-3).
    private MutableLiveData<Integer> savedOnlyCount;
    // What the album detail says about the last refresh (null until it ended), and whether the
    // user's own pull-to-refresh failed since the detail last said so. Both belong to the shown page.
    private Boolean detailFailed;
    private boolean pullFailed;

    // The notes the page observes: the saved copy first, then the last getAlbumInfo() answer, which
    // a refresh feeds again.
    private MutableLiveData<AlbumInfo> albumInfo;
    // The outcome of the getAlbumInfo2 call: null until it ended, true when it failed, false when the server answered.
    private MutableLiveData<Boolean> albumInfoFailed;

    // The saved copy of the notes, read when needed: the library is not ready before the app has started.
    private final Supplier<AlbumExtrasStore> extrasStore;

    // NetworkGraph.offlineMode's state: no usable network, or the server is unreachable.
    private final LiveData<Boolean> offline;

    // Tells when the app left offline mode, so the notes that failed are asked again. (The tracks
    // are refreshed on a reconnect by the library repository itself.)
    private final ReconnectGate reconnectGate;
    private ServerChangeGate serverChangeGate = new ServerChangeGate(null, java.util.Collections.emptyMap());
    private final ServerChangeLoadQueue infoChangeQueue = new ServerChangeLoadQueue();
    private int infoSequence;
    private int serverChangeEpoch;


    // True while a pull-to-refresh runs.
    private final MutableLiveData<Boolean> refreshing = new MutableLiveData<>(false);

    // Counts the pages shown (setAlbum). A refresh that ends after the page moved on, to another
    // album or to a new view of the same one, must not touch the page that is shown now.
    private int page;

    // The step before a pull (ManualRefresh.prepareThen), and whether the model was cleared: the
    // quiet refresh after a background probe does nothing then.
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;

    public AlbumPageViewModel(@NonNull Application application) {
        this(application, new AlbumRepository(), new ArtistRepository(), new FavoriteRepository(), LibraryGraph::getAlbumRepository,
                LibraryGraph::getAlbumExtrasStore, NetworkGraph.getOfflineMode().isOfflineLiveData(), NetworkGraph.getOfflineMode().currentReconnects());
        serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
        infoChangeQueue.setActiveServerProvider(ActiveServer::current);
    }

    @VisibleForTesting
    AlbumPageViewModel(@NonNull Application application, @NonNull AlbumRepository albumRepository, @NonNull ArtistRepository artistRepository,
                       @NonNull FavoriteRepository favoriteRepository, @NonNull Supplier<AlbumLibraryRepository> libraryRepository,
                       @NonNull Supplier<AlbumExtrasStore> extrasStore, @NonNull LiveData<Boolean> offline, long reconnectsAtStart) {
        this(application, albumRepository, artistRepository, favoriteRepository, libraryRepository, extrasStore, offline, reconnectsAtStart,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    AlbumPageViewModel(@NonNull Application application, @NonNull AlbumRepository albumRepository, @NonNull ArtistRepository artistRepository,
                       @NonNull FavoriteRepository favoriteRepository, @NonNull Supplier<AlbumLibraryRepository> libraryRepository,
                       @NonNull Supplier<AlbumExtrasStore> extrasStore, @NonNull LiveData<Boolean> offline, long reconnectsAtStart,
                       @NonNull BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.prepare = prepare;

        this.albumRepository = albumRepository;
        this.artistRepository = artistRepository;
        this.favoriteRepository = favoriteRepository;
        this.libraryRepository = libraryRepository;
        this.extrasStore = extrasStore;
        this.offline = offline;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
    }

    public LiveData<List<Child>> getAlbumSongLiveList() {
        return albumSongLiveList;
    }

    /** The state of the album's track list, for the page to close itself on {@link TracksState#REMOVED}. What the list shows is {@link #getTracksSectionState()}. */
    public LiveData<TracksState> getTracksState() {
        return tracksState;
    }

    /**
     * The track list: what the screen shows, by {@link SectionAvailability}. The tracks, with
     * "Couldn't update" over them when the last refresh failed and the app is online; offline with
     * nothing saved "You're offline, and nothing is saved on your device yet"; online and failed with nothing saved "Couldn't update"; an album the
     * server answered with no tracks "No content"; the first load "Loading…". Available once
     * {@link #setAlbum} was called.
     */
    public LiveData<SectionState> getTracksSectionState() {
        return tracksSectionState;
    }

    public MutableLiveData<AlbumID3> getAlbum() {
        return album;
    }

    public void setAlbum(LifecycleOwner owner, AlbumID3 album) {
        this.albumId = album.getId();
        // A new page: a refresh of the earlier one has nothing left to end here.
        page++;
        refreshing.setValue(false);
        // A new page asks for its own notes and starts its track list with nothing and no outcome.
        albumInfo = null;
        albumInfoFailed = null;
        detailFailed = null;
        pullFailed = false;
        MutableLiveData<List<Child>> data = new MutableLiveData<>();
        MutableLiveData<Boolean> failed = new MutableLiveData<>(null);
        tracksData = data;
        tracksFailed = failed;
        MutableLiveData<Integer> savedCount = new MutableLiveData<>(null);
        savedOnlyCount = savedCount;
        SectionStateLiveData base = new SectionStateLiveData(data, failed, offline);
        // Saved songs instead of the album: always the "saved on this phone" notice, offline or not,
        // so a part of an album is never presented as the album.
        MediatorLiveData<SectionState> shown = new MediatorLiveData<>();
        Runnable update = () -> {
            SectionState state = savedCount.getValue() != null && base.getValue() != null ? SectionState.DATA_SAVED_ONLY : base.getValue();
            if (state != null && state != shown.getValue()) shown.setValue(state);
        };
        shown.addSource(base, s -> update.run());
        shown.addSource(savedCount, s -> update.run());
        tracksSectionState = shown;
        // setValue, not postValue: setAlbum runs on the main thread, and a posted navigation album
        // could land after the first cached album from the detail below and overwrite it.
        this.album.setValue(album);
        this.artistId = album.getArtistId();

        LiveData<AlbumDetail> detail = libraryRepository.get().albumDetailLiveData(albumId);
        // The album's tracks, or (never fetched, and the load is offline or failed) the saved ones. The
        // adapter and the Play and Shuffle buttons follow this one list, so they play what is shown.
        this.albumSongLiveList = Transformations.map(detail, d -> d.getSavedOnly() ? d.getSavedTracks() : d.getTracks());
        this.tracksState = Transformations.map(detail, AlbumDetail::getTracksState);

        detail.observe(owner, d -> {
            // The repository reuses the album instance across state-only changes: skip those, so
            // the page does not rebuild its adapter (and lose the scroll position) needlessly.
            AlbumID3 cached = d.getAlbum();
            if (cached != null && cached != this.album.getValue()) this.album.setValue(cached);

            if (tracksData == data) publishTracks(d, data, failed);
        });
    }

    /**
     * Gives the track list's section its data and its outcome from the album detail. The tracks
     * count only when {@link TracksState#AVAILABLE} (rows saved without a successful fetch are
     * partial, D-3). Their outcome: the first load has none, an album that was fetched says whether
     * its last refresh failed, one that never was and failed is failed. An album the server says is
     * gone has neither (the page closes itself).
     */
    private void publishTracks(AlbumDetail detail, MutableLiveData<List<Child>> data, MutableLiveData<Boolean> failed) {
        TracksState state = detail.getTracksState();
        boolean available = state == TracksState.AVAILABLE;
        detailFailed = state == TracksState.UNAVAILABLE ? Boolean.TRUE
                : available ? Boolean.valueOf(detail.getLastRefreshFailed()) : null;
        // Once the detail no longer says "failed", an earlier failure of the user's pull is over too.
        if (!Boolean.TRUE.equals(detailFailed)) pullFailed = false;

        boolean savedOnly = detail.getSavedOnly();
        if (savedOnlyCount != null) {
            Integer count = savedOnly ? detail.getSavedTracks().size() : null;
            if (!java.util.Objects.equals(savedOnlyCount.getValue(), count)) savedOnlyCount.setValue(count);
        }
        data.setValue(available ? detail.getTracks() : savedOnly ? detail.getSavedTracks() : null);
        failed.setValue(tracksOutcome());
    }

    /**
     * The number of songs the page shows from this phone when it could not load the album, null when
     * it shows the album. For the header's "N of M songs saved".
     */
    public LiveData<Integer> getSavedOnlyCount() {
        return savedOnlyCount;
    }

    /** What the track list's load ended with: failed when the detail says so, or the user's pull just failed. */
    @Nullable
    private Boolean tracksOutcome() {
        return Boolean.TRUE.equals(detailFailed) || pullFailed ? Boolean.TRUE : detailFailed;
    }

    public void setFavorite() {
        setFavorite(null);
    }

    /** Favourites are saved locally before delivery. */
    public void setFavorite(Runnable onSavedForLater) {
        AlbumID3 currentAlbum = album.getValue();
        if (currentAlbum == null) return;
        setFavorite(FavoriteRegistry.resolve(FavoriteRegistry.Kind.ALBUM, currentAlbum.getId(), currentAlbum.getStarred() != null), onSavedForLater);
    }

    public void setFavorite(boolean currentlyStarred, Runnable onSavedForLater) {
        AlbumID3 currentAlbum = album.getValue();
        if (currentAlbum == null) return;
        if (currentlyStarred) {
            // The app's offline state, as the "Offline" chip shows it: a server on the local network
            // answers also without validated internet, and a server known to be down is not tried.
            if (NetworkGraph.getOfflineMode().current()) {
                removeFavoriteOffline(currentAlbum, onSavedForLater);
            } else {
                removeFavoriteOnline(currentAlbum, onSavedForLater);
            }
        } else {
            if (NetworkGraph.getOfflineMode().current()) {
                setFavoriteOffline(currentAlbum, onSavedForLater);
            } else {
                setFavoriteOnline(currentAlbum, onSavedForLater);
            }
        }
    }

    private void removeFavoriteOffline(AlbumID3 album, Runnable onSavedForLater) {
        Date previousStarred = album.getStarred();
        favoriteRepository.enqueueWithStatus(null, album.getId(), null, false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { album.setStarred(previousStarred); if (this.album.getValue() == album) this.album.postValue(album); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });
        album.setStarred(null);
        this.album.postValue(album);
    }

    private void removeFavoriteOnline(AlbumID3 album, Runnable onSavedForLater) {
        Date previousStarred = album.getStarred();
        favoriteRepository.enqueueWithStatus(null, album.getId(), null, false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { album.setStarred(previousStarred); if (this.album.getValue() == album) this.album.postValue(album); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });

        album.setStarred(null);
        this.album.postValue(album);
    }

    private void setFavoriteOffline(AlbumID3 album, Runnable onSavedForLater) {
        Date previousStarred = album.getStarred();
        favoriteRepository.enqueueWithStatus(null, album.getId(), null, true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { album.setStarred(previousStarred); if (this.album.getValue() == album) this.album.postValue(album); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            // Starred offline: the songs come from the saved library, see StarredAutoDownload.
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onAlbumStarred(getApplication(), album.getId());
        });
        album.setStarred(new Date());
        this.album.postValue(album);
    }

    private void setFavoriteOnline(AlbumID3 album, Runnable onSavedForLater) {
        Date previousStarred = album.getStarred();
        favoriteRepository.enqueueWithStatus(null, album.getId(), null, true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { album.setStarred(previousStarred); if (this.album.getValue() == album) this.album.postValue(album); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onAlbumStarred(getApplication(), album.getId());
        });

        album.setStarred(new Date());
        this.album.postValue(album);
    }

    /**
     * The artist of the shown album, to open its page: always one answer ({@link AssetLookup}), also
     * when the server cannot answer, from the saved artist or, when none is saved, from the album's
     * artist id and name. Only an album with no artist id cannot be opened.
     */
    public LiveData<AssetLookup<ArtistID3>> getArtist() {
        AlbumID3 shown = album.getValue();
        return artistRepository.lookupArtist(artistId, shown != null ? shown.getArtist() : null);
    }

    /**
     * The notes of the shown album. The LiveData first has the saved copy (if there is one, read
     * off the main thread), and then the server's answer, which replaces it and is saved. A copy
     * that arrives after the answer, or after the page moved on, is dropped. A failed call posts
     * nothing and saves nothing, so the notes on screen stay. An answer with no notes is an
     * {@link AlbumInfo} with none: see {@link #hasNotes}. Asks the server on each call.
     *
     * <p>The notes are a detail of the header, not a section: they show when there are some and
     * are hidden otherwise, with no notice.
     */
    public LiveData<AlbumInfo> getAlbumInfo() {
        MutableLiveData<Boolean> failed = new MutableLiveData<>(null);
        albumInfoFailed = failed;
        // What the page observes: no value until the saved copy or the answer. Not the repository's own LiveData.
        MutableLiveData<AlbumInfo> info = new MutableLiveData<>(null);
        albumInfo = info;

        AlbumExtrasStore store = extrasStore.get();
        String serverId = store.serverIdForRequest();
        showSavedInfo(store, serverId, albumId, info);
        askAlbumInfo(store, serverId, albumId, info, failed);
        return info;
    }

    /** True when the answer has notes to show: not null, not blank, and not empty once readable (the page shows them that way). */
    public static boolean hasNotes(@Nullable AlbumInfo info) {
        String notes = info == null ? null : info.getNotes();
        return notes != null && !notes.trim().isEmpty() && !MusicUtil.forceReadableString(notes).trim().isEmpty();
    }

    /** Puts the saved notes of the album into {@code target}, unless an answer is already there or the page moved on. */
    private void showSavedInfo(AlbumExtrasStore store, @Nullable String serverId, String albumId, MutableLiveData<AlbumInfo> target) {
        if (serverId == null) return;
        int startedOn = page;
        int epoch = serverChangeEpoch;
        store.readInfoAsync(serverId, albumId, saved -> {
            if (saved != null && epoch == serverChangeEpoch && startedOn == page && albumInfo == target && target.getValue() == null) target.setValue(saved);
        });
    }

    /**
     * Asks the server for the notes and gives the answer to {@code target} (the LiveData the page
     * observes) and to the store. A failed call posts nothing, saves nothing and says "failed"; a
     * page that moved on drops the report and the answer, but the answer is still saved for its
     * album, under the server the request was sent for.
     */
    private void askAlbumInfo(AlbumExtrasStore store, @Nullable String serverId, String albumId,
                              MutableLiveData<AlbumInfo> target, MutableLiveData<Boolean> failed) {
        int sequence = ++infoSequence;
        int epoch = serverChangeEpoch;
        long count = serverId == null ? 0L : store.changeCount(serverId);
        infoChangeQueue.select(serverId);
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token infoChangeQueueToken = infoChangeQueue.started();
        // The reporting overload: a failed call posts nothing and reports it.
        MutableLiveData<AlbumInfo> fresh = albumRepository.getAlbumInfo(albumId, outcome -> {
            store.deliverIfCurrent(serverId, count, () -> { if (albumInfo == target && sequence == infoSequence) failed.setValue(outcome); });
            if (infoChangeQueue.finished(infoChangeQueueToken)) reloadAlbumInfo();
        });
        PageRefresh.forwardAnswer(fresh, target, () -> store.isCurrent(serverId, count) && albumInfo == target && sequence == infoSequence, answer -> {
            if (serverId != null && store.isCurrent(serverId, count) && epoch == serverChangeEpoch && (sequence == infoSequence || albumInfo != target)) store.saveInfoAsync(serverId, albumId, answer, count);
        }, work -> store.deliverIfCurrent(serverId, count, work));
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode and the notes failed to load, they are asked again, for the
     * album on screen, with no spinner and no message. Notes that loaded are left alone. The tracks
     * are not reloaded here: the library repository refreshes them on a reconnect. Main thread only.
     */
    public void onServerChanges(java.util.Map<String, Long> counts) {
        onServerChanges(ActiveServer.current(), counts);
    }

    @VisibleForTesting
    void onServerChanges(String serverId, java.util.Map<String, Long> counts) {
        boolean selectionChanged = !java.util.Objects.equals(serverChangeGate.getServer(), serverId);
        infoChangeQueue.select(serverId);
        boolean changed = serverChangeGate.changed(serverId, counts);
        if (!changed && !selectionChanged) return;
        serverChangeEpoch++;
        if (albumInfo != null) {
            infoSequence++;
            if (changed && infoChangeQueue.request()) reloadAlbumInfo();
        }
    }

    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects) || albumId == null) return;

        if (albumInfo != null && Boolean.TRUE.equals(albumInfoFailed.getValue())) {
            albumInfoFailed.setValue(null);
            reloadAlbumInfo();
        }
    }

    /**
     * Pull-to-refresh: asks the server for the album again, whatever its age and the failure
     * cool-down, and for the notes too. The tracks update by themselves through the flow the page
     * observes; a failed call keeps what is shown (the repository keeps its rows and the notes stay
     * as they are), and the track list reports the failure ("Couldn't update" over the saved tracks
     * when online). Does nothing while a refresh runs. Main thread only.
     *
     * <ul>
     *   <li>{@link #getRefreshing()} is true until the album refresh ended. The notes do not hold it.</li>
     *   <li>{@code onFailed} runs once, on the main thread, after the spinner went off, when the
     *   refresh failed. Not for an album the server says is gone (the page closes itself on
     *   {@link TracksState#REMOVED}), and not for a refresh that was skipped.</li>
     *   <li>A refresh that ends after the page moved to another album does nothing.</li>
     * </ul>
     *
     * @param onFailed what to do when the refresh failed; it may outlive the screen, so it must not
     *                 touch a view that can be gone. May be null.
     */
    public void refresh(@Nullable Runnable onFailed) {
        if (albumId == null || Boolean.TRUE.equals(refreshing.getValue())) return;

        refreshing.setValue(true);
        int startedOn = page;

        // ManualRefresh waits up to 1.5 s for the probe when the server is marked unreachable. Not online: the pull ends here with the offline message
        // (onFailed reads the offline state) and the probe it keeps running asks again, quietly,
        // if the server answers.
        prepare.accept(online -> {
            if (startedOn != page) return;

            if (!online) {
                refreshing.setValue(false);
                if (onFailed != null) onFailed.run();
            } else {
                forceRefresh(startedOn, onFailed, true);
            }
        }, () -> {
            if (cleared || startedOn != page) return;
            forceRefresh(startedOn, null, false);
        });
    }

    /** The pull's request: the notes and the album, whatever their age. Quiet: no spinner to end and no message. */
    private void forceRefresh(int startedOn, @Nullable Runnable onFailed, boolean loud) {
        reloadAlbumInfo();
        libraryRepository.get().refreshAlbumForcedAsync(albumId, outcome -> {
            if (startedOn != page) return;

            if (loud) refreshing.setValue(false);
            reportPullOutcome(outcome);
            if (loud && onFailed != null && PageRefresh.isAnnouncedFailure(outcome)) onFailed.run();
        });
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }

    /**
     * The track list's outcome follows the pull as well as the album detail: an answer says "not
     * failed" and replaces the data (through the flow), a failure keeps the saved tracks and says
     * "failed". The album's sync state records the same failure, so this only makes sure it is
     * heard when the repository could not record it. A skipped pull, and an album that is gone,
     * change nothing.
     */
    private void reportPullOutcome(SyncOutcome outcome) {
        if (tracksFailed == null) return;

        if (outcome instanceof SyncOutcome.Success) {
            pullFailed = false;
        } else if (PageRefresh.isAnnouncedFailure(outcome)) {
            pullFailed = true;
        } else {
            return;
        }
        tracksFailed.setValue(tracksOutcome());
    }

    /** True from the start of a pull-to-refresh until the album refresh ended. Drives the spinner. */
    public LiveData<Boolean> getRefreshing() {
        return refreshing;
    }

    /**
     * Asks the notes again and gives the answer to the LiveData the page observes and to the store.
     * A failed call posts and saves nothing, so the notes on screen stay (and it says "failed", for
     * {@link #onReconnects}); an answer for a page that is gone is dropped.
     */
    private void reloadAlbumInfo() {
        MutableLiveData<AlbumInfo> target = albumInfo;
        if (target == null) return; // the page has not asked for the notes

        AlbumExtrasStore store = extrasStore.get();
        askAlbumInfo(store, store.serverIdForRequest(), albumId, target, albumInfoFailed);
    }
}
