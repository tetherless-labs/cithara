package com.gesaracino.cithara.ui.fragment;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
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

import androidx.lifecycle.MutableLiveData;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.fragment.app.Fragment;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentAlbumCatalogueBinding;
import com.gesaracino.cithara.helper.recyclerview.GridItemDecoration;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.AlbumCatalogueAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.TileSizeManager;
import com.gesaracino.cithara.viewmodel.AlbumCatalogueViewModel;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.library.album.AlbumCatalogueUiState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@OptIn(markerClass = UnstableApi.class)
public class AlbumCatalogueFragment extends Fragment implements ClickCallback {
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    private static final String TAG = "AlbumCatalogueFragment";

    private FragmentAlbumCatalogueBinding bind;
    private MainActivity activity;
    private AlbumCatalogueViewModel albumCatalogueViewModel;
    private int spanCount = 2;
    private int tileSpacing = 20;
    private AlbumCatalogueAdapter albumAdapter;
    private String currentSortOrder;
    private List<com.gesaracino.cithara.subsonic.models.AlbumID3> originalAlbums;
    private String searchQuery = "";

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
        currentSortOrder = Preferences.getAlbumSortOrder();

        initData();
    }

    @Override
    public void onResume() {
        super.onResume();
        String latestSort = Preferences.getAlbumSortOrder();
        
        if (!latestSort.equals(currentSortOrder)) {
            currentSortOrder = latestSort;
        }
        // Re-apply sort when returning to fragment
        if (originalAlbums != null && currentSortOrder != null) {
            applySortToAlbums(currentSortOrder);
        } else {
            Log.d(TAG, "onResume - Cannot re-sort, missing data");
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        albumCatalogueViewModel.stopLoading();
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentAlbumCatalogueBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());

        TileSizeManager.getInstance().calculateTileSize( requireContext() );
        spanCount = TileSizeManager.getInstance().getTileSpanCount( requireContext() );
        tileSpacing = TileSizeManager.getInstance().getTileSpacing( requireContext() );

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        initAppBar();
        initAlbumCatalogueView();
        initProgressLoader();
        initCatalogueState();
        initSwipeRefresh();
        observeCatalogueEvents();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void initData() {
        albumCatalogueViewModel = new ViewModelProvider(requireActivity()).get(AlbumCatalogueViewModel.class);
        if (!albumCatalogueViewModel.onMusicFolderChanged(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId())) {
            albumCatalogueViewModel.loadAlbums();
        }
    }

    private void observeCatalogueEvents() {
        com.gesaracino.cithara.core.network.NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), albumCatalogueViewModel::onReconnects);
        new ViewModelProvider(requireActivity()).get(com.gesaracino.cithara.viewmodel.MainViewModel.class)
                .getActiveMusicFolderId().observe(getViewLifecycleOwner(), ignored ->
                        albumCatalogueViewModel.onMusicFolderChanged(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId()));
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                albumCatalogueViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), albumCatalogueViewModel::onServerChanges);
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

    @SuppressLint("ClickableViewAccessibility")
    private void initAlbumCatalogueView() {
        bind.albumCatalogueRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), spanCount));
        bind.albumCatalogueRecyclerView.addItemDecoration(new GridItemDecoration(spanCount, tileSpacing, false));
        bind.albumCatalogueRecyclerView.setHasFixedSize(true);

        searchQuery = "";
        albumAdapter = new AlbumCatalogueAdapter(this, true);
        albumAdapter.setStateRestorationPolicy(RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY);
        bind.albumCatalogueRecyclerView.setAdapter(albumAdapter);
        albumCatalogueViewModel.getAlbumList().observe(getViewLifecycleOwner(), albums -> {
            originalAlbums = albums;
            currentSortOrder = Preferences.getAlbumSortOrder();
            applySortToAlbums(currentSortOrder);
            updateSortIndicator();
            ListPageHeader.showCount(bind.albumCatalogueCountTextView,
                    ListPageHeader.countText(getResources(), ListPageHeader.Kind.ALBUMS, albums.size()));
            // The sort button follows the list, not the loading state.
            bind.albumListSortImageView.setEnabled(!albums.isEmpty());
        });

        bind.albumCatalogueRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.albumListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_album_popup_menu));
        updateSortIndicator();
    }

    private void applySortToAlbums(String sortOrder) {
        if (originalAlbums == null) {
            return;
        }
        // Random is the view model's kept order (not a new shuffle per update or resume).
        albumAdapter.setItemsWithoutFilter(Constants.ALBUM_ORDER_BY_RANDOM.equals(sortOrder)
                ? albumCatalogueViewModel.randomOrder(originalAlbums)
                : originalAlbums);
        if (sortOrder != null) {
            albumAdapter.sort(sortOrder);
        }
        // setItemsWithoutFilter drops the active search filter; a new list (background
        // revalidation, onResume) must not clear what the user typed. The filter works on the
        // unsorted full list, so the sort is applied again once it has published its result.
        if (!searchQuery.isEmpty()) {
            albumAdapter.getFilter().filter(searchQuery, count -> {
                if (sortOrder != null) {
                    albumAdapter.sort(sortOrder);
                }
            });
        }
    }

    private void initProgressLoader() {
        albumCatalogueViewModel.getLoadingStatus().observe(getViewLifecycleOwner(), isLoading ->
                bind.albumListProgressLoader.setVisibility(isLoading ? View.VISIBLE : View.GONE));
    }

    private void initCatalogueState() {
        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        albumCatalogueViewModel.getState().observe(getViewLifecycleOwner(), state -> {
            ScreenViews.apply(state, bind.albumCatalogueRecyclerView, bind.albumCatalogueEmptyLayout,
                    bind.albumCatalogueEmptyTextView, bind.albumCatalogueNoticeTextView, R.string.section_empty,
                    true); // the catalogue has its own progress view
            showNothingSaved();
        });
        // With nothing saved the empty state also says what happened and offers Retry.
        albumCatalogueViewModel.getUiState().observe(getViewLifecycleOwner(), state -> showNothingSaved());
        albumCatalogueViewModel.getPull().getState().observe(getViewLifecycleOwner(), state -> showNothingSaved());
        ListRetry.onTap(bind.albumCatalogueEmptyRetry, R.string.album_catalogue_title, albumCatalogueViewModel.getPull()::pullByTap);
    }

    private void showNothingSaved() {
        SectionState state = albumCatalogueViewModel.getState().getValue();
        AlbumCatalogueUiState albums = albumCatalogueViewModel.getUiState().getValue();
        PullState pull = albumCatalogueViewModel.getPull().getState().getValue();
        if (bind == null || state == null || albums == null || pull == null) return;
        pageSpeaks.setValue(AlbumCatalogueViews.apply(bind, state, albums, pull));
    }

    private void initSwipeRefresh() {
        // The spinner is also the loading sign of this screen, so the view model gives it.
        PullBinding.bind(this, bind.albumCatalogueSwipeRefresh, albumCatalogueViewModel.getPull(), false, pageSpeaks,
                albumCatalogueViewModel.getPull()::pull, albumCatalogueViewModel.getSwipeRefreshing());
    }

    private void updateSortIndicator() {
        if (bind == null) return;

        ListPageHeader.showSort(bind.albumListSortImageView, ListPageHeader.albumSortLabel(currentSortOrder));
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
                searchQuery = newText == null ? "" : newText;
                albumAdapter.getFilter().filter(newText);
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
            String newSortOrder = null;
            
            if (menuItem.getItemId() == R.id.menu_album_sort_name) {
                newSortOrder = Constants.ALBUM_ORDER_BY_NAME;
            } else if (menuItem.getItemId() == R.id.menu_album_sort_artist) {
                newSortOrder = Constants.ALBUM_ORDER_BY_ARTIST;
            } else if (menuItem.getItemId() == R.id.menu_album_sort_year) {
                newSortOrder = Constants.ALBUM_ORDER_BY_YEAR;
            } else if (menuItem.getItemId() == R.id.menu_album_sort_random) {
                newSortOrder = Constants.ALBUM_ORDER_BY_RANDOM;
            } else if (menuItem.getItemId() == R.id.menu_album_sort_recently_added) {
                newSortOrder = Constants.ALBUM_ORDER_BY_RECENTLY_ADDED;
            } else if (menuItem.getItemId() == R.id.menu_album_sort_recently_played) {
                newSortOrder = Constants.ALBUM_ORDER_BY_RECENTLY_PLAYED;
            } else if (menuItem.getItemId() == R.id.menu_album_sort_most_played) {
                newSortOrder = Constants.ALBUM_ORDER_BY_MOST_PLAYED;
            }

            if (newSortOrder != null) {
                currentSortOrder = newSortOrder;
                // Picking Random is the one thing that changes the random order.
                if (Constants.ALBUM_ORDER_BY_RANDOM.equals(newSortOrder)) albumCatalogueViewModel.reshuffle();
                Preferences.setAlbumSortOrder(newSortOrder);
                applySortToAlbums(newSortOrder);
                updateSortIndicator();
                return true;
            }

            return false;
        });

        ChoiceMenu.show(popup, ChoiceMenu.albumSortItem(currentSortOrder));
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumPageFragment, bundle);
        hideKeyboard(requireView());
    }

    @Override
    public void onAlbumLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumBottomSheetDialog, bundle);
    }
}