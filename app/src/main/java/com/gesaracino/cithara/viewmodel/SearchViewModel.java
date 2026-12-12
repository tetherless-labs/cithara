package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModelKt;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.core.search.ResultsState;
import com.gesaracino.cithara.core.search.SavedSearch;
import com.gesaracino.cithara.core.search.SearchFilter;
import com.gesaracino.cithara.core.search.SearchResultsController;
import com.gesaracino.cithara.core.search.SearchSuggestionController;
import com.gesaracino.cithara.core.search.SearchSuggestionSource;
import com.gesaracino.cithara.core.search.SuggestionState;
import com.gesaracino.cithara.model.RecentSearch;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.SearchingRepository;
import com.gesaracino.cithara.subsonic.models.Child;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import kotlin.Unit;

/**
 * Scoped to the activity: it outlives the view of the Search tab, so the last query, its results,
 * the chosen chip and the scroll position survive a trip to an album page and a rotation.
 */
@UnstableApi
public class SearchViewModel extends AndroidViewModel {
    private static final String TAG = "SearchViewModel";

    private String query = "";
    private String suggestionQuery = "";
    private String musicFolder = com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId();

    private final SearchingRepository searchingRepository;
    private final MutableLiveData<SuggestionState> suggestionState = new MutableLiveData<>(SuggestionState.Recent.INSTANCE);
    private final SearchSuggestionController suggestionController;
    private final MutableLiveData<ResultsState> resultsState = new MutableLiveData<>(ResultsState.Idle.INSTANCE);
    private final SearchResultsController resultsController;

    public SearchViewModel(@NonNull Application application) {
        super(application);

        searchingRepository = new SearchingRepository();
        SearchSuggestionSource source = new SearchSuggestionSource(searchingRepository, new PlaylistRepository());
        suggestionController = new SearchSuggestionController(
                ViewModelKt.getViewModelScope(this),
                () -> NetworkGraph.getOfflineMode().current(),
                (query, continuation) -> source.load(query, continuation),
                state -> {
                    suggestionState.setValue(state);
                    return Unit.INSTANCE;
                },
                SearchSuggestionController.DEBOUNCE_MS,
                (query, continuation) -> source.offline(query, continuation));
        resultsController = new SearchResultsController(
                ViewModelKt.getViewModelScope(this),
                () -> NetworkGraph.getOfflineMode().current(),
                (query, continuation) -> source.results(query, continuation),
                continuation -> source.savedPlaylists(continuation),
                state -> {
                    resultsState.setValue(state);
                    return Unit.INSTANCE;
                },
                (query, continuation) -> source.allSongs(query, continuation),
                (query, continuation) -> source.savedMatches(query, SavedSearch.RESULT_LIMIT, continuation),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    /**
     * Feed it every value of {@code OfflineMode.reconnectsLiveData()}. After a counted reconnect the
     * last query is run again when what the page shows did not come from the server (see
     * {@link SearchResultsController#onReconnects}). Main thread only.
     */
    public void onReconnects(long reconnects) {
        resultsController.onReconnects(reconnects);
    }

    /** "Retry" of the page: the last query again, in place. */
    public void retry() {
        if (!query.isEmpty()) resultsController.refresh(query);
    }

    public void onMusicFolderChanged(String folder) {
        if (java.util.Objects.equals(musicFolder, folder)) return;
        musicFolder = folder;
        suggestionController.onQueryChanged(suggestionQuery);
        if (!query.isEmpty()) resultsController.refresh(query);
    }

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;

        if (!query.isEmpty()) {
            insertNewSearch(query);
        }
    }

    /** The full search: the answer replaces the last one and is kept until the next search or {@link #clearResults()}. */
    public void search(String text) {
        resultsController.search(text);
    }

    /**
     * Collects every song that matches the query (in pages, off the main thread) and hands them to
     * {@code onSongs}, which runs on the main thread; it is not called if a new search replaces this one.
     */
    public void playAll(String query, Consumer<List<Child>> onSongs) {
        resultsController.playAll(query, songs -> {
            onSongs.accept(new ArrayList<Child>(songs));
            return Unit.INSTANCE;
        });
    }

    /** The query was cleared: the results page goes back to the empty state. */
    public void clearResults() {
        query = "";
        resultsController.clear();
    }

    /** What the results page shows now; it keeps its value while the view is away. */
    public LiveData<ResultsState> getResultsState() {
        return resultsState;
    }

    public SearchFilter getFilter() {
        return resultsController.getFilter();
    }

    public void selectFilter(SearchFilter filter) {
        resultsController.selectFilter(filter);
    }

    public int getScrollY() {
        return resultsController.getScrollY();
    }

    public void rememberScroll(int y) {
        resultsController.rememberScroll(y);
    }

    public void insertNewSearch(String search) {
        searchingRepository.insert(new RecentSearch(search, System.currentTimeMillis() / 1000L));
    }

    public void deleteRecentSearch(String search) {
        searchingRepository.delete(new RecentSearch(search, 0));
    }

    /** What the suggestion list of the search view shows now. */
    public LiveData<SuggestionState> getSuggestionState() {
        return suggestionState;
    }

    /**
     * The text of the search field changed. The request is sent after a pause in typing and only the
     * answer for the latest text is published (see {@link SearchSuggestionController}).
     */
    public void onSuggestionQueryChanged(String text) {
        suggestionQuery = text;
        suggestionController.onQueryChanged(text);
    }

    @Override
    protected void onCleared() {
        suggestionController.cancel();
        resultsController.cancel();
    }

    public List<String> getRecentSearchSuggestion() {
        ArrayList<String> suggestions = new ArrayList<>();
        suggestions.addAll(searchingRepository.getRecentSearchSuggestion());

        return suggestions;
    }
}
