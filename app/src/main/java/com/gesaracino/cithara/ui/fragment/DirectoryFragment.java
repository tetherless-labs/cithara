package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentDirectoryBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.interfaces.DialogClickCallback;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.repository.DirectoryRepository;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Directory;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.viewmodel.PullController;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.util.FolderCollection;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.adapter.MusicDirectoryAdapter;
import com.gesaracino.cithara.ui.dialog.DownloadDirectoryDialog;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.viewmodel.DirectoryViewModel;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@UnstableApi
public class DirectoryFragment extends Fragment implements ClickCallback {
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private static final String TAG = "DirectoryFragment";

    private FragmentDirectoryBinding bind;
    private MainActivity activity;
    private DirectoryViewModel directoryViewModel;

    private MusicDirectoryAdapter musicDirectoryAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private DirectoryRepository directoryRepository;

    private MenuItem menuItem;
    private boolean hasDownloadableSongs = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setHasOptionsMenu(true);
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        inflater.inflate(R.menu.directory_page_menu, menu);

        menuItem = menu.findItem(R.id.action_download_directory);
        if (menuItem != null) {
            menuItem.setVisible(hasDownloadableSongs);
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentDirectoryBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        directoryViewModel = new ViewModelProvider(requireActivity()).get(DirectoryViewModel.class);
        directoryRepository = new DirectoryRepository();

        Bundle args = getArguments();
        if (args == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        initAppBar();
        initDirectoryListView();

        requireActivity().getSupportFragmentManager().setFragmentResultListener(
                DownloadDirectoryDialog.REQUEST_KEY,
                getViewLifecycleOwner(),
                (requestKey, result) -> downloadDirectorySongs()
        );

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        initializeMediaBrowser();
    }

    @Override
    public void onStop() {
        releaseMediaBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        menuItem = null;
        bind = null;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == R.id.action_download_directory) {
            DownloadDirectoryDialog dialog = new DownloadDirectoryDialog();
            dialog.show(requireActivity().getSupportFragmentManager(), null);
            return true;
        }

        return false;
    }

    private void downloadDirectorySongs() {
        Bundle args = getArguments();
        if (args == null) return;
        // Offline nothing can be downloaded: say so and start nothing.
        if (ActionFeedback.blockedOffline(getActivity())) return;
        // The songs are the ones on the page: the directory the view model holds, no new request.
        Directory directory = directoryViewModel.getDirectory(args.getString(Constants.MUSIC_DIRECTORY_ID)).getValue();
        List<Child> songs = directory != null && directory.getChildren() != null
                ? directory.getChildren().stream().filter(child -> !child.isDir()).collect(Collectors.toList())
                : new ArrayList<>();
        if (songs.isEmpty()) {
            ActionFeedback.serverActionFailed(getActivity(), R.string.action_load_songs_failed);
            return;
        }
        if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
        DownloadUtil.download(requireContext(), songs, null, null);
        ActionFeedback.downloading(getActivity(), songs.size());
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.toolbar);

        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        bind.toolbar.setNavigationOnClickListener(v -> activity.navController.navigateUp());
        // The folder's name comes with its content; until then the bar shows no title, not the app's.
        bind.toolbar.setTitle(R.string.empty_string);
    }

    private void initDirectoryListView() {
        bind.directoryRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.directoryRecyclerView.setHasFixedSize(true);

        musicDirectoryAdapter = new MusicDirectoryAdapter(this);
        bind.directoryRecyclerView.setAdapter(musicDirectoryAdapter);
        String directoryId = getArguments().getString(Constants.MUSIC_DIRECTORY_ID);
        // The list, a notice over it, or the message (loading, offline, couldn't update, no content).
        directoryViewModel.state(directoryId).observe(getViewLifecycleOwner(), state -> {
            if (bind != null) {
                ScreenViews.apply(state, bind.directoryRecyclerView, bind.directoryEmptyLayout, bind.directoryMessageTextView,
                        bind.directoryNoticeTextView, R.string.section_empty);
                showNothingSaved(directoryId);
            }
        });
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), directoryViewModel::onReconnects);
        directoryViewModel.getDirectory(directoryId).observe(getViewLifecycleOwner(), directory -> {
            if (directory == null || bind == null) return;

            bind.toolbar.setTitle(directory.getName());

            musicDirectoryAdapter.setItems(directory.getChildren());

            hasDownloadableSongs = directory.getChildren() != null && directory.getChildren()
                    .stream()
                    .anyMatch(child -> !child.isDir());

            if (menuItem != null) {
                menuItem.setVisible(hasDownloadableSongs);
            }
        });
        directoryViewModel.load(directoryId);
        initPull(directoryId);
    }

    /** Pull to refresh. The layout holds the empty state too, so the gesture starts only at the top of the list. */
    private void initPull(String directoryId) {
        PullController pull = directoryViewModel.getPull(directoryId);
        pull.getState().observe(getViewLifecycleOwner(), state -> showNothingSaved(directoryId));
        ListRetry.onTap(bind.directoryEmptyRetry, R.string.aa_music_folder, pull::pullByTap);
        bind.directorySwipeRefresh.setOnChildScrollUpCallback((parent, child) ->
                bind != null && (bind.directoryRecyclerView.canScrollVertically(-1)));
        PullBinding.bind(this, bind.directorySwipeRefresh, pull, false, pageSpeaks);
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved(String directoryId) {
        SectionState state = directoryViewModel.state(directoryId).getValue();
        PullState pull = directoryViewModel.getPull(directoryId).getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.directoryEmptyLayout, bind.directoryMessageTextView,
                bind.directoryEmptyRetry, R.string.section_empty, false, directoryViewModel.isLoading(directoryId)));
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
    }

    @Override
    public void onMediaLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.songBottomSheetDialog, bundle);
    }

    @Override
    public void onMusicDirectoryClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.directoryFragment, bundle);
    }

    @Override
    public void onMusicDirectoryPlay(Bundle bundle) {
        String directoryId = bundle.getString(Constants.MUSIC_DIRECTORY_ID);
        // Offline nothing can be collected: say so and send no request.
        if (directoryId != null && !ActionFeedback.blockedOffline(activity)) {
            ActionFeedback.show(activity, R.string.folder_play_collecting);
            collectAndPlayDirectorySongs(directoryId);
        }
    }

    private void collectAndPlayDirectorySongs(String directoryId) {
        FolderCollection.collect(directoryId, directoryRepository::fetchMusicDirectory, (allSongs, failedFolders) -> {
            // The screen is gone: nothing to tell or start from here.
            if (bind == null) return;
            if (!allSongs.isEmpty()) {
                MediaManager.startQueue(mediaBrowserListenableFuture, allSongs, 0);
                activity.setBottomSheetInPeek(true);
                int playing = failedFolders > 0 ? R.plurals.folder_play_playing_partial_plural : R.plurals.folder_play_playing_plural;
                ActionFeedback.show(activity, activity.getResources().getQuantityString(playing, allSongs.size(), allSongs.size()));
            } else if (failedFolders > 0) {
                ActionFeedback.serverActionFailed(activity, R.string.action_load_songs_failed);
            } else {
                ActionFeedback.show(activity, R.string.folder_play_no_songs);
            }
        });
    }
}