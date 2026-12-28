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
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentArtistListPageBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.adapter.ArtistHorizontalAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.viewmodel.ArtistListPageViewModel;

import java.util.List;

@UnstableApi
public class ArtistListPageFragment extends Fragment implements ClickCallback {
    private FragmentArtistListPageBinding bind;

    private MainActivity activity;
    private ArtistListPageViewModel artistListPageViewModel;

    private ArtistHorizontalAdapter artistHorizontalAdapter;
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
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

        bind = FragmentArtistListPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        artistListPageViewModel = new ViewModelProvider(requireActivity()).get(ArtistListPageViewModel.class);

        Bundle args = getArguments();
        if (args == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        init(args);
        initAppBar();
        initArtistListView();

        return view;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init(Bundle args) {
        // The name of the list when the arguments give no other one.
        bind.toolbar.setTitle(R.string.artist_list_page_title);
        if (args.getString(Constants.ARTIST_STARRED) != null) {
            artistListPageViewModel.title = Constants.ARTIST_STARRED;
            bind.toolbar.setTitle(R.string.artist_list_page_starred);
        } else if (args.getString(Constants.ARTIST_DOWNLOADED) != null) {
            artistListPageViewModel.title = Constants.ARTIST_DOWNLOADED;
            bind.toolbar.setTitle(R.string.artist_list_page_downloaded);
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

    @SuppressLint("ClickableViewAccessibility")
    private void initArtistListView() {
        bind.artistListRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.artistListRecyclerView.setHasFixedSize(true);

        artistHorizontalAdapter = new ArtistHorizontalAdapter(this);
        bind.artistListRecyclerView.setAdapter(artistHorizontalAdapter);
        artistListPageViewModel.getArtistList().observe(getViewLifecycleOwner(), artists -> {
            artistHorizontalAdapter.setItems(artists);
            // A new list keeps the order the user chose.
            if (sortOrder != null) artistHorizontalAdapter.sort(sortOrder);
            showHeader(artists);
        });

        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        artistListPageViewModel.getArtistsSectionState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;

            ScreenViews.apply(state, bind.artistListRecyclerView, bind.artistListEmptyLayout,
                    bind.artistListMessageTextView, bind.artistListNoticeTextView, R.string.section_empty);
            showNothingSaved();
        });
        artistListPageViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());
        ListRetry.onTap(bind.artistListEmptyRetry, R.string.artist_list_page_title, artistListPageViewModel.getPull()::pullByTap);

        // Loads the starred list again once the app leaves offline mode, if the load failed.
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), artistListPageViewModel::onReconnects);

        // Once per view: the page opens the list the arguments describe. After the observers, so a
        // list that is delivered at once is not missed.
        artistListPageViewModel.openList();

        // Pull to refresh: the layout's direct child is not the list (the empty state shares it),
        // so the gesture starts only when the list is at its top.
        bind.artistListSwipeRefresh.setOnChildScrollUpCallback((parent, child) ->
                bind.artistListRecyclerView.canScrollVertically(-1));
        // After the views' own observers: the bar is silent while the page speaks.
        PullBinding.bind(this, bind.artistListSwipeRefresh, artistListPageViewModel.getPull(), false, pageSpeaks);

        bind.artistListRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.artistListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_horizontal_artist_popup_menu));
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = artistListPageViewModel.getArtistsSectionState().getValue();
        PullState pull = artistListPageViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.artistListEmptyLayout, bind.artistListMessageTextView,
                bind.artistListEmptyRetry, R.string.section_empty));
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
                artistHorizontalAdapter.getFilter().filter(newText);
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
            if (menuItem.getItemId() == R.id.menu_horizontal_artist_sort_name) {
                sortOrder = Constants.ARTIST_ORDER_BY_NAME;
            } else if (menuItem.getItemId() == R.id.menu_horizontal_artist_sort_most_recently_starred) {
                sortOrder = Constants.ARTIST_ORDER_BY_MOST_RECENTLY_STARRED;
            } else if (menuItem.getItemId() == R.id.menu_horizontal_artist_sort_least_recently_starred) {
                sortOrder = Constants.ARTIST_ORDER_BY_LEAST_RECENTLY_STARRED;
            } else {
                return false;
            }

            artistHorizontalAdapter.sort(sortOrder);
            ListPageHeader.showSort(bind.artistListSortImageView, ListPageHeader.artistSortLabel(sortOrder));
            return true;
        });

        ChoiceMenu.show(popup, ChoiceMenu.starredArtistSortItem(sortOrder));
    }

    /** The line under the bar: the count (both lists are whole) and the sort button. */
    private void showHeader(@Nullable List<ArtistID3> artists) {
        if (bind == null) return;

        // No count until a list was delivered.
        ListPageHeader.showCount(bind.artistListCountTextView, artists == null ? null
                : ListPageHeader.countText(getResources(), ListPageHeader.Kind.ARTISTS, artists.size()));

        bind.artistListSortImageView.setVisibility(View.VISIBLE);
        ListPageHeader.showSort(bind.artistListSortImageView, ListPageHeader.artistSortLabel(sortOrder));

        ListPageHeader.showRow(bind.artistListControls, bind.artistListCountTextView, bind.artistListSortImageView);
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistPageFragment, bundle);
    }

    @Override
    public void onArtistLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.artistBottomSheetDialog, bundle);
    }
}