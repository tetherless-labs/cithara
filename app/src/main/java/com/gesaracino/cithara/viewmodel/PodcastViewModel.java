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
import com.gesaracino.cithara.library.sync.RefreshResult;
import com.gesaracino.cithara.repository.ListAnswer;
import com.gesaracino.cithara.repository.PodcastRepository;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * The Podcast tab (OUX-2.06). Its two lists, the channels and the newest episodes, follow section 6 of the
 * offline-first architecture through {@link PodcastFeed}: items shown (null until delivered), the outcome of the
 * last request and the offline mode give the {@link SectionState} of each. The tab's own empty state ("No podcasts
 * yet" and Hide tab) belongs to {@link SectionState#EMPTY} of the channels only: a real empty list (or a server
 * documented to have no podcasts). A request that could not be made or answered, and an answer without the list,
 * never count as an empty list.
 */
public class PodcastViewModel extends AndroidViewModel {
    private static final int NEWEST_COUNT = 20;

    private final PodcastRepository podcastRepository;
    private List<PendingPodcastAction> pending = java.util.Collections.emptyList();
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;
    private final List<Consumer<RefreshResult>> waitingForResult = new ArrayList<>();
    private final ReconnectGate reconnectGate;

    private final PodcastFeed<PodcastChannel> channels = new PodcastFeed<>(list -> PodcastOverlay.channels(list, this.pending));
    // The episodes the tab shows: the downloaded ones.
    private final PodcastFeed<PodcastEpisode> newest = new PodcastFeed<>(list -> playable(PodcastOverlay.episodes(list, this.pending)));
    private final SectionStateLiveData channelsState;
    private final SectionStateLiveData newestState;

    public PodcastViewModel(@NonNull Application application) {
        this(application, new PodcastRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    PodcastViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        this(application, podcastRepository, isOffline, reconnectsAtStart,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a reporting pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    PodcastViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart,
                     @NonNull BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.podcastRepository = podcastRepository;
        this.prepare = prepare;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        this.channelsState = channels.state(isOffline);
        this.newestState = newest.state(isOffline);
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

    /** The user's Retry of the channels: asks the server once. Main thread only. */
    public void retryChannels() {
        channels.retry(done -> podcastRepository.getPodcastChannelsFresh(done));
    }

    /** The user's Retry of the newest episodes: asks the server once. Main thread only. */
    public void retryNewest() {
        newest.retry(done -> podcastRepository.getNewestPodcastEpisodesFresh(done));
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
     * the app leaves offline mode, a list whose request failed is asked for again; one that loaded is left alone.
     * Main thread only.
     */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        channels.retryIfFailed(done -> podcastRepository.getPodcastChannels(done));
        newest.retryIfFailed(done -> podcastRepository.getNewestPodcastEpisodes(NEWEST_COUNT, done));
    }

    /**
     * The pull that reports: probes first when the server is marked unreachable ({@code ManualRefresh}; nothing is
     * sent without a device network, the result is OFFLINE), then asks the server again for both lists and tells
     * {@code onResult}, exactly once, on the main thread: DONE (the server sent both lists, empty ones included),
     * NO_LIST (it answered, but without one of them), FAILED or OFFLINE.
     * What is shown stays whatever the result. A pull that arrives while one runs joins it. Main thread only.
     * Offline, the result is OFFLINE (after the probe, at most 1.5 s, when the server is marked unreachable); if the probe that {@code ManualRefresh} keeps
     * running then finds the server, both lists are asked for again once more, quietly (no result is
     * told; nothing happens once the model is cleared).
     */
    public void refresh(@NonNull Consumer<RefreshResult> onResult) {
        waitingForResult.add(onResult);
        if (waitingForResult.size() > 1) return;
        prepare.accept(online -> {
            if (!online) {
                finishRefresh(RefreshResult.OFFLINE);
                return;
            }
            RefreshResult.Collector lists = new RefreshResult.Collector(2, this::finishRefresh);
            Consumer<ListAnswer> ended = answer -> lists.add(RefreshResult.of(answer));
            channels.request(done -> podcastRepository.getPodcastChannelsFresh(done), ended);
            newest.request(done -> podcastRepository.getNewestPodcastEpisodesFresh(done), ended);
        }, () -> {
            if (!cleared) reloadPodcasts();
        });
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }

    private void finishRefresh(RefreshResult result) {
        List<Consumer<RefreshResult>> toTell = new ArrayList<>(waitingForResult);
        waitingForResult.clear();
        for (Consumer<RefreshResult> consumer : toTell) consumer.accept(result);
    }

    /** A confirmed queued change asks for a real answer. */
    public void refreshPodcastChannelsAfterWrite() {
        channels.request(done -> podcastRepository.getPodcastChannelsFresh(done), null);
    }

    public void refreshNewestPodcastEpisodesAfterWrite() {
        newest.request(done -> podcastRepository.getNewestPodcastEpisodesFresh(done), null);
    }

    /** The user changed a channel in the editor: both lists are asked for again. */
    public void reloadPodcasts() {
        channels.request(done -> podcastRepository.getPodcastChannelsFresh(done), null);
        newest.request(done -> podcastRepository.getNewestPodcastEpisodesFresh(done), null);
    }
}
