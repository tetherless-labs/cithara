package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import androidx.media3.common.util.UnstableApi;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.catalogue.CatalogueState;
import com.gesaracino.cithara.library.sync.RefreshOrigin;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Preferences;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

@UnstableApi
public class PlaylistCatalogueViewModel extends AndroidViewModel {
    private static final String PART = "playlists";
    private final MutableLiveData<String> sortOrder = new MutableLiveData<>();
    private final PullController pull;
    private final ReconnectGate reconnectGate;
    private final LiveData<List<Playlist>> sortedPlaylistList;
    private final LiveData<SectionState> state;
    private final Consumer<Consumer<SyncOutcome>> refreshCatalogue;
    private String type;

    public PlaylistCatalogueViewModel(@NonNull Application application) {
        this(application, new PlaylistRepository(), LibraryGraph.getPlaylistCatalogueRepository().stateLiveData(),
                NetworkGraph.getOfflineMode().isOfflineLiveData(),
                callback -> LibraryGraph.getPlaylistCatalogueRepository().refreshAsync(RefreshOrigin.USER, callback), PullEnvironment.production(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    PlaylistCatalogueViewModel(@NonNull Application application, PlaylistRepository playlists,
            LiveData<CatalogueState<Playlist>> snapshot, LiveData<Boolean> offline,
            Consumer<Consumer<SyncOutcome>> refreshCatalogue) {
        this(application, playlists, snapshot, offline, refreshCatalogue, PullEnvironment.production(), 0L);
    }

    @VisibleForTesting
    PlaylistCatalogueViewModel(@NonNull Application application, PlaylistRepository playlists,
            LiveData<CatalogueState<Playlist>> snapshot, LiveData<Boolean> offline,
            Consumer<Consumer<SyncOutcome>> refreshCatalogue,
            PullEnvironment environment) {
        this(application, playlists, snapshot, offline, refreshCatalogue, environment, 0L);
    }

    @VisibleForTesting
    PlaylistCatalogueViewModel(@NonNull Application application, PlaylistRepository playlists,
            LiveData<CatalogueState<Playlist>> snapshot, LiveData<Boolean> offline,
            Consumer<Consumer<SyncOutcome>> refreshCatalogue, PullEnvironment environment, long reconnectsAtStart) {
        super(application);
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        this.refreshCatalogue = refreshCatalogue;
        this.pull = new PullController(Collections.singletonList(new PullPart(PART,
                ended -> this.refreshCatalogue.accept(outcome -> ended.accept(PullControllerKt.pullEndOf(outcome))))), environment);
        String savedOrder = Preferences.getHomeSortPlaylists();
        sortOrder.setValue(savedOrder != null ? savedOrder : com.gesaracino.cithara.util.Constants.PLAYLIST_ORDER_BY_NAME);
        LiveData<List<Playlist>> sorted = Transformations.switchMap(sortOrder, playlists::getSortedPlaylists);
        sortedPlaylistList = CataloguePlaylistOrder.ordered(snapshot, sorted, Integer.MAX_VALUE);
        state = SectionStateLiveData.catalogue(snapshot, offline);
    }

    /** The screen's pull to refresh: one forced read of the catalogue, asked by the user. */
    public PullController getPull() { return pull; }

    /** Feed it every value of the offline mode reconnect count: what a failed pull left in the page is out of date. */
    public void onReconnects(long reconnects) {
        if (reconnectGate.backOnline(reconnects)) pull.forgetProblem();
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }


    public void setSortOrder(String order) { Preferences.setHomeSortPlaylists(order); sortOrder.setValue(order); }
    public LiveData<List<Playlist>> getSortedPlaylistList() { return sortedPlaylistList; }
    public LiveData<SectionState> getState() { return state; }
    public void setType(String type) { this.type = type; }
    public String getType() { return type; }
}
