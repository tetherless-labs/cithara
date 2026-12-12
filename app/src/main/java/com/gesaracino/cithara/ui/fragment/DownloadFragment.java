package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentDownloadBinding;
import com.gesaracino.cithara.databinding.ItemDownloadWaitingBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.model.DownloadStack;
import com.gesaracino.cithara.navigation.NavigationController;
import com.gesaracino.cithara.navigation.TabReselect;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.adapter.DownloadHorizontalAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadStorage;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.DownloadViewModel;
import com.gesaracino.cithara.viewmodel.DownloadWaitingGroup;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

@UnstableApi
public class DownloadFragment extends Fragment implements ClickCallback, ScrollToTop {
    private static final String TAG = "DownloadFragment";
    private static final java.util.concurrent.Executor RETRY_EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor();

    private FragmentDownloadBinding bind;
    private MainActivity activity;
    private NavigationController navigationController;

    private DownloadViewModel downloadViewModel;

    private DownloadHorizontalAdapter downloadHorizontalAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    private MaterialToolbar materialToolbar;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();
        navigationController = activity.getNavigationController();

        bind = FragmentDownloadBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        downloadViewModel = new ViewModelProvider(requireActivity()).get(DownloadViewModel.class);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        initAppBar();
        initDownloadedView();
    }

    @Override
    public void onResume() {
        super.onResume();
        updateRefreshButton();
    }

    // The folder is set in the settings (this screen's menu opens them), so it is checked on every return.
    private void updateRefreshButton() {
        if (bind == null) return;
        bind.downloadedRefreshImageView.setVisibility(
                DownloadStorage.refreshButtonVisible(Preferences.getDownloadDirectoryUri()) ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onStart() {
        super.onStart();

        initializeMediaBrowser();
        activity.toggleBottomNavigationBarVisibilityOnOrientationChange();
        activity.setBottomSheetVisibility(true);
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

    private void initAppBar() {
        materialToolbar = bind.getRoot().findViewById(R.id.toolbar);

        activity.setSupportActionBar(materialToolbar);
        navigationController.setHamburgerMenuForLandscape(activity, materialToolbar);

        Objects.requireNonNull(materialToolbar.getOverflowIcon()).setTint(requireContext().getResources().getColor(R.color.titleTextColor, null));
    }

    private void initDownloadedView() {
        bind.downloadedRecyclerView.setHasFixedSize(true);

        downloadHorizontalAdapter = new DownloadHorizontalAdapter(this);
        bind.downloadedRecyclerView.setAdapter(downloadHorizontalAdapter);
        bind.downloadFastScrollbar.setViewsToUse(R.layout.layout_fast_scrollbar, R.id.fastscroller_bubble, R.id.fastscroller_handle);
        bind.downloadFastScrollbar.setRecyclerView(bind.downloadedRecyclerView);

        downloadViewModel.getDownloadedTracks(getViewLifecycleOwner()).observe(getViewLifecycleOwner(), songs -> {
            if (songs != null) {
                if (DownloadWaitingGroup.emptyScreenVisible(songs)) {
                    if (bind != null) {
                        bind.emptyDownloadLayout.setVisibility(View.VISIBLE);
                        bind.downloadDownloadedSector.setVisibility(View.GONE);
                        bind.downloadedGroupByImageView.setVisibility(View.GONE);
                        bind.downloadFastScrollbar.setVisibility(View.GONE);
                    }
                } else {
                    if (bind != null) {
                        bind.emptyDownloadLayout.setVisibility(View.GONE);
                        bind.downloadDownloadedSector.setVisibility(View.VISIBLE);
                        bind.downloadedGroupByImageView.setVisibility(View.VISIBLE);
                        // Whether it shows is up to the scroller: only while a long list scrolls.
                        bind.downloadFastScrollbar.setVisibility(View.VISIBLE);

                        finishDownloadView(songs);
                    }
                }

                if (bind != null) bind.loadingProgressBar.setVisibility(View.GONE);
            }
        });

        // The songs that wait: listed above the downloads, and also when nothing is downloaded.
        downloadViewModel.getWaitingGroup().observe(getViewLifecycleOwner(), this::showWaitingGroup);

        downloadViewModel.getRefreshResult().observe(getViewLifecycleOwner(), count -> {
            if (count == null || bind == null) {
                return;
            }

            if (count == 0) {
                ActionFeedback.show(activity, R.string.download_refresh_no_changes);
            } else {
                ActionFeedback.show(activity, getResources().getQuantityString(R.plurals.download_refresh_removed, count, count));
            }
        });

        bind.downloadRetryFailed.setOnClickListener(view -> retryFailedDownloads());
        bind.downloadedGroupByImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.download_popup_menu));
        bind.downloadedGoBackImageView.setOnClickListener(view -> downloadViewModel.popViewStack());
        bind.downloadedRefreshImageView.setOnClickListener(view -> downloadViewModel.refreshExternalDownloads());
    }

    private void showWaitingGroup(DownloadWaitingGroup.State group) {
        if (bind == null || group == null) return;

        bind.downloadWaitingGroup.setVisibility(group.getVisible() ? View.VISIBLE : View.GONE);
        if (!group.getVisible()) return;

        bind.downloadWaitingTitle.setText(getString(R.string.download_waiting_title, group.getTotal()));
        bind.downloadWaitingList.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (Child song : group.getRows()) {
            ItemDownloadWaitingBinding row = ItemDownloadWaitingBinding.inflate(inflater, bind.downloadWaitingList, false);
            row.downloadWaitingItemTitle.setText(song.getTitle());
            String artist = song.getArtist();
            String album = song.getAlbum();
            String subtitle = artist != null && !artist.isEmpty() ? artist : album;
            // A failed download stays in the group and is sent again: it says so instead of its artist.
            if (group.isFailed(song)) subtitle = getString(R.string.download_waiting_failed);
            row.downloadWaitingItemSubtitle.setText(subtitle);
            row.downloadWaitingItemSubtitle.setVisibility(subtitle == null || subtitle.isEmpty() ? View.GONE : View.VISIBLE);
            bind.downloadWaitingList.addView(row.getRoot());
        }
        bind.downloadWaitingMore.setVisibility(group.getHidden() > 0 ? View.VISIBLE : View.GONE);
        if (group.getHidden() > 0) {
            bind.downloadWaitingMore.setText(getResources().getQuantityString(R.plurals.download_waiting_more, group.getHidden(), group.getHidden()));
        }
        bind.downloadRetryFailed.setVisibility(group.getHasFailed() ? View.VISIBLE : View.GONE);
    }

    /** "Retry failed downloads": sends the failed songs again; they run now or wait, and the message says which. */
    private void retryFailedDownloads() {
        // Reads the download table and may build the download manager: off the main thread (P3-D-09).
        Context appContext = requireContext().getApplicationContext();
        RETRY_EXECUTOR.execute(() -> {
            int sent = DownloadUtil.retryFailedDownloadsByUser(appContext);
            new Handler(Looper.getMainLooper()).post(() -> {
                if (bind != null && activity != null) ActionFeedback.downloading(activity, sent);
            });
        });
    }

    private void finishDownloadView(List<Child> songs) {
        downloadViewModel.getViewStack().observe(getViewLifecycleOwner(), stack -> {
            bind.downloadedRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

            DownloadStack lastLevel = stack.get(stack.size() - 1);

            switch (lastLevel.getId()) {
                case Constants.DOWNLOAD_TYPE_TRACK:
                    downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, lastLevel.getId(), lastLevel.getView(), songs);
                    break;
                case Constants.DOWNLOAD_TYPE_ALBUM:
                    downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, lastLevel.getId(), lastLevel.getView(), songs);
                    break;
                case Constants.DOWNLOAD_TYPE_ARTIST:
                    downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_ALBUM, lastLevel.getId(), lastLevel.getView(), songs);
                    break;
                case Constants.DOWNLOAD_TYPE_GENRE:
                    downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, lastLevel.getId(), lastLevel.getView(), songs);
                    break;
                case Constants.DOWNLOAD_TYPE_YEAR:
                    downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, lastLevel.getId(), lastLevel.getView(), songs);
                    break;
                case Constants.DOWNLOAD_TYPE_PLAYLIST:
                    downloadHorizontalAdapter.setItems(Constants.DOWNLOAD_TYPE_TRACK, lastLevel.getId(), lastLevel.getView(), songs);
                    break;
            }

            bind.downloadedGoBackImageView.setVisibility(stack.size() > 1 ? View.VISIBLE : View.GONE);

            setupBackPressing(stack.size());
            setupShuffleButton();
        });
    }

    private void setupShuffleButton() {
        bind.shuffleDownloadedTextViewClickable.setOnClickListener(view -> {
            List<Child> songs = downloadHorizontalAdapter.getShuffling();
            // Shuffle all is a shuffle: the minimum star rating setting applies.
            if (songs != null) songs = MusicUtil.ratingFiltered(songs);

            if (songs != null && !songs.isEmpty()) {
                Collections.shuffle(songs);
                MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                activity.setBottomSheetInPeek(true);
            }
        });
    }

    private void setupBackPressing(int stackSize) {
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (stackSize > 1) {
                    downloadViewModel.popViewStack();
                } else {
                    activity.navController.navigateUp();
                }

                remove();
            }
        });
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_download_group_by_track) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_TRACK);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_album) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_ALBUM);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_artist) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_ARTIST);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_genre) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_GENRE);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_year) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_YEAR);
            }

            if (menuItem.getItemId() == R.id.menu_download_group_by_playlist) {
                return setDownloadViewModel(Constants.DOWNLOAD_TYPE_PLAYLIST);
            }

            // The folder is chosen in Settings, where changing it asks first and deletes what was downloaded.
            if (menuItem.getItemId() == R.id.menu_download_set_directory) {
                activity.openDownloadStorageSettings();
                return true;
            }

            return false;
        });
        ChoiceMenu.show(popup, ChoiceMenu.downloadViewItem(Preferences.getDefaultDownloadViewType()));
    }

    private boolean setDownloadViewModel(String downloadType) {
        downloadViewModel.initViewStack(new DownloadStack(downloadType, null));
        Preferences.setDefaultDownloadViewType(downloadType);
        return true;
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    @Override
    public void onYearClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_YEAR, bundle.getString(Constants.DOWNLOAD_TYPE_YEAR)));
    }

    @Override
    public void onGenreClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_GENRE, bundle.getString(Constants.DOWNLOAD_TYPE_GENRE)));
    }

    @Override
    public void onArtistClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ARTIST, bundle.getString(Constants.DOWNLOAD_TYPE_ARTIST)));
    }

    @Override
    public void onAlbumClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_ALBUM, bundle.getString(Constants.DOWNLOAD_TYPE_ALBUM)));
    }

    @Override
    public void onPlaylistClick(Bundle bundle) {
        downloadViewModel.pushViewStack(new DownloadStack(Constants.DOWNLOAD_TYPE_PLAYLIST, bundle.getString(Constants.DOWNLOAD_TYPE_PLAYLIST)));
    }

    @Override
    public void onMediaClick(Bundle bundle) {
        MediaManager.startQueue(mediaBrowserListenableFuture, bundle.getParcelableArrayList(Constants.TRACKS_OBJECT), bundle.getInt(Constants.ITEM_POSITION));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onDownloadGroupLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.downloadBottomSheetDialog, bundle);
    }

    @Override
    public void scrollToTop() {
        if (bind == null) return;
        bind.downloadedRecyclerView.scrollToPosition(0);
        TabReselect.expandAppBar(bind.getRoot());
    }
}
