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
import com.gesaracino.cithara.library.sync.RefreshResult;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Preferences;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

@UnstableApi
public class PlaylistCatalogueViewModel extends AndroidViewModel {
    private final MutableLiveData<String> sortOrder = new MutableLiveData<>();
    private final MutableLiveData<Boolean> refreshing = new MutableLiveData<>(false);
    private final LiveData<List<Playlist>> sortedPlaylistList;
    private final LiveData<SectionState> state;
    private final Consumer<Consumer<SyncOutcome>> refreshCatalogue;
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;
    private final List<Consumer<RefreshResult>> waiting = new ArrayList<>();
    private String type;

    public PlaylistCatalogueViewModel(@NonNull Application application) {
        this(application, new PlaylistRepository(), LibraryGraph.getPlaylistCatalogueRepository().stateLiveData(),
                NetworkGraph.getOfflineMode().isOfflineLiveData(),
                callback -> LibraryGraph.getPlaylistCatalogueRepository().refreshAsync(callback));
    }

    @VisibleForTesting
    PlaylistCatalogueViewModel(@NonNull Application application, PlaylistRepository playlists,
            LiveData<CatalogueState<Playlist>> snapshot, LiveData<Boolean> offline,
            Consumer<Consumer<SyncOutcome>> refreshCatalogue) {
        this(application, playlists, snapshot, offline, refreshCatalogue,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    @VisibleForTesting
    PlaylistCatalogueViewModel(@NonNull Application application, PlaylistRepository playlists,
            LiveData<CatalogueState<Playlist>> snapshot, LiveData<Boolean> offline,
            Consumer<Consumer<SyncOutcome>> refreshCatalogue,
            BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.refreshCatalogue = refreshCatalogue;
        this.prepare = prepare;
        String savedOrder = Preferences.getHomeSortPlaylists();
        sortOrder.setValue(savedOrder != null ? savedOrder : com.gesaracino.cithara.util.Constants.PLAYLIST_ORDER_BY_NAME);
        LiveData<List<Playlist>> sorted = Transformations.switchMap(sortOrder, playlists::getSortedPlaylists);
        sortedPlaylistList = CataloguePlaylistOrder.ordered(snapshot, sorted, Integer.MAX_VALUE);
        state = SectionStateLiveData.catalogue(snapshot, offline);
    }

    /**
     * The pull that reports: probes first when the server is marked unreachable
     * ({@code ManualRefresh}), then forces the catalogue, and tells {@code onResult} how it ended,
     * exactly once on the main thread. A pull that arrives while one runs joins it and gets the
     * same result. The saved rows stay whatever the result. Offline, the result is OFFLINE
     * and the spinner ends (after the probe, at most 1.5 s, when the server is marked unreachable); if the probe that {@code ManualRefresh} keeps running
     * then finds the server, the catalogue is forced once more, quietly (no spinner, no result;
     * nothing happens once the model is cleared).
     */
    public void refresh(@NonNull Consumer<RefreshResult> onResult) {
        waiting.add(onResult);
        if (waiting.size() > 1) return;
        refreshing.setValue(true);
        prepare.accept(online -> {
            if (!online) {
                finish(RefreshResult.OFFLINE);
            } else {
                refreshCatalogue.accept(outcome -> finish(RefreshResult.of(outcome)));
            }
        }, () -> {
            if (!cleared) refreshCatalogue.accept(outcome -> { });
        });
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }

    private void finish(RefreshResult result) {
        refreshing.setValue(false);
        List<Consumer<RefreshResult>> toTell = new ArrayList<>(waiting);
        waiting.clear();
        for (Consumer<RefreshResult> consumer : toTell) consumer.accept(result);
    }

    public LiveData<Boolean> getRefreshing() { return refreshing; }
    public void setSortOrder(String order) { Preferences.setHomeSortPlaylists(order); sortOrder.setValue(order); }
    public LiveData<List<Playlist>> getSortedPlaylistList() { return sortedPlaylistList; }
    public LiveData<SectionState> getState() { return state; }
    public void setType(String type) { this.type = type; }
    public String getType() { return type; }
}
