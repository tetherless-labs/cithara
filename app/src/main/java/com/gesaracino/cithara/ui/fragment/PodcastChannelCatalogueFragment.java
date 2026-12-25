package com.gesaracino.cithara.ui.fragment;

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
import android.widget.SearchView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentPodcastChannelCatalogueBinding;
import com.gesaracino.cithara.helper.recyclerview.GridItemDecoration;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.PodcastChannelCatalogueAdapter;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import com.gesaracino.cithara.ui.section.ListPageHeader;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.viewmodel.PodcastChannelCatalogueViewModel;

@OptIn(markerClass = UnstableApi.class)
public class PodcastChannelCatalogueFragment extends Fragment implements ClickCallback {
    private static final String TAG = "PodcastChannelCatalogue";

    private FragmentPodcastChannelCatalogueBinding bind;
    private MainActivity activity;
    private PodcastChannelCatalogueViewModel podcastChannelCatalogueViewModel;

    private PodcastChannelCatalogueAdapter podcastChannelCatalogueAdapter;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentPodcastChannelCatalogueBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        podcastChannelCatalogueViewModel = new ViewModelProvider(requireActivity()).get(PodcastChannelCatalogueViewModel.class);

        initAppBar();
        initPodcastChannelCatalogueView();

        return view;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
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
    private void initPodcastChannelCatalogueView() {
        bind.podcastChannelCatalogueRecyclerView.setLayoutManager(new GridLayoutManager(requireContext(), 2));
        bind.podcastChannelCatalogueRecyclerView.addItemDecoration(new GridItemDecoration(2, 20, false));
        bind.podcastChannelCatalogueRecyclerView.setHasFixedSize(true);

        podcastChannelCatalogueAdapter = new PodcastChannelCatalogueAdapter(this);
        podcastChannelCatalogueAdapter.setStateRestorationPolicy(RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY);
        bind.podcastChannelCatalogueRecyclerView.setAdapter(podcastChannelCatalogueAdapter);
        podcastChannelCatalogueViewModel.getPodcastChannels().observe(getViewLifecycleOwner(), albums -> {
            if (albums != null) {
                podcastChannelCatalogueAdapter.setItems(albums);
                // The whole list is here: the count is the number of channels.
                ListPageHeader.showCount(bind.podcastChannelCatalogueCountTextView,
                        ListPageHeader.countText(getResources(), ListPageHeader.Kind.PODCASTS, albums.size()));
                ListPageHeader.showRow(bind.podcastChannelCatalogueControls, bind.podcastChannelCatalogueCountTextView);
            }
        });

        // The grid, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        podcastChannelCatalogueViewModel.getState().observe(getViewLifecycleOwner(), state -> showState());
        podcastChannelCatalogueViewModel.getAnsweredWithoutList().observe(getViewLifecycleOwner(), noList -> showState());
        ListRetry.onTap(bind.podcastChannelCatalogueRetryButton, R.string.podcast_channel_catalogue_title,
                podcastChannelCatalogueViewModel::retry);

        // Asks again for the channels when the app leaves offline mode after the request failed.
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), podcastChannelCatalogueViewModel::onReconnects);
        // A queued addition or removal shows at once, laid over whatever the server last answered.
        com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.pending().observe(getViewLifecycleOwner(), podcastChannelCatalogueViewModel::setPendingChanges);
        podcastChannelCatalogueViewModel.load();

        bind.podcastChannelCatalogueRecyclerView.setOnTouchListener((v, event) -> {
            hideKeyboard(v);
            return false;
        });
    }

    private void showState() {
        SectionState state = podcastChannelCatalogueViewModel.getState().getValue();
        if (bind == null || state == null) return;

        ScreenViews.apply(state, bind.podcastChannelCatalogueRecyclerView, bind.podcastChannelCatalogueEmptyLayout,
                bind.podcastChannelCatalogueMessageTextView, bind.podcastChannelCatalogueNoticeTextView,
                R.string.podcast_info_empty_title);
        ListRetry.apply(state, bind.podcastChannelCatalogueMessageTextView, bind.podcastChannelCatalogueRetryButton,
                Boolean.TRUE.equals(podcastChannelCatalogueViewModel.getAnsweredWithoutList().getValue()),
                R.string.podcast_list_missing);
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
                podcastChannelCatalogueAdapter.getFilter().filter(newText);
                return false;
            }
        });

        searchView.setPadding(-32, 0, 0, 0);
    }

    private void hideKeyboard(View view) {
        InputMethodManager imm = (InputMethodManager) requireActivity().getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
    }

    @Override
    public void onPodcastChannelClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.podcastChannelPageFragment, bundle);
        hideKeyboard(requireView());
    }

    @Override
    public void onPodcastChannelLongClick(Bundle bundle) {
        // Navigation.findNavController(requireView()).navigate(R.id.albumBottomSheetDialog, bundle);
    }
}