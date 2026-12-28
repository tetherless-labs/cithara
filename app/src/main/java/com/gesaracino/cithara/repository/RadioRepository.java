package com.gesaracino.cithara.repository;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.InternetRadioStationDao;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.model.InternetRadioStationCache;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;
import com.gesaracino.cithara.subsonic.models.InternetRadioStations;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.library.radio.RadioCapabilities;
import com.gesaracino.cithara.library.radio.RadioOutbox;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier;
import com.gesaracino.cithara.subsonic.capability.CapabilityState;
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities;
import com.gesaracino.cithara.subsonic.profile.ServerPolicies;
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore;
import com.gesaracino.cithara.util.RadioCoverArtDownloader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Internet radio: the stations of the server, the writes to it, and the stations stored on the device.
 *
 * <p>What the server supports is decided by {@link OperationCapabilities} from conclusive evidence only. A request
 * is skipped, and a change refused at save time, only when the server's reported API version predates the
 * operation or its documentation says it lacks it. An answer that is not a success (an error of any code, 404, 410,
 * 501, an authentication or permission refusal, a 5xx, no answer) is a failure of that one request: it is never
 * remembered as "not supported", so the next request is sent again. Only a success (for the list, a usable
 * one) is remembered, for the one operation. The list then falls back to the stations on the device, as any
 * failed load does.
 *
 * <p>The automatic loads (opening the tab, a reconnect, a server change) skip the request while the list is known
 * not to be supported. A manual refresh ({@link #refreshInternetRadioStations}) always sends it; when it succeeds
 * the waiting radio changes that were backed off are made due at once.
 *
 * <p>A change is also refused at save time when the list is known not to be supported: the outbox delivers every
 * queued radio change only after a fresh read of the station list, so such a change could never be delivered. The
 * stations stored on the device ({@code source = 'local'}) need no server and are never affected.
 *
 * <p>SYNC-002: an ok answer with an empty list ({@code {}} or {@code []} inside its container) is the server's
 * own empty list and empties its cache; an ok answer that says nothing about the stations is a failed
 * request (see {@link #getInternetRadioStations()}). The server is asked for the list, and a copy the HTTP cache
 * answers by itself is not taken; the saved stations belong to the server that was active; and where Ampache's
 * rule ({@link ServerPolicies#AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL}) is active a create or an update
 * without a home page sends a single space, which that server stores as an empty one.
 */
public class RadioRepository {
    // The operation names as they go on the wire, the keys of the capability records.
    private static final String OP_GET_INTERNET_RADIO_STATIONS = RadioCapabilities.LIST;
    private static final String OP_CREATE_INTERNET_RADIO_STATION = RadioCapabilities.CREATE;
    private static final String OP_UPDATE_INTERNET_RADIO_STATION = RadioCapabilities.UPDATE;
    private static final String OP_DELETE_INTERNET_RADIO_STATION = RadioCapabilities.DELETE;

    /** What Ampache stores as "no home page" and accepts where an empty or missing one fails (SYNC-002). */
    private static final String BLANK_HOME_PAGE = " ";

    @Nullable
    private OperationCapabilities capabilities;

    /** Where the profile of the active server is read for its rules; opened on first use, like the capabilities. */
    @Nullable
    private ServerProfileStore profiles;

    /** The id of the active server; read when a request is made, so an answer belongs to the server that was asked. */
    private final Supplier<String> activeServerId;
    private final com.gesaracino.cithara.library.sync.ServerChangeCounter changes;
    private final CacheWriter cacheWriter;
    /** Counts the writes to the radio cache that the epoch does not see; a list read that crossed one is not written (OBR-004). */
    private final com.gesaracino.cithara.library.radio.RadioRevision revision;
    private final DurableSubmitter durableSubmitter;

    @androidx.annotation.VisibleForTesting
    interface DurableSubmitter {
        void submit(String server, long epoch, String action, String id, String name, String stream,
                    String homepage, java.util.function.Consumer<Boolean> done);
    }

    @androidx.annotation.VisibleForTesting
    interface CacheWriter {
        void replace(String serverId, List<InternetRadioStationCache> stations);
    }

    @OptIn(markerClass = UnstableApi.class)
    private static void replaceCache(String serverId, List<InternetRadioStationCache> stations) {
        AppDatabase db = AppDatabase.getInstance();
        db.runInTransaction(() -> {
            db.internetRadioStationDao().deleteSubsonic(serverId);
            db.internetRadioStationDao().deleteSubsonic("");
            db.internetRadioStationDao().insertAllFor(serverId, stations);
        });
    }

    /** Production: the capabilities and the profile of the active server, opened on first use. */
    public RadioRepository() {
        this.activeServerId = ActiveServer::current;
        this.changes = LibraryGraph.INSTANCE.getServerChangeCounter();
        this.cacheWriter = RadioRepository::replaceCache;
        this.revision = LibraryGraph.INSTANCE.getRadioRevision();
        this.durableSubmitter = com.gesaracino.cithara.library.radio.RadioOutboxBridge::submit;
    }

    public RadioRepository(@NonNull OperationCapabilities capabilities) {
        this();
        this.capabilities = capabilities;
    }

    /**
     * For tests: the profile store and the active server id are given. Both stand for what the production
     * constructors read (the profile store of the app and {@link ActiveServer#current()}).
     */
    public RadioRepository(@NonNull OperationCapabilities capabilities, @NonNull ServerProfileStore profiles, @NonNull Supplier<String> activeServerId) {
        this(capabilities, profiles, activeServerId, LibraryGraph.INSTANCE.getServerChangeCounter());
    }

    @androidx.annotation.VisibleForTesting
    RadioRepository(@NonNull OperationCapabilities capabilities, @NonNull ServerProfileStore profiles, @NonNull Supplier<String> activeServerId, @NonNull com.gesaracino.cithara.library.sync.ServerChangeCounter changes) {
        this(capabilities, profiles, activeServerId, changes, RadioRepository::replaceCache);
    }

    @androidx.annotation.VisibleForTesting
    RadioRepository(@NonNull OperationCapabilities capabilities, @NonNull ServerProfileStore profiles, @NonNull Supplier<String> activeServerId, @NonNull com.gesaracino.cithara.library.sync.ServerChangeCounter changes, @NonNull CacheWriter cacheWriter) {
        this(capabilities, profiles, activeServerId, changes, cacheWriter,
                com.gesaracino.cithara.library.radio.RadioOutboxBridge::submit);
    }

    @androidx.annotation.VisibleForTesting
    RadioRepository(@NonNull OperationCapabilities capabilities, @NonNull ServerProfileStore profiles, @NonNull Supplier<String> activeServerId,
                    @NonNull com.gesaracino.cithara.library.sync.ServerChangeCounter changes, @NonNull CacheWriter cacheWriter,
                    @NonNull DurableSubmitter durableSubmitter) {
        this(capabilities, profiles, activeServerId, changes, cacheWriter, durableSubmitter, new com.gesaracino.cithara.library.radio.RadioRevision());
    }

    @androidx.annotation.VisibleForTesting
    RadioRepository(@NonNull OperationCapabilities capabilities, @NonNull ServerProfileStore profiles, @NonNull Supplier<String> activeServerId,
                    @NonNull com.gesaracino.cithara.library.sync.ServerChangeCounter changes, @NonNull CacheWriter cacheWriter,
                    @NonNull DurableSubmitter durableSubmitter, @NonNull com.gesaracino.cithara.library.radio.RadioRevision revision) {
        this.revision = revision;
        this.capabilities = capabilities;
        this.profiles = profiles;
        this.activeServerId = activeServerId;
        this.changes = changes;
        this.cacheWriter = cacheWriter;
        this.durableSubmitter = durableSubmitter;
    }

    /**
     * The key of the partition of the radio cache that belongs to the active server. An app with no active
     * server (nothing signed in, or a test that does not set one) uses {@code ''}, the partition of the
     * stations on the device and of the rows cached before schema 30.
     */
    @NonNull
    private String cacheServerId() {
        String id = activeServerId.get();
        return id == null ? "" : id;
    }

    /** A home page that is only white space is no home page: the list and the editor show it empty (Ampache gives " " back). */
    private static void dropBlankHomePages(List<InternetRadioStation> stations) {
        for (InternetRadioStation station : stations) {
            String homePage = station.getHomePageUrl();
            if (homePage != null && homePage.trim().isEmpty()) {
                station.setHomePageUrl(null);
            }
        }
    }

    /**
     * The capabilities of the active server, opened on first use so that building the repository needs no profile
     * store. Null when the store cannot be opened: then every operation is sent and none is recorded.
     */
    @Nullable
    private synchronized OperationCapabilities capabilities() {
        if (capabilities == null) {
            try {
                capabilities = RadioCapabilities.forActiveServer();
            } catch (RuntimeException e) {
                return null;
            }
        }
        return capabilities;
    }

    /** What is known of the operation for the active server; unknown when the capabilities cannot be opened. */
    private CapabilityState stateOf(String operation) {
        OperationCapabilities c = capabilities();
        return c == null ? CapabilityState.UNKNOWN : c.state(operation);
    }

    /**
     * The stations of a list answer that may replace the saved ones, or null when it says nothing
     * about them: not a live ok answer, no container, the list sent as {@code null}, or a station
     * without an id. An empty list is the server's own. Only a usable list is remembered as
     * supported, for the server that was asked ([serverId], taken before the request).
     */
    @Nullable
    private List<InternetRadioStation> usableStations(Response<ApiResponse> response, String serverId) {
        AnswerEvidence evidence = AnswerEvidenceClassifier.INSTANCE.classify(response);
        if (!(evidence instanceof AnswerEvidence.Ok)) return null;
        InternetRadioStations container = response.body().getSubsonicResponse().getInternetRadioStations();
        if (container == null || container.sentAsNull("internetRadioStation")) return null;
        List<InternetRadioStation> stations = new ArrayList<>();
        if (container.getInternetRadioStations() != null) stations.addAll(container.getInternetRadioStations());
        for (InternetRadioStation station : stations) {
            if (station == null || station.getId() == null || station.getId().trim().isEmpty()) return null;
        }
        OperationCapabilities c = capabilities();
        if (c != null && !serverId.isEmpty()) c.boundTo(serverId).record(OP_GET_INTERNET_RADIO_STATIONS, evidence);
        return stations;
    }

    /**
     * The stations of the active server, then the ones stored on the device, by name.
     *
     * While the device has a network the server is always asked. Without one nothing is sent, and a list the HTTP
     * cache answers is a failed request like any other. What each answer does to the cache of this server
     * (SYNC-002, F-24; the stations stored on the device are never touched):
     * - an ok answer with stations: the server's cached stations are replaced by them;
     * - an ok answer whose container holds none ({@code {}} or an empty list): the server has none, the cached
     *   ones are removed and the tab is empty;
     * - anything else (no network, an HTTP error, an answer that is not ok, an ok answer without the container,
     *   with the list sent as {@code null} or with a station without an id, a list known not to be supported):
     *   the cache is kept and shown as it is, so the tab works offline.
     *
     * The cache is kept per server: only the partition of the server that was active when the request was made is
     * read and replaced. Rows cached before schema 30 ({@code server_id = ''}, source subsonic) belong to no known
     * server: they are shown only while a failed request finds no cached station of this server (the first
     * offline start after the update), and are deleted by the first ok answer of any server, which refills the
     * cache of its own.
     */
    public MutableLiveData<List<InternetRadioStation>> getInternetRadioStations() {
        MutableLiveData<List<InternetRadioStation>> radioStation = new MutableLiveData<>(new ArrayList<>());
        loadInto(radioStation, false);
        return radioStation;
    }

    private void loadInto(MutableLiveData<List<InternetRadioStation>> radioStation, boolean retried) {
        final String serverId = cacheServerId();
        final long count = changes.current(serverId);
        final long rev = revision.current(serverId);
        final long read = revision.order(serverId).send();

        if (stateOf(OP_GET_INTERNET_RADIO_STATIONS) == CapabilityState.NOT_SUPPORTED) {
            // What a failed call gives: the stations of the device (and any cached ones).
            fallbackToCache(radioStation, serverId, count);
            return;
        }

        App.getSubsonicClientInstance(false)
                .getInternetRadioClient()
                .getInternetRadioStationsForDisplay()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (changes.current(serverId) != count) return;
                        final AtomicReference<List<InternetRadioStation>> usable = new AtomicReference<>();
                        if (!changes.deliverIfCurrent(serverId, count, () -> usable.set(usableStations(response, serverId)))) return;
                        List<InternetRadioStation> stations = usable.get();
                        if (stations != null) {
                            dropBlankHomePages(stations);
                            cacheAndMerge(radioStation, serverId, stations, count, rev, read, retried ? null : () -> loadInto(radioStation, true));
                        } else {
                            fallbackToCache(radioStation, serverId, count);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        fallbackToCache(radioStation, serverId, count);
                    }
                });
    }

    /**
     * The reporting variant of {@link #getInternetRadioStations()} for the Radio tab (AOS-8), which shows the saved
     * stations at once ({@link #readSavedStations}) and needs to know how the request ended. The cache is treated
     * exactly as the old signature treats it (SYNC-002). Nothing is returned through a {@code LiveData}: the
     * answer and the outcome come back on the main thread, one outcome per call, after the call returned.
     * <ul>
     *   <li>A failed call (no network, an HTTP error, a status other than ok, or an ok answer that says nothing
     *       about the stations, as above) changes nothing, delivers nothing and reports {@code true}.</li>
     *   <li>An ok answer replaces the cached stations of the server, delivers them with the stations of the
     *       device by name (an empty list when there are none) and reports {@code false}.</li>
     *   <li>A list that is known not to be supported (the API version or the documentation of the server) is
     *       not requested, and is an answer with nothing: the cached stations and the ones of the device are
     *       delivered as they are, and {@code false} is reported. Any answer that is not ok, an error 0 or a 404
     *       included, is a failure and is never remembered.</li>
     *   <li>An answer that arrives when another server is the active one is not shown (the cache of the
     *       server that was asked is still written) and reports {@code true}, like a failed load (D-10).</li>
     * </ul>
     *
     * @param onAnswered the stations to show, called before {@code onOutcome} reports {@code false}
     * @param onOutcome called once: true if the load failed, false if the server answered
     */
    public void getInternetRadioStations(@NonNull Consumer<List<InternetRadioStation>> onAnswered, @NonNull Consumer<Boolean> onOutcome) {
        load(false, onAnswered, onOutcome);
    }

    /**
     * The manual refresh (pull, long press): as {@link #getInternetRadioStations(Consumer, Consumer)}, but the
     * request is always sent, even for a list that is known not to be supported. A usable list is remembered as
     * supported and makes the waiting radio changes of the server that were backed off due at once; any failure
     * changes no capability.
     */
    public void refreshInternetRadioStations(@NonNull Consumer<List<InternetRadioStation>> onAnswered, @NonNull Consumer<Boolean> onOutcome) {
        load(true, onAnswered, onOutcome);
    }

    private void load(boolean manual, @NonNull Consumer<List<InternetRadioStation>> onAnswered, @NonNull Consumer<Boolean> onOutcome) {
        load(manual, onAnswered, onOutcome, false);
    }

    /** [retried]: this is the one repeat of a read that crossed a write to the radio cache (OBR-004). */
    private void load(boolean manual, @NonNull Consumer<List<InternetRadioStation>> onAnswered, @NonNull Consumer<Boolean> onOutcome, boolean retried) {
        final String serverId = cacheServerId();
        final long count = changes.current(serverId);
        final long rev = revision.current(serverId);
        final long read = revision.order(serverId).send();

        if (!manual && stateOf(OP_GET_INTERNET_RADIO_STATIONS) == CapabilityState.NOT_SUPPORTED) {
            answerFromSaved(serverId, count, onAnswered, onOutcome);
            return;
        }

        App.getSubsonicClientInstance(false)
                .getInternetRadioClient()
                .getInternetRadioStationsForDisplay()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (changes.current(serverId) != count) {
                            postToMain(() -> reportVoid(onOutcome));
                            return;
                        }
                        final AtomicReference<List<InternetRadioStation>> usable = new AtomicReference<>();
                        if (!changes.deliverIfCurrent(serverId, count, () -> {
                            usable.set(usableStations(response, serverId));
                            if (manual && usable.get() != null) releaseRadioRetries(serverId);
                        })) {
                            postToMain(() -> reportVoid(onOutcome));
                            return;
                        }
                        List<InternetRadioStation> stations = usable.get();
                        if (stations == null) {
                            // Only the HTTP cache answered, or the server answered without a list.
                            boolean cacheOnly = LoadOutcome.missedServer(response, manual);
                            postToMain(() -> {
                                if (cacheOnly) ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
                                else ListOutcome.report(onOutcome, ListAnswer.NO_LIST);
                            });
                        } else {
                            dropBlankHomePages(stations);
                            cacheAndMerge(serverId, stations, count, rev, read, retried ? null : () -> load(manual, onAnswered, onOutcome, true),
                                    merged -> deliver(serverId, merged, count, onAnswered, onOutcome), () -> postToMain(() -> reportVoid(onOutcome)));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        postToMain(() -> ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.of(t)));
                    }
                });
    }

    /**
     * The library in use changed meanwhile: the answer is not shown, and a pull says nothing.
     */
    private static void reportVoid(Consumer<Boolean> onOutcome) {
        ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.Void.INSTANCE);
    }

    /**
     * The server answered the list: its backed-off radio changes are due now and the outbox is asked to work.
     * Other kinds of change are left as they are.
     */
    @OptIn(markerClass = UnstableApi.class)
    private void releaseRadioRetries(String serverId) {
        if (serverId.isEmpty()) return;
        executeInBackground(() -> {
            try {
                AppDatabase.getInstance().outboxDao().makeKindRetryDue(serverId, RadioOutbox.KIND, System.currentTimeMillis());
                requestOutboxWork();
            } catch (RuntimeException e) {
                // The changes stay as they are: the next trigger of the outbox sends them.
            }
        });
    }

    @androidx.annotation.VisibleForTesting
    void executeInBackground(Runnable work) { new Thread(work).start(); }

    @androidx.annotation.VisibleForTesting
    void requestOutboxWork() { LibraryGraph.INSTANCE.requestOutboxWork(); }

    /**
     * The stations the Radio tab shows before the server answers: the cached stations of the active server (the
     * rows cached before schema 30 stand in while it has none), then the ones of the device, by name. The
     * read runs off the main thread and {@code onRead} is called once on the main thread, with an empty list
     * when nothing is saved. A copy read for a server that is no longer the active one is dropped: the callback
     * is not called. Nothing is written.
     *
     * <p>The caller must not show the copy over an answer that arrived after it asked: the read can end later.
     */
    public void readSavedStations(@NonNull Consumer<List<InternetRadioStation>> onRead) {
        final String serverId = cacheServerId();
        final long count = changes.current(serverId);
        new Thread(() -> {
            List<InternetRadioStation> saved = savedStations(serverId);
            postToMain(() -> changes.deliverIfCurrent(serverId, count, () -> {
                if (serverId.equals(cacheServerId())) onRead.accept(saved);
            }));
        }).start();
    }

    /** What "not supported" answers: the saved stations and the ones of the device, delivered as an answer. */
    private void answerFromSaved(String serverId, long count, Consumer<List<InternetRadioStation>> onAnswered, Consumer<Boolean> onOutcome) {
        new Thread(() -> {
            List<InternetRadioStation> saved = savedStations(serverId);
            deliver(serverId, saved, count, onAnswered, onOutcome);
        }).start();
    }

    /** Hands an answer to the caller on the main thread, unless the active server is no longer the one asked (D-10). */
    private void deliver(String serverId, List<InternetRadioStation> stations, long count, Consumer<List<InternetRadioStation>> onAnswered, Consumer<Boolean> onOutcome) {
        postToMain(() -> {
            if (!changes.deliverIfCurrent(serverId, count, () -> {
                if (!serverId.equals(cacheServerId())) { onOutcome.accept(true); return; }
                onAnswered.accept(stations);
                onOutcome.accept(false);
            })) onOutcome.accept(true);
        });
    }

    @androidx.annotation.VisibleForTesting
    void postToMain(Runnable work) {
        new Handler(Looper.getMainLooper()).post(work);
    }

    /**
     * Replaces the cached stations of the server with the answer (in one transaction, so a failure keeps the old
     * ones), shows them with the stations of the device, then fetches their covers.
     */
    private void cacheAndMerge(MutableLiveData<List<InternetRadioStation>> liveData, String serverId, List<InternetRadioStation> subsonicStations, long count, long rev, long read, Runnable repeat) {
        cacheAndMerge(serverId, subsonicStations, count, rev, read, repeat, list -> postToMain(() -> changes.deliverIfCurrent(serverId, count, () -> liveData.setValue(list))), () -> {});
    }

    /** The same, handing the list to {@code deliver} (on the thread of the work, before the covers are fetched). */
    @androidx.annotation.VisibleForTesting
    void executeCacheWrite(Runnable work) { new Thread(work).start(); }

    private void cacheAndMerge(String serverId, List<InternetRadioStation> subsonicStations, long count, long rev, long read, Runnable repeat,
                               Consumer<List<InternetRadioStation>> deliver, Runnable stale) {
        executeCacheWrite(() -> {
            AppDatabase db = AppDatabase.getInstance();
            List<InternetRadioStationCache> cacheList = subsonicStations.stream()
                    .map(InternetRadioStationCache::new)
                    .collect(Collectors.toList());
            // The counter is bumped inside the same fence by every writer of the cache, so this check is exact: an older answer
            // is not written; it is requested once more, and if that one crosses a write too it is dropped (OBR-004).
            final boolean[] crossed = {false};
            // The list of a read sent later is already saved: this one is not written over it.
            final boolean[] overtaken = {false};
            boolean committed = changes.commitIfCurrent(serverId, count, () -> {
                if (revision.current(serverId) != rev) crossed[0] = true;
                else if (!revision.order(serverId).use(read)) overtaken[0] = true;
                else cacheWriter.replace(serverId, cacheList);
            });
            if (crossed[0] && repeat != null) { repeat.run(); return; }
            if (!committed || crossed[0]) { stale.run(); return; }

            if (changes.current(serverId) != count) { stale.run(); return; }
            // The newer list is there: it answers this read too.
            if (overtaken[0]) { deliver.accept(savedStations(serverId)); return; }
            List<InternetRadioStation> merged = new ArrayList<>(subsonicStations);
            for (InternetRadioStationCache local : db.internetRadioStationDao().getLocal()) {
                merged.add(local.toInternetRadioStation());
            }
            merged = pendingOverlay(serverId, merged);
            sortByName(merged);
            deliver.accept(merged);

            for (InternetRadioStationCache cache : cacheList) {
                if (cache.getCoverArtUrl() != null && !cache.getCoverArtUrl().isEmpty()) {
                    RadioCoverArtDownloader.downloadCoverArt(cache.getId(), cache.getCoverArtUrl());
                }
            }
        });
    }

    /** The cached stations of the server and the ones of the device; nothing is posted when there are none. */
    private void fallbackToCache(MutableLiveData<List<InternetRadioStation>> liveData, String serverId, long count) {
        new Thread(() -> {
            List<InternetRadioStation> cached = savedStations(serverId);
            if (!cached.isEmpty()) postToMain(() -> changes.deliverIfCurrent(serverId, count, () -> liveData.setValue(cached)));
        }).start();
    }

    /**
     * The saved stations of the server (the rows cached before schema 30 stand in while it has none) and the ones
     * of the device, by name, with the changes still waiting to be sent applied. Reads the database and sends no
     * request: not for the main thread. Public for the car, which shows these stations when the server cannot be asked.
     */
    public List<InternetRadioStation> savedStations(String serverId) {
        InternetRadioStationDao dao = AppDatabase.getInstance().internetRadioStationDao();
        Map<String, InternetRadioStationCache> byId = new LinkedHashMap<>();
        for (InternetRadioStationCache cache : dao.getAll(serverId)) {
            if (!InternetRadioStationCache.SOURCE_LOCAL.equals(cache.getSource())) byId.put(cache.getId(), cache);
        }
        if (byId.isEmpty() && !serverId.isEmpty()) {
            // Nothing cached for this server yet: the rows of before schema 30 stand in until a request is answered.
            for (InternetRadioStationCache cache : dao.getAll("")) {
                if (!InternetRadioStationCache.SOURCE_LOCAL.equals(cache.getSource())) byId.put(cache.getId(), cache);
            }
        }
        for (InternetRadioStationCache cache : dao.getLocal()) {
            byId.put(cache.getId(), cache);
        }
        List<InternetRadioStation> saved = byId.values().stream()
                .map(InternetRadioStationCache::toInternetRadioStation)
                .collect(Collectors.toList());
        dropBlankHomePages(saved);
        saved = pendingOverlay(serverId, saved);
        sortByName(saved);
        return saved;
    }

    private List<InternetRadioStation> pendingOverlay(String serverId, List<InternetRadioStation> stations) {
        if (serverId.isEmpty() || AppDatabase.getInstance().outboxDao() == null) return stations;
        List<InternetRadioStation> result = new ArrayList<>(com.gesaracino.cithara.library.radio.RadioOutbox.overlay(AppDatabase.getInstance(), serverId, stations));
        long epoch = changes.current(serverId);
        for (InternetRadioStation station : result) {
            if (!isLocalStation(station.getId())) {
                station.setOwnerServerId(serverId);
                station.setOwnerEpoch(epoch);
            }
        }
        return result;
    }

    private void sortByName(List<InternetRadioStation> stations) {
        stations.sort(Comparator.comparing(
                station -> station.getName() == null ? "" : station.getName(),
                String.CASE_INSENSITIVE_ORDER));
    }

    public void createLocalStation(String name, String streamUrl, String homepageUrl, String coverArtUrl, Runnable onComplete) {
        new Thread(() -> {
            String id = "local_" + UUID.randomUUID().toString();
            InternetRadioStationCache cache = new InternetRadioStationCache();
            cache.setId(id);
            cache.setName(name);
            cache.setStreamUrl(streamUrl);
            cache.setHomePageUrl(homepageUrl);
            cache.setSource(InternetRadioStationCache.SOURCE_LOCAL);
            cache.setCoverArtUrl(coverArtUrl);

            AppDatabase.getInstance().internetRadioStationDao().insert(cache);

            if (coverArtUrl != null && !coverArtUrl.isEmpty()) {
                RadioCoverArtDownloader.downloadCoverArt(id, coverArtUrl);
            }

            if (onComplete != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(onComplete);
            }
        }).start();
    }

    public void updateLocalStation(String id, String name, String streamUrl, String homepageUrl, String coverArtUrl, Runnable onComplete) {
        new Thread(() -> {
            AppDatabase db = AppDatabase.getInstance();
            InternetRadioStationCache cache = db.internetRadioStationDao().getById(id);
            if (cache != null) {
                cache.setName(name);
                cache.setStreamUrl(streamUrl);
                cache.setHomePageUrl(homepageUrl);
                cache.setCoverArtUrl(coverArtUrl);
                db.internetRadioStationDao().update(cache);

                if (coverArtUrl != null && !coverArtUrl.isEmpty()) {
                    RadioCoverArtDownloader.downloadCoverArt(id, coverArtUrl);
                }
            }

            if (onComplete != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(onComplete);
            }
        }).start();
    }

    public void deleteLocalStation(String id, Runnable onComplete) {
        new Thread(() -> {
            AppDatabase.getInstance().internetRadioStationDao().deleteById(id);
            RadioCoverArtDownloader.deleteCoverArt(id);

            if (onComplete != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(onComplete);
            }
        }).start();
    }

    public boolean isLocalStation(String stationId) {
        return stationId != null && stationId.startsWith("local_");
    }

    /**
     * What the server answered to a create, update or delete of a station, without the wire types: the
     * caller decides what to show. {@link #getMessage()} is the server's own text for
     * {@link Kind#SERVER_MESSAGE} (it can be null, as the server sent it) and the transport's text for
     * {@link Kind#NETWORK_ERROR}; {@link #getHttpCode()} is set for {@link Kind#HTTP_ERROR}.
     */
    public static final class WriteResult {
        public enum Kind {
            /** The server accepted the change. */
            OK,
            /** The intent is saved on this device and waiting for the server. */
            PENDING,
            /** Nothing was saved: the server's API version or documentation says it does not manage radio stations. */
            NOT_SUPPORTED,
            /** The server refused with a message of its own. */
            SERVER_MESSAGE,
            /** The server refused without saying why. */
            SERVER_ERROR_UNKNOWN,
            /** A non-success HTTP status, or a success without a body. */
            HTTP_ERROR,
            /** The request did not complete. */
            NETWORK_ERROR,
            /** The answer was neither ok nor failed: nothing to report. */
            NO_ANSWER
        }

        private final Kind kind;
        private final int httpCode;
        private final String message;

        private WriteResult(Kind kind, int httpCode, String message) {
            this.kind = kind;
            this.httpCode = httpCode;
            this.message = message;
        }

        public Kind getKind() { return kind; }
        public int getHttpCode() { return httpCode; }
        public String getMessage() { return message; }
    }

    /** Receives the answer to a write, on the thread the HTTP client calls back on. */
    public interface WriteListener {
        void onResult(@NonNull WriteResult result);
    }

    public void createInternetRadioStation(String name, String streamURL, String homepageURL, WriteListener listener) {
        enqueueDurable(OP_CREATE_INTERNET_RADIO_STATION, "create", null, name, streamURL, homepageURL, listener);
    }

    public void updateInternetRadioStation(String id, String name, String streamURL, String homepageURL, WriteListener listener) {
        enqueueDurable(OP_UPDATE_INTERNET_RADIO_STATION, "update", id, name, streamURL, homepageURL, listener);
    }

    public void deleteInternetRadioStation(String id, WriteListener listener) {
        enqueueDurable(OP_DELETE_INTERNET_RADIO_STATION, "delete", id, null, null, null, listener);
    }

    private void enqueueDurable(String operation, String action, String id, String name, String stream,
                                String homepage, WriteListener listener) {
        // The outbox delivers every queued radio change only after a fresh read of the station list, so a change
        // for a server whose list is known not to be supported could never be delivered: refuse it at once and
        // spare a saved change that cannot succeed. An operation that is not known to be missing (unknown, or
        // supported) is saved and queued, and a failure of the server is dealt with at delivery.
        if (stateOf(operation) == CapabilityState.NOT_SUPPORTED || stateOf(OP_GET_INTERNET_RADIO_STATIONS) == CapabilityState.NOT_SUPPORTED) {
            postToMain(() -> listener.onResult(new WriteResult(WriteResult.Kind.NOT_SUPPORTED, 0, null)));
            return;
        }
        String server = activeServerId.get();
        if (server == null || server.isEmpty()) {
            postToMain(() -> listener.onResult(new WriteResult(WriteResult.Kind.SERVER_ERROR_UNKNOWN, 0, null)));
            return;
        }
        long epoch = changes.current(server);
        durableSubmitter.submit(server, epoch, action, id, name, stream, homepage,
                saved -> listener.onResult(new WriteResult(saved ? WriteResult.Kind.PENDING : WriteResult.Kind.SERVER_ERROR_UNKNOWN, 0, null)));
    }
}
