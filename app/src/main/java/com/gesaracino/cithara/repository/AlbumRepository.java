package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import android.util.Log;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.library.dao.YearRange;
import com.gesaracino.cithara.interfaces.DecadesCallback;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.album.AlbumListState;
import com.gesaracino.cithara.library.starred.StarredRepository;
import com.gesaracino.cithara.library.starred.StarredState;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.AlbumInfo;
import com.gesaracino.cithara.subsonic.models.AlbumList2;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.util.Constants.SeedType;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import java.util.function.Supplier;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class AlbumRepository {
    /** The year range of the cached catalogue of the active server, see {@link #getDecades(Consumer)}. */
    private final Supplier<LiveData<YearRange>> catalogueYears;
    /** Requests the regular, non-forced revalidation of the catalogue. */
    private final Runnable requestCatalogueSync;

    /** The rule of the links to an album, see {@link SavedLinkLookup}. */
    private final SavedLinkLookup<AlbumID3> linkLookup;

    public AlbumRepository() {
        // Resolved when used: nothing touches the library graph while the repository is built.
        this(() -> LibraryGraph.getAlbumRepository().catalogueYearRangeLiveData(),
                () -> LibraryGraph.getAlbumRepository().refreshCatalogueAsync(false), null);
    }

    /** For tests: the cached years and the sync request are given. */
    AlbumRepository(Supplier<LiveData<YearRange>> catalogueYears, Runnable requestCatalogueSync) {
        this(catalogueYears, requestCatalogueSync, null);
    }

    /** For tests: the rule of the links to an album, with its collaborators given. */
    @androidx.annotation.VisibleForTesting
    public AlbumRepository(@NonNull SavedLinkLookup<AlbumID3> linkLookup) {
        this(() -> null, () -> { }, linkLookup);
    }

    private AlbumRepository(Supplier<LiveData<YearRange>> catalogueYears, Runnable requestCatalogueSync,
                            @Nullable SavedLinkLookup<AlbumID3> linkLookup) {
        this.catalogueYears = catalogueYears;
        this.requestCatalogueSync = requestCatalogueSync;
        this.linkLookup = linkLookup != null ? linkLookup
                : new SavedLinkLookup<>(com.gesaracino.cithara.ui.feedback.OfflineNotice::isOffline,
                        this::askServerForAlbum, AlbumRepository::readSavedAlbum);
    }

    public MutableLiveData<List<AlbumID3>> getAlbums(String type, int size, Integer fromYear, Integer toYear) {
        return loadAlbums(type, size, fromYear, toYear, false, null, false);
    }

    /**
     * Reporting mode: like {@link #getAlbums(String, int, Integer, Integer)}, except that the
     * LiveData has no initial value and a failure posts nothing (the old one posts an empty list).
     * So a caller that already has a list sees nothing change until the server has answered, and
     * keeps its list when the call fails.
     *
     * @param onOutcome called once, on the main thread, when the call ends: true if it failed,
     *                  false if the server answered (also with no albums). An ok answer
     *                  without a usable list is a failure. May be null.
     */
    public MutableLiveData<List<AlbumID3>> getAlbums(String type, int size, Integer fromYear, Integer toYear, @Nullable Consumer<Boolean> onOutcome) {
        return getAlbums(type, size, fromYear, toYear, false, onOutcome);
    }

    /**
     * As {@link #getAlbums(String, int, Integer, Integer, Consumer)}; with {@code fromServer} (a pull) only an
     * answer of the server counts, one of the HTTP cache is a failure.
     */
    public MutableLiveData<List<AlbumID3>> getAlbums(String type, int size, Integer fromYear, Integer toYear, boolean fromServer,
                                                    @Nullable Consumer<Boolean> onOutcome) {
        return loadAlbums(type, size, fromYear, toYear, fromServer, onOutcome, true);
    }

    private MutableLiveData<List<AlbumID3>> loadAlbums(String type, int size, Integer fromYear, Integer toYear, boolean fromServer,
                                                       @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<AlbumID3>> listLiveAlbums = reporting ? new MutableLiveData<>() : new MutableLiveData<>(new ArrayList<>());

        albumListCall(type, size, fromYear, toYear, fromServer)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        List<AlbumID3> albums = LoadOutcome.missedServer(response, fromServer) ? null : usableAlbums(response);
                        // An ok answer without a usable list says nothing about the albums.
                        boolean failed = albums == null || LoadOutcome.isFailure(response, null);
                        if (albums != null) {
                            listLiveAlbums.setValue(albums);
                        } else {
                            Log.e("AlbumRepository", "API Error on getAlbums. HTTP Code: " + response.code());
                            if (!reporting) {
                                listLiveAlbums.setValue(new ArrayList<>());
                            }
                        }
                        if (failed && !LoadOutcome.missedServer(response, fromServer) && !LoadOutcome.isFailure(response, null)) {
                            ListOutcome.report(onOutcome, ListAnswer.NO_LIST);
                        } else {
                            LoadOutcome.report(onOutcome, response, null, fromServer);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e("AlbumRepository", "Network Failure on getAlbums: " + t.getMessage());
                        if (!reporting) listLiveAlbums.setValue(new ArrayList<>());
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return listLiveAlbums;
    }

    /** The getAlbumList2 request of the active server and music folder; {@code fromServer} takes the variant the cache never answers. */
    private static Call<ApiResponse> albumListCall(String type, int size, Integer fromYear, Integer toYear, boolean fromServer) {
        com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient client = App.getSubsonicClientInstance(false).getAlbumSongListClient();
        return fromServer
                ? client.getAlbumList2ForSync(type, size, 0, fromYear, toYear)
                : client.getAlbumList2(type, size, 0, fromYear, toYear);
    }

    /**
     * The albums of a getAlbumList2 answer, or null when it holds no usable list (see
     * {@code AlbumList2.usableAlbums}). An answer of an empty list is an empty list, not null.
     */
    @Nullable
    private static List<AlbumID3> usableAlbums(@NonNull Response<ApiResponse> response) {
        if (!response.isSuccessful() || response.body() == null || response.body().getSubsonicResponse() == null) return null;
        AlbumList2 list = response.body().getSubsonicResponse().getAlbumList2();
        return list == null ? null : list.usableAlbums();
    }

    /**
     * The starred albums of the active server, from the library cache (stale-while-revalidate,
     * or network-only without a library cache; see StarredRepository). Starts with an empty list,
     * then follows the cache.
     *
     * @param random false: all of them, newest star first. true: a random sample of {@code size},
     *               picked with a fresh seed per call, posted once its load has settled.
     *               Every list posted is a copy, so a caller may change it (shuffle, filter).
     */
    public MutableLiveData<List<AlbumID3>> getStarredAlbums(boolean random, int size) {
        MediatorLiveData<List<AlbumID3>> starredAlbums = new MediatorLiveData<>();
        starredAlbums.setValue(new ArrayList<>());

        StarredRepository starred = LibraryGraph.getStarredRepository();
        if (random) {
            starredAlbums.addSource(starred.starredAlbumsSampleLiveData(size, new Random().nextLong()), state -> {
                if (state.getSettled()) starredAlbums.setValue(new ArrayList<>(state.getItems()));
            });
        } else {
            starredAlbums.addSource(starred.starredAlbumsLiveData(), items -> starredAlbums.setValue(new ArrayList<>(items)));
        }
        return starredAlbums;
    }

    /**
     * The saved snapshot of an album list ({@code recent}, {@code frequent} or {@code newest}, the
     * top 20 in the server's order, or {@code newReleases}, this year's 20 newest albums: what Home
     * shows, for the active server and music folder), with the outcome of the load that fills it. Observing it also starts the
     * regular revalidation of that snapshot (at most once an hour). Nothing is loaded until the
     * LiveData is observed. The album list page shows it until the server's longer list arrives.
     */
    public LiveData<AlbumListState> getSavedAlbumList(String type) {
        return LibraryGraph.getAlbumRepository().albumListStateLiveData(type);
    }

    /**
     * The starred albums of the active server with the outcome of their load, newest star first:
     * the same saved copy and revalidation as {@link #getStarredAlbums}, plus whether the last
     * load failed and whether the first load of an empty copy has an answer (the starred album
     * list page). Nothing is loaded until the LiveData is observed.
     */
    public LiveData<StarredState<AlbumID3>> getStarredAlbumsState() {
        return LibraryGraph.getStarredRepository().starredAlbumsStateLiveData();
    }

    /** Asks the server for the starred data again, with no outcome (the reload after a reconnect). */
    public void reloadStarredAlbums() {
        LibraryGraph.getStarredRepository().refreshAsync(true);
    }

    /**
     * A user-forced reload of the starred data: like {@link #reloadStarredAlbums()}, and the
     * outcome comes to {@code callback} on the main thread, exactly once.
     */
    public void reloadStarredAlbums(Consumer<SyncOutcome> callback) {
        LibraryGraph.getStarredRepository().refreshForcedAsync(callback);
    }

    /**
     * Sends the rating and tells {@code onOutcome}, on the main thread, what the answer means
     * ({@link RatingAnswer}): {@link ApiOutcome.Ok} only when the server stored it. Called exactly once.
     */
    public void setRating(String id, int rating, Consumer<ApiOutcome> onOutcome) {
        App.getSubsonicClientInstance(false)
                .getMediaAnnotationClient()
                .setRating(id, rating)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        onOutcome.accept(RatingAnswer.outcome(response));
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        onOutcome.accept(RatingAnswer.outcome(t));
                    }
                });
    }

    public MutableLiveData<List<Child>> getAlbumTracks(String id) {
        MutableLiveData<List<Child>> albumTracks = new MutableLiveData<>();
        getAlbumTracks(id, albumTracks::setValue);
        return albumTracks;
    }

    /**
     * The tracks for a screen that reads them as it opens (an item sheet). Online it asks the server,
     * as {@link #getAlbumTracks(String)}. Offline ({@code offline}: no network, or the server
     * unreachable) it sends no request: it reads the phone's copy at once and posts it, or an empty
     * list when none is saved (R2-3).
     */
    public MutableLiveData<List<Child>> getAlbumTracks(String id, boolean offline) {
        if (!offline) return getAlbumTracks(id);

        MutableLiveData<List<Child>> albumTracks = new MutableLiveData<>();
        getSavedAlbumTracks(id, albumTracks::setValue, () -> albumTracks.setValue(Collections.emptyList()));
        return albumTracks;
    }

    /**
     * Callback-based album fetch that always reports. When the request fails it reports the cached
     * tracks of the album, or an empty list if there are none.
     */
    public void getAlbumTracks(String id, Consumer<List<Child>> onResult) {
        getAlbumTracks(id, onResult, () -> onResult.accept(Collections.emptyList()));
    }

    /**
     * Callback-based album fetch that reports a failed request through onFailed instead of an empty list.
     * A failed request first falls back to the cached tracks of the album (reported through onResult);
     * onFailed runs only if there are none.
     */
    public void getAlbumTracks(String id, Consumer<List<Child>> onResult, Runnable onFailed) {
        getAlbumTracksOrGone(id, onResult, onFailed, onFailed);
    }

    /**
     * As {@link #getAlbumTracks(String, Consumer, Runnable)}, telling a failure apart from the server
     * saying the album no longer exists. The request runs with the client's own timeouts and is never
     * cut short, so a slow server is not taken for a silent one: a failed request reports the cached
     * tracks through onResult, or {@code onUnreachable} when none are saved; {@code onGone} runs when
     * the server said the album no longer exists.
     */
    public void getAlbumTracksOrGone(String id, Consumer<List<Child>> onResult,
                                     Runnable onGone, Runnable onUnreachable) {
        getAlbumTracksOrGone(id, onResult, onGone, onResult, onUnreachable);
    }

    /**
     * As the four-argument form, but the saved copy that stands in for a failed request goes to
     * {@code onSaved}, apart from a real answer in {@code onResult}: a caller must not take a copy
     * that may hold nothing playable for what the server said.
     */
    public void getAlbumTracksOrGone(String id, Consumer<List<Child>> onResult, Runnable onGone,
                                     Consumer<List<Child>> onSaved, Runnable onUnreachable) {
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getAlbum(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (AlbumCacheFallback.shouldFallBack(response, null)) {
                            fallBackToCachedTracks(id, onSaved, onUnreachable);
                            return;
                        }
                        if (response.body().getSubsonicResponse().getAlbum() == null) {
                            // Error 70, album gone: no fallback, report the failure as before (D-10).
                            onGone.run();
                            return;
                        }
                        List<Child> tracks = new ArrayList<>();
                        if (response.body().getSubsonicResponse().getAlbum().getSongs() != null) {
                            tracks.addAll(response.body().getSubsonicResponse().getAlbum().getSongs());
                        }
                        onResult.accept(tracks);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        fallBackToCachedTracks(id, onSaved, onUnreachable);
                    }
                });
    }

    /** Read-only fallback (D-5): cached tracks to onResult, or onFailed when the cache has none. */
    private void fallBackToCachedTracks(String id, Consumer<List<Child>> onResult, Runnable onFailed) {
        getSavedAlbumTracks(id, onResult, onFailed);
    }

    /**
     * The phone's copy of the album's tracks, with no request: to onResult, or onFailed when none
     * are saved. The same read as the fallback of a failed request.
     */
    public void getSavedAlbumTracks(String id, Consumer<List<Child>> onResult, Runnable onFailed) {
        try {
            LibraryGraph.getAlbumRepository().cachedAlbumTracksAsync(id, cached -> {
                if (cached == null || cached.isEmpty()) {
                    onFailed.run();
                } else {
                    onResult.accept(cached);
                }
            });
        } catch (RuntimeException e) {
            Log.e("AlbumRepository", "Cached album tracks unavailable: " + e.getClass().getSimpleName());
            onFailed.run();
        }
    }

    /** The album, from the server or, when the request fails, from the library cache. Without either it never emits. */
    public MutableLiveData<AlbumID3> getAlbum(String id) {
        MutableLiveData<AlbumID3> album = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getAlbum(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (AlbumCacheFallback.shouldFallBack(response, null)) {
                            fallBackToCachedAlbum(id, album);
                            return;
                        }
                        // Error 70, album gone: no fallback and nothing is set, as before (D-10).
                        if (response.body().getSubsonicResponse().getAlbum() != null) {
                            album.setValue(response.body().getSubsonicResponse().getAlbum());
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        fallBackToCachedAlbum(id, album);
                    }
                });

        return album;
    }

    /**
     * For the asset link navigator: always delivers exactly one outcome, unlike {@link #getAlbum}
     * which stays silent when the album is gone or the call fails. Gone (error 70, or an "ok" answer
     * with no songs) is NOT_FOUND. When the call cannot be checked the cached album, if any, is
     * FOUND (as {@link #getAlbum} would show it), otherwise UNREACHABLE. While offline the server is
     * not asked: the cached album is used (see {@link SavedLinkLookup}).
     */
    public MutableLiveData<AssetLookup<AlbumID3>> lookupAlbum(String id) {
        MutableLiveData<AssetLookup<AlbumID3>> result = new MutableLiveData<>();
        linkLookup.lookup(id, result::setValue);
        return result;
    }

    /** The server half of {@link #lookupAlbum}: one request, always one classified answer. */
    private void askServerForAlbum(String id, Consumer<AssetLookup<AlbumID3>> deliver) {
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getAlbum(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        deliver.accept(AssetLookup.classify(response, null, AssetLookup::albumWithSongs));
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        deliver.accept(AssetLookup.unreachable());
                    }
                });
    }

    /** The saved half of {@link #lookupAlbum}: the cached album of the active server, or null. */
    private static void readSavedAlbum(String id, Consumer<AlbumID3> deliver) {
        try {
            LibraryGraph.getAlbumRepository().cachedAlbumAsync(id, deliver);
        } catch (RuntimeException e) {
            Log.e("AlbumRepository", "Cached album unavailable: " + e.getClass().getSimpleName());
            deliver.accept(null);
        }
    }

    /** Read-only fallback (D-5): sets the cached album if there is one, otherwise leaves the LiveData untouched. */
    private void fallBackToCachedAlbum(String id, MutableLiveData<AlbumID3> album) {
        try {
            LibraryGraph.getAlbumRepository().cachedAlbumAsync(id, cached -> {
                if (cached != null) album.setValue(cached);
            });
        } catch (RuntimeException e) {
            Log.e("AlbumRepository", "Cached album unavailable: " + e.getClass().getSimpleName());
        }
    }

    public MutableLiveData<AlbumInfo> getAlbumInfo(String id) {
        return loadAlbumInfo(id, null, false);
    }

    /**
     * Reporting mode: like {@link #getAlbumInfo(String)}, except that only an answer that may
     * replace the saved notes is posted ({@link LoadOutcome#savable}; an empty info is an answer
     * with nothing), a failed call posts nothing, and the outcome is reported.
     *
     * @param onOutcome called once, on the main thread, after the info was posted: true if the call
     *                  failed (transport, non-2xx, "not supported" included, no body, no envelope,
     *                  status other than ok, no info in the answer, or an answer of the HTTP cache
     *                  alone), false if the server answered. May be null.
     */
    public MutableLiveData<AlbumInfo> getAlbumInfo(String id, @Nullable Consumer<Boolean> onOutcome) {
        return loadAlbumInfo(id, onOutcome, true);
    }

    private MutableLiveData<AlbumInfo> loadAlbumInfo(String id, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<AlbumInfo> albumInfo = new MutableLiveData<>();

        com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient client = App.getSubsonicClientInstance(false).getBrowsingClient();
        // The reporting mode may replace the saved notes: it asks the server, whatever the cache holds.
        (reporting ? client.getAlbumInfo2ForRefresh(id) : client.getAlbumInfo2(id))
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        AlbumInfo info;
                        if (reporting) {
                            info = LoadOutcome.savable(response, SubsonicResponse::getAlbumInfo, null);
                        } else {
                            info = response.isSuccessful() && response.body() != null
                                    && response.body().getSubsonicResponse() != null
                                    ? response.body().getSubsonicResponse().getAlbumInfo() : null;
                        }
                        if (info != null) albumInfo.setValue(info);
                        if (reporting && info == null) LoadOutcome.reportNoItem(onOutcome, response);
                        else LoadOutcome.report(onOutcome, false);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return albumInfo;
    }

    public MutableLiveData<List<Child>> getInstantMix(AlbumID3 album, int count) {
        // Delegate to the centralized SongRepository
        return new SongRepository().getInstantMix(album.getId(), SeedType.ALBUM, count);
    }

    /**
     * Reporting mode of {@link #getInstantMix(AlbumID3, int)}: ends once, as
     * {@link SongRepository#getInstantMixReporting} does (a failure posts nothing and reports true;
     * an answer posts the mix, empty when there are no songs, and reports false).
     */
    public MutableLiveData<List<Child>> getInstantMixReporting(AlbumID3 album, int count, @Nullable Consumer<Boolean> onOutcome) {
        return new SongRepository().getInstantMixReporting(album.getId(), SeedType.ALBUM, count, onOutcome);
    }


    public MutableLiveData<List<Integer>> getDecades() {
        return getDecades(null);
    }

    /**
     * Flashback's decades, from the first year to the last year, every ten years.
     *
     * The years come from the cached album catalogue of the active server and music folder (one
     * aggregate query, {@code LibraryAlbumDao.observeYearRange}), which works offline and is the
     * same on every server. The result is observed: when the catalogue fills (or changes) the
     * decades follow, and the first answer of Room decides what to do:
     * <ul>
     *   <li>the catalogue has albums with a year: the decades are posted at once, no request is made;</li>
     *   <li>it has none (never synced, empty, another folder not synced yet): the one regular,
     *   non-forced revalidation of the catalogue is requested (the same unit the Library tab and the
     *   background refresh run; nothing is started if it is fresh or in its failure cool-down), and
     *   meanwhile the decades come from two getAlbumList2 calls (the oldest and the newest album), one
     *   after the other, as before. That fallback is right on the servers that honour a reversed year
     *   range; Gonic and Ampache do not (LIB-004), so it shows one decade or none there, until the
     *   catalogue arrives and replaces it.</li>
     * </ul>
     * The fallback is failed when either call failed (transport failure, non-2xx, status other than
     * ok, no usable album list); it is not failed when the server answered both, even with no albums
     * at all (then no decades are posted, as before). The outcome is reported once, when the load has ended; a
     * catalogue that arrives after a failed fallback reports "not failed" once more.
     *
     * @param onOutcome called on the main thread, as described above. May be null.
     */
    public MutableLiveData<List<Integer>> getDecades(@Nullable Consumer<Boolean> onOutcome) {
        return getDecades(false, onOutcome);
    }

    /**
     * As {@link #getDecades(Consumer)}; with {@code fromServer} (a pull) the two getAlbumList2 calls of the
     * fallback, when it is needed, count only with an answer of the server.
     */
    public MutableLiveData<List<Integer>> getDecades(boolean fromServer, @Nullable Consumer<Boolean> onOutcome) {
        MediatorLiveData<List<Integer>> decades = new MediatorLiveData<>();
        // The outcome reported so far (null: none yet), and whether the decades come from the catalogue.
        Boolean[] reported = {null};
        boolean[] fromCatalogue = {false};
        NoListReason[] why = {null};
        Consumer<Boolean> finish = new ListOutcome(reason -> why[0] = reason, answer -> {
            if (reported[0] != null) return;
            reported[0] = answer != ListAnswer.LIST;
            ListOutcome.report(onOutcome, answer, why[0]);
        });
        boolean[] fallbackStarted = {false};

        decades.addSource(catalogueYears.get(), range -> {
            if (range != null && range.getHasYears()) {
                List<Integer> cached = decadesBetween(range.getMinYear(), range.getMaxYear());
                fromCatalogue[0] = true;
                if (!cached.equals(decades.getValue())) decades.setValue(cached);
                // The section has its decades, also after a failed fallback; an answered fallback has said so already.
                if (!Boolean.FALSE.equals(reported[0])) {
                    reported[0] = false;
                    ListOutcome.report(onOutcome, ListAnswer.LIST, NoListReason.NotAsked.INSTANCE);
                }
            } else if (!fallbackStarted[0]) {
                fallbackStarted[0] = true;
                requestCatalogueSync.run();
                loadDecadesFromServer(decades, fromCatalogue, fromServer, finish);
            }
        });

        return decades;
    }

    /** Every decade from the one of {@code first} to the one of {@code last}, oldest first. */
    static List<Integer> decadesBetween(int first, int last) {
        List<Integer> decadeList = new ArrayList<>();
        int startDecade = first - (first % 10);
        int lastDecade = last - (last % 10);
        while (startDecade <= lastDecade) {
            decadeList.add(startDecade);
            startDecade = startDecade + 10;
        }
        return decadeList;
    }

    private void loadDecadesFromServer(MutableLiveData<List<Integer>> decades, boolean[] fromCatalogue, boolean fromServer, Consumer<Boolean> finish) {
        getFirstAlbum(fromServer, finish, new DecadesCallback() {
            @Override
            public void onLoadYear(int first) {
                getLastAlbum(fromServer, finish, new DecadesCallback() {
                    @Override
                    public void onLoadYear(int last) {
                        // The catalogue may have answered while the requests were on their way: it wins.
                        if (first != -1 && last != -1 && !fromCatalogue[0]) {
                            decades.setValue(decadesBetween(first, last));
                        }
                        // A failed call has reported already (and later reports are ignored), so this
                        // is the answered case, with or without albums.
                        finish.accept(false);
                    }
                });
            }
        });
    }

    /** {@code finish} gets the outcome when the load stops here: the call failed, or there is no album. */
    private void getFirstAlbum(boolean fromServer, Consumer<Boolean> finish, DecadesCallback callback) {
        albumListCall("byYear", 1, 1900, Calendar.getInstance().get(Calendar.YEAR), fromServer)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        List<AlbumID3> albums = LoadOutcome.missedServer(response, fromServer) ? null : usableAlbums(response);
                        if (albums != null && !albums.isEmpty()) {
                            callback.onLoadYear(albums.get(0).getYear());
                        } else if (albums == null || LoadOutcome.isFailure(response, null)) {
                            reportNoYears(finish, response, fromServer);
                        } else {
                            finish.accept(false);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        ListOutcome.report(finish, ListAnswer.NONE, NoListReason.of(t));
                        callback.onLoadYear(-1);
                    }
                });
    }

    private void getLastAlbum(boolean fromServer, Consumer<Boolean> finish, DecadesCallback callback) {
        albumListCall("byYear", 1, Calendar.getInstance().get(Calendar.YEAR), 1900, fromServer)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        List<AlbumID3> albums = LoadOutcome.missedServer(response, fromServer) ? null : usableAlbums(response);
                        if (albums != null) {
                            callback.onLoadYear(albums.isEmpty() ? -1 : albums.get(0).getYear());
                        } else {
                            reportNoYears(finish, response, fromServer);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        ListOutcome.report(finish, ListAnswer.NONE, NoListReason.of(t));
                        callback.onLoadYear(-1);
                    }
                });
    }

    private static void reportNoYears(Consumer<Boolean> finish, Response<ApiResponse> response, boolean fromServer) {
        if (LoadOutcome.missedServer(response, fromServer)) {
            ListOutcome.report(finish, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
        } else {
            ListOutcome.report(finish, ListAnswer.NO_LIST);
        }
    }
}
