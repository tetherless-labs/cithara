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
import com.gesaracino.cithara.library.sync.RefreshOrigin;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/** The shared saved genre catalogue, sorted for the full list. */
public class GenreCatalogueViewModel extends AndroidViewModel {
    private static final String PART = "genres";
    private final LiveData<List<Genre>> sortedGenres;
    private final LiveData<SectionState> state;
    private final PullController pull;
    private final ReconnectGate reconnectGate;
    private final Consumer<Consumer<SyncOutcome>> refresh;

    public GenreCatalogueViewModel(@NonNull Application application) {
        this(application, LibraryGraph.getGenreCatalogueRepository().stateLiveData(),
                NetworkGraph.getOfflineMode().isOfflineLiveData(),
                callback -> LibraryGraph.getGenreCatalogueRepository().refreshAsync(RefreshOrigin.USER, callback), PullEnvironment.production(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    GenreCatalogueViewModel(@NonNull Application application, LiveData<CatalogueState<Genre>> catalogue,
                            LiveData<Boolean> offline, Consumer<Consumer<SyncOutcome>> refresh) {
        this(application, catalogue, offline, refresh, PullEnvironment.production(), 0L);
    }

    @VisibleForTesting
    GenreCatalogueViewModel(@NonNull Application application, LiveData<CatalogueState<Genre>> catalogue,
                            LiveData<Boolean> offline, Consumer<Consumer<SyncOutcome>> refresh,
                            PullEnvironment environment) {
        this(application, catalogue, offline, refresh, environment, 0L);
    }

    @VisibleForTesting
    GenreCatalogueViewModel(@NonNull Application application, LiveData<CatalogueState<Genre>> catalogue,
            LiveData<Boolean> offline, Consumer<Consumer<SyncOutcome>> refresh, PullEnvironment environment, long reconnectsAtStart) {
        super(application);
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        this.refresh = refresh;
        this.pull = new PullController(Collections.singletonList(new PullPart(PART,
                ended -> this.refresh.accept(outcome -> ended.accept(PullControllerKt.pullEndOf(outcome))))), environment);
        sortedGenres = Transformations.map(catalogue, value -> GenreOrder.byName(value.getRows()));
        state = SectionStateLiveData.catalogue(catalogue, offline);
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


    private long randomSeed = RandomOrder.newSeed();

    /** The Random order of {@code genres}: it stays until {@link #reshuffle()}; {@code genres} is not changed. */
    public List<Genre> randomOrder(List<Genre> genres) {
        return RandomOrder.shuffled(genres, randomSeed,
                Comparator.comparing(genre -> genre.getGenre() == null ? "" : genre.getGenre()));
    }

    /** The user picked Random again: the next {@link #randomOrder} is another order. */
    public void reshuffle() { randomSeed = RandomOrder.newSeed(); }

    public LiveData<List<Genre>> getGenreList() { return sortedGenres; }
    public LiveData<SectionState> getState() { return state; }
}
