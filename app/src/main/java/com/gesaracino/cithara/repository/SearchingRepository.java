package com.gesaracino.cithara.repository;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.RecentSearchDao;
import com.gesaracino.cithara.model.RecentSearch;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.List;

import retrofit2.Call;

public class SearchingRepository {
    /** The most songs, albums and artists the full results page asks for. */
    public static final int RESULT_SONGS = 100;
    public static final int RESULT_ALBUMS = 50;
    public static final int RESULT_ARTISTS = 50;

    private final RecentSearchDao recentSearchDao = AppDatabase.getInstance().recentSearchDao();

    /**
     * The request behind the full results page. The caller runs it (and cancels it when a newer
     * search replaces it).
     */
    public Call<ApiResponse> resultsCall(String query) {
        return App.getSubsonicClientInstance(false)
                .getSearchingClient()
                .search3(query, RESULT_SONGS, 0, RESULT_ALBUMS, 0, RESULT_ARTISTS, 0);
    }

    /** One page of matching songs (no artists or albums), for "Play all". The caller runs it. */
    public Call<ApiResponse> songsPageCall(String query, int offset, int limit) {
        return App.getSubsonicClientInstance(false)
                .getSearchingClient()
                .search3(query, limit, offset, 0, 0, 0, 0);
    }

    /**
     * The request behind the typed suggestions of the search view: a few artists, albums and songs.
     * The caller runs it (and cancels it when the text changes).
     */
    public Call<ApiResponse> typedSuggestionsCall(String query) {
        return App.getSubsonicClientInstance(false)
                .getSearchingClient()
                .search3(query, 5, 0, 5, 0, 5, 0);
    }

    public void insert(RecentSearch recentSearch) {
        InsertThreadSafe insert = new InsertThreadSafe(recentSearchDao, recentSearch);
        Thread thread = new Thread(insert);
        thread.start();
    }

    public void delete(RecentSearch recentSearch) {
        DeleteThreadSafe delete = new DeleteThreadSafe(recentSearchDao, recentSearch);
        Thread thread = new Thread(delete);
        thread.start();
    }

    public List<String> getRecentSearchSuggestion() {
        List<String> recent = new ArrayList<>();

        RecentThreadSafe suggestionsThread = new RecentThreadSafe(recentSearchDao);
        Thread thread = new Thread(suggestionsThread);
        thread.start();

        try {
            thread.join();
            recent = suggestionsThread.getRecent();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return recent;
    }

    private static class DeleteThreadSafe implements Runnable {
        private final RecentSearchDao recentSearchDao;
        private final RecentSearch recentSearch;

        public DeleteThreadSafe(RecentSearchDao recentSearchDao, RecentSearch recentSearch) {
            this.recentSearchDao = recentSearchDao;
            this.recentSearch = recentSearch;
        }

        @Override
        public void run() {
            recentSearchDao.delete(recentSearch);
        }
    }

    private static class InsertThreadSafe implements Runnable {
        private final RecentSearchDao recentSearchDao;
        private final RecentSearch recentSearch;

        public InsertThreadSafe(RecentSearchDao recentSearchDao, RecentSearch recentSearch) {
            this.recentSearchDao = recentSearchDao;
            this.recentSearch = recentSearch;
        }

        @Override
        public void run() {
            recentSearchDao.insert(recentSearch);
        }
    }

    private static class RecentThreadSafe implements Runnable {
        private final RecentSearchDao recentSearchDao;
        private List<String> recent = new ArrayList<>();

        public RecentThreadSafe(RecentSearchDao recentSearchDao) {
            this.recentSearchDao = recentSearchDao;
        }

        @Override
        public void run() {
            if(Preferences.isSearchSortingChronologicallyEnabled()){
                recent = recentSearchDao.getRecent();
            }
            else {
                recent = recentSearchDao.getAlpha();
            }
        }

        public List<String> getRecent() {
            return recent;
        }
    }
}
