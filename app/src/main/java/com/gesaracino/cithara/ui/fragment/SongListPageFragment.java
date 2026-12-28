package com.gesaracino.cithara.ui.fragment;

import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.ui.section.SectionState;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.section.ListRetry;
import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.PopupMenu;
import android.widget.SearchView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentSongListPageBinding;
import com.gesaracino.cithara.helper.recyclerview.PaginationScrollListener;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.SongHorizontalAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.gesaracino.cithara.viewmodel.SongListPageViewModel;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.Collections;
import java.util.List;

@UnstableApi
public class SongListPageFragment extends Fragment implements ClickCallback {
    private static final String TAG = "SongListPageFragment";

    private FragmentSongListPageBinding bind;
    private MainActivity activity;
    private SongListPageViewModel songListPageViewModel;
    private PlaybackViewModel playbackViewModel;

    private SongHorizontalAdapter songHorizontalAdapter;
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    // null until the user picks one: the list is in the server's order.
    private String sortOrder = null;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentSongListPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        songListPageViewModel = new ViewModelProvider(requireActivity()).get(SongListPageViewModel.class);
        playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackViewModel.class);

        Bundle args = getArguments();
        if (args == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        init(args);
        // Once per view: the page loads the list the arguments describe.
        songListPageViewModel.prepareMusicFolderForOpen(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId());
        songListPageViewModel.openList();
        new ViewModelProvider(requireActivity()).get(com.gesaracino.cithara.viewmodel.MainViewModel.class)
                .getActiveMusicFolderId().observe(getViewLifecycleOwner(), ignored ->
                        songListPageViewModel.onMusicFolderChanged(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId()));
        initAppBar();
        initButtons();
        initSongListView();
        initSwipeToRefresh();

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
        setMediaBrowserListenableFuture();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init(Bundle args) {
        if (args.getString(Constants.MEDIA_RECENTLY_PLAYED) != null) {
            songListPageViewModel.title = Constants.MEDIA_RECENTLY_PLAYED;
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_recently_played);
        } else if (args.getString(Constants.MEDIA_MOST_PLAYED) != null) {
            songListPageViewModel.title = Constants.MEDIA_MOST_PLAYED;
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_most_played);
        } else if (args.getString(Constants.MEDIA_RECENTLY_ADDED) != null) {
            songListPageViewModel.title = Constants.MEDIA_RECENTLY_ADDED;
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_recently_added);
        } else if (args.getString(Constants.MEDIA_BY_GENRE) != null) {
            songListPageViewModel.title = Constants.MEDIA_BY_GENRE;
            songListPageViewModel.genre = args.getParcelable(Constants.GENRE_OBJECT);
            songListPageViewModel.toolbarTitle = songListPageViewModel.genre.getGenre();
        } else if (args.getString(Constants.MEDIA_BY_ARTIST) != null) {
            songListPageViewModel.title = Constants.MEDIA_BY_ARTIST;
            songListPageViewModel.artist = args.getParcelable(Constants.ARTIST_OBJECT);
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_top, songListPageViewModel.artist.getName());
        } else if (args.getString(Constants.MEDIA_BY_GENRES) != null) {
            songListPageViewModel.title = Constants.MEDIA_BY_GENRES;
            songListPageViewModel.filters = args.getStringArrayList("filters_list");
            songListPageViewModel.filterNames = args.getStringArrayList("filter_name_list");
            songListPageViewModel.toolbarTitle = songListPageViewModel.getFiltersTitle();
        } else if (args.getString(Constants.MEDIA_BY_YEAR) != null) {
            songListPageViewModel.title = Constants.MEDIA_BY_YEAR;
            songListPageViewModel.year = args.getInt("year_object");
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_year, songListPageViewModel.year);
        } else if (args.getString(Constants.MEDIA_STARRED) != null) {
            songListPageViewModel.title = Constants.MEDIA_STARRED;
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_starred);
        } else if (args.getString(Constants.MEDIA_DOWNLOADED) != null) {
            songListPageViewModel.title = Constants.MEDIA_DOWNLOADED;
            songListPageViewModel.toolbarTitle = getString(R.string.song_list_page_downloaded);
        } else if (args.getParcelable(Constants.ALBUM_OBJECT) != null) {
            songListPageViewModel.album = args.getParcelable(Constants.ALBUM_OBJECT);
            songListPageViewModel.title = Constants.MEDIA_FROM_ALBUM;
            songListPageViewModel.toolbarTitle = songListPageViewModel.album.getName();
        }
        // The page's name, on the bar for good.
        bind.toolbar.setTitle(songListPageViewModel.toolbarTitle);
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.toolbar);

        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        bind.toolbar.setNavigationOnClickListener(v -> {
            hideKeyboard(v);
            activity.navController.navigateUp();
        });
    }

    private void initButtons() {
        bind.songListShuffleImageView.setOnClickListener(v -> {
            // The list on screen when the button is pressed; none yet, nothing to play.
            List<Child> songs = songListPageViewModel.getSongList().getValue();
            if (songs == null) return;

            // A shuffle is a mix: the minimum star rating applies. A filtered copy also leaves the list on
            // screen untouched. If every song is filtered out nothing starts.
            List<Child> shuffled = MusicUtil.ratingFiltered(songs);
            if (shuffled.isEmpty()) return;

            Collections.shuffle(shuffled);
            MediaManager.startQueue(mediaBrowserListenableFuture, shuffled.subList(0, Math.min(500, shuffled.size())), 0);
            activity.setBottomSheetInPeek(true);
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void initSongListView() {
        bind.songListRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.songListRecyclerView.setHasFixedSize(true);

        songHorizontalAdapter = new SongHorizontalAdapter(getViewLifecycleOwner(), this, true, false, null);
        bind.songListRecyclerView.setAdapter(songHorizontalAdapter);
        setMediaBrowserListenableFuture();
        reapplyPlayback();
        songListPageViewModel.getSongList().observe(getViewLifecycleOwner(), songs -> {
            songHorizontalAdapter.setItems(songs);
            reapplyPlayback();
            showHeader(songs);
        });

        // Loads the list again once the app leaves offline mode, if the load failed.
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                songListPageViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), songListPageViewModel::onServerChanges);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), songListPageViewModel::onReconnects);

        bind.songListRecyclerView.addOnScrollListener(new PaginationScrollListener((LinearLayoutManager) bind.songListRecyclerView.getLayoutManager()) {
            @Override
            protected void loadMoreItems() {
                songListPageViewModel.getSongsByPage();
            }

            @Override
            public boolean isLoading() {
                return songListPageViewModel.isLoadingMore();
            }
        });

        bind.songListRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.songListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_song_popup_menu));
        showHeader(null);
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        inflater.inflate(R.menu.toolbar_menu, menu);

        MenuItem searchItem = menu.findItem(R.id.action_search);

        SearchView searchView = (SearchView) searchItem.getActionView();
        searchView.setImeOptions(EditorInfo.IME_ACTION_DONE);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                searchView.clearFocus();
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                songHorizontalAdapter.getFilter().filter(newText);
                return false;
            }
        });

        searchView.setPadding(-32, 0, 0, 0);
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) requireActivity().getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_song_sort_name) {
                sortOrder = Constants.MEDIA_BY_TITLE;
            } else if (menuItem.getItemId() == R.id.menu_song_sort_most_recently_starred) {
                sortOrder = Constants.MEDIA_MOST_RECENTLY_STARRED;
            } else if (menuItem.getItemId() == R.id.menu_song_sort_least_recently_starred) {
                sortOrder = Constants.MEDIA_LEAST_RECENTLY_STARRED;
            } else {
                return false;
            }

            songHorizontalAdapter.sort(sortOrder);
            ListPageHeader.showSort(bind.songListSortImageView, ListPageHeader.songSortLabel(sortOrder));
            return true;
        });

        ChoiceMenu.show(popup, ChoiceMenu.songSortItem(sortOrder));
    }

    /**
     * The line under the bar: the count, the sort button and shuffle. The count is there only when
     * the page holds the whole list: a genre or a year is a sample of at most 500 songs, and a full
     * sample may be only part of it. The recently played, most played and recently added songs have
     * no total either. Sort is for the artist's top songs, the filtered genres and the starred songs.
     */
    private void showHeader(@Nullable List<Child> children) {
        if (bind == null) return;

        String title = songListPageViewModel.title == null ? "" : songListPageViewModel.title;
        int size = children == null ? 0 : children.size();
        boolean whole;
        boolean sortable = false;
        switch (title) {
            case Constants.MEDIA_BY_GENRE:
                whole = ListPageHeader.isWholeList(size, songListPageViewModel.maxNumberByGenre);
                break;
            case Constants.MEDIA_BY_YEAR:
                whole = ListPageHeader.isWholeList(size, songListPageViewModel.maxNumberByYear);
                break;
            case Constants.MEDIA_BY_ARTIST:
            case Constants.MEDIA_BY_GENRES:
            case Constants.MEDIA_STARRED:
                whole = true;
                sortable = true;
                break;
            default:
                whole = false;
        }
        ListPageHeader.showCount(bind.songListCountTextView,
                whole ? ListPageHeader.countText(getResources(), ListPageHeader.Kind.SONGS, size) : null);

        bind.songListSortImageView.setVisibility(sortable ? View.VISIBLE : View.GONE);
        if (sortable) ListPageHeader.showSort(bind.songListSortImageView, ListPageHeader.songSortLabel(sortOrder));
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        hideKeyboard(requireView());
        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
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

    /**
     * The state of the page and its pull to refresh. The layout's direct child is not the list (the notice and the
     * empty state share it), so the gesture starts only when the list is at its top.
     */
    public void initSwipeToRefresh() {
        RecyclerView list = bind.songListRecyclerView;
        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        songListPageViewModel.getSongsSectionState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;

            // The artist's saved top songs were saved by the artist page; the others are the phone's downloads.
            int savedOnlyText = Constants.MEDIA_BY_ARTIST.equals(songListPageViewModel.title)
                    ? R.string.section_saved_only_songs : R.string.section_saved_only_downloaded_songs;
            ScreenViews.apply(state, bind.songListRecyclerView, bind.songListEmptyLayout,
                    bind.songListMessageTextView, bind.songListNoticeTextView, R.string.section_empty, false, savedOnlyText);
            showNothingSaved();
        });
        songListPageViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());
        ListRetry.onTap(bind.songListEmptyRetry, R.string.search_title_song, songListPageViewModel.getPull()::pullByTap);
        bind.swipeSongListToRefresh.setOnChildScrollUpCallback((parent, child) -> list.canScrollVertically(-1));
        // After the views' own observers: the bar is silent while the page speaks.
        PullBinding.bind(this, bind.swipeSongListToRefresh, songListPageViewModel.getPull(), false, pageSpeaks);
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = songListPageViewModel.getSongsSectionState().getValue();
        PullState pull = songListPageViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.songListEmptyLayout, bind.songListMessageTextView,
                bind.songListEmptyRetry, R.string.section_empty));
    }
}