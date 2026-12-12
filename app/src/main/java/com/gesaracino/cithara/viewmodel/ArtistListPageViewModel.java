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
import com.gesaracino.cithara.library.starred.StarredState;
import com.gesaracino.cithara.library.sync.RefreshResult;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.ui.section.KnownEmpty;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Constants;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The artist list page: the starred artists and the downloaded artists. It is on the shared screen
 * code, like the album list page: what the list shows is {@link #getArtistsSectionState()}, by the
 * screen rule of {@code SectionAvailability}: the artists the page holds (null until the starred
 * list is settled), the outcome of the last load (null until one ended, true when it failed,
 * false when the server answered, also with no artists), the offline mode, and whether the starred
 * list is known to be empty.
 *
 * Starred: the saved copy and its sync state, which follow the repository by themselves; a pull
 * forces the sync and reports one result; a reconnect asks again when the last load failed.
 * Downloaded: a local list with nothing to load, so nothing fails and being offline says nothing
 * about it.
 */
public class ArtistListPageViewModel extends AndroidViewModel {
    private final Supplier<LiveData<StarredState<ArtistID3>>> starredState;
    private final Consumer<Consumer<SyncOutcome>> forcedRefresh;
    private final Runnable reload;
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;
    private final List<Consumer<RefreshResult>> waitingForResult = new ArrayList<>();

    public String title;

    // The artists on screen: null until a list was delivered.
    private final MediatorLiveData<List<ArtistID3>> shown = new MediatorLiveData<>();
    // The outcome of the last load: null until it ended, true when it failed, false when answered.
    private final MediatorLiveData<Boolean> loadFailed = new MediatorLiveData<>();
    // The last answer was an empty one.
    private final MediatorLiveData<Boolean> knownEmpty = new MediatorLiveData<>();
    private final MediatorLiveData<Boolean> offlineForState = new MediatorLiveData<>();
    private final LiveData<Boolean> offline;
    private final SectionStateLiveData artistsSectionState;
    private final ReconnectGate reconnectGate;

    @Nullable
    private LiveData<StarredState<ArtistID3>> starredSource;
    @Nullable
    private String openKey;
    private boolean localList;

    public ArtistListPageViewModel(@NonNull Application application) {
        this(application,
                () -> LibraryGraph.getStarredRepository().starredArtistsStateLiveData(),
                callback -> LibraryGraph.getStarredRepository().refreshForcedAsync(callback),
                () -> LibraryGraph.getStarredRepository().refreshAsync(true),
                NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects(),
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /**
     * @param starredState the starred artists with the outcome of their load
     * @param forcedRefresh a forced sync of the starred data; the callback gets its outcome
     * @param reload the sync after a reconnect, with no outcome
     * @param prepare the step before a reporting pull ({@code ManualRefresh.prepareThen})
     */
    @VisibleForTesting
    ArtistListPageViewModel(@NonNull Application application,
                            @NonNull Supplier<LiveData<StarredState<ArtistID3>>> starredState,
                            @NonNull Consumer<Consumer<SyncOutcome>> forcedRefresh,
                            @NonNull Runnable reload,
                            @NonNull LiveData<Boolean> offline,
                            long reconnectsAtStart,
                            @NonNull BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.starredState = starredState;
        this.forcedRefresh = forcedRefresh;
        this.reload = reload;
        this.offline = offline;
        this.prepare = prepare;
        offlineForState.addSource(offline, value -> offlineForState.setValue(Boolean.TRUE.equals(value) && !localList));
        this.artistsSectionState = new SectionStateLiveData(shown, loadFailed, offlineForState, knownEmpty);
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
    }

    /** The artists on screen: null until a list was delivered. It starts no load: {@link #openList()} does. */
    public LiveData<List<ArtistID3>> getArtistList() {
        return shown;
    }

    /**
     * What the list shows, by {@code SectionAvailability}: the artists, with "Couldn't update" over
     * them when the last load got no usable answer and the app is online; offline with nothing
     * saved the offline text; a list known to be empty (also offline) EMPTY ("No content"); the
     * first load LOADING.
     */
    public LiveData<SectionState> getArtistsSectionState() {
        return artistsSectionState;
    }

    /**
     * Opens the list the title describes, once per view of the page. Another list than the one on
     * screen starts a new page: the artists and the outcome are cleared at once.
     */
    public void openList() {
        String key = title == null ? "" : title;
        if (key.equals(openKey)) return;
        openKey = key;
        detachStarred();
        loadFailed.setValue(null); // before the list, so the new page starts loading and not failed
        shown.setValue(null);
        knownEmpty.setValue(false);

        if (Constants.ARTIST_STARRED.equals(key)) {
            setLocalList(false);
            LiveData<StarredState<ArtistID3>> source = starredState.get();
            starredSource = source;
            loadFailed.addSource(source, state -> loadFailed.setValue(state.getSettled() ? state.getLoadFailed() : null));
            // The repository's list is shared with its flow and the adapter sorts its own: a copy.
            shown.addSource(source, state -> shown.setValue(state.getSettled() ? new ArrayList<>(state.getItems()) : null));
            knownEmpty.addSource(source, state -> knownEmpty.setValue(KnownEmpty.of(state)));
        } else {
            // The downloaded artists, or a list this page does not load: local only, nothing failed.
            setLocalList(true);
            shown.setValue(new ArrayList<>());
            loadFailed.setValue(false);
        }
    }

    private void detachStarred() {
        LiveData<StarredState<ArtistID3>> source = starredSource;
        if (source != null) {
            loadFailed.removeSource(source);
            shown.removeSource(source);
            knownEmpty.removeSource(source);
        }
        starredSource = null;
    }

    /** A local list needs no connection: the state ignores the offline mode for it. */
    private void setLocalList(boolean local) {
        if (localList == local) return;
        localList = local;
        offlineForState.setValue(Boolean.TRUE.equals(offline.getValue()) && !localList);
    }

    /**
     * The pull that reports: probes first when the server is marked unreachable
     * ({@code ManualRefresh}; nothing is sent without a device network, the result is OFFLINE),
     * then forces the sync of the starred data and tells {@code onResult}, exactly once, on the
     * main thread: DONE, FAILED, or OFFLINE. The artists on screen stay whatever the result. The
     * downloaded list has nothing to ask (DONE). A pull that arrives while one runs joins it and
     * gets the same result. Main thread only. Offline, the result is OFFLINE (after the probe, at most 1.5 s, when the server is marked unreachable);
     * if the probe that {@code ManualRefresh} keeps running then finds the server, the starred sync
     * is forced once more, quietly (no result is told; nothing happens if the page on screen has
     * changed or the model is cleared).
     */
    public void refresh(@NonNull Consumer<RefreshResult> onResult) {
        waitingForResult.add(onResult);
        if (waitingForResult.size() > 1) return;
        String pulledOn = openKey;
        prepare.accept(online -> {
            if (!online) {
                finishRefresh(RefreshResult.OFFLINE);
            } else if (Constants.ARTIST_STARRED.equals(openKey)) {
                forcedRefresh.accept(outcome -> finishRefresh(RefreshResult.of(outcome)));
            } else {
                finishRefresh(RefreshResult.DONE);
            }
        }, () -> {
            if (cleared || pulledOn == null || !pulledOn.equals(openKey)) return;
            if (Constants.ARTIST_STARRED.equals(openKey)) forcedRefresh.accept(outcome -> { });
        });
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

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode and the last load of the starred list failed, the sync runs
     * again, with no message. A load that went well is left alone. Main thread only.
     */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        if (Constants.ARTIST_STARRED.equals(openKey) && Boolean.TRUE.equals(loadFailed.getValue())) reload.run();
    }
}
