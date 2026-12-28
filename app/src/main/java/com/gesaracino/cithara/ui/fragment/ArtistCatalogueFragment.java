package com.gesaracino.cithara.ui.fragment;

import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.ui.section.SectionState;
import androidx.lifecycle.MutableLiveData;
import com.gesaracino.cithara.ui.section.ListRetry;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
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
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import android.util.Log;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentArtistCatalogueBinding;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.helper.recyclerview.GridItemDecoration;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.ArtistCatalogueAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.TileSizeManager;
import com.gesaracino.cithara.viewmodel.ArtistCatalogueViewModel;
import com.gesaracino.cithara.subsonic.models.ArtistID3;

import java.util.ArrayList;
import java.util.List;

@UnstableApi
public class ArtistCatalogueFragment extends Fragment implements ClickCallback {
    private static final String TAG = "ArtistCatalogueFragment";

    private FragmentArtistCatalogueBinding bind;
    private MainActivity activity;
    private ArtistCatalogueViewModel artistCatalogueViewModel;

    private ArtistCatalogueAdapter artistAdapter;
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private int spanCount = 2;
    private int tileSpacing = 20;

    // What the user chose on this screen. A new emission of the list (a reload after a failed load)
    // must not drop the filter or the sort.
    private String searchQuery = "";
    private String sortOrder = Preferences.getArtistSortOrder();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);

        initData();
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentArtistCatalogueBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());

        TileSizeManager.getInstance().calculateTileSize( requireContext() );
        spanCount = TileSizeManager.getInstance().getTileSpanCount( requireContext() );
        tileSpacing = TileSizeManager.getInstance().getTileSpacing( requireContext() );

        initAppBar();

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        // The view lifecycle exists only from here on: every observer is bound to this view.
        initArtistCatalogueView();
        observeCatalogueEvents();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void initData() {
        artistCatalogueViewModel = new ViewModelProvider(requireActivity()).get(ArtistCatalogueViewModel.class);
        if (!artistCatalogueViewModel.onMusicFolderChanged(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId())) {
            artistCatalogueViewModel.loadArtists();
        }
    }

    private void observeCatalogueEvents() {
        new ViewModelProvider(requireActivity()).get(com.gesaracino.cithara.viewmodel.MainViewModel.class)
                .getActiveMusicFolderId().observe(getViewLifecycleOwner(), ignored ->
                        artistCatalogueViewModel.onMusicFolderChanged(com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId()));
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                artistCatalogueViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), artistCatalogueViewModel::onServerChanges);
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
    private void initArtistCatalogueView() {
        bind.artistCatalogueRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), spanCount));
        bind.artistCatalogueRecyclerView.addItemDecoration(new GridItemDecoration(spanCount, tileSpacing, false));
        bind.artistCatalogueRecyclerView.setHasFixedSize(true);

        artistAdapter = new ArtistCatalogueAdapter(this);
        artistAdapter.setStateRestorationPolicy(RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY);
        bind.artistCatalogueRecyclerView.setAdapter(artistAdapter);
        artistCatalogueViewModel.getArtistList().observe(getViewLifecycleOwner(), artistList -> {
            artistAdapter.setItems(orderedForRandom(artistList));
            artistAdapter.sort(sortOrder);
            if (!searchQuery.trim().isEmpty()) filterArtists(searchQuery);
            ListPageHeader.showCount(bind.artistCatalogueCountTextView,
                    ListPageHeader.countText(getResources(), ListPageHeader.Kind.ARTISTS, artistList.size()));
            // The sort button follows the list, not the loading state.
            bind.artistListSortImageView.setEnabled(!artistList.isEmpty());
        });

        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        artistCatalogueViewModel.getState().observe(getViewLifecycleOwner(), state -> {
            ScreenViews.apply(state, bind.artistCatalogueRecyclerView, bind.artistCatalogueEmptyLayout,
                    bind.artistCatalogueEmptyTextView, bind.artistCatalogueNoticeTextView, R.string.section_empty);
            showNothingSaved();
        });
        artistCatalogueViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());
        ListRetry.onTap(bind.artistCatalogueEmptyRetry, R.string.artist_catalogue_title, artistCatalogueViewModel.getPull()::pullByTap);
        // Refreshes once when the app leaves offline mode after a load that failed.
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), artistCatalogueViewModel::onReconnects);

        // After the views' own observers: the bar is silent while the page speaks. The spinner is also the loading
        // sign of this screen, so the view model gives it.
        PullBinding.bind(this, bind.artistCatalogueSwipeRefresh, artistCatalogueViewModel.getPull(), false, pageSpeaks,
                artistCatalogueViewModel.getPull()::pull, artistCatalogueViewModel.getSwipeRefreshing());

        bind.artistCatalogueRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.artistListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_artist_popup_menu));
        showSortLabel();
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = artistCatalogueViewModel.getState().getValue();
        PullState pull = artistCatalogueViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.artistCatalogueEmptyLayout, bind.artistCatalogueEmptyTextView,
                bind.artistCatalogueEmptyRetry, R.string.section_empty));
    }

    private void showSortLabel() {
        ListPageHeader.showSort(bind.artistListSortImageView, ListPageHeader.artistSortLabel(sortOrder));
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        inflater.inflate(R.menu.toolbar_menu, menu);

        MenuItem searchItem = menu.findItem(R.id.action_search);

        SearchView searchView = (SearchView) searchItem.getActionView();
        searchView.setImeOptions(EditorInfo.IME_ACTION_DONE);

        searchView.setQueryHint(getString(R.string.filter_artist));
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                // this toast may be overkill...
                Toast.makeText(requireContext(), getString(R.string.artist_catalogue_search_toast, query), Toast.LENGTH_SHORT).show();
                searchQuery = query == null ? "" : query;
                filterArtists(query);
                return true;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                searchQuery = newText == null ? "" : newText;
                filterArtists(newText);
                return true;
            }
        });

        searchView.setPadding(-32, 0, 0, 0);
    }

    /** The view model's kept random order when Random is the sort; otherwise the list as it is. */
    private List<ArtistID3> orderedForRandom(List<ArtistID3> artists) {
        return Constants.ARTIST_ORDER_BY_RANDOM.equals(sortOrder) ? artistCatalogueViewModel.randomOrder(artists) : artists;
    }

    private void filterArtists(String query) {
        List<ArtistID3> allArtists = artistCatalogueViewModel.getArtistList().getValue();
        if (allArtists != null) allArtists = orderedForRandom(allArtists);

        if (allArtists == null || allArtists.isEmpty()) {
            return;
        }
        
        if (query == null || query.trim().isEmpty()) {
            artistAdapter.setItems(allArtists);
        } else {
            String searchQuery = query.toLowerCase().trim();
            List<ArtistID3> filteredArtists = new ArrayList<>();
            
            for (ArtistID3 artist : allArtists) {
                if (artist.getName() != null && 
                    artist.getName().toLowerCase().contains(searchQuery)) {
                    filteredArtists.add(artist);
                }
            }
            artistAdapter.setItems(filteredArtists);
        }
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_artist_sort_name) {
                sortOrder = Constants.ARTIST_ORDER_BY_NAME;
                artistAdapter.sort(sortOrder);
                showSortLabel();
                return true;
            } else if (menuItem.getItemId() == R.id.menu_artist_sort_random) {
                sortOrder = Constants.ARTIST_ORDER_BY_RANDOM;
                // Picking Random is the one thing that changes the random order.
                artistCatalogueViewModel.reshuffle();
                List<ArtistID3> all = artistCatalogueViewModel.getArtistList().getValue();
                if (all != null) artistAdapter.setItems(artistCatalogueViewModel.randomOrder(all));
                if (!searchQuery.trim().isEmpty()) filterArtists(searchQuery);
                showSortLabel();
                return true;
            } else if (menuItem.getItemId() == R.id.menu_artist_sort_album_count) {
                sortOrder = Constants.ARTIST_ORDER_BY_ALBUM_COUNT;
                artistAdapter.sort(sortOrder);
                showSortLabel();
                return true;
            }

            return false;
        });

        ChoiceMenu.show(popup, ChoiceMenu.artistSortItem(sortOrder));
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistPageFragment, bundle);
        hideKeyboard(requireView());
    }

    @Override
    public void onArtistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistBottomSheetDialog, bundle);
    }
}