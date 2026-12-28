package com.gesaracino.cithara.viewmodel;

import java.util.Collections;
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
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.ui.section.KnownEmpty;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Constants;

import java.util.ArrayList;
import java.util.List;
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
    private static final String LIST = "list";
    private final PullController pull;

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
                PullEnvironment.production());
    }

    /**
     * @param starredState the starred artists with the outcome of their load
     * @param forcedRefresh a forced sync of the starred data; the callback gets its outcome
     * @param reload the sync after a reconnect, with no outcome
     * @param environment what the pull needs from the app
     */
    @VisibleForTesting
    ArtistListPageViewModel(@NonNull Application application,
                            @NonNull Supplier<LiveData<StarredState<ArtistID3>>> starredState,
                            @NonNull Consumer<Consumer<SyncOutcome>> forcedRefresh,
                            @NonNull Runnable reload,
                            @NonNull LiveData<Boolean> offline,
                            long reconnectsAtStart,
                            @NonNull PullEnvironment environment) {
        super(application);
        this.starredState = starredState;
        this.forcedRefresh = forcedRefresh;
        this.reload = reload;
        this.offline = offline;
        // Only the starred list is the server's. The pull belongs to the list on screen.
        this.pull = new PullController(Collections.singletonList(new PullPart(LIST,
                ended -> this.forcedRefresh.accept(outcome -> ended.accept(PullControllerKt.pullEndOf(outcome))),
                () -> Constants.ARTIST_STARRED.equals(openKey))), environment, () -> openKey);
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
        pull.checkScope();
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

    /** The page's pull to refresh: a forced sync of the starred data. A list of the phone's own has nothing to ask. */
    public PullController getPull() {
        return pull;
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode and the last load of the starred list failed, the sync runs
     * again, with no message. A load that went well is left alone, and so is one that the pull asks
     * for or has got since: its own answer can be what brought the app back online.
     * Main thread only.
     */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        pull.forgetProblem();
        if (pull.covers(LIST, reconnects)) return;
        if (Constants.ARTIST_STARRED.equals(openKey) && Boolean.TRUE.equals(loadFailed.getValue())) reload.run();
    }
}
