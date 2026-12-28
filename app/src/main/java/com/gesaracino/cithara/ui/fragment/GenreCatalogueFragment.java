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
import com.gesaracino.cithara.databinding.FragmentGenreCatalogueBinding;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.helper.recyclerview.GridItemDecoration;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.GenreCatalogueAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.TileSizeManager;
import com.gesaracino.cithara.viewmodel.GenreCatalogueViewModel;

@OptIn(markerClass = UnstableApi.class)
public class GenreCatalogueFragment extends Fragment implements ClickCallback {
    private FragmentGenreCatalogueBinding bind;
    private MainActivity activity;
    private GenreCatalogueViewModel genreCatalogueViewModel;

    private GenreCatalogueAdapter genreCatalogueAdapter;
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private int spanCount = 2;
    private int tileSpacing = 20;

    // What the user typed on this screen. A new emission of the list (a reload after a failed load)
    // must not drop the filter.
    private String searchQuery = "";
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

        bind = FragmentGenreCatalogueBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        genreCatalogueViewModel = new ViewModelProvider(requireActivity()).get(GenreCatalogueViewModel.class);

        TileSizeManager.getInstance().calculateGenreSize( requireContext() );
        spanCount = TileSizeManager.getInstance().getGenreSpanCount( requireContext() );
        tileSpacing = TileSizeManager.getInstance().getGenreSpacing( requireContext() );

        init();
        initAppBar();
        initGenreCatalogueView();

        return view;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init() {
        bind.filterGenresTextViewClickable.setOnClickListener(v -> activity.navController.navigate(R.id.action_genreCatalogueFragment_to_filterFragment));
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
    private void initGenreCatalogueView() {
        bind.genreCatalogueRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), spanCount));
        bind.genreCatalogueRecyclerView.addItemDecoration(new GridItemDecoration(spanCount, tileSpacing, false));
        bind.genreCatalogueRecyclerView.setHasFixedSize(true);

        genreCatalogueAdapter = new GenreCatalogueAdapter(this);
        genreCatalogueAdapter.setStateRestorationPolicy(RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY);
        bind.genreCatalogueRecyclerView.setAdapter(genreCatalogueAdapter);

        genreCatalogueViewModel.getGenreList().observe(getViewLifecycleOwner(), genres -> {
            genreCatalogueAdapter.setItems(Constants.GENRE_ORDER_BY_RANDOM.equals(sortOrder)
                    ? genreCatalogueViewModel.randomOrder(genres) : genres);
            // A reload keeps the order the user chose.
            if (sortOrder != null) genreCatalogueAdapter.sort(sortOrder);
            if (!searchQuery.trim().isEmpty()) genreCatalogueAdapter.getFilter().filter(searchQuery);
            ListPageHeader.showCount(bind.genreCatalogueCountTextView,
                    ListPageHeader.countText(getResources(), ListPageHeader.Kind.GENRES, genres.size()));
        });

        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        genreCatalogueViewModel.getState().observe(getViewLifecycleOwner(), state -> {
            ScreenViews.apply(state, bind.genreCatalogueRecyclerView, bind.genreCatalogueEmptyLayout,
                    bind.genreCatalogueMessageTextView, bind.genreCatalogueNoticeTextView, R.string.section_empty);
            showNothingSaved();
        });
        genreCatalogueViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());
        ListRetry.onTap(bind.genreCatalogueEmptyRetry, R.string.genre_catalogue_title, genreCatalogueViewModel.getPull()::pullByTap);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), genreCatalogueViewModel::onReconnects);

        initSwipeRefresh();

        bind.genreCatalogueRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.genreListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_genre_popup_menu));
        showSortLabel();
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = genreCatalogueViewModel.getState().getValue();
        PullState pull = genreCatalogueViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.genreCatalogueEmptyLayout, bind.genreCatalogueMessageTextView,
                bind.genreCatalogueEmptyRetry, R.string.section_empty));
    }

    /**
     * Pull to refresh. The layout's direct child is not the list (the empty state shares it), so
     * the gesture starts only when the grid is at its top.
     */
    private void initSwipeRefresh() {
        RecyclerView grid = bind.genreCatalogueRecyclerView;
        bind.genreCatalogueSwipeRefresh.setOnChildScrollUpCallback((parent, child) -> grid.canScrollVertically(-1));
        PullBinding.bind(this, bind.genreCatalogueSwipeRefresh, genreCatalogueViewModel.getPull(), false, pageSpeaks);
    }

    /** "Sort" until the user picks an order: the server's order is not one of the choices. */
    private void showSortLabel() {
        ListPageHeader.showSort(bind.genreListSortImageView, ListPageHeader.genreSortLabel(sortOrder));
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
                genreCatalogueAdapter.getFilter().filter(query);
                searchView.clearFocus();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                searchQuery = newText == null ? "" : newText;
                genreCatalogueAdapter.getFilter().filter(newText);
                return true;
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
            if (menuItem.getItemId() == R.id.menu_genre_sort_name) {
                sortOrder = Constants.GENRE_ORDER_BY_NAME;
                genreCatalogueAdapter.sort(sortOrder);
                showSortLabel();
                return true;
            } else if (menuItem.getItemId() == R.id.menu_genre_sort_random) {
                sortOrder = Constants.GENRE_ORDER_BY_RANDOM;
                // Picking Random is the one thing that changes the random order.
                genreCatalogueViewModel.reshuffle();
                java.util.List<com.gesaracino.cithara.subsonic.models.Genre> all =genreCatalogueViewModel.getGenreList().getValue();
                if (all != null) genreCatalogueAdapter.setItems(genreCatalogueViewModel.randomOrder(all));
                if (!searchQuery.trim().isEmpty()) genreCatalogueAdapter.getFilter().filter(searchQuery);
                showSortLabel();
                return true;
            }

            return false;
        });

        ChoiceMenu.show(popup, ChoiceMenu.genreSortItem(sortOrder));
    }

    @Override
    public void onGenreClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songListPageFragment, bundle);
        hideKeyboard(requireView());
    }
}
