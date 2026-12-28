package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.podcast.PendingPodcastAction;
import com.gesaracino.cithara.library.podcast.PodcastOverlay;
import com.gesaracino.cithara.repository.PodcastRepository;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The Podcast tab (OUX-2.06). Its two lists, the channels and the newest episodes, follow section 6 of the
 * offline-first architecture through {@link PodcastFeed}: items shown (null until delivered), the outcome of the
 * last request and the offline mode give the {@link SectionState} of each. The tab's own empty state ("No podcasts
 * yet" and Hide tab) belongs to {@link SectionState#EMPTY} of the channels only: a real empty list (or a server
 * documented to have no podcasts). A request that could not be made or answered, and an answer without the list,
 * never count as an empty list.
 *
 * <p>The tab's pull to refresh is {@link #getPull()}: its two parts are the two lists.
 */
public class PodcastViewModel extends AndroidViewModel {
    private static final int NEWEST_COUNT = 20;
    private static final String CHANNELS = "channels";
    private static final String NEWEST = "newest";

    private final PodcastRepository podcastRepository;
    private List<PendingPodcastAction> pending = java.util.Collections.emptyList();
    private final ReconnectGate reconnectGate;
    private final PullController pull;

    private final PodcastFeed<PodcastChannel> channels;
    // The episodes the tab shows: the downloaded ones.
    private final PodcastFeed<PodcastEpisode> newest;
    private final SectionStateLiveData channelsState;
    private final SectionStateLiveData newestState;

    public PodcastViewModel(@NonNull Application application) {
        this(application, new PodcastRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    PodcastViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        this(application, podcastRepository, isOffline, reconnectsAtStart, PullEnvironment.production());
    }

    @VisibleForTesting
    PodcastViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart,
                     @NonNull PullEnvironment environment) {
        super(application);
        this.podcastRepository = podcastRepository;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        this.channels = new PodcastFeed<>(list -> PodcastOverlay.channels(list, this.pending), environment.getAccount()::get);
        this.newest = new PodcastFeed<>(list -> playable(PodcastOverlay.episodes(list, this.pending)), environment.getAccount()::get);
        this.channelsState = channels.state(isOffline);
        this.newestState = newest.state(isOffline);
        this.pull = new PullController(Arrays.asList(
                new PullPart(CHANNELS, ended -> channels.pull(done -> podcastRepository.getPodcastChannelsFresh(done), ended)),
                new PullPart(NEWEST, ended -> newest.pull(done -> podcastRepository.getNewestPodcastEpisodesFresh(done), ended))),
                environment);
    }

    /** The tab's pull to refresh: the channels and the newest episodes. */
    public PullController getPull() {
        return pull;
    }

    /** True when the last channel request got no list; null until one ended. */
    public LiveData<Boolean> getChannelsFailed() {
        return channels.failedState();
    }

    /** True when the last newest-episodes request got no list; null until one ended. */
    public LiveData<Boolean> getNewestFailed() {
        return newest.failedState();
    }

    /**
     * The queued podcast changes (null: unknown, as none). They are laid over what the server answered, so a change
     * shows at once and stays shown whatever the next answer says; the last answer is shown again now. Main thread only.
     */
    public void setPendingChanges(@Nullable List<PendingPodcastAction> actions) {
        pending = actions == null ? java.util.Collections.emptyList() : actions;
        channels.reshape();
        newest.reshape();
    }

    private static List<PodcastEpisode> playable(List<PodcastEpisode> episodes) {
        return episodes.stream()
                .filter(episode -> Objects.equals(episode.getStatus(), "completed"))
                .collect(Collectors.toList());
    }

    /** The channels shown; null until the server answered. */
    public LiveData<List<PodcastChannel>> getPodcastChannels() {
        return channels.items();
    }

    /** The downloaded newest episodes shown; null until the server answered. */
    public LiveData<List<PodcastEpisode>> getNewestPodcastEpisodes() {
        return newest.items();
    }

    /**
     * What the tab shows of the channels. {@link SectionState#EMPTY} is the only state in which the tab says
     * "No podcasts yet" and offers Hide tab.
     */
    public LiveData<SectionState> getChannelsState() {
        return channelsState;
    }

    /** True when the server answered the last channel request, but without a usable list. */
    public LiveData<Boolean> getChannelsAnsweredWithoutList() {
        return channels.answeredWithoutList();
    }

    /** True when the server answered the last newest-episodes request, but without a usable list. */
    public LiveData<Boolean> getNewestAnsweredWithoutList() {
        return newest.answeredWithoutList();
    }

    /** The user's Retry of the channels: a pull of that list only. Main thread only. */
    public void retryChannels() {
        pull.pullByTap(CHANNELS);
    }

    /** The user's Retry of the newest episodes: a pull of that list only. Main thread only. */
    public void retryNewest() {
        pull.pullByTap(NEWEST);
    }

    /** What the Newest podcasts section shows. */
    public LiveData<SectionState> getNewestState() {
        return newestState;
    }

    /**
     * Opens the tab: asks for the channels and the newest episodes, whichever the server has not answered yet
     * and that are not on their way. Every call tries again, so a failed first load does not keep the tab as it
     * was for the rest of the session. Main thread only.
     */
    public void loadPodcasts() {
        channels.loadIfNeeded(done -> podcastRepository.getPodcastChannels(done));
        newest.loadIfNeeded(done -> podcastRepository.getNewestPodcastEpisodes(NEWEST_COUNT, done));
    }

    /**
     * Feed it every value of the offline mode reconnect count ({@code OfflineMode.reconnectsLiveData()}). When
     * the app leaves offline mode, a list whose request failed is asked for again; one that loaded is left alone, and
     * so is one that the pull asks for or has got since. Main thread only.
     */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        pull.forgetProblem();
        if (!pull.covers(CHANNELS, reconnects)) channels.retryIfFailed(done -> podcastRepository.getPodcastChannels(done));
        if (!pull.covers(NEWEST, reconnects)) newest.retryIfFailed(done -> podcastRepository.getNewestPodcastEpisodes(NEWEST_COUNT, done));
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }

    /** A confirmed queued change asks for a real answer. */
    public void refreshPodcastChannelsAfterWrite() {
        channels.fresh(done -> podcastRepository.getPodcastChannelsFresh(done));
    }

    public void refreshNewestPodcastEpisodesAfterWrite() {
        newest.fresh(done -> podcastRepository.getNewestPodcastEpisodesFresh(done));
    }

    /** The user changed a channel in the editor: both lists are asked for again. */
    public void reloadPodcasts() {
        channels.fresh(done -> podcastRepository.getPodcastChannelsFresh(done));
        newest.fresh(done -> podcastRepository.getNewestPodcastEpisodesFresh(done));
    }
}
