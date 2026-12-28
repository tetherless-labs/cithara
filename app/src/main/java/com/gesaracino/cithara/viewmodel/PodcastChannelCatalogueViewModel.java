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
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.Collections;
import java.util.List;

/**
 * The podcast channel catalogue (OUX-2.06): the channels and their {@link SectionState}, with a reload when the app
 * leaves offline mode after a request failed. See {@link PodcastFeed}.
 */
public class PodcastChannelCatalogueViewModel extends AndroidViewModel {
    private final PodcastRepository podcastRepository;
    private List<PendingPodcastAction> pending = java.util.Collections.emptyList();
    private final ReconnectGate reconnectGate;
    private final PodcastFeed<PodcastChannel> channels;
    private final SectionStateLiveData state;
    private final PullController pull;
    private static final String PART = "channels";

    public PodcastChannelCatalogueViewModel(@NonNull Application application) {
        this(application, new PodcastRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    PodcastChannelCatalogueViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository,
                                     @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        this(application, podcastRepository, isOffline, reconnectsAtStart, PullEnvironment.production());
    }

    @VisibleForTesting
    PodcastChannelCatalogueViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository,
                                     @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart, @NonNull PullEnvironment environment) {
        super(application);
        this.podcastRepository = podcastRepository;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        // An answer that was asked for under another account is not shown.
        this.channels = new PodcastFeed<>(list -> PodcastOverlay.channels(list, this.pending),
                () -> environment.getAccount().get());
        this.state = channels.state(isOffline);
        this.pull = new PullController(Collections.singletonList(new PullPart(PART,
                ended -> channels.pull(done -> podcastRepository.getPodcastChannelsFresh(done), ended))), environment);
    }

    /**
     * The queued podcast changes (null: unknown, as none). They are laid over what the server answered, so a change
     * shows at once and stays shown whatever the next answer says; the last answer is shown again now. Main thread only.
     */
    public void setPendingChanges(@Nullable List<PendingPodcastAction> actions) {
        pending = actions == null ? java.util.Collections.emptyList() : actions;
        channels.reshape();
    }

    /** The channels; null until the server answered. */
    public LiveData<List<PodcastChannel>> getPodcastChannels() {
        return channels.items();
    }

    /** What the screen shows: the grid, the grid with a notice, a centred message, or "No podcasts yet". */
    public LiveData<SectionState> getState() {
        return state;
    }

    /** True when the server answered the last channel request, but without a usable list. */
    public LiveData<Boolean> getAnsweredWithoutList() {
        return channels.answeredWithoutList();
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
        return channels.busy();
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }

    /** A visit of the screen: asks for the channels, unless a request is on its way. Main thread only. */
    public void load() {
        channels.load(done -> podcastRepository.getPodcastChannels(done));
    }

    /** A queued change was confirmed: asks the server again, network only. Main thread only. */
    public void refreshAfterWrite() {
        channels.fresh(done -> podcastRepository.getPodcastChannelsFresh(done));
    }

    /** Feed it every value of the offline mode reconnect count; a request that failed is sent again. Main thread only. */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        pull.forgetProblem();
        if (pull.covers(PART, reconnects)) return;
        channels.retryIfFailed(done -> podcastRepository.getPodcastChannels(done));
    }
}
