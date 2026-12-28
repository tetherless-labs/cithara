package com.gesaracino.cithara.repository;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.album.SavedSongReader;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.library.starred.StarredRepository;
import com.gesaracino.cithara.library.starred.StarredState;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.subsonic.profile.ServerPolicies;
import com.gesaracino.cithara.subsonic.profile.ServerProfile;
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.util.Constants.SeedType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class SongRepository {

    private static final String TAG = "SongRepository";

    public interface MediaCallbackInternal {
        void onSongsAvailable(List<Child> songs);
    }

    /** Whether the active server needs getSongsByGenre for the genre page, see {@link #getGenreSample}. */
    private final BooleanSupplier genreSampleNeedsSongsByGenre;

    /** The rule of the links to a song, see {@link SavedLinkLookup}. */
    private final SavedLinkLookup<Child> linkLookup;

    public SongRepository() {
        this(() -> genreSampleNeedsSongsByGenre(new ServerProfileStore(), ActiveServer.current()), null);
    }

    /** For tests: the answer to "does the active server need getSongsByGenre" is given. */
    SongRepository(BooleanSupplier genreSampleNeedsSongsByGenre) {
        this(genreSampleNeedsSongsByGenre, null);
    }

    /** For tests: the rule of the links to a song, with its collaborators given. */
    @VisibleForTesting
    public SongRepository(@NonNull SavedLinkLookup<Child> linkLookup) {
        this(() -> false, linkLookup);
    }

    private SongRepository(BooleanSupplier genreSampleNeedsSongsByGenre, @Nullable SavedLinkLookup<Child> linkLookup) {
        this.genreSampleNeedsSongsByGenre = genreSampleNeedsSongsByGenre;
        // Resolved when used: nothing touches the database or the network state while the repository is built.
        this.linkLookup = linkLookup != null ? linkLookup
                : new SavedLinkLookup<>(OfflineNotice::isOffline, this::askServerForSong, SongRepository::readSavedSong);
    }

    /**
     * The starred songs of the active server, from the library cache (stale-while-revalidate, or
     * network-only without a library cache; see StarredRepository). Starts with an empty list,
     * then follows the cache.
     *
     * @param random false: all of them, newest star first. true: a random sample of {@code size},
     *               picked with a fresh seed per call, posted once its load has settled.
     *               Every list posted is a copy, so a caller may change it (shuffle, filter).
     */
    public MutableLiveData<List<Child>> getStarredSongs(boolean random, int size) {
        MediatorLiveData<List<Child>> starredSongs = new MediatorLiveData<>();
        starredSongs.setValue(new ArrayList<>());

        StarredRepository starred = LibraryGraph.getStarredRepository();
        if (random) {
            starredSongs.addSource(starred.starredSongsSampleLiveData(size, new Random().nextLong()), state -> {
                if (state.getSettled()) starredSongs.setValue(new ArrayList<>(state.getItems()));
            });
        } else {
            starredSongs.addSource(starred.starredSongsLiveData(), items -> starredSongs.setValue(new ArrayList<>(items)));
        }
        return starredSongs;
    }

    /**
     * The starred songs of the active server with the outcome of their load, newest star first: the
     * same saved copy and revalidation as {@link #getStarredSongs}, plus whether the last load
     * failed and whether the first load of an empty copy has an answer (the starred song list page).
     * Nothing is loaded until the LiveData is observed.
     */
    public LiveData<StarredState<Child>> getStarredSongsState() {
        return LibraryGraph.getStarredRepository().starredSongsStateLiveData();
    }

    /**
     * The user's pull-to-refresh of the starred songs: asks the server whatever freshness says, and
     * tells {@code onOutcome} the result on the main thread, once. The list from
     * {@link #getStarredSongsState()} follows the saved copy by itself.
     */
    public void refreshStarredSongs(Consumer<SyncOutcome> onOutcome) {
        LibraryGraph.getStarredRepository().refreshForcedAsync(onOutcome);
    }

    /** Asks the server for the starred data again, with no outcome (the reload after a reconnect). */
    public void reloadStarredSongs() {
        LibraryGraph.getStarredRepository().refreshAsync(true);
    }

    /**
     * Used by ViewModels. Updates the LiveData list incrementally as songs are found.
     */
    public MutableLiveData<List<Child>> getInstantMix(String id, SeedType type, int count) {
        MutableLiveData<List<Child>> instantMix = new MutableLiveData<>(new ArrayList<>());
        Set<String> trackIds = new HashSet<>();

        performSmartMix(id, type, count, songs -> {
            List<Child> current = instantMix.getValue();
            if (current != null) {
                for (Child s : songs) {
                    if (!trackIds.contains(s.getId())) {
                        current.add(s);
                        trackIds.add(s.getId());
                    }
                }

                if (current.size() < count / 2) {
                    fetchSimilarOnly(id, count, remainder -> {
                        for (Child r : remainder) {
                            if (!trackIds.contains(r.getId())) {
                                current.add(r);
                                trackIds.add(r.getId());
                            }
                        }
                        instantMix.postValue(current);
                    });
                } else {
                    instantMix.postValue(current);
                }
            }
        });

        return instantMix;
    }

    /**
     * Reporting mode of {@link #getInstantMix(String, SeedType, int)}, for a caller that must tell the
     * user why nothing plays. It has its own name because a lambda would be ambiguous with the
     * {@link MediaCallbackInternal} overload. It sends the same requests and builds the same mix
     * (the seed's songs, then the similar ones when there are fewer than half of {@code count}),
     * but ends once, as the "Failure signal" rule says:
     * <ul>
     *   <li>a request that failed (transport, non-2xx, status other than ok, and the similar-songs request
     *       of a mix that still needs it) posts nothing and reports true: a partial mix is not played
     *       as if it were the whole one;</li>
     *   <li>an answer posts the mix, an empty list when there are no songs, and reports false. A similar-songs
     *       request the server answered without songs counts as such an answer also when it is an error that only
     *       says it has none to give ({@link #isAnswerWithoutSimilarSongs}); the mix is then what the seed gave
     *       (a track gives itself).</li>
     * </ul>
     * The LiveData has no value until the mix ends.
     *
     * @param onOutcome called once, on the main thread, after the list was posted: true if it
     *                  failed, false if the server answered. May be null.
     */
    public MutableLiveData<List<Child>> getInstantMixReporting(String id, SeedType type, int count, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<List<Child>> instantMix = new MutableLiveData<>();

        fetchMixSeed(id, type, count, seed -> {
            if (seed == null) {
                LoadOutcome.report(onOutcome, true);
                return;
            }
            List<Child> songs = new ArrayList<>();
            Set<String> trackIds = new HashSet<>();
            addNewSongs(songs, trackIds, seed);

            if (seed.isEmpty() || songs.size() >= count / 2) {
                instantMix.setValue(songs);
                LoadOutcome.report(onOutcome, false);
                return;
            }
            fetchSimilarOnlyStep(id, count, similar -> {
                if (similar == null) {
                    LoadOutcome.report(onOutcome, true);
                    return;
                }
                addNewSongs(songs, trackIds, similar);
                instantMix.setValue(songs);
                LoadOutcome.report(onOutcome, false);
            });
        });

        return instantMix;
    }

    /** The end of one request of a reporting mix: its songs (an empty list for an answer with none), or null when it failed. */
    private interface MixStep {
        void onStep(@Nullable List<Child> songs);
    }

    private static void addNewSongs(List<Child> into, Set<String> trackIds, List<Child> songs) {
        for (Child song : songs) {
            if (trackIds.add(song.getId())) into.add(song);
        }
    }

    private static List<Child> firstSongs(@Nullable List<Child> songs, int count) {
        return songs == null ? null : new ArrayList<>(songs.subList(0, Math.min(count, songs.size())));
    }

    private void fetchMixSeed(String id, SeedType type, int count, MixStep step) {
        switch (type) {
            case ARTIST:
                enqueueMixStep(App.getSubsonicClientInstance(false).getBrowsingClient().getSimilarSongs2(id, count),
                        res -> res.getSimilarSongs2() != null ? firstSongs(res.getSimilarSongs2().getSongs(), count) : null, true, step);
                break;
            case ALBUM:
                enqueueMixStep(App.getSubsonicClientInstance(false).getBrowsingClient().getAlbum(id),
                        res -> res.getAlbum() != null ? firstSongs(res.getAlbum().getSongs(), count) : null, false, step);
                break;
            case TRACK:
                enqueueMixStep(App.getSubsonicClientInstance(false).getBrowsingClient().getSong(id),
                        res -> res.getSong() != null ? Collections.singletonList(res.getSong()) : null, false, step);
                break;
        }
    }

    private void fetchSimilarOnlyStep(String id, int count, MixStep step) {
        enqueueMixStep(App.getSubsonicClientInstance(false).getBrowsingClient().getSimilarSongs(id, count),
                res -> res.getSimilarSongs() != null ? firstSongs(res.getSimilarSongs().getSongs(), count) : null, true, step);
    }

    /**
     * True when the server answered a similar-songs request with an error that only says it has nothing to give: HTTP
     * 404, 410 or 501, or Subsonic error 0 or 70. Such servers differ (some have no similar songs at all), so it is an
     * answer with no songs, and nothing is remembered about the server. A cached answer, a sign-in refusal and every
     * other error are failures.
     */
    private static boolean isAnswerWithoutSimilarSongs(@NonNull Response<ApiResponse> response) {
        if (AnswerEvidenceClassifier.INSTANCE.classify(response) instanceof AnswerEvidence.CacheOnly) return false;
        ApiOutcome outcome = ApiOutcomeClassifier.Companion.getDEFAULT().classify(response);
        if (outcome instanceof ApiOutcome.Http) {
            int status = ((ApiOutcome.Http) outcome).getStatus();
            return status == 404 || status == 410 || status == 501;
        }
        return outcome instanceof ApiOutcome.NotFound
                || outcome instanceof ApiOutcome.ServerError && ((ApiOutcome.ServerError) outcome).getCode() == 0;
    }

    private void enqueueMixStep(Call<ApiResponse> call, java.util.function.Function<SubsonicResponse, List<Child>> songsOf,
                                boolean similarSongs, MixStep step) {
        call.enqueue(new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (LoadOutcome.isFailure(response, null)) {
                    step.onStep(similarSongs && isAnswerWithoutSimilarSongs(response) ? new ArrayList<>() : null);
                    return;
                }
                List<Child> songs = null;
                if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse() != null) {
                    songs = songsOf.apply(response.body().getSubsonicResponse());
                }
                step.onStep(songs != null ? songs : new ArrayList<>());
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "instant mix request failed: " + t.getClass().getSimpleName());
                step.onStep(null);
            }
        });
    }

    /**
     * Overloaded method used by other Repositories
     */
    public void getInstantMix(String id, SeedType type, int count, MediaCallbackInternal callback) {
        new MediaCallbackAccumulator(callback, count).start(id, type);
    }

    private class MediaCallbackAccumulator {
        private final MediaCallbackInternal originalCallback;
        private final int targetCount;
        private final List<Child> accumulatedSongs = new ArrayList<>();
        private final Set<String> trackIds = new HashSet<>();
        private boolean isComplete = false;
        
        MediaCallbackAccumulator(MediaCallbackInternal callback, int count) {
            this.originalCallback = callback;
            this.targetCount = count;
        }
        
        void start(String id, SeedType type) {
            performSmartMix(id, type, targetCount, this::onBatchReceived);
        }
        
        private void onBatchReceived(List<Child> batch) {
            if (isComplete || batch == null || batch.isEmpty()) {
                return;
            }

            int added = 0;
            for (Child song : batch) {
                if (!trackIds.contains(song.getId()) && accumulatedSongs.size() < targetCount) {
                    trackIds.add(song.getId());
                    accumulatedSongs.add(song);
                    added++;
                }
            }
            
            if (accumulatedSongs.size() >= targetCount) {
                originalCallback.onSongsAvailable(new ArrayList<>(accumulatedSongs));
                isComplete = true;
            }
        }

    }

    private void performSmartMix(final String id, final SeedType type, final int count, final MediaCallbackInternal callback) {
        switch (type) {
            case ARTIST:
                fetchSimilarByArtist(id, count, callback);
                break;
            case ALBUM:
                fetchAlbumSongs(id, count, callback);
                break;
            case TRACK:
                fetchSingleTrackThenSimilar(id, count, callback);
                break;
        }
    }

    private void fetchAlbumSongs(String albumId, int count, MediaCallbackInternal callback) {
        App.getSubsonicClientInstance(false).getBrowsingClient().getAlbum(albumId).enqueue(new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (response.isSuccessful() && response.body() != null && 
                    response.body().getSubsonicResponse().getAlbum() != null) {
                    List<Child> albumSongs = response.body().getSubsonicResponse().getAlbum().getSongs();
                    if (albumSongs != null && !albumSongs.isEmpty()) {
                        int fromAlbum = Math.min(count, albumSongs.size());
                        List<Child> limitedAlbumSongs = albumSongs.subList(0, fromAlbum);
                        callback.onSongsAvailable(new ArrayList<>(limitedAlbumSongs));

                    }
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "fetchAlbumSongsThenSimilar.onFailure()", t);
            }
        });
    }

    private void fetchSimilarByArtist(String artistId, final int count, final MediaCallbackInternal callback) {
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getSimilarSongs2(artistId, count)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        List<Child> similar = extractSongs(response, "similarSongs2");
                        Log.d(TAG, "fetchSimilarByArtist.onResponse() - similar songs: " + similar.size());

                        if (!similar.isEmpty()) {
                            List<Child> limitedSimilar = similar.subList(0, Math.min(count, similar.size()));
                            callback.onSongsAvailable(limitedSimilar);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "fetchSimilarByArtist.onFailure()", t);
                    }
                });
    }

    private void fetchSingleTrackThenSimilar(String trackId, int count, MediaCallbackInternal callback) {
        App.getSubsonicClientInstance(false).getBrowsingClient().getSong(trackId).enqueue(new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (response.isSuccessful() && response.body() != null) {
                    Child song = response.body().getSubsonicResponse().getSong();
                    if (song != null) {
                        callback.onSongsAvailable(Collections.singletonList(song));
                    }
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "fetchSingleTrackThenSimilar.onFailure()", t);
            }
        });
    }

    private void fetchSimilarOnly(String id, int count, MediaCallbackInternal callback) {
        App.getSubsonicClientInstance(false).getBrowsingClient().getSimilarSongs(id, count).enqueue(new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                List<Child> songs = extractSongs(response, "similarSongs");
                if (!songs.isEmpty()) {
                    int limit = Math.min(count, songs.size());
                    callback.onSongsAvailable(songs.subList(0, limit));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                Log.e(TAG, "fetchSimilarOnly.onFailure()", t);
            }
        });
    }


    public MutableLiveData<List<Child>> getContinuousMix(String trackId, String artistId, int count) {
        MutableLiveData<List<Child>> continuousMix = new MutableLiveData<>();

        if (artistId != null && !artistId.isEmpty()) {
            App.getSubsonicClientInstance(false)
                    .getBrowsingClient()
                    .getSimilarSongs2(artistId, count)
                    .enqueue(new Callback<ApiResponse>() {
                        @Override
                        public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                            List<Child> songs = extractSongs(response, "similarSongs2");
                            if (!songs.isEmpty()) {
                                continuousMix.postValue(songs);
                            } else {
                                fetchContinuousFallback(trackId, count, continuousMix);
                            }
                        }

                        @Override
                        public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                            fetchContinuousFallback(trackId, count, continuousMix);
                        }
                    });
        } else {
            fetchContinuousFallback(trackId, count, continuousMix);
        }

        return continuousMix;
    }

    private void fetchContinuousFallback(String trackId, int count, MutableLiveData<List<Child>> target) {
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getSimilarSongs(trackId, count)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        target.postValue(extractSongs(response, "similarSongs"));
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        target.postValue(new ArrayList<>());
                    }
                });
    }

    private List<Child> extractSongs(Response<ApiResponse> response, String type) {
        if (response.isSuccessful() && response.body() != null) {
            SubsonicResponse res = response.body().getSubsonicResponse();
            List<Child> list = null;
            if (type.equals("similarSongs") && res.getSimilarSongs() != null) {
                list = res.getSimilarSongs().getSongs();
            } else if (type.equals("similarSongs2") && res.getSimilarSongs2() != null) {
                list = res.getSimilarSongs2().getSongs();
            }
            return (list != null) ? list : new ArrayList<>();
        }

        return new ArrayList<>();
    }

    public MutableLiveData<List<Child>> getRandomSample(int number, Integer fromYear, Integer toYear) {
        return loadRandomSample(number, fromYear, toYear, false, null, false);
    }

    /**
     * Reporting mode: like {@link #getRandomSample(int, Integer, Integer)}, but a failure posts
     * nothing (the old one posts an empty list for a non-2xx answer), so a caller that already has
     * a sample keeps it.
     *
     * @param onOutcome called once, on the main thread, after the list was posted: true if it
     *                  failed, false if the server answered (also with no songs). May be null.
     */
    public MutableLiveData<List<Child>> getRandomSample(int number, Integer fromYear, Integer toYear, @Nullable Consumer<Boolean> onOutcome) {
        return getRandomSample(number, fromYear, toYear, false, onOutcome);
    }

    /**
     * As {@link #getRandomSample(int, Integer, Integer, Consumer)}; with {@code fromServer} (a pull, or an answer
     * that is saved as a new pick) only an answer of the server counts, one of the HTTP cache is a failure.
     */
    public MutableLiveData<List<Child>> getRandomSample(int number, Integer fromYear, Integer toYear, boolean fromServer,
                                                        @Nullable Consumer<Boolean> onOutcome) {
        return loadRandomSample(number, fromYear, toYear, fromServer, onOutcome, true);
    }

    private MutableLiveData<List<Child>> loadRandomSample(int number, Integer fromYear, Integer toYear, boolean fromServer,
                                                          @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<Child>> randomSongsSample = new MutableLiveData<>();
        com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient client = App.getSubsonicClientInstance(false).getAlbumSongListClient();
        Call<ApiResponse> request = fromServer
                ? client.getRandomSongsForRefresh(number, fromYear, toYear)
                : client.getRandomSongs(number, fromYear, toYear);
        request.enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (reporting && (LoadOutcome.isFailure(response, null) || LoadOutcome.missedServer(response, fromServer))) {
                    LoadOutcome.report(onOutcome, response, null, fromServer);
                    return;
                }
                if (reporting && fromServer && response.body().getSubsonicResponse().getRandomSongs() == null) {
                    // A pull takes an answer without its list for no list, as every screen does: the songs shown stay.
                    ListOutcome.report(onOutcome, LoadOutcome.withoutList(response));
                    return;
                }
                List<Child> songs = new ArrayList<>();
                if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getRandomSongs() != null) {
                    List<Child> returned = response.body().getSubsonicResponse().getRandomSongs().getSongs();
                    if (returned != null) {
                        songs.addAll(returned);
                    }
                }
                // LMS ignores fromYear and toYear (F-15, API-002) and answers songs of every year: keep the asked years.
                if ((fromYear != null || toYear != null) && genreSampleNeedsSongsByGenre.getAsBoolean()) {
                    songs = songsOfYears(songs, fromYear, toYear);
                }
                randomSongsSample.setValue(songs);
                LoadOutcome.report(onOutcome, reporting ? false : LoadOutcome.isFailure(response, null));
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                LoadOutcome.report(onOutcome, null, t);
            }
        });
        return randomSongsSample;
    }

    /** The songs whose year lies in the inclusive range; a song with no year is not in any range. A null bound is open. */
    static List<Child> songsOfYears(@NonNull List<Child> songs, @Nullable Integer fromYear, @Nullable Integer toYear) {
        List<Child> kept = new ArrayList<>();
        for (Child song : songs) {
            Integer year = song.getYear();
            if (year == null || year <= 0) continue;
            if (fromYear != null && year < fromYear) continue;
            if (toYear != null && year > toYear) continue;
            kept.add(song);
        }
        return kept;
    }

    public MutableLiveData<List<Child>> getRandomSampleWithGenre(int number, Integer fromYear, Integer toYear, String genre) {
        return loadRandomSampleWithGenre(number, fromYear, toYear, genre, false, null, false);
    }

    private MutableLiveData<List<Child>> loadRandomSampleWithGenre(int number, Integer fromYear, Integer toYear, String genre, boolean fromServer,
                                                                   @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<Child>> randomSongsSample = new MutableLiveData<>();

        com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient client = App.getSubsonicClientInstance(false).getAlbumSongListClient();
        Call<ApiResponse> request = fromServer
                ? client.getRandomSongsForRefresh(number, fromYear, toYear, genre)
                : client.getRandomSongs(number, fromYear, toYear, genre);
        request.enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (reporting && (LoadOutcome.isFailure(response, null) || LoadOutcome.missedServer(response, fromServer))) {
                    LoadOutcome.report(onOutcome, response, null, fromServer);
                    return;
                }
                if (reporting && fromServer && response.body().getSubsonicResponse().getRandomSongs() == null) {
                    // A pull takes an answer without its list for no list, as every screen does: the songs shown stay.
                    ListOutcome.report(onOutcome, LoadOutcome.withoutList(response));
                    return;
                }
                List<Child> songs = new ArrayList<>();
                if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getRandomSongs() != null) {
                    List<Child> returned = response.body().getSubsonicResponse().getRandomSongs().getSongs();
                    if (returned != null) {
                        songs.addAll(returned);
                    }
                }
                randomSongsSample.setValue(songs);
                LoadOutcome.report(onOutcome, false);
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                LoadOutcome.report(onOutcome, null, t);
            }
        });
        return randomSongsSample;
    }

    /**
     * The songs of the genre page: up to {@code number} songs of {@code genre}, in a random order.
     *
     * Where the server ignores the genre of getRandomSongs and answers unfiltered random songs
     * ({@link ServerPolicies#LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS}, F-15) the page asks getSongsByGenre
     * instead: the first {@code number} songs of the genre, shuffled on the client so that the page
     * still shows its songs in a random order, as it does where getRandomSongs does the filtering.
     * Every other server is asked as before (getRandomSongs with the genre and 0 to {@code toYear}).
     */
    public MutableLiveData<List<Child>> getGenreSample(int number, int toYear, String genre) {
        return loadGenreSample(number, toYear, genre, false, null, false);
    }

    /**
     * Reporting mode: like {@link #getGenreSample(int, int, String)} (same request choice), except
     * that a failed call posts nothing, so a caller that already has a sample keeps it, and a valid
     * answer always posts, an empty list when the genre has no songs.
     *
     * @param onOutcome called once, on the main thread, after the list was posted: true if the call
     *                  failed, false if the server answered (also with no songs). May be null.
     */
    public MutableLiveData<List<Child>> getGenreSample(int number, int toYear, String genre, @Nullable Consumer<Boolean> onOutcome) {
        return getGenreSample(number, toYear, genre, false, onOutcome);
    }

    /**
     * As {@link #getGenreSample(int, int, String, Consumer)}; with {@code fromServer} (a pull) only an answer of
     * the server counts, one of the HTTP cache is a failure.
     */
    public MutableLiveData<List<Child>> getGenreSample(int number, int toYear, String genre, boolean fromServer,
                                                       @Nullable Consumer<Boolean> onOutcome) {
        return loadGenreSample(number, toYear, genre, fromServer, onOutcome, true);
    }

    private MutableLiveData<List<Child>> loadGenreSample(int number, int toYear, String genre, boolean fromServer,
                                                         @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        if (genreSampleNeedsSongsByGenre.getAsBoolean()) {
            return getShuffledSongsOfGenre(number, genre, fromServer, onOutcome, reporting);
        }
        return loadRandomSampleWithGenre(number, 0, toYear, genre, fromServer, onOutcome, reporting);
    }

    /** True when the active server (a ServerPolicies rule) ignores the genre of getRandomSongs. */
    static boolean genreSampleNeedsSongsByGenre(@NonNull ServerProfileStore store, @Nullable String serverId) {
        if (serverId == null || serverId.isEmpty()) return false;
        return genreSampleNeedsSongsByGenre(store.get(serverId));
    }

    static boolean genreSampleNeedsSongsByGenre(@NonNull ServerProfile profile) {
        return ServerPolicies.INSTANCE.isActive(ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS, profile, false);
    }

    private MutableLiveData<List<Child>> getShuffledSongsOfGenre(int number, String genre, boolean fromServer,
                                                                 @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<Child>> songsOfGenre = new MutableLiveData<>();

        songsByGenreCall(genre, number, fromServer).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (reporting && (LoadOutcome.isFailure(response, null) || LoadOutcome.missedServer(response, fromServer))) {
                    LoadOutcome.report(onOutcome, response, null, fromServer);
                    return;
                }
                if (reporting && fromServer && response.body().getSubsonicResponse().getSongsByGenre() == null) {
                    // A pull takes an answer without its list for no list, as every screen does: the songs shown stay.
                    ListOutcome.report(onOutcome, LoadOutcome.withoutList(response));
                    return;
                }
                List<Child> songs = new ArrayList<>();
                if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getSongsByGenre() != null) {
                    List<Child> returned = response.body().getSubsonicResponse().getSongsByGenre().getSongs();
                    if (returned != null) {
                        songs.addAll(returned);
                    }
                }
                Collections.shuffle(songs);
                songsOfGenre.setValue(songs);
                LoadOutcome.report(onOutcome, false);
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                LoadOutcome.report(onOutcome, null, t);
            }
        });
        return songsOfGenre;
    }

    /** The first page of a genre; {@code fromServer} takes the variant the HTTP cache never answers. */
    private static Call<ApiResponse> songsByGenreCall(String genre, int count, boolean fromServer) {
        com.gesaracino.cithara.subsonic.api.albumsonglist.AlbumSongListClient client = App.getSubsonicClientInstance(false).getAlbumSongListClient();
        return fromServer ? client.getSongsByGenreForRefresh(genre, count, 0) : client.getSongsByGenre(genre, count, 0);
    }

    /** A live now-playing report is never queued and never carries a play timestamp. */
    public void nowPlaying(String id) {
        App.getSubsonicClientInstance(false).getMediaAnnotationClient().scrobble(id, false).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {}
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {}
        });
    }

    /**
     * Sends the rating and tells {@code onOutcome}, on the main thread, what the answer means
     * ({@link RatingAnswer}): {@link ApiOutcome.Ok} only when the server stored it. Called exactly once.
     */
    public void setRating(String id, int rating, Consumer<ApiOutcome> onOutcome) {
        App.getSubsonicClientInstance(false).getMediaAnnotationClient().setRating(id, rating).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                onOutcome.accept(RatingAnswer.outcome(response));
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                onOutcome.accept(RatingAnswer.outcome(t));
            }
        });
    }

    public MutableLiveData<List<Child>> getSongsByGenre(String id, int page) {
        return loadSongsByGenre(id, page, null, false);
    }

    /**
     * Reporting mode: like {@link #getSongsByGenre(String, int)} (a later page of a genre), except
     * that a failed call posts nothing and a valid answer always posts, an empty list when the page
     * has no songs.
     *
     * @param onOutcome called once, on the main thread, after the list was posted: true if the call
     *                  failed, false if the server answered (also with no songs). May be null.
     */
    public MutableLiveData<List<Child>> getSongsByGenre(String id, int page, @Nullable Consumer<Boolean> onOutcome) {
        return loadSongsByGenre(id, page, onOutcome, true);
    }

    private MutableLiveData<List<Child>> loadSongsByGenre(String id, int page, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<Child>> songsByGenre = new MutableLiveData<>();
        App.getSubsonicClientInstance(false).getAlbumSongListClient().getSongsByGenre(id, 100, 100 * page).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (reporting) {
                    if (LoadOutcome.isFailure(response, null)) {
                        LoadOutcome.report(onOutcome, response, null);
                        return;
                    }
                    List<Child> songs = new ArrayList<>();
                    if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getSongsByGenre() != null) {
                        List<Child> returned = response.body().getSubsonicResponse().getSongsByGenre().getSongs();
                        if (returned != null) songs.addAll(returned);
                    }
                    songsByGenre.setValue(songs);
                    LoadOutcome.report(onOutcome, false);
                    return;
                }
                if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getSongsByGenre() != null) {
                    songsByGenre.setValue(response.body().getSubsonicResponse().getSongsByGenre().getSongs());
                }
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                LoadOutcome.report(onOutcome, null, t);
            }
        });
        return songsByGenre;
    }

    /**
     * Reporting mode of {@link #getSongsByGenres(ArrayList)} (the genre filter page). The old one
     * posts the answer of each genre as it arrives, each replacing the last, so the page ends up
     * with the songs of one genre only. This one asks every genre, waits for all of them and posts
     * once the songs of all, in the order of {@code genresId} and without a song twice. If any genre
     * got no usable answer the load failed as a whole: nothing is posted and it reports true, so a
     * caller that has a list keeps it. With no genre at all it posts an empty list.
     *
     * @param onOutcome called once, on the main thread, after the list was posted: true if the load
     *                  failed, false if the server answered (also with no songs). May be null.
     */
    public MutableLiveData<List<Child>> getSongsByGenres(ArrayList<String> genresId, @Nullable Consumer<Boolean> onOutcome) {
        return getSongsByGenres(genresId, false, onOutcome);
    }

    /**
     * As {@link #getSongsByGenres(ArrayList, Consumer)}; with {@code fromServer} (a pull) a genre counts only with
     * an answer of the server.
     */
    public MutableLiveData<List<Child>> getSongsByGenres(ArrayList<String> genresId, boolean fromServer,
                                                         @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<List<Child>> songsByGenre = new MutableLiveData<>();
        int count = genresId.size();
        if (count == 0) {
            songsByGenre.setValue(new ArrayList<>());
            LoadOutcome.report(onOutcome, false);
            return songsByGenre;
        }

        List<List<Child>> answers = new ArrayList<>(Collections.nCopies(count, (List<Child>) null));
        boolean[] failed = {false};
        boolean[] noList = {false};
        // Why the first genre without an answer got none.
        Response<?>[] failedResponse = {null};
        Throwable[] failure = {null};
        int[] pending = {count};
        for (int i = 0; i < count; i++) {
            int index = i;
            songsByGenreCall(genresId.get(i), 500, fromServer).enqueue(new Callback<ApiResponse>() {
                @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                    if (LoadOutcome.isFailure(response, null) || LoadOutcome.missedServer(response, fromServer)) {
                        failed[0] = true;
                        if (failedResponse[0] == null) failedResponse[0] = response;
                    } else if (fromServer && response.body().getSubsonicResponse().getSongsByGenre() == null) {
                        noList[0] = true;
                    } else {
                        List<Child> songs = new ArrayList<>();
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getSongsByGenre() != null) {
                            List<Child> returned = response.body().getSubsonicResponse().getSongsByGenre().getSongs();
                            if (returned != null) songs.addAll(returned);
                        }
                        answers.set(index, songs);
                    }
                    oneEnded();
                }
                @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                    failed[0] = true;
                    if (failure[0] == null) failure[0] = t;
                    oneEnded();
                }

                private void oneEnded() {
                    if (--pending[0] > 0) return;
                    if (failed[0]) {
                        LoadOutcome.report(onOutcome, (Response<ApiResponse>) failedResponse[0], failure[0], fromServer);
                        return;
                    }
                    if (noList[0]) {
                        ListOutcome.report(onOutcome, ListAnswer.NO_LIST);
                        return;
                    }
                    List<Child> merged = new ArrayList<>();
                    Set<String> seen = new HashSet<>();
                    for (List<Child> answer : answers) {
                        for (Child song : answer) {
                            if (song.getId() == null || seen.add(song.getId())) merged.add(song);
                        }
                    }
                    songsByGenre.setValue(merged);
                    LoadOutcome.report(onOutcome, false);
                }
            });
        }
        return songsByGenre;
    }

    public MutableLiveData<List<Child>> getSongsByGenres(ArrayList<String> genresId) {
        MutableLiveData<List<Child>> songsByGenre = new MutableLiveData<>();
        for (String id : genresId) {
            App.getSubsonicClientInstance(false).getAlbumSongListClient().getSongsByGenre(id, 500, 0).enqueue(new Callback<ApiResponse>() {
                @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                    List<Child> songs = new ArrayList<>();
                    if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getSongsByGenre() != null) {
                        List<Child> returned = response.body().getSubsonicResponse().getSongsByGenre().getSongs();
                        if (returned != null) {
                            songs.addAll(returned);
                        }
                    }
                    songsByGenre.setValue(songs);
                }
                @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {}
            });
        }
        return songsByGenre;
    }

    public MutableLiveData<Child> getSong(String id) {
        MutableLiveData<Child> song = new MutableLiveData<>();
        App.getSubsonicClientInstance(false).getBrowsingClient().getSong(id).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                if (response.isSuccessful() && response.body() != null) {
                    song.setValue(response.body().getSubsonicResponse().getSong());
                }
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {}
        });
        return song;
    }

    /**
     * For the asset link navigator: always delivers exactly one outcome, unlike {@link #getSong}
     * which stays silent when the call fails.
     */
    public MutableLiveData<AssetLookup<Child>> lookupSong(String id) {
        MutableLiveData<AssetLookup<Child>> result = new MutableLiveData<>();
        linkLookup.lookup(id, result::setValue);
        return result;
    }

    /** The server half of {@link #lookupSong}: one request, always one classified answer. */
    private void askServerForSong(String id, Consumer<AssetLookup<Child>> deliver) {
        App.getSubsonicClientInstance(false).getBrowsingClient().getSong(id).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                deliver.accept(AssetLookup.classify(response, null, sr -> sr.getSong()));
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                deliver.accept(AssetLookup.unreachable());
            }
        });
    }

    /** The saved half of {@link #lookupSong}: the saved song or completed download of the active server, or null. */
    private static void readSavedSong(String id, Consumer<Child> deliver) {
        SavedSongReader.forApp().cachedSongAsync(id, deliver);
    }

    public MutableLiveData<String> getSongLyrics(Child song) {
        return getSongLyrics(song, null);
    }

    /**
     * As {@link #getSongLyrics(Child)}; {@code onEnded} gets the lyrics text (null when the server has
     * none) and whether the request failed, when it ends and before the value is posted.
     */
    public MutableLiveData<String> getSongLyrics(Child song, @Nullable java.util.function.BiConsumer<String, Boolean> onEnded) {
        MutableLiveData<String> lyrics = new MutableLiveData<>(null);
        App.getSubsonicClientInstance(false).getMediaRetrievalClient().getLyrics(song.getArtist(), song.getTitle()).enqueue(new Callback<ApiResponse>() {
            @Override public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                boolean answered = response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse() != null;
                String text = answered && response.body().getSubsonicResponse().getLyrics() != null
                        ? response.body().getSubsonicResponse().getLyrics().getValue() : null;
                if (onEnded != null) onEnded.accept(text, !answered);
                if (text != null) lyrics.setValue(text);
            }
            @Override public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                if (onEnded != null) onEnded.accept(null, true);
            }
        });
        return lyrics;
    }
}