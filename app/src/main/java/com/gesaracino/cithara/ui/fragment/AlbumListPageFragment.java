package com.gesaracino.cithara.ui.fragment;

import com.gesaracino.cithara.viewmodel.PullState;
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
import androidx.appcompat.widget.SearchView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.fragment.app.Fragment;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentAlbumListPageBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.AlbumHorizontalAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.viewmodel.AlbumListPageViewModel;

import java.util.List;

@OptIn(markerClass = UnstableApi.class)
public class AlbumListPageFragment extends Fragment implements ClickCallback {
    private FragmentAlbumListPageBinding bind;

    private MainActivity activity;
    private AlbumListPageViewModel albumListPageViewModel;
    private AlbumHorizontalAdapter albumHorizontalAdapter;
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    // null until the user picks one (starred albums only): the list is in the server's order.
    private String sortOrder = null;
    // True while the page shows the albums saved on the phone and not the list itself: it counts none.
    private boolean savedOnlyShown;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentAlbumListPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        albumListPageViewModel = new ViewModelProvider(this).get(AlbumListPageViewModel.class);

        Bundle args = getArguments();
        if (args == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        init(args);
        initAppBar();
        initAlbumListView();

        return view;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void init(Bundle args) {
        // The name of the list when the arguments give no other one.
        bind.toolbar.setTitle(R.string.album_list_page_title);
        if (args.getString(Constants.ALBUM_RECENTLY_PLAYED) != null) {
            albumListPageViewModel.title = Constants.ALBUM_RECENTLY_PLAYED;
            bind.toolbar.setTitle(R.string.album_list_page_recently_played);
        } else if (args.getString(Constants.ALBUM_MOST_PLAYED) != null) {
            albumListPageViewModel.title = Constants.ALBUM_MOST_PLAYED;
            bind.toolbar.setTitle(R.string.album_list_page_most_played);
        } else if (args.getString(Constants.ALBUM_RECENTLY_ADDED) != null) {
            albumListPageViewModel.title = Constants.ALBUM_RECENTLY_ADDED;
            bind.toolbar.setTitle(R.string.album_list_page_recently_added);
        } else if (args.getString(Constants.ALBUM_STARRED) != null) {
            albumListPageViewModel.title = Constants.ALBUM_STARRED;
            bind.toolbar.setTitle(R.string.album_list_page_starred);
        } else if (args.getString(Constants.ALBUM_NEW_RELEASES) != null) {
            albumListPageViewModel.title = Constants.ALBUM_NEW_RELEASES;
            bind.toolbar.setTitle(R.string.album_list_page_new_releases);
        } else if (args.getString(Constants.ALBUM_DOWNLOADED) != null) {
            albumListPageViewModel.title = Constants.ALBUM_DOWNLOADED;
            bind.toolbar.setTitle(R.string.album_list_page_downloaded);
        } else if (args.getParcelable(Constants.ARTIST_OBJECT) != null) {
            albumListPageViewModel.artist = args.getParcelable(Constants.ARTIST_OBJECT);
            albumListPageViewModel.title = Constants.ALBUM_FROM_ARTIST;
            bind.toolbar.setTitle(albumListPageViewModel.artist.getName());
        } else if (args.getParcelableArrayList(Constants.ALBUMS_OBJECT) != null) {
            albumListPageViewModel.albums = args.getParcelableArrayList(Constants.ALBUMS_OBJECT);
            albumListPageViewModel.title = args.getString(Constants.ALBUM_LIST_TITLE, "");
            bind.toolbar.setTitle(albumListPageViewModel.title);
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
    private void initAlbumListView() {
        bind.albumListRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.albumListRecyclerView.setHasFixedSize(true);

        albumHorizontalAdapter = new AlbumHorizontalAdapter(this);
        // Defer scroll position restoration until the async album list has loaded; otherwise
        // RecyclerView restores against the empty adapter and drops the position (scrolls to top
        // on back). Matches ArtistCatalogueFragment, which is why Artists already behaves.
        albumHorizontalAdapter.setStateRestorationPolicy(RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY);

        bind.albumListRecyclerView.setAdapter(albumHorizontalAdapter);
        // A new list keeps the order the user chose: the adapter applies it to every list it is given.
        if (sortOrder != null) albumHorizontalAdapter.sort(sortOrder);
        albumListPageViewModel.getAlbumList().observe(getViewLifecycleOwner(), albums -> {
            albumHorizontalAdapter.setItems(albums);
            showHeader(albums);
        });

        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        albumListPageViewModel.getAlbumsSectionState().observe(getViewLifecycleOwner(), state -> {
            if (bind == null || state == null) return;

            ScreenViews.apply(state, bind.albumListRecyclerView, bind.albumListEmptyLayout,
                    bind.albumListMessageTextView, bind.albumListNoticeTextView, R.string.section_empty,
                    false, R.string.section_saved_only_albums);
            boolean savedOnly = state == SectionState.DATA_SAVED_ONLY;
            if (savedOnly != savedOnlyShown) {
                savedOnlyShown = savedOnly;
                showHeader(albumListPageViewModel.getAlbumList().getValue());
            }
            showNothingSaved();
        });
        albumListPageViewModel.getPull().getState().observe(getViewLifecycleOwner(), pull -> showNothingSaved());
        ListRetry.onTap(bind.albumListEmptyRetry, R.string.album_list_page_title, albumListPageViewModel.getPull()::pullByTap);

        // Loads the list again once the app leaves offline mode, if the load failed.
        com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData().observe(getViewLifecycleOwner(), server ->
                albumListPageViewModel.onServerChanges(com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().getCounts().getValue()));
        com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().countsLiveData().observe(getViewLifecycleOwner(), albumListPageViewModel::onServerChanges);
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), albumListPageViewModel::onReconnects);

        // Once per view: the page loads the list the arguments describe. After the observers, so a
        // list that is delivered at once is not missed.
        albumListPageViewModel.openList();

        bind.albumListRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });

        bind.albumListSortImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.sort_horizontal_album_popup_menu));

        // Pull to refresh: the layout's direct child is not the list (the empty state shares it),
        // so the gesture starts only when the list is at its top.
        bind.albumListSwipeRefresh.setOnChildScrollUpCallback((parent, child) ->
                bind.albumListRecyclerView.canScrollVertically(-1));
        // After the views' own observers: the bar is silent while the page speaks.
        PullBinding.bind(this, bind.albumListSwipeRefresh, albumListPageViewModel.getPull(), false, pageSpeaks);
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved() {
        SectionState state = albumListPageViewModel.getAlbumsSectionState().getValue();
        PullState pull = albumListPageViewModel.getPull().getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.albumListEmptyLayout, bind.albumListMessageTextView,
                bind.albumListEmptyRetry, R.string.section_empty));
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        inflater.inflate(R.menu.artist_list_menu, menu);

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
                albumHorizontalAdapter.getFilter().filter(newText);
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
            if (menuItem.getItemId() == R.id.menu_horizontal_album_sort_name) {
                sortOrder = Constants.ALBUM_ORDER_BY_NAME;
            } else if (menuItem.getItemId() == R.id.menu_horizontal_album_sort_most_recently_starred) {
                sortOrder = Constants.ALBUM_ORDER_BY_MOST_RECENTLY_STARRED;
            } else if (menuItem.getItemId() == R.id.menu_horizontal_album_sort_least_recently_starred) {
                sortOrder = Constants.ALBUM_ORDER_BY_LEAST_RECENTLY_STARRED;
            } else {
                return false;
            }

            albumHorizontalAdapter.sort(sortOrder);
            ListPageHeader.showSort(bind.albumListSortImageView, ListPageHeader.albumSortLabel(sortOrder));
            return true;
        });

        ChoiceMenu.show(popup, ChoiceMenu.starredAlbumSortItem(sortOrder));
    }

    /**
     * The line under the bar. The count is there only when the page holds the whole list: the
     * lists the server was asked for at most {@code maxNumber} of get none when they are full, and
     * none while only the saved snapshot of Home's lists (20 albums) is shown; the new releases are
     * the first 20 of a year. Only the starred albums can be sorted.
     */
    private void showHeader(@Nullable List<AlbumID3> albums) {
        if (bind == null) return;

        String title = albumListPageViewModel.title;
        int size = albums == null ? 0 : albums.size();
        boolean whole;
        switch (title == null ? "" : title) {
            case Constants.ALBUM_RECENTLY_PLAYED:
            case Constants.ALBUM_MOST_PLAYED:
            case Constants.ALBUM_RECENTLY_ADDED:
                whole = albumListPageViewModel.hasServerAnswer() && ListPageHeader.isWholeList(size, albumListPageViewModel.maxNumber);
                break;
            case Constants.ALBUM_NEW_RELEASES:
                whole = false;
                break;
            default:
                whole = true;
        }
        // The saved albums are a part of the list, never the list: no count.
        if (savedOnlyShown) whole = false;
        ListPageHeader.showCount(bind.albumListCountTextView,
                whole ? ListPageHeader.countText(getResources(), ListPageHeader.Kind.ALBUMS, size) : null);

        boolean sortable = Constants.ALBUM_STARRED.equals(title);
        bind.albumListSortImageView.setVisibility(sortable ? View.VISIBLE : View.GONE);
        if (sortable) ListPageHeader.showSort(bind.albumListSortImageView, ListPageHeader.albumSortLabel(sortOrder));

        ListPageHeader.showRow(bind.albumListControls, bind.albumListCountTextView, bind.albumListSortImageView);
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumPageFragment, bundle);
    }

    @Override
    public void onAlbumLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.albumBottomSheetDialog, bundle);
    }
}