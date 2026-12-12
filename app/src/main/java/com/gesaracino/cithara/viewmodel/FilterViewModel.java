package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Transformations;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.catalogue.CatalogueState;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import java.util.ArrayList;
import java.util.List;

/** The filter uses the same saved genre catalogue as the library and full list. */
public class FilterViewModel extends AndroidViewModel {
    private final ArrayList<String> selectedFiltersID = new ArrayList<>();
    private final ArrayList<String> selectedFilters = new ArrayList<>();
    private final LiveData<List<Genre>> sortedGenres;
    private final LiveData<SectionState> state;

    public FilterViewModel(@NonNull Application application) {
        this(application, LibraryGraph.getGenreCatalogueRepository().stateLiveData(),
                NetworkGraph.getOfflineMode().isOfflineLiveData());
    }

    @VisibleForTesting
    FilterViewModel(@NonNull Application application, LiveData<CatalogueState<Genre>> catalogue, LiveData<Boolean> offline) {
        super(application);
        sortedGenres = Transformations.map(catalogue, value -> GenreOrder.byName(value.getRows()));
        state = SectionStateLiveData.catalogue(catalogue, offline);
    }

    public LiveData<List<Genre>> getGenreList() { return sortedGenres; }
    public LiveData<SectionState> getState() { return state; }
    public void addFilter(String filterID, String filterName) { selectedFiltersID.add(filterID); selectedFilters.add(filterName); }
    public void removeFilter(String filterID, String filterName) { selectedFiltersID.remove(filterID); selectedFilters.remove(filterName); }
    public ArrayList<String> getFilters() { return selectedFiltersID; }
    public ArrayList<String> getFilterNames() { return selectedFilters; }
}
