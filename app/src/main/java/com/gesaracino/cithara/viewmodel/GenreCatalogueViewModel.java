package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.catalogue.CatalogueState;
import com.gesaracino.cithara.library.sync.RefreshResult;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** The shared saved genre catalogue, sorted for the full list. */
public class GenreCatalogueViewModel extends AndroidViewModel {
    private final LiveData<List<Genre>> sortedGenres;
    private final LiveData<SectionState> state;
    private final MutableLiveData<Boolean> refreshing = new MutableLiveData<>(false);
    private final Consumer<Consumer<SyncOutcome>> refresh;
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;
    private final List<Consumer<RefreshResult>> waiting = new ArrayList<>();

    public GenreCatalogueViewModel(@NonNull Application application) {
        this(application, LibraryGraph.getGenreCatalogueRepository().stateLiveData(),
                NetworkGraph.getOfflineMode().isOfflineLiveData(),
                callback -> LibraryGraph.getGenreCatalogueRepository().refreshAsync(callback));
    }

    @VisibleForTesting
    GenreCatalogueViewModel(@NonNull Application application, LiveData<CatalogueState<Genre>> catalogue,
                            LiveData<Boolean> offline, Consumer<Consumer<SyncOutcome>> refresh) {
        this(application, catalogue, offline, refresh,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    @VisibleForTesting
    GenreCatalogueViewModel(@NonNull Application application, LiveData<CatalogueState<Genre>> catalogue,
                            LiveData<Boolean> offline, Consumer<Consumer<SyncOutcome>> refresh,
                            BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.refresh = refresh;
        this.prepare = prepare;
        sortedGenres = Transformations.map(catalogue, value -> GenreOrder.byName(value.getRows()));
        state = SectionStateLiveData.catalogue(catalogue, offline);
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
                refresh.accept(outcome -> finish(RefreshResult.of(outcome)));
            }
        }, () -> {
            if (!cleared) refresh.accept(outcome -> { });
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

    private long randomSeed = RandomOrder.newSeed();

    /** The Random order of {@code genres}: it stays until {@link #reshuffle()}; {@code genres} is not changed. */
    public List<Genre> randomOrder(List<Genre> genres) {
        return RandomOrder.shuffled(genres, randomSeed,
                Comparator.comparing(genre -> genre.getGenre() == null ? "" : genre.getGenre()));
    }

    /** The user picked Random again: the next {@link #randomOrder} is another order. */
    public void reshuffle() { randomSeed = RandomOrder.newSeed(); }

    public LiveData<Boolean> getRefreshing() { return refreshing; }
    public LiveData<List<Genre>> getGenreList() { return sortedGenres; }
    public LiveData<SectionState> getState() { return state; }
}
