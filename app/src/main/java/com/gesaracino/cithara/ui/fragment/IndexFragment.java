package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentIndexBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.repository.DirectoryRepository;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Indexes;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.adapter.MusicDirectoryAdapter;
import com.gesaracino.cithara.ui.adapter.MusicIndexAdapter;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.viewmodel.PullController;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.FolderCollection;
import com.gesaracino.cithara.util.IndexUtil;
import com.gesaracino.cithara.viewmodel.IndexViewModel;
import com.google.common.util.concurrent.ListenableFuture;

@UnstableApi
public class IndexFragment extends Fragment implements ClickCallback {
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private static final String TAG = "IndexFragment";

    private FragmentIndexBinding bind;
    private MainActivity activity;
    private IndexViewModel indexViewModel;

    private MusicIndexAdapter musicIndexAdapter;
    private MusicDirectoryAdapter rootSongsAdapter;
    private ConcatAdapter foldersAndSongsAdapter;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private DirectoryRepository directoryRepository;
    private MusicFolder musicFolder;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentIndexBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        indexViewModel = new ViewModelProvider(requireActivity()).get(IndexViewModel.class);
        directoryRepository = new DirectoryRepository();
        musicFolder = getArguments() != null ? getArguments().getParcelable(Constants.MUSIC_FOLDER_OBJECT) : null;

        initAppBar();
        initDirectoryListView();
        init();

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
        bind = null;
    }

    private void init() {
        if (musicFolder != null) {
            indexViewModel.setMusicFolder(musicFolder);
            bind.toolbar.setTitle(musicFolder.getName());
        }
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.toolbar);

        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        bind.toolbar.setNavigationOnClickListener(v -> activity.navController.navigateUp());
        // The folder's name is set by init(); without one the bar shows no title, not the app's.
        bind.toolbar.setTitle(R.string.empty_string);
    }

    private void initDirectoryListView() {
        bind.indexRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.indexRecyclerView.setHasFixedSize(true);

        musicIndexAdapter = new MusicIndexAdapter(this);
        rootSongsAdapter = new MusicDirectoryAdapter(this);
        foldersAndSongsAdapter = new ConcatAdapter(musicIndexAdapter, rootSongsAdapter);
        bind.indexRecyclerView.setAdapter(musicIndexAdapter);

        String folderId = musicFolder != null ? musicFolder.getId() : null;
        indexViewModel.getIndexes(folderId).observe(getViewLifecycleOwner(), indexes -> {
            if (indexes != null && bind != null) {
                musicIndexAdapter.setItems(IndexUtil.getArtist(indexes));
                List<Child> rootSongs = getRootSongs(indexes);
                rootSongsAdapter.setItems(rootSongs);
                showRootSongs(!rootSongs.isEmpty());
            }
        });
        // The list, a notice over it, or the message (loading, offline, couldn't update, no content).
        indexViewModel.state(folderId).observe(getViewLifecycleOwner(), state -> {
            if (bind != null) {
                ScreenViews.apply(state, bind.indexContent, bind.indexEmptyLayout, bind.indexMessageTextView,
                        bind.indexNoticeTextView, R.string.section_empty);
                showNothingSaved(folderId);
            }
        });
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), indexViewModel::onReconnects);
        indexViewModel.load(folderId);
        initPull(folderId);

        bind.fastScrollbar.setRecyclerView(bind.indexRecyclerView);
        bind.fastScrollbar.setViewsToUse(R.layout.layout_fast_scrollbar, R.id.fastscroller_bubble, R.id.fastscroller_handle);
    }

    /** Pull to refresh. The layout holds the empty state too, so the gesture starts only at the top of the list. */
    private void initPull(String folderId) {
        PullController pull = indexViewModel.getPull(folderId);
        pull.getState().observe(getViewLifecycleOwner(), state -> showNothingSaved(folderId));
        ListRetry.onTap(bind.indexEmptyRetry, R.string.library_title_music_folder, pull::pullByTap);
        bind.indexSwipeRefresh.setOnChildScrollUpCallback((parent, child) ->
                bind != null && (bind.indexRecyclerView.canScrollVertically(-1) || bind.fastScrollbar.isDragging()));
        PullBinding.bind(this, bind.indexSwipeRefresh, pull, false, pageSpeaks);
    }

    /** With nothing saved the empty state also says what a pull found and offers Retry. */
    private void showNothingSaved(String folderId) {
        SectionState state = indexViewModel.state(folderId).getValue();
        PullState pull = indexViewModel.getPull(folderId).getState().getValue();
        if (bind == null || state == null || pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.indexEmptyLayout, bind.indexMessageTextView,
                bind.indexEmptyRetry, R.string.section_empty, false, indexViewModel.isLoading(folderId)));
    }

    /** The songs stored directly in the folder (the answer's "child" entries), folders left out. */
    static List<Child> getRootSongs(Indexes indexes) {
        List<Child> songs = new ArrayList<>();
        if (indexes.getChildren() != null) {
            for (Child child : indexes.getChildren()) {
                if (child != null && !child.isDir()) songs.add(child);
            }
        }
        return songs;
    }

    /**
     * The folders, then the folder's own songs under them. Without songs the list is the folder
     * adapter alone, as ever.
     */
    private void showRootSongs(boolean show) {
        RecyclerView.Adapter<?> wanted = show ? foldersAndSongsAdapter : musicIndexAdapter;
        if (bind.indexRecyclerView.getAdapter() != wanted) {
            bind.indexRecyclerView.setAdapter(wanted);
        }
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
    public void onMusicIndexClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.directoryFragment, bundle);
    }

    @Override
    public void onMusicIndexPlay(Bundle bundle) {
        String directoryId = bundle.getString(Constants.MUSIC_DIRECTORY_ID);
        // Offline nothing can be collected: say so and send no request.
        if (directoryId != null && !ActionFeedback.blockedOffline(activity)) {
            ActionFeedback.show(activity, R.string.folder_play_collecting);
            collectAndPlayDirectorySongs(directoryId);
        }
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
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

