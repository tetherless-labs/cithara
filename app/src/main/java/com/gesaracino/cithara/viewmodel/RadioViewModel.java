package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.sync.RefreshResult;
import com.gesaracino.cithara.repository.RadioRepository;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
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
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;
    private final List<Consumer<RefreshResult>> waitingForResult = new ArrayList<>();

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
        this(application, radioRepository, isOffline, reconnectsAtStart,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a reporting pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    RadioViewModel(@NonNull Application application, @NonNull RadioRepository radioRepository, @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart,
                   @NonNull BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.prepare = prepare;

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

    /**
     * The pull that reports: probes first when the server is marked unreachable
     * ({@code ManualRefresh}; nothing is sent without a device network, the result is OFFLINE),
     * then asks the server again and tells {@code onResult}, exactly once, on the main thread:
     * DONE, FAILED, or OFFLINE. The stations shown stay whatever the result. A pull that arrives
     * while one runs joins it and gets the same result. Main thread only. Offline, the result is
     * OFFLINE (after the probe, at most 1.5 s, when the server is marked unreachable); if the probe that {@code ManualRefresh} keeps running then finds the server,
     * the request is sent once more, quietly (no result is told; nothing happens once the model is cleared).
     */
    public void refreshInternetRadioStations(@NonNull Consumer<RefreshResult> onResult) {
        waitingForResult.add(onResult);
        if (waitingForResult.size() > 1) return;
        prepare.accept(online -> {
            if (!online) {
                finishRefresh(RefreshResult.OFFLINE);
            } else {
                request(failed -> finishRefresh(failed ? RefreshResult.FAILED : RefreshResult.DONE), true);
            }
        }, () -> {
            if (!cleared) request(failed -> { });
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

        if (Boolean.TRUE.equals(loadFailed.getValue())) {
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
        request(null);
    }

    /** {@code onEnded}, when not null, gets whether this request failed, once, when it ends. */
    private void request(@Nullable Consumer<Boolean> onEnded) {
        request(onEnded, false);
    }

    /** {@code manual}: the person asked (pull, long press), so the server is asked even if the list is known not to be supported. */
    private void request(@Nullable Consumer<Boolean> onEnded, boolean manual) {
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
        Consumer<Boolean> onOutcome =
                failed -> {
                    requestsRunning--;
                    if (number == requestNumber) loadFailed.setValue(failed);
                    if (onEnded != null) onEnded.accept(failed);
                    if (serverChangeQueue.finished(serverChangeQueueToken)) request();
                };
        if (manual) radioRepository.refreshInternetRadioStations(onAnswered, onOutcome);
        else radioRepository.getInternetRadioStations(onAnswered, onOutcome);
    }
}
