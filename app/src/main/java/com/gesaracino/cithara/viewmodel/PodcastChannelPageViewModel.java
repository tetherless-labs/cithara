package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Transformations;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.podcast.PendingPodcastAction;
import com.gesaracino.cithara.library.podcast.PodcastOverlay;
import com.gesaracino.cithara.repository.ActionResult;
import com.gesaracino.cithara.repository.PodcastRepository;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The page of one podcast channel (OUX-2.06): its episodes and their {@link SectionState} (see {@link PodcastFeed}),
 * a reload when the app leaves offline mode after a request failed, and the "download on the server" action of an
 * episode, which reports how it ended. Scope it to the page (one view model per page), not to the activity.
 */
public class PodcastChannelPageViewModel extends AndroidViewModel {
    private static final String TAG = "PodcastChannelPageViewModel";
    private final PodcastRepository podcastRepository;
    private final ReconnectGate reconnectGate;
    private final PodcastFeed<PodcastEpisode> episodes;
    private final SectionStateLiveData state;
    private final PullController pull;
    private static final String PART = "episodes";

    private PodcastChannel podcastChannel;
    private List<PendingPodcastAction> pending = java.util.Collections.emptyList();

    public PodcastChannelPageViewModel(@NonNull Application application) {
        this(application, new PodcastRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    PodcastChannelPageViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository,
                                @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        this(application, podcastRepository, isOffline, reconnectsAtStart, PullEnvironment.production());
    }

    @VisibleForTesting
    PodcastChannelPageViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository,
                                @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart, @NonNull PullEnvironment environment) {
        super(application);
        this.podcastRepository = podcastRepository;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        // An answer that was asked for under another account is not shown.
        this.episodes = new PodcastFeed<>(list -> PodcastOverlay.channelEpisodes(this.podcastChannel == null ? null : this.podcastChannel.getId(), list, this.pending),
                () -> environment.getAccount().get());
        this.state = episodes.state(isOffline);
        this.pull = new PullController(Collections.singletonList(new PullPart(PART,
                ended -> episodes.pull(done -> Transformations.map(
                        podcastRepository.getPodcastChannelWithEpisodesFresh(podcastChannel.getId(), done), PodcastChannelPageViewModel::episodesOf), ended))), environment);
    }

    /** The episodes of the channel; null until the server answered. */
    public LiveData<List<PodcastEpisode>> getEpisodes() {
        return episodes.items();
    }

    /** What the page shows of the episodes: the list, the list with a notice, a message, or "No episodes available". */
    public LiveData<SectionState> getState() {
        return state;
    }

    /**
     * The queued podcast changes (null: unknown, as none). They are laid over what the server answered, so a change
     * shows at once and stays shown whatever the next answer says; the last answer is shown again now. Main thread only.
     */
    public void setPendingChanges(@Nullable List<PendingPodcastAction> actions) {
        pending = actions == null ? java.util.Collections.emptyList() : actions;
        episodes.reshape();
    }

    public PodcastChannel getPodcastChannel() {
        return podcastChannel;
    }

    public void setPodcastChannel(PodcastChannel podcastChannel) {
        this.podcastChannel = podcastChannel;
    }

    /** The episodes of one channel answer; the channel the server does not list has none. Null passes through. */
    private static List<PodcastEpisode> episodesOf(@Nullable List<PodcastChannel> channels) {
        if (channels == null) return null;
        if (channels.isEmpty() || channels.get(0) == null || channels.get(0).getEpisodes() == null) return new ArrayList<>();
        return channels.get(0).getEpisodes();
    }

    /** Asks for the episodes unless the server already answered or a request is on its way. Main thread only. */
    public void load() {
        String id = podcastChannel.getId();
        episodes.loadIfNeeded(done -> Transformations.map(
                podcastRepository.getPodcastChannels(true, id, done), PodcastChannelPageViewModel::episodesOf));
    }

    /** True when the server answered the last episode request, but without a usable list. */
    public LiveData<Boolean> getAnsweredWithoutList() {
        return episodes.answeredWithoutList();
    }

    /** The screen's pull to refresh: one read of the server, asked by the user. */
    public PullController getPull() {
        return pull;
    }

    /** The user's Retry: the same pull, asked with a button. Main thread only. */
    public void retry() {
        pull.pullByTap();
    }

    /** True while a request is on its way. */
    public boolean isLoading() {
        return episodes.busy();
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }

    /** A queued change was confirmed: asks the server again, network only. Main thread only. */
    public void refreshAfterWrite() {
        episodes.fresh(done -> Transformations.map(
                podcastRepository.getPodcastChannelWithEpisodesFresh(podcastChannel.getId(), done), PodcastChannelPageViewModel::episodesOf));
    }

    /** Feed it every value of the offline mode reconnect count; a request that failed is sent again. Main thread only. */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        pull.forgetProblem();
        if (pull.covers(PART, reconnects)) return;
        String id = podcastChannel.getId();
        episodes.retryIfFailed(done -> Transformations.map(
                podcastRepository.getPodcastChannels(true, id, done), PodcastChannelPageViewModel::episodesOf));
    }

    /**
     * Asks the server to download an episode. [onResult] gets, once, on the main thread, after the call ended:
     * DONE (the server took the request), NOT_SUPPORTED (it has no such operation) or FAILED (no answer, an HTTP
     * error, a status other than ok; the screen words it from the offline state at that moment). Nothing is said
     * before it ends.
     */
    public void requestPodcastEpisodeDownload(PodcastEpisode podcastEpisode, @NonNull Consumer<ActionResult> onResult) {
        if (podcastEpisode == null || podcastEpisode.getId() == null) {
            onResult.accept(ActionResult.FAILED);
            return;
        }
        podcastRepository.downloadPodcastEpisode(podcastEpisode.getId(), result -> {
            if (result.kind == PodcastRepository.Result.Kind.NETWORK_ERROR) {
                Log.e(TAG, "downloadPodcastEpisode network error", result.error);
            } else if (result.kind == PodcastRepository.Result.Kind.OK) {
                Log.d(TAG, "downloadPodcastEpisode successful for id: " + podcastEpisode.getId());
            } else {
                Log.e(TAG, "downloadPodcastEpisode failed with code: " + result.httpCode);
            }
            onResult.accept(actionResultOf(result.kind));
        });
    }

    @VisibleForTesting
    static ActionResult actionResultOf(PodcastRepository.Result.Kind kind) {
        switch (kind) {
            case OK:
                return ActionResult.DONE;
            case NOT_SUPPORTED:
                return ActionResult.NOT_SUPPORTED;
            default:
                return ActionResult.FAILED;
        }
    }
}
