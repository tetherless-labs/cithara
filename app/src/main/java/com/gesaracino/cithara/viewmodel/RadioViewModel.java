package com.gesaracino.cithara.viewmodel;

import com.gesaracino.cithara.repository.NoListReason;
import com.gesaracino.cithara.repository.ListOutcome;
import com.gesaracino.cithara.repository.ListAnswer;
import java.util.Collections;
import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.repository.RadioRepository;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.List;
import java.util.function.Consumer;

/**
 * The Radio tab (AOS-8). Stale-while-revalidate: on opening, the saved stations of the active server and the
 * stations of the device are shown as soon as they are read, while the request goes out; an answer replaces
 * them, a failure keeps what is shown. The three inputs of the screen state (section 6 of the offline-first
 * architecture) are the stations shown (null until something was delivered), the outcome of the last request
 * (null until it ended, true when it failed, false when the server answered) and the offline mode.
 *
 * <p>Two things can arrive later than they were asked for, and neither may take the place of what is newer:
 * a saved copy read off the main thread (dropped once an answer was delivered after it was asked for, and
 * when a later read was asked for) and the answer of an earlier request (dropped once a later request's
 * answer was shown).
 */
public class RadioViewModel extends AndroidViewModel {
    private final RadioRepository radioRepository;
    private static final String STATIONS = "stations";
    private final PullController pull;

    // The stations shown: saved, on the device and answered. Null until something was delivered.
    private final MutableLiveData<List<InternetRadioStation>> internetRadioStations = new MutableLiveData<>(null);

    // Outcome of the last request: null until one has finished, true when it failed, false when the
    // server answered. See SectionStateLiveData.
    private final MutableLiveData<Boolean> loadFailed = new MutableLiveData<>(null);

    private final ReconnectGate reconnectGate;
    private ServerChangeGate serverChangeGate = new ServerChangeGate(null, java.util.Collections.emptyMap());
    private final ServerChangeLoadQueue serverChangeQueue = new ServerChangeLoadQueue();
    private final SectionStateLiveData state;

    // The number of the request that started last: only its outcome is recorded.
    private int requestNumber;
    // The number of the newest request whose answer was shown: an older one is dropped.
    private int shownRequest;
    // Requests that have not ended.
    private int requestsRunning;
    // The number of the saved read asked for last: only its copy is shown.
    private int savedReadNumber;

    public RadioViewModel(@NonNull Application application) {
        this(application, new RadioRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
        serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
        serverChangeQueue.setActiveServerProvider(ActiveServer::current);
    }

    @VisibleForTesting
    RadioViewModel(@NonNull Application application, @NonNull RadioRepository radioRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        this(application, radioRepository, isOffline, reconnectsAtStart, PullEnvironment.production());
    }

    @VisibleForTesting
    RadioViewModel(@NonNull Application application, @NonNull RadioRepository radioRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart,
                   @NonNull PullEnvironment environment) {
        super(application);
        this.pull = new PullController(Collections.singletonList(new PullPart(STATIONS,
                ended -> request(end -> ended.accept(end), true))), environment);

        this.radioRepository = radioRepository;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        this.state = new SectionStateLiveData(internetRadioStations, loadFailed, isOffline);
    }

    /** The stations shown; null until the saved ones were read or the server answered. */
    public LiveData<List<InternetRadioStation>> getInternetRadioStations() {
        return internetRadioStations;
    }

    /** What the tab shows: the list, the list with a notice, a centred message, or the empty state. */
    public LiveData<SectionState> getState() {
        return state;
    }

    /**
     * Opens the tab: shows the saved stations and asks the server, unless the server already answered or a
     * request is on its way. Until it has answered every call tries again, so a failed first load does not
     * keep the tab as it was for the rest of the session. Main thread only.
     */
    public void loadInternetRadioStations() {
        if (Boolean.FALSE.equals(loadFailed.getValue()) || requestsRunning > 0) return;

        if (internetRadioStations.getValue() == null) readSaved();
        request();
    }

    /**
     * Pull-to-refresh and the long press on the title: asks the server again, whatever the tab holds. An answer
     * replaces the stations; a failure leaves them as they are. Main thread only.
     */
    public void refreshInternetRadioStations() {
        request(null, true);
    }

    /** The tab's pull to refresh: the station list, asked even if the server is known not to have it. */
    public PullController getPull() {
        return pull;
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }

    /**
     * After a station was added, edited or deleted: shows the saved stations again, which already hold the change
     * for a station of the device (so it works offline), and asks the server, whose answer holds the change for a
     * station of the server. Main thread only.
     */
    public void reloadInternetRadioStations() {
        readSaved();
        request();
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`). When the app
     * leaves offline mode, a request that failed is sent again; a tab that loaded fine is left alone. Main
     * thread only.
     */
    public void onServerChanges(java.util.Map<String, Long> counts) {
        onServerChanges(ActiveServer.current(), counts);
    }

    @VisibleForTesting
    void onServerChanges(String serverId, java.util.Map<String, Long> counts) {
        boolean selectionChanged = !java.util.Objects.equals(serverChangeGate.getServer(), serverId);
        serverChangeQueue.select(serverId);
        boolean changed = serverChangeGate.changed(serverId, counts);
        if (!changed && !selectionChanged) return;
        pull.checkScope();
        requestNumber++;
        shownRequest = requestNumber;
        savedReadNumber++;
        if (changed && serverChangeQueue.request()) request();
    }

    public void onRadioChanged(String server) {
        if (java.util.Objects.equals(server, ActiveServer.current())) readSaved();
    }

    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;

        pull.forgetProblem();
        if (Boolean.TRUE.equals(loadFailed.getValue()) && !pull.covers(STATIONS, reconnects)) {
            loadFailed.setValue(null);
            request();
        }
    }

    private void readSaved() {
        int number = ++savedReadNumber;
        int shownBefore = shownRequest;
        radioRepository.readSavedStations(saved -> {
            // A newer read, or an answer that came after this one was asked for, is the better copy.
            if (number != savedReadNumber || shownBefore != shownRequest) return;
            internetRadioStations.setValue(saved);
        });
    }

    private void request() {
        request(null, false);
    }

    /**
     * {@code onEnded}, when not null, gets how this request ended, once. {@code manual}: the person asked (pull, long
     * press), so the server is asked even if the list is known not to be supported.
     */
    private void request(@Nullable Consumer<PullEnd> onEnded, boolean manual) {
        int number = ++requestNumber;
        requestsRunning++;
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token serverChangeQueueToken = serverChangeQueue.started();
        Consumer<List<InternetRadioStation>> onAnswered =
                answered -> {
                    // The answer of a request that was passed by a later one that already answered is older.
                    if (number < shownRequest) return;
                    shownRequest = number;
                    internetRadioStations.setValue(answered);
                };
        NoListReason[] why = {null};
        Consumer<Boolean> onOutcome = new ListOutcome(reason -> why[0] = reason, answer -> {
            requestsRunning--;
            if (number == requestNumber) loadFailed.setValue(answer != ListAnswer.LIST);
            if (onEnded != null) onEnded.accept(PullControllerKt.pullEndOf(answer, why[0]));
            if (serverChangeQueue.finished(serverChangeQueueToken)) request();
        });
        if (manual) radioRepository.refreshInternetRadioStations(onAnswered, onOutcome);
        else radioRepository.getInternetRadioStations(onAnswered, onOutcome);
    }
}
