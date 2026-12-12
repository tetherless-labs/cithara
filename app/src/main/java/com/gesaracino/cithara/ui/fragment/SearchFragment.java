package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.SearchOfflineText;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.core.search.ResultsState;
import com.gesaracino.cithara.core.search.ScrollRestore;
import com.gesaracino.cithara.core.search.SearchFilter;
import com.gesaracino.cithara.core.search.SearchResults;
import com.gesaracino.cithara.core.search.SearchResultsLayout;
import com.gesaracino.cithara.core.search.SearchSuggestion;
import com.gesaracino.cithara.core.search.SuggestionLabels;
import com.gesaracino.cithara.core.search.SuggestionState;
import com.gesaracino.cithara.core.search.SuggestionType;
import com.gesaracino.cithara.databinding.FragmentSearchBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.navigation.TabReselect;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.SearchingRepository;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.AlbumHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.ArtistHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.PlaylistHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.gesaracino.cithara.viewmodel.SearchViewModel;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.search.SearchView;
import com.google.android.material.shape.RelativeCornerSize;
import com.google.android.material.shape.ShapeAppearanceModel;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@UnstableApi
public class SearchFragment extends Fragment implements ClickCallback, ScrollToTop {
    private static final String TAG = "SearchFragment";

    /** How long a restored scroll position waits for the lists to fill (they load their rows off the main thread). */
    private static final long RESTORE_SCROLL_TIMEOUT_MS = 1500;

    private FragmentSearchBinding bind;
    private MainActivity activity;
    private SearchViewModel searchViewModel;
    private PlaybackViewModel playbackViewModel;

    private ArtistHorizontalAdapter artistAdapter;
    private AlbumHorizontalAdapter albumAdapter;
    private SongHorizontalAdapter songHorizontalAdapter;
    private PlaylistHorizontalAdapter playlistHorizontalAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    // The typed suggestions on screen (in order), for the queue of a tapped song.
    private boolean showingResults = false;
    private List<SearchSuggestion> shownSuggestions = Collections.emptyList();

    // True while the code (not the user) changes the text or the chips.
    private boolean settingText = false;
    private boolean settingChips = false;
    // The first results of a new view are shown where the previous view left them. The fragment
    // outlives its views, so this is armed again in every onCreateView.
    private final ScrollRestore scrollRestore = new ScrollRestore();
    // "Play all" is collecting every matching song.
    private boolean playAllLoading = false;
    private String playAllLabel = "";
    @Nullable
    private String serverName;

    /** The "nothing saved matches" sentence for the cause that applies: no network, or a server that is not answering. */
    private String noMatchText() {
        SearchOfflineText.Text text = SearchOfflineText.INSTANCE.noMatch(
                NetworkGraph.getOfflineMode().currentStatus(), serverName);
        return text.getTakesName() ? getString(text.getRes(), serverName) : getString(text.getRes());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentSearchBinding.inflate(inflater, container, false);
        scrollRestore.newView();
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        searchViewModel = new ViewModelProvider(requireActivity()).get(SearchViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        new ViewModelProvider(requireActivity()).get(com.gesaracino.cithara.viewmodel.MainViewModel.class)
                .getActiveMusicFolderId().observe(getViewLifecycleOwner(), ignored ->
                        searchViewModel.onMusicFolderChanged(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId()));

        initSearchResultView();
        initSearchView();
        initSearchBar();
        initChips();
        bind.searchRetry.setOnClickListener(v -> searchViewModel.retry());
        searchViewModel.getResultsState().observe(getViewLifecycleOwner(), this::renderResults);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), searchViewModel::onReconnects);
        OfflineStatusChip.activeServerName().observe(getViewLifecycleOwner(), name -> serverName = name);
        inputFocus();

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        initializeMediaBrowser();

        MediaManager.registerPlaybackObserver(mediaBrowserListenableFuture, playbackViewModel);
        observePlayback();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (songHorizontalAdapter != null) setMediaBrowserListenableFuture();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        // The view model keeps the results; the scroll position is what the next view needs from this one.
        if (bind != null) {
            searchViewModel.rememberScroll(bind.searchResultNestedScrollView.getScrollY());
        }
        super.onDestroyView();
        bind = null;
    }

    private void initSearchResultView() {
        // Songs
        bind.searchResultTracksRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        songHorizontalAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, true, false, null);
        setMediaBrowserListenableFuture();
        reapplyPlayback();
        bind.searchResultTracksRecyclerView.setAdapter(songHorizontalAdapter);

        // Albums
        bind.searchResultAlbumRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        albumAdapter = new AlbumHorizontalAdapter(this);
        bind.searchResultAlbumRecyclerView.setAdapter(albumAdapter);

        // Artists
        bind.searchResultArtistRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        artistAdapter = new ArtistHorizontalAdapter(this);
        bind.searchResultArtistRecyclerView.setAdapter(artistAdapter);

        // Playlists
        bind.searchResultPlaylistRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        playlistHorizontalAdapter = new PlaylistHorizontalAdapter(this);
        bind.searchResultPlaylistRecyclerView.setAdapter(playlistHorizontalAdapter);

        bindSeeAll(bind.searchSongSeeAll, SuggestionType.SONG, R.string.search_title_song);
        bindSeeAll(bind.searchAlbumSeeAll, SuggestionType.ALBUM, R.string.search_title_album);
        bindSeeAll(bind.searchArtistSeeAll, SuggestionType.ARTIST, R.string.search_title_artist);
        bindSeeAll(bind.searchPlaylistSeeAll, SuggestionType.PLAYLIST, R.string.search_title_playlist);
    }

    private void bindSeeAll(View button, SuggestionType type, int sectionName) {
        button.setContentDescription(getString(R.string.section_see_all_description, getString(sectionName)));
        button.setOnClickListener(v -> applyFilter(SearchResultsLayout.filterOf(type)));
    }

    private void initSearchView() {
        setRecentSuggestions();

        bind.searchView
                .getEditText()
                .setOnEditorActionListener((textView, actionId, keyEvent) -> {
                    String query = bind.searchView.getText().toString();

                    if (isQueryValid(query)) {
                        search(query);
                        return true;
                    }

                    return false;
                });

        bind.searchView
                .getEditText()
                .addTextChangedListener(new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence charSequence, int start, int count, int after) {

                    }

                    @Override
                    public void onTextChanged(CharSequence charSequence, int start, int before, int count) {
                        if (!settingText) searchViewModel.onSuggestionQueryChanged(charSequence.toString());
                    }

                    @Override
                    public void afterTextChanged(Editable editable) {

                    }
                });

        // A text set by the code (the query of the results) is not typing: the suggestions for it are
        // asked for when the search view opens to refine it.
        bind.searchView.addTransitionListener((searchView, previousState, newState) -> {
            if (newState == SearchView.TransitionState.SHOWING) {
                searchViewModel.onSuggestionQueryChanged(bind.searchView.getText().toString());
            }
        });

        // The view model outlives this view: start from an empty field, as the new view has.
        searchViewModel.onSuggestionQueryChanged("");
        searchViewModel.getSuggestionState().observe(getViewLifecycleOwner(), this::renderSuggestions);
    }

    /** The bar keeps the query on screen with a clear button; tapping the bar opens the search view to refine it. */
    private void initSearchBar() {
        bind.searchBar.inflateMenu(R.menu.search_bar_menu);
        bind.searchBar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.search_bar_clear) {
                clearSearch();
                return true;
            }
            return false;
        });
    }

    private void initChips() {
        bind.searchChips.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (settingChips || checkedIds.isEmpty()) return;
            applyFilter(filterOfChip(checkedIds.get(0)));
        });
    }

    private static SearchFilter filterOfChip(int chipId) {
        if (chipId == R.id.search_chip_songs) return SearchFilter.SONGS;
        if (chipId == R.id.search_chip_albums) return SearchFilter.ALBUMS;
        if (chipId == R.id.search_chip_artists) return SearchFilter.ARTISTS;
        if (chipId == R.id.search_chip_playlists) return SearchFilter.PLAYLISTS;
        return SearchFilter.ALL;
    }

    private static int chipOfFilter(SearchFilter filter) {
        switch (filter) {
            case SONGS:
                return R.id.search_chip_songs;
            case ALBUMS:
                return R.id.search_chip_albums;
            case ARTISTS:
                return R.id.search_chip_artists;
            case PLAYLISTS:
                return R.id.search_chip_playlists;
            case ALL:
            default:
                return R.id.search_chip_all;
        }
    }

    private void applyFilter(SearchFilter filter) {
        searchViewModel.selectFilter(filter);
        scrollRestore.pageChanged();
        renderResults(searchViewModel.getResultsState().getValue());
        bind.searchResultNestedScrollView.scrollTo(0, 0);
    }

    private void renderSuggestions(SuggestionState state) {
        if (bind == null) return;

        if (state instanceof SuggestionState.Searching) {
            // Keep the answer of the previous text on screen while the next one is on its way.
            if (!showingResults) clearSuggestions();
        } else if (state instanceof SuggestionState.Recent) {
            clearSuggestions();
            setRecentSuggestions();
        } else if (state instanceof SuggestionState.TooShort) {
            clearSuggestions();
            addSuggestionMessage(getString(R.string.search_suggestion_too_short));
        } else if (state instanceof SuggestionState.Error) {
            clearSuggestions();
            addSuggestionMessage(getString(R.string.search_failed));
        } else if (state instanceof SuggestionState.Offline) {
            // What is saved on the phone stays, above the offline message.
            SuggestionState.Offline offline = (SuggestionState.Offline) state;
            clearSuggestions();
            showingResults = !offline.getItems().isEmpty();
            shownSuggestions = offline.getItems();
            for (SearchSuggestion suggestion : offline.getItems()) {
                addTypedSuggestion(suggestion);
            }
            addSuggestionMessage(offline.getItems().isEmpty() ? noMatchText() : getString(R.string.offline_refresh));
        } else if (state instanceof SuggestionState.NoResults) {
            clearSuggestions();
            addSuggestionMessage(getString(R.string.search_suggestion_no_results, ((SuggestionState.NoResults) state).getQuery()));
        } else if (state instanceof SuggestionState.Results) {
            SuggestionState.Results results = (SuggestionState.Results) state;
            clearSuggestions();
            showingResults = true;
            shownSuggestions = results.getItems();
            for (SearchSuggestion suggestion : results.getItems()) {
                addTypedSuggestion(suggestion);
            }
            addSeeAllSuggestion(results.getQuery());
        }
    }

    private void clearSuggestions() {
        showingResults = false;
        shownSuggestions = Collections.emptyList();
        bind.searchViewSuggestionContainer.removeAllViews();
    }

    private void addSuggestionMessage(String message) {
        TextView view = (TextView) LayoutInflater.from(bind.searchViewSuggestionContainer.getContext())
                .inflate(R.layout.item_search_message, bind.searchViewSuggestionContainer, false);
        view.setText(message);
        bind.searchViewSuggestionContainer.addView(view);
    }

    private void addSeeAllSuggestion(String query) {
        View view = LayoutInflater.from(bind.searchViewSuggestionContainer.getContext()).inflate(R.layout.item_search_suggestion, bind.searchViewSuggestionContainer, false);

        ImageView leadingImageView = view.findViewById(R.id.search_suggestion_icon);
        TextView titleView = view.findViewById(R.id.search_suggestion_title);
        view.findViewById(R.id.search_suggestion_delete_icon).setVisibility(View.GONE);

        leadingImageView.setImageDrawable(getResources().getDrawable(R.drawable.ic_search, null));
        titleView.setText(getString(R.string.search_suggestion_see_all, query));

        view.setOnClickListener(v -> search(query));

        bind.searchViewSuggestionContainer.addView(view);
    }

    private void addTypedSuggestion(SearchSuggestion suggestion) {
        View view = LayoutInflater.from(bind.searchViewSuggestionContainer.getContext()).inflate(R.layout.item_search_suggestion_typed, bind.searchViewSuggestionContainer, false);

        ShapeableImageView cover = view.findViewById(R.id.search_suggestion_cover);
        TextView titleView = view.findViewById(R.id.search_suggestion_title);
        TextView subtitleView = view.findViewById(R.id.search_suggestion_subtitle);

        bindCover(cover, suggestion);
        titleView.setText(suggestion.getTitle());
        subtitleView.setText(suggestion.subtitle(suggestionLabels()));

        view.setOnClickListener(v -> openSuggestion(suggestion));

        bind.searchViewSuggestionContainer.addView(view);
    }

    /** The artwork of a suggestion or of the top result: round for artists, rounded square for the rest. */
    private void bindCover(ShapeableImageView cover, SearchSuggestion suggestion) {
        boolean round = suggestion.getType() == SuggestionType.ARTIST;
        ShapeAppearanceModel.Builder shape = cover.getShapeAppearanceModel().toBuilder();
        if (round) {
            shape.setAllCornerSizes(new RelativeCornerSize(0.5f));
        } else {
            shape.setAllCornerSizes(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 8, getResources().getDisplayMetrics()));
        }
        cover.setShapeAppearanceModel(shape.build());

        CustomGlideRequest.ResourceType resourceType;
        switch (suggestion.getType()) {
            case ARTIST:
                resourceType = CustomGlideRequest.ResourceType.Artist;
                break;
            case ALBUM:
                resourceType = CustomGlideRequest.ResourceType.Album;
                break;
            case PLAYLIST:
                resourceType = CustomGlideRequest.ResourceType.Playlist;
                break;
            default:
                resourceType = CustomGlideRequest.ResourceType.Song;
                break;
        }
        CustomGlideRequest.Builder
                .from(requireContext(), suggestion.getCoverArtId(), resourceType)
                .build()
                .into(cover);
    }

    private SuggestionLabels suggestionLabels() {
        return new SuggestionLabels() {
            @NonNull
            @Override
            public String artist() {
                return getString(R.string.search_suggestion_artist);
            }

            @NonNull
            @Override
            public String album(@Nullable String artist) {
                return TextUtils.isEmpty(artist) ? getString(R.string.search_suggestion_album) : getString(R.string.search_suggestion_album_by, artist);
            }

            @NonNull
            @Override
            public String song(@Nullable String artist) {
                return TextUtils.isEmpty(artist) ? getString(R.string.search_suggestion_song) : getString(R.string.search_suggestion_song_by, artist);
            }

            @NonNull
            @Override
            public String playlist(int songCount) {
                return getResources().getQuantityString(R.plurals.search_suggestion_playlist, songCount, songCount);
            }
        };
    }

    /**
     * A tap on a suggestion opens what it names. The name is kept as a recent search (a playlist
     * is not: the full search does not look for playlists), and the search view closes.
     */
    private void openSuggestion(SearchSuggestion suggestion) {
        if (suggestion.getType() != SuggestionType.PLAYLIST) {
            searchViewModel.setQuery(suggestion.getTitle());
        }
        List<SearchSuggestion> shown = shownSuggestions;
        bind.searchView.hide();

        // A song plays like a tap on a song of the results: the songs found are the queue, from this one.
        ArrayList<Child> songs = new ArrayList<>();
        int position = 0;
        if (suggestion.getType() == SuggestionType.SONG) {
            for (SearchSuggestion other : shown) {
                if (other.getType() != SuggestionType.SONG) continue;
                if (other.getId().equals(suggestion.getId())) position = songs.size();
                songs.add((Child) other.getPayload());
            }
        }
        openItem(suggestion, songs, position);
    }

    /** Opens the artist, album or playlist page, or plays the song with [songs] as the queue. */
    private void openItem(SearchSuggestion item, ArrayList<Child> songs, int position) {
        Bundle bundle = new Bundle();
        switch (item.getType()) {
            case ARTIST:
                bundle.putParcelable(Constants.ARTIST_OBJECT, ((ArtistID3) item.getPayload()).strippedForNav());
                bundle.putBoolean(Constants.MEDIA_MIX, false);
                bundle.putBoolean(Constants.MEDIA_BEST_OF, false);
                onArtistClick(bundle);
                break;
            case ALBUM:
                bundle.putParcelable(Constants.ALBUM_OBJECT, ((AlbumID3) item.getPayload()).strippedForNav());
                onAlbumClick(bundle);
                break;
            case PLAYLIST:
                bundle.putParcelable(Constants.PLAYLIST_OBJECT, (Playlist) item.getPayload());
                onPlaylistClick(bundle);
                break;
            case SONG:
            default:
                bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, songs);
                bundle.putInt(Constants.ITEM_POSITION, position);
                onMediaClick(bundle);
                break;
        }
    }

    public void setRecentSuggestions() {
        bind.searchViewSuggestionContainer.removeAllViews();

        for (String suggestion : searchViewModel.getRecentSearchSuggestion()) {
            View view = LayoutInflater.from(bind.searchViewSuggestionContainer.getContext()).inflate(R.layout.item_search_suggestion, bind.searchViewSuggestionContainer, false);

            ImageView leadingImageView = view.findViewById(R.id.search_suggestion_icon);
            TextView titleView = view.findViewById(R.id.search_suggestion_title);
            ImageView tailingImageView = view.findViewById(R.id.search_suggestion_delete_icon);

            leadingImageView.setImageDrawable(getResources().getDrawable(R.drawable.ic_history, null));
            titleView.setText(suggestion);

            view.setOnClickListener(v -> search(suggestion));

            tailingImageView.setOnClickListener(v -> {
                searchViewModel.deleteRecentSearch(suggestion);
                setRecentSuggestions();
            });

            bind.searchViewSuggestionContainer.addView(view);
        }
    }

    /** A new search replaces the results on screen; the bar takes the query when the page renders. */
    public void search(String query) {
        searchViewModel.setQuery(query);
        scrollRestore.pageChanged();
        playAllLoading = false;
        bind.searchView.hide();
        searchViewModel.search(query);
    }

    /** The clear button of the bar: no query, no results, the recent searches again. */
    private void clearSearch() {
        playAllLoading = false;
        searchViewModel.clearResults();
        setSearchViewText("");
        bind.searchView.show();
    }

    private void setSearchViewText(CharSequence text) {
        if (TextUtils.equals(bind.searchView.getText(), text)) return;
        settingText = true;
        try {
            bind.searchView.setText(text);
        } finally {
            settingText = false;
        }
    }

    /** Draws the page for what the view model holds: the same on a new search, back from a result and after a rotation. */
    private void renderResults(ResultsState state) {
        if (bind == null || state == null) return;

        String query = "";
        boolean loading = false;
        boolean error = false;
        boolean failed = false;
        SearchResults results = null;
        List<Playlist> offlinePlaylists = Collections.emptyList();
        if (state instanceof ResultsState.Loading) {
            query = ((ResultsState.Loading) state).getQuery();
            loading = true;
        } else if (state instanceof ResultsState.Loaded) {
            results = ((ResultsState.Loaded) state).getResults();
            query = results.getQuery();
        } else if (state instanceof ResultsState.Failed) {
            query = ((ResultsState.Failed) state).getQuery();
            offlinePlaylists = ((ResultsState.Failed) state).getPlaylists();
            error = true;
            failed = true;
        } else if (state instanceof ResultsState.Offline) {
            query = ((ResultsState.Offline) state).getQuery();
            error = true;
        }
        boolean idle = state instanceof ResultsState.Idle;

        bind.searchBar.setText(query);
        bind.searchBar.getMenu().findItem(R.id.search_bar_clear).setVisible(!idle);
        setSearchViewText(query);

        bind.searchLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        bind.searchErrorMessage.setVisibility(error ? View.VISIBLE : View.GONE);
        if (failed) {
            bind.searchErrorMessage.setText(R.string.search_failed);
        } else if (error) {
            bind.searchErrorMessage.setText(noMatchText());
        }
        bind.searchRetry.setVisibility(failed ? View.VISIBLE : View.GONE);
        bind.searchOfflineNotice.setVisibility(results != null && results.getSavedOnly() ? View.VISIBLE : View.GONE);

        SearchFilter filter = SearchFilter.ALL;
        List<SearchFilter> filters = Collections.emptyList();
        if (results != null) {
            filters = SearchResultsLayout.filters(results);
            filter = SearchResultsLayout.effectiveFilter(results, searchViewModel.getFilter());
        }

        // Chips
        bind.searchChipsScroll.setVisibility(filters.isEmpty() ? View.GONE : View.VISIBLE);
        bind.searchChipAll.setVisibility(filters.contains(SearchFilter.ALL) ? View.VISIBLE : View.GONE);
        bind.searchChipSongs.setVisibility(filters.contains(SearchFilter.SONGS) ? View.VISIBLE : View.GONE);
        bind.searchChipAlbums.setVisibility(filters.contains(SearchFilter.ALBUMS) ? View.VISIBLE : View.GONE);
        bind.searchChipArtists.setVisibility(filters.contains(SearchFilter.ARTISTS) ? View.VISIBLE : View.GONE);
        bind.searchChipPlaylists.setVisibility(filters.contains(SearchFilter.PLAYLISTS) ? View.VISIBLE : View.GONE);
        settingChips = true;
        try {
            bind.searchChips.check(chipOfFilter(filter));
        } finally {
            settingChips = false;
        }

        // Sections
        List<Child> songs = Collections.emptyList();
        List<AlbumID3> albums = Collections.emptyList();
        List<ArtistID3> artists = Collections.emptyList();
        List<Playlist> playlists = offlinePlaylists;
        SearchSuggestion top = null;
        if (results != null) {
            songs = SearchResultsLayout.songs(results, filter);
            albums = SearchResultsLayout.albums(results, filter);
            artists = SearchResultsLayout.artists(results, filter);
            playlists = SearchResultsLayout.playlists(results, filter);
            if (filter == SearchFilter.ALL) top = SearchResultsLayout.topResult(results);
        }
        songHorizontalAdapter.setItems(new ArrayList<>(songs));
        albumAdapter.setItems(new ArrayList<>(albums));
        artistAdapter.setItems(new ArrayList<>(artists));
        playlistHorizontalAdapter.setItems(new ArrayList<>(playlists));

        bind.searchSongSector.setVisibility(songs.isEmpty() ? View.GONE : View.VISIBLE);
        bind.searchAlbumSector.setVisibility(albums.isEmpty() ? View.GONE : View.VISIBLE);
        bind.searchArtistSector.setVisibility(artists.isEmpty() ? View.GONE : View.VISIBLE);
        bind.searchPlaylistSector.setVisibility(playlists.isEmpty() ? View.GONE : View.VISIBLE);

        boolean all = filter == SearchFilter.ALL && results != null;
        bind.searchSongSeeAll.setVisibility(all && SearchResultsLayout.hasMore(results, SuggestionType.SONG) ? View.VISIBLE : View.GONE);
        bind.searchAlbumSeeAll.setVisibility(all && SearchResultsLayout.hasMore(results, SuggestionType.ALBUM) ? View.VISIBLE : View.GONE);
        bind.searchArtistSeeAll.setVisibility(all && SearchResultsLayout.hasMore(results, SuggestionType.ARTIST) ? View.VISIBLE : View.GONE);
        bind.searchPlaylistSeeAll.setVisibility(all && SearchResultsLayout.hasMore(results, SuggestionType.PLAYLIST) ? View.VISIBLE : View.GONE);

        bindPlayAll(results, filter);

        bindTopResult(top, results);

        boolean noResults = results != null && results.isEmpty();
        bind.emptyResponseContainer.setVisibility(noResults ? View.VISIBLE : View.GONE);
        if (noResults) {
            bind.searchNoResultsText.setText(getString(R.string.search_suggestion_no_results, query));
        }

        Integer scrollTo = scrollRestore.onRender(results != null, searchViewModel.getScrollY());
        if (scrollTo != null) restoreScrollPosition(scrollTo);
    }

    /**
     * The "Play all" row of the Songs chip. The list shows the songs of the first request, but the
     * row plays every match: the label names the number only when that request did not hit its cap.
     */
    private void bindPlayAll(@Nullable SearchResults results, SearchFilter filter) {
        if (results == null || filter != SearchFilter.SONGS || results.getSongs().isEmpty()) {
            bind.searchPlayAll.setVisibility(View.GONE);
            return;
        }
        Integer count = SearchResultsLayout.playAllCount(results, SearchingRepository.RESULT_SONGS);
        playAllLabel = count == null
                ? getString(R.string.search_play_all_songs)
                : getString(R.string.search_all_songs_play, getString(R.string.search_all_songs, String.valueOf(count)));
        showPlayAllState();
        List<Child> found = results.getSongs();
        bind.searchPlayAll.setOnClickListener(v -> playAll(results.getQuery(), found));
        bind.searchPlayAll.setVisibility(View.VISIBLE);
    }

    private void showPlayAllState() {
        bind.searchPlayAll.setText(playAllLoading ? getString(R.string.search_all_songs_loading) : playAllLabel);
        bind.searchPlayAll.setEnabled(!playAllLoading);
    }

    /** Collects every song that matches (in pages, off the main thread) and plays them from the first. */
    private void playAll(String query, List<Child> found) {
        if (playAllLoading) return;
        playAllLoading = true;
        showPlayAllState();
        searchViewModel.playAll(query, songs -> {
            playAllLoading = false;
            if (bind == null || !isAdded()) return;
            showPlayAllState();
            // If the pages could not be fetched, play at least what the page lists.
            playSongs(new ArrayList<>(songs.isEmpty() ? found : songs));
        });
    }

    private void bindTopResult(@Nullable SearchSuggestion top, @Nullable SearchResults results) {
        bind.searchTopResultTitleLabel.setVisibility(top == null ? View.GONE : View.VISIBLE);
        bind.searchTopResult.getRoot().setVisibility(top == null ? View.GONE : View.VISIBLE);
        if (top == null) return;

        bindCover(bind.searchTopResult.searchTopResultCover, top);
        bind.searchTopResult.searchTopResultTitle.setText(top.getTitle());
        bind.searchTopResult.searchTopResultSubtitle.setText(top.subtitle(suggestionLabels()));

        ArrayList<Child> queue = new ArrayList<>();
        int position = 0;
        if (top.getType() == SuggestionType.SONG && results != null) {
            queue.addAll(results.getSongs());
            position = Math.max(0, queue.indexOf((Child) top.getPayload()));
        }
        final ArrayList<Child> songQueue = queue;
        final int songPosition = position;
        bind.searchTopResult.getRoot().setOnClickListener(v -> openItem(top, songQueue, songPosition));

        boolean canPlay = top.getType() == SuggestionType.ARTIST || top.getType() == SuggestionType.ALBUM;
        bind.searchTopResult.searchTopResultPlay.setVisibility(canPlay ? View.VISIBLE : View.GONE);
        boolean savedOnly = results != null && results.getSavedOnly();
        bind.searchTopResult.searchTopResultPlay.setOnClickListener(v -> playTopResult(top, savedOnly));
    }

    /**
     * What "Play" does on the album sheet and "Shuffle" on the artist sheet: an album plays in order,
     * an artist plays a shuffled selection of its songs.
     */
    private void playTopResult(SearchSuggestion top, boolean savedOnly) {
        if (savedOnly) {
            // The page lists what the phone holds: play from the phone's copy, with no request that would wait on
            // a server that is not answering (P3-A-03). With none saved, say so.
            playTopResultSaved(top);
            return;
        }
        if (top.getType() == SuggestionType.ALBUM) {
            new AlbumRepository().getAlbumTracks(top.getId(), songs -> {
                if (songs != null && !songs.isEmpty() && isAdded()) playSongs(new ArrayList<>(songs));
            });
        } else if (top.getType() == SuggestionType.ARTIST) {
            LiveData<List<Child>> random = new ArtistRepository().getRandomSong((ArtistID3) top.getPayload(), 50);
            random.observe(getViewLifecycleOwner(), new Observer<List<Child>>() {
                @Override
                public void onChanged(List<Child> songs) {
                    if (songs == null) return;
                    random.removeObserver(this);
                    MusicUtil.ratingFilter(songs);
                    if (!songs.isEmpty()) {
                        playSongs(new ArrayList<>(songs));
                    }
                }
            });
        }
    }

    /** "Play" of the top result from the phone's saved tracks only: an album in order, an artist shuffled (up to 50). */
    private void playTopResultSaved(SearchSuggestion top) {
        Runnable none = () -> {
            if (isAdded()) com.gesaracino.cithara.ui.feedback.ActionFeedback.show(getActivity(), R.string.section_offline_nothing_saved);
        };
        if (top.getType() == SuggestionType.ALBUM) {
            new AlbumRepository().getSavedAlbumTracks(top.getId(), songs -> {
                if (isAdded()) playSongs(new ArrayList<>(songs));
            }, none);
        } else if (top.getType() == SuggestionType.ARTIST) {
            new ArtistRepository().getSavedArtistSongs(top.getId(), null, 0, songs -> {
                if (!isAdded()) return;
                // An artist played shuffled is a mix: the minimum star rating setting applies.
                ArrayList<Child> shuffled = new ArrayList<>(MusicUtil.ratingFiltered(songs));
                if (shuffled.isEmpty()) return;
                Collections.shuffle(shuffled);
                playSongs(new ArrayList<>(shuffled.subList(0, Math.min(50, shuffled.size()))));
            }, none);
        }
    }

    private void playSongs(ArrayList<Child> songs) {
        if (mediaBrowserListenableFuture == null || activity == null) return;
        MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
        activity.setBottomSheetInPeek(true);
    }

    /** Scrolls to [y] once the lists are long enough: their rows arrive after the first layout. */
    private void restoreScrollPosition(int y) {
        if (y <= 0 || bind == null) return;
        final androidx.core.widget.NestedScrollView scroll = bind.searchResultNestedScrollView;
        final ViewTreeObserver.OnGlobalLayoutListener[] listener = new ViewTreeObserver.OnGlobalLayoutListener[1];
        final Runnable stop = () -> {
            if (scroll.getViewTreeObserver().isAlive()) {
                scroll.getViewTreeObserver().removeOnGlobalLayoutListener(listener[0]);
            }
        };
        listener[0] = () -> {
            View content = scroll.getChildAt(0);
            if (content == null) return;
            if (content.getHeight() - scroll.getHeight() >= y) {
                scroll.scrollTo(0, y);
                stop.run();
            }
        };
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(listener[0]);
        scroll.postDelayed(stop, RESTORE_SCROLL_TIMEOUT_MS);
    }

    private boolean isQueryValid(String query) {
        return !query.equals("") && query.trim().length() > 1;
    }

    /** The search view opens on its own only for an empty page: with results on screen the page stays as it was. */
    private void inputFocus() {
        if (searchViewModel.getResultsState().getValue() instanceof ResultsState.Idle) {
            bind.searchView.show();
        }
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        songHorizontalAdapter.notifyDataSetChanged();
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onPlaylistClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.playlistPageFragment, bundle);
    }

    @Override
    public void onPlaylistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.playlistRowBottomSheetDialog, bundle);
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumPageFragment, bundle);
    }

    @Override
    public void onAlbumLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumBottomSheetDialog, bundle);
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistPageFragment, bundle);
    }

    @Override
    public void onArtistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistBottomSheetDialog, bundle);
    }

    private void observePlayback() {
        playbackViewModel.getCurrentSongId().observe(getViewLifecycleOwner(), id -> {
            if (songHorizontalAdapter != null) {
                Boolean playing = playbackViewModel.getIsPlaying().getValue();
                songHorizontalAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
        playbackViewModel.getIsPlaying().observe(getViewLifecycleOwner(), playing -> {
            if (songHorizontalAdapter != null) {
                String id = playbackViewModel.getCurrentSongId().getValue();
                songHorizontalAdapter.setPlaybackState(id, playing != null && playing);
            }
        });
    }

    private void reapplyPlayback() {
        if (songHorizontalAdapter != null) {
            String id = playbackViewModel.getCurrentSongId().getValue();
            Boolean playing = playbackViewModel.getIsPlaying().getValue();
            songHorizontalAdapter.setPlaybackState(id, playing != null && playing);
        }
    }

    private void setMediaBrowserListenableFuture() {
        songHorizontalAdapter.setMediaBrowserListenableFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void scrollToTop() {
        if (bind == null) return;
        bind.searchResultNestedScrollView.smoothScrollTo(0, 0);
        TabReselect.expandAppBar(bind.getRoot());
    }
}
