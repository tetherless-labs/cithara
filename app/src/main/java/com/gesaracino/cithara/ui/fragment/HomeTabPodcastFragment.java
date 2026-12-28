package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.os.Handler;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.lifecycle.MutableLiveData;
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
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.interfaces.ScrollToTop;
import com.gesaracino.cithara.interfaces.PodcastCallback;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.adapter.PodcastChannelHorizontalAdapter;
import com.gesaracino.cithara.ui.adapter.PodcastEpisodeAdapter;
import com.gesaracino.cithara.ui.dialog.PodcastChannelEditorDialog;
import com.gesaracino.cithara.ui.section.ListRetry;
import com.gesaracino.cithara.ui.section.SectionHeaders;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionViews;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.UIUtil;
import com.gesaracino.cithara.viewmodel.PodcastViewModel;
import com.gesaracino.cithara.viewmodel.PullState;
import com.google.common.util.concurrent.ListenableFuture;

@UnstableApi
public class HomeTabPodcastFragment extends Fragment implements ClickCallback, PodcastCallback, ScrollToTop {
    /** Whether the page itself says what happened to the pull; see {@link PullBinding}. */
    private final MutableLiveData<Boolean> pageSpeaks = new MutableLiveData<>();
    private static final String TAG = "HomeTabPodcastFragment";

    private FragmentHomeTabPodcastBinding bind;
    private MainActivity activity;
    private PodcastViewModel podcastViewModel;

    private PodcastEpisodeAdapter podcastEpisodeAdapter;
    private PodcastChannelHorizontalAdapter podcastChannelHorizontalAdapter;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        activity = (MainActivity) getActivity();

        bind = FragmentHomeTabPodcastBinding.inflate(inflater, container, false);
        View view = bind.getRoot();
        podcastViewModel = new ViewModelProvider(requireActivity()).get(PodcastViewModel.class);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        requireActivity().getSupportFragmentManager().setFragmentResultListener(PodcastChannelEditorDialog.REQUEST_KEY, getViewLifecycleOwner(), (requestKey, result) -> {
            onDismiss();
        });

        init();
        initPodcastChannelsView();
        initNewestPodcastsView();
        // After the views' own observers: the bar is silent while the page speaks.
        PullBinding.bind(this, bind.homePodcastSwipeRefresh, podcastViewModel.getPull(), true, pageSpeaks);
        // The tab's state is the state of the channels, and the newest episodes follow it: the view model asks
        // for both lists once, and asks again for a list that failed when the app leaves offline mode.
        podcastViewModel.getChannelsState().observe(getViewLifecycleOwner(), state -> showPodcasts());
        podcastViewModel.getNewestState().observe(getViewLifecycleOwner(), state -> showPodcasts());
        // A later request can end the other way while the state stays the same.
        podcastViewModel.getChannelsAnsweredWithoutList().observe(getViewLifecycleOwner(), noList -> showPodcasts());
        podcastViewModel.getNewestAnsweredWithoutList().observe(getViewLifecycleOwner(), noList -> showPodcasts());
        // Nothing saved: what the empty place says follows the last outcome and the pull's result.
        podcastViewModel.getChannelsFailed().observe(getViewLifecycleOwner(), failed -> showPodcasts());
        podcastViewModel.getNewestFailed().observe(getViewLifecycleOwner(), failed -> showPodcasts());
        podcastViewModel.getPull().getState().observe(getViewLifecycleOwner(), state -> showPodcasts());
        NetworkGraph.getOfflineMode().reconnectsLiveData().observe(getViewLifecycleOwner(), podcastViewModel::onReconnects);
        podcastViewModel.loadPodcasts();
        // Each refusal is announced once per revision for the session of the activity, not on every visit to the tab.
        com.gesaracino.cithara.ui.feedback.ShownRefusals shownRefusals = new androidx.lifecycle.ViewModelProvider(requireActivity())
                .get(com.gesaracino.cithara.ui.feedback.RefusalMessagesViewModel.class).getShown();
        java.util.Set<String> previousPodcastActions = new java.util.HashSet<>();
        java.util.Set<String> refreshedPodcastActions = new java.util.HashSet<>();
        com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.pending().observe(getViewLifecycleOwner(), actions -> {
            // The queued changes are laid over both lists at once, whatever the server last answered.
            podcastViewModel.setPendingChanges(actions);
            if (actions == null || !isAdded()) { previousPodcastActions.clear(); refreshedPodcastActions.clear(); return; }
            java.util.Set<String> current = new java.util.HashSet<>();
            for (com.gesaracino.cithara.library.podcast.PendingPodcastAction action : actions) {
                current.add(action.getRevision());
                if ("confirmed".equals(action.getState()) && refreshedPodcastActions.add(action.getRevision())) {
                    podcastViewModel.refreshPodcastChannelsAfterWrite();
                    podcastViewModel.refreshNewestPodcastEpisodesAfterWrite();
                }
                int text = com.gesaracino.cithara.ui.feedback.LegacyActionMessages.podcastChangeTextFor(action.getState());
                if (text != 0 && shownRefusals.firstTime(action.getRevision(), action.getState())) {
                    com.gesaracino.cithara.ui.feedback.ActionFeedback.show(requireActivity(), text);
                }
            }
            if (!current.containsAll(previousPodcastActions)) {
                podcastViewModel.refreshPodcastChannelsAfterWrite();
                podcastViewModel.refreshNewestPodcastEpisodesAfterWrite();
            }
            previousPodcastActions.clear();
            previousPodcastActions.addAll(current);
        });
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
        // Pull to refresh, as on the Music tab. The channels and episodes scroll together, so the
        // gesture starts only when they are at the top.
        bind.homePodcastSwipeRefresh.setOnChildScrollUpCallback((parent, child) ->
                bind.homePodcastSector.canScrollVertically(-1));

        bind.podcastChannelsPreTextView.setOnClickListener(v -> {
            PodcastChannelEditorDialog dialog = new PodcastChannelEditorDialog(this);
            dialog.show(activity.getSupportFragmentManager(), null);
        });

        SectionHeaders.labelSeeAll(bind.podcastChannelsTextViewClickable, bind.podcastChannelsTitle);
        bind.podcastChannelsTextViewClickable.setOnClickListener(v -> activity.navController.navigate(R.id.action_homeFragment_to_podcastChannelCatalogueFragment));
        bind.hideSectionButton.setOnClickListener(v -> Preferences.setPodcastSectionHidden());

        ListRetry.onTap(bind.podcastChannelsRetry, R.string.home_title_podcast_channels, podcastViewModel::retryChannels);
        ListRetry.onTap(bind.emptyPodcastRetry, R.string.home_title_podcast_channels, podcastViewModel::retryChannels);
        ListRetry.onTap(bind.newestPodcastsRetry, R.string.home_title_newest_podcasts, podcastViewModel::retryNewest);
    }

    private void initPodcastChannelsView() {
        bind.podcastChannelsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));

        podcastChannelHorizontalAdapter = new PodcastChannelHorizontalAdapter(this);
        bind.podcastChannelsRecyclerView.setAdapter(podcastChannelHorizontalAdapter);
        podcastViewModel.getPodcastChannels().observe(getViewLifecycleOwner(), podcastChannels -> {
            if (podcastChannels != null) podcastChannelHorizontalAdapter.setItems(podcastChannels);
        });
    }

    private void initNewestPodcastsView() {
        bind.newestPodcastsRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.newestPodcastsRecyclerView.addItemDecoration(UIUtil.getDividerItemDecoration(requireContext()));

        podcastEpisodeAdapter = new PodcastEpisodeAdapter(getViewLifecycleOwner(), this);
        bind.newestPodcastsRecyclerView.setAdapter(podcastEpisodeAdapter);
        podcastViewModel.getNewestPodcastEpisodes().observe(getViewLifecycleOwner(), podcastEpisodes -> {
            if (podcastEpisodes != null) podcastEpisodeAdapter.setItems(podcastEpisodes);
        });
    }

    /**
     * The tab follows the state of its channels. Only {@link SectionState#EMPTY} (the server answered with no
     * channel, or has no podcasts) shows the tab's own empty state with Hide tab; offline, "Loading…" and
     * "Couldn't update" are the sections' messages, and the Newest podcasts section waits for the channels, so
     * the tab says one thing. What a list without an answer says is {@link PodcastTabViews}'.
     */
    private void showPodcasts() {
        if (bind == null) return;

        SectionState channelsState = podcastViewModel.getChannelsState().getValue();
        SectionState newestState = podcastViewModel.getNewestState().getValue();
        if (channelsState == null) channelsState = SectionState.LOADING;
        if (newestState == null) newestState = SectionState.LOADING;

        PullState pull = podcastViewModel.getPull().getState().getValue();
        pageSpeaks.setValue(PodcastTabViews.apply(bind, channelsState, newestState,
                Boolean.TRUE.equals(podcastViewModel.getChannelsAnsweredWithoutList().getValue()),
                Boolean.TRUE.equals(podcastViewModel.getNewestAnsweredWithoutList().getValue()),
                Boolean.TRUE.equals(podcastViewModel.getChannelsFailed().getValue()),
                Boolean.TRUE.equals(podcastViewModel.getNewestFailed().getValue()),
                pull == null ? new PullState() : pull));
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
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
    public void onPodcastChannelClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.podcastChannelPageFragment, bundle);
    }

    @Override
    public void onPodcastChannelLongClick(Bundle bundle) {
        Navigation.findNavController(requireView()).navigate(R.id.podcastChannelBottomSheetDialog, bundle);
    }

    @Override
    public void onDismiss() {
        new Handler().postDelayed(() -> {
            if (podcastViewModel != null) podcastViewModel.reloadPodcasts();
        }, 1000);
    }

    @Override
    public void scrollToTop() {
        if (bind != null) bind.homePodcastSector.smoothScrollTo(0, 0);
    }
}
