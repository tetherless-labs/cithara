package com.gesaracino.cithara.ui.fragment;

import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.ui.section.SectionState;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.section.ListRetry;
import android.annotation.SuppressLint;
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
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentPlaylistCatalogueBinding;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.PlaylistHorizontalAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.viewmodel.PlaylistCatalogueViewModel;

@UnstableApi
public class PlaylistCatalogueFragment extends Fragment implements ClickCallback {
    private FragmentPlaylistCatalogueBinding bind;
    private MainActivity activity;
    private PlaylistCatalogueViewModel playlistCatalogueViewModel;

    private PlaylistHorizontalAdapter playlistHorizontalAdapter;

    // What the user typed on this screen. The list is the database table, which emits again on
    // every write (the refresh after the screen opens writes it); that must not drop the filter.
    private String searchQuery = "";

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentPlaylistCatalogueBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        playlistCatalogueViewModel = new ViewModelProvider(requireActivity()).get(PlaylistCatalogueViewModel.class);

        Bundle args = getArguments();
        if (args == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        init(args);
        initAppBar();
        initPlaylistCatalogueView();

        return view;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init(Bundle args) {
        if (args.getString(Constants.PLAYLIST_ALL) != null) {
            playlistCatalogueViewModel.setType(Constants.PLAYLIST_ALL);
        } else if (args.getString(Constants.PLAYLIST_DOWNLOADED) != null) {
            playlistCatalogueViewModel.setType(Constants.PLAYLIST_DOWNLOADED);
        }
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

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        playlistCatalogueViewModel.getSortedPlaylistList().observe(getViewLifecycleOwner(), playlists -> {
            if (playlists != null) {
                android.util.Log.d("CitharaLog", "UI Update: Received " + playlists.size() + " items");
                playlistHorizontalAdapter.setItems(playlists);
                playlistHorizontalAdapter.notifyDataSetChanged(); 
                if (!searchQuery.trim().isEmpty()) playlistHorizontalAdapter.getFilter().filter(searchQuery);
                ListPageHeader.showCount(bind.playlistCatalogueCountTextView,
                        ListPageHeader.countText(getResources(), ListPageHeader.Kind.PLAYLISTS, playlists.size()));
            }
        });

        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show,
        // also when the server has no playlists.
        playlistCatalogueViewModel.getState().observe(getViewLifecycleOwner(), state -> {
            ScreenViews.apply(state, bind.playlistCatalogueRecyclerView, bind.playlistCatalogueEmptyLayout,
                    bind.playlistCatalogueMessageTextView, bind.playlistCatalogueNoticeTextView,
                    R.string.playlist_catalogue_empty);
            showNothingSaved();
        });
        playlistCatalogueViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());
        ListRetry.onTap(bind.playlistCatalogueEmptyRetry, R.string.playlist_catalogue_title, playlistCatalogueViewModel.getPull()::pullByTap);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), playlistCatalogueViewModel::onReconnects);
        // After the views' own observers: the bar is silent while the page speaks.
        PullBinding.bind(this, bind.playlistCatalogueSwipeRefresh, playlistCatalogueViewModel.getPull(), false, pageSpeaks);
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = playlistCatalogueViewModel.getState().getValue();
        PullState pull = playlistCatalogueViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.playlistCatalogueEmptyLayout, bind.playlistCatalogueMessageTextView,
                bind.playlistCatalogueEmptyRetry, R.string.playlist_catalogue_empty));
    }

    @SuppressLint("ClickableViewAccessibility")
    private void initPlaylistCatalogueView() {
        bind.playlistCatalogueRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.playlistCatalogueRecyclerView.setHasFixedSize(true);

        playlistHorizontalAdapter = new PlaylistHorizontalAdapter(this);
        bind.playlistCatalogueRecyclerView.setAdapter(playlistHorizontalAdapter);

        bind.playlistCatalogueRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.playlistListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_playlist_popup_menu));
        showSortLabel();

        initSwipeRefresh();
    }

    /** The layout's direct child is not the list (the empty state shares it), so the gesture starts only at the top. */
    private void initSwipeRefresh() {
        RecyclerView list = bind.playlistCatalogueRecyclerView;
        bind.playlistCatalogueSwipeRefresh.setOnChildScrollUpCallback((parent, child) -> list.canScrollVertically(-1));
    }

    /** The order is the one the view model keeps in the preferences. */
    private void showSortLabel() {
        ListPageHeader.showSort(bind.playlistListSortImageView,
                ListPageHeader.playlistSortLabel(Preferences.getHomeSortPlaylists()));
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
                searchQuery = query == null ? "" : query;
                searchView.clearFocus();
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                searchQuery = newText == null ? "" : newText;
                playlistHorizontalAdapter.getFilter().filter(newText);
                return false;
            }
        });

        searchView.setPadding(-32, 0, 0, 0);
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            int id = menuItem.getItemId();
            if (id == R.id.menu_playlist_sort_name) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_NAME);
            } else if (id == R.id.menu_playlist_sort_pinned) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_PINNED);
            } else if (id == R.id.menu_playlist_sort_random) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_RANDOM);
            } else if (id == R.id.menu_playlist_sort_date) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_DATE);
            } else if (id == R.id.menu_playlist_sort_songs) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_SONGS);
            } else if (id == R.id.menu_playlist_sort_last_played) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_LAST_PLAYED);
            } else if (id == R.id.menu_playlist_sort_last_updated) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_LAST_UPDATED);
            } else if (id == R.id.menu_playlist_sort_both) {
                playlistCatalogueViewModel.setSortOrder(Constants.PLAYLIST_ORDER_BY_BOTH);
            }
            showSortLabel();
            return true;
        });
        ChoiceMenu.show(popup, ChoiceMenu.playlistSortItem(Preferences.getHomeSortPlaylists()));
    }

    @Override
    public void onPlaylistClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.playlistPageFragment, bundle);
        hideKeyboard(requireView());
    }

    @Override
    public void onPlaylistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.playlistRowBottomSheetDialog, bundle);
    }
}
