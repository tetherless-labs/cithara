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

import java.util.List;

/**
 * The podcast channel catalogue (OUX-2.06): the channels and their {@link SectionState}, with a reload when the app
 * leaves offline mode after a request failed. See {@link PodcastFeed}.
 */
public class PodcastChannelCatalogueViewModel extends AndroidViewModel {
    private final PodcastRepository podcastRepository;
    private List<PendingPodcastAction> pending = java.util.Collections.emptyList();
    private final ReconnectGate reconnectGate;
    private final PodcastFeed<PodcastChannel> channels = new PodcastFeed<>(list -> PodcastOverlay.channels(list, this.pending));
    private final SectionStateLiveData state;

    public PodcastChannelCatalogueViewModel(@NonNull Application application) {
        this(application, new PodcastRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    PodcastChannelCatalogueViewModel(@NonNull Application application, @NonNull PodcastRepository podcastRepository,
                                     @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        super(application);
        this.podcastRepository = podcastRepository;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        this.state = channels.state(isOffline);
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

    /** The user's Retry: asks the server once. Main thread only. */
    public void retry() {
        channels.retry(done -> podcastRepository.getPodcastChannelsFresh(done));
    }

    /** Asks for the channels unless the server already answered or a request is on its way. Main thread only. */
    public void load() {
        channels.loadIfNeeded(done -> podcastRepository.getPodcastChannels(done));
    }

    /** Feed it every value of the offline mode reconnect count; a request that failed is sent again. Main thread only. */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;
        channels.retryIfFailed(done -> podcastRepository.getPodcastChannels(done));
    }
}
