package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages;
import com.gesaracino.cithara.ui.offline.OfflineStatusChip;
import com.gesaracino.cithara.ui.offline.TopBarStatusChip;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.ScreenViews;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.viewmodel.PullState;
import com.gesaracino.cithara.library.podcast.PendingPodcastAction;
import com.gesaracino.cithara.library.podcast.PodcastOutboxBridge;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentPodcastChannelPageBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.PodcastEpisodeAdapter;
import com.gesaracino.cithara.ui.section.ChoiceMenu;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.UIUtil;
import com.gesaracino.cithara.viewmodel.PodcastChannelPageViewModel;
import com.google.common.util.concurrent.ListenableFuture;

@UnstableApi
public class PodcastChannelPageFragment extends Fragment implements ClickCallback {
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();

    private FragmentPodcastChannelPageBinding bind;
    private MainActivity activity;
    private PodcastChannelPageViewModel podcastChannelPageViewModel;

    private PodcastEpisodeAdapter podcastEpisodeAdapter;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentPodcastChannelPageBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this);
        TopBarStatusChip.attach(bind.toolbar, bind.offlineStatusChip.getRoot());
        // One view model per page: the episodes of one channel are not the ones of the next.
        podcastChannelPageViewModel = new ViewModelProvider(this).get(PodcastChannelPageViewModel.class);

        Bundle args = getArguments();
        PodcastChannel channelArg = args != null ? args.getParcelable(Constants.PODCAST_CHANNEL_OBJECT) : null;
        if (channelArg == null) {
            if (activity != null && activity.navController != null) activity.navController.navigateUp();
            return view;
        }

        init(channelArg);
        initAppBar();
        initPodcastChannelInfo();
        initPodcastChannelEpisodesView();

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

    private void init(PodcastChannel channel) {
        podcastChannelPageViewModel.setPodcastChannel(channel);
    }

    private void initAppBar() {
        activity.setSupportActionBar(bind.toolbar);

        if (activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        bind.toolbar.setNavigationOnClickListener(v -> activity.navController.navigateUp());
        bind.toolbar.setTitle(podcastChannelPageViewModel.getPodcastChannel().getTitle());
    }

    private void initPodcastChannelInfo() {
        String normalizePodcastChannelDescription = MusicUtil.forceReadableString(podcastChannelPageViewModel.getPodcastChannel().getDescription());

        if (bind != null) {
            bind.podcastChannelDescriptionTextView.setVisibility(!normalizePodcastChannelDescription.trim().isEmpty() ? View.VISIBLE : View.GONE);
            bind.podcastChannelDescriptionTextView.setText(normalizePodcastChannelDescription);
            bind.podcastEpisodesFilterImageView.setOnClickListener(view -> showPopupMenu(view, R.menu.filter_podcast_episode_popup_menu));
        }
    }

    private void initPodcastChannelEpisodesView() {
        bind.podcastEpisodesRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.podcastEpisodesRecyclerView.addItemDecoration(UIUtil.getDividerItemDecoration(requireContext()));

        podcastEpisodeAdapter = new PodcastEpisodeAdapter(getViewLifecycleOwner(), this);
        bind.podcastEpisodesRecyclerView.setAdapter(podcastEpisodeAdapter);
        podcastChannelPageViewModel.getEpisodes().observe(getViewLifecycleOwner(), episodes -> {
            if (episodes != null) podcastEpisodeAdapter.setItems(episodes);
        });

        // The list, a notice over it, or the empty state (illustration and line) when there is nothing to show.
        podcastChannelPageViewModel.getState().observe(getViewLifecycleOwner(), state -> showState());
        podcastChannelPageViewModel.getAnsweredWithoutList().observe(getViewLifecycleOwner(), noList -> showState());
        ListRetry.onTap(bind.podcastEpisodesRetryButton, R.string.podcast_channel_page_title_episode_section,
                podcastChannelPageViewModel::retry);

        // Asks again for the episodes when the app leaves offline mode after the request failed.
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), podcastChannelPageViewModel::onReconnects);

        java.util.Set<String> refreshed = new java.util.HashSet<>();
        PodcastOutboxBridge.pending().observe(getViewLifecycleOwner(), actions -> {
            podcastChannelPageViewModel.setPendingChanges(actions);
            if (actions == null) { refreshed.clear(); return; }
            for (PendingPodcastAction action : actions) {
                if ("confirmed".equals(action.getState()) && refreshed.add(action.getRevision())) {
                    podcastChannelPageViewModel.refreshAfterWrite();
                }
            }
        });

        podcastChannelPageViewModel.load();
        initSwipeRefresh();
    }

    /** Pull to refresh, bound after the views' own observers: the bar is silent while the page speaks. */
    private void initSwipeRefresh() {
        podcastChannelPageViewModel.getPull().getState().observe(getViewLifecycleOwner(), state -> showState());
        bind.podcastChannelPageSwipeRefresh.setScrollTargets(bind.appBarLayout, bind.podcastEpisodesRecyclerView);
        PullBinding.bind(this, bind.podcastChannelPageSwipeRefresh, podcastChannelPageViewModel.getPull(), false, pageSpeaks);
    }

    private void showState() {
        SectionState state = podcastChannelPageViewModel.getState().getValue();
        if (bind == null || state == null) return;

        ScreenViews.apply(state, bind.podcastEpisodesRecyclerView, bind.podcastEpisodesEmptyLayout,
                bind.podcastEpisodesMessageTextView, bind.podcastEpisodesNoticeTextView,
                R.string.podcast_channel_page_title_no_episode_available);
        PullState pull = podcastChannelPageViewModel.getPull().getState().getValue();
        if (pull == null) return;
        pageSpeaks.setValue(PullPage.apply(state, pull, bind.podcastEpisodesEmptyLayout, bind.podcastEpisodesMessageTextView,
                bind.podcastEpisodesRetryButton, R.string.podcast_channel_page_title_no_episode_available, false, podcastChannelPageViewModel.isLoading()));
        // The server answered without a list: the page says that, not only that nothing could be updated.
        if (state == SectionState.NOTICE_ONLY && !pull.getRunning()
                && Boolean.TRUE.equals(podcastChannelPageViewModel.getAnsweredWithoutList().getValue())) {
            bind.podcastEpisodesMessageTextView.setText(R.string.podcast_episode_list_missing);
        }
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void showPopupMenu(View view, int menuResource) {
        PopupMenu popup = new PopupMenu(requireContext(), view);
        popup.getMenuInflater().inflate(menuResource, popup.getMenu());

        popup.setOnMenuItemClickListener(menuItem -> {
            if (menuItem.getItemId() == R.id.menu_podcast_filter_download) {
                podcastEpisodeAdapter.sort(Constants.PODCAST_FILTER_BY_DOWNLOAD);
                return true;
            } else if (menuItem.getItemId() == R.id.menu_podcast_filter_all) {
                podcastEpisodeAdapter.sort(Constants.PODCAST_FILTER_BY_ALL);
                return true;
            }

            return false;
        });

        ChoiceMenu.show(popup, ChoiceMenu.podcastFilterItem(podcastEpisodeAdapter.getFilter()));
    }

    @Override
    public void onPodcastEpisodeClick(Bundle bundle) {
        MediaManager.startPodcast(mediaBrowserListenableFuture, bundle.getParcelable(Constants.PODCAST_OBJECT));
        activity.setBottomSheetInPeek(true);
    }

    @Override
    public void onPodcastEpisodeLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.podcastEpisodeBottomSheetDialog, bundle);
    }

    @Override
    public void onPodcastEpisodeAltClick(Bundle bundle) {
        PodcastEpisode episode = bundle.getParcelable(Constants.PODCAST_OBJECT);
        MainActivity host = activity;
        // Nothing is said before the call ends: the text is the outcome, worded from the offline state then.
        podcastChannelPageViewModel.requestPodcastEpisodeDownload(episode, result -> {
            if (host != null) ActionFeedback.show(host, LegacyActionMessages.podcastDownloadText(result));
        });
    }
}