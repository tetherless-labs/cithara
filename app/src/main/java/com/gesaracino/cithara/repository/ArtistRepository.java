package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.Nullable;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import android.util.Log;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.interfaces.MediaCallback;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.artist.ArtistSongFilter;
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource;
import com.gesaracino.cithara.library.starred.StarredRepository;
import com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistInfo2;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.IndexID3;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.subsonic.models.TopSongs;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.util.Constants.SeedType;
import com.gesaracino.cithara.util.OpenSubsonicExtensionsUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class ArtistRepository {
    private static final String TOP_SONGS_BY_ARTIST_ID = "topSongsByArtistId";

    private final AlbumRepository albumRepository;
    private final ArtistLinkLookup linkLookup;

    public ArtistRepository() {
        this.albumRepository = new AlbumRepository();
        // Resolved when used: nothing touches the library graph or the network state while the repository is built.
        this.linkLookup = new ArtistLinkLookup(OfflineNotice::isOffline, this::askServerForArtist, ArtistRepository::readSavedArtist);
    }

    /** For tests: the rule of the links to an artist, with its collaborators given. */
    @VisibleForTesting
    public ArtistRepository(@NonNull ArtistLinkLookup linkLookup) {
        this.albumRepository = new AlbumRepository();
        this.linkLookup = linkLookup;
    }

    public void getArtistAllSongs(String artistId, ArtistSongsCallback callback) {
        Log.d("ArtistSync", "Getting albums for artist: " + artistId);

        // Get the artist info first, which contains the albums
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(artistId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (ArtistCacheFallback.shouldFallBack(response, null)) {
                            fallBackToCachedSongs(artistId, callback);
                            return;
                        }
                        if (response.isSuccessful() && response.body() != null && 
                            response.body().getSubsonicResponse().getArtist() != null) {
                            
                            List<AlbumID3> albums = response.body().getSubsonicResponse().getArtist().getAlbums();
                            Log.d("ArtistSync", "Got albums directly: " + (albums != null ? albums.size() : 0));
                            
                            if (albums != null && !albums.isEmpty()) {
                                // Pass target artist id and name so we can filter compilation tracks
                                ArtistID3 artist = response.body().getSubsonicResponse().getArtist();
                                String targetName = artist != null ? artist.getName() : null;
                                fetchAllAlbumSongsWithCallback(albums, artistId, targetName, callback);
                            } else {
                                Log.d("ArtistSync", "No albums found in artist response");
                                callback.onSongsCollected(new ArrayList<>());
                            }
                        } else {
                            Log.d("ArtistSync", "Failed to get artist info");
                            callback.onFailed(new ArrayList<>());
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.d("ArtistSync", "Error getting artist info: " + t.getMessage());
                        fallBackToCachedSongs(artistId, callback);
                    }
                });
    }

    /**
     * Read-only fallback (D-5): the cached songs of the artist's albums, always reported through
     * {@code onFailed} (possibly empty). A caller that needs the complete artist, such as the
     * artist download, overrides {@code onFailed} and queues nothing; the others get the cached
     * songs through the default {@code onFailed}.
     */
    private void fallBackToCachedSongs(String artistId, ArtistSongsCallback callback) {
        try {
            LibraryGraph.getArtistRepository().cachedArtistSongsAsync(artistId, null, 0, songs -> callback.onFailed(songs));
        } catch (RuntimeException e) {
            Log.e("ArtistRepository", "Cached artist songs unavailable: " + e.getClass().getSimpleName());
            callback.onFailed(new ArrayList<>());
        }
    }

    /**
     * The phone's copy of the artist's songs, with no request: {@code onSongs} with them, or
     * {@code onNone} when none are saved. {@code artistName} and {@code count} are those of the
     * cached fallbacks (a null name and 0 for all the songs, the name and a count for a sample).
     */
    public void getSavedArtistSongs(String artistId, @Nullable String artistName, int count,
                                    Consumer<List<Child>> onSongs, Runnable onNone) {
        try {
            LibraryGraph.getArtistRepository().cachedArtistSongsAsync(artistId, artistName, count, songs -> {
                if (songs == null || songs.isEmpty()) onNone.run();
                else onSongs.accept(songs);
            });
        } catch (RuntimeException e) {
            Log.e("ArtistRepository", "Cached artist songs unavailable: " + e.getClass().getSimpleName());
            onNone.run();
        }
    }

    /** Read-only fallback (D-5) of the artist shuffle: nothing is emitted when no songs are cached. */
    private void fallBackToCachedRandomSongs(ArtistID3 artist, int count, MutableLiveData<List<Child>> randomSongs, @Nullable Consumer<Boolean> onOutcome) {
        try {
            LibraryGraph.getArtistRepository().cachedArtistSongsAsync(artist.getId(), artist.getName(), count, songs -> {
                if (!songs.isEmpty()) randomSongs.setValue(songs);
                if (onOutcome != null) onOutcome.accept(songs.isEmpty());
            });
        } catch (RuntimeException e) {
            Log.e("ArtistRepository", "Cached artist songs unavailable: " + e.getClass().getSimpleName());
            if (onOutcome != null) onOutcome.accept(true);
        }
    }

    private void fetchAllAlbumSongsWithCallback(List<AlbumID3> albums, String targetArtistId, String targetArtistName, ArtistSongsCallback callback) {
        if (albums == null || albums.isEmpty()) {
            Log.d("ArtistSync", "No albums to process");
            callback.onSongsCollected(new ArrayList<>());
            return;
        }

        List<Child> allSongs = new ArrayList<>();
        AtomicInteger remainingAlbums = new AtomicInteger(albums.size());
        AtomicBoolean anyFailed = new AtomicBoolean(false);
        Log.d("ArtistSync", "Processing " + albums.size() + " albums");
        
        for (AlbumID3 album : albums) {
            Log.d("ArtistSync", "Getting tracks for album: " + album.getName());
            Consumer<List<Child>> onAlbumTracks = songs -> {
                Log.d("ArtistSync", "Got " + (songs != null ? songs.size() : 0) + " songs from album");
                if (songs != null) {
                    List<Child> filtered = new ArrayList<>();
                    for (Child song : songs) {
                        if (ArtistSongFilter.keep(song, targetArtistId, targetArtistName)) filtered.add(song);
                    }
                    allSongs.addAll(filtered);
                }
                
                int remaining = remainingAlbums.decrementAndGet();
                Log.d("ArtistSync", "Remaining albums: " + remaining);
                
                if (remaining == 0) {
                    Log.d("ArtistSync", "All albums processed. Total songs: " + allSongs.size());
                    if (anyFailed.get()) callback.onFailed(allSongs);
                    else callback.onSongsCollected(allSongs);
                }
            };
            albumRepository.getAlbumTracks(album.getId(), onAlbumTracks, () -> {
                Log.d("ArtistSync", "Failed to get tracks for album: " + album.getName());
                anyFailed.set(true);
                onAlbumTracks.accept(null);
            });
        }
    }

    public interface ArtistSongsCallback {
        void onSongsCollected(List<Child> songs);

        /** The artist or one of its albums could not be loaded; songs holds what was. By default reported as collected. */
        default void onFailed(List<Child> songs) {
            onSongsCollected(songs);
        }
    }

    /**
     * Returns a LiveData that emits all tracks for the given artist once collected.
     * Internally reuses {@link #getArtistAllSongs(String, ArtistSongsCallback)} for its
     * batched album-track fetching. Uses postValue because the callback fires off-main-thread.
     */
    public androidx.lifecycle.LiveData<List<Child>> getArtistAllTracksLive(String artistId) {
        androidx.lifecycle.MutableLiveData<List<Child>> result = new androidx.lifecycle.MutableLiveData<>();
        getArtistAllSongs(artistId, result::postValue);
        return result;
    }

    /**
     * The starred artists of the active server, from the library cache (stale-while-revalidate, or
     * network-only without a library cache; see StarredRepository). Starts with an empty list,
     * then follows the cache.
     *
     * @param random false: all of them, newest star first. true: a random sample of {@code size},
     *               picked with a fresh seed per call, posted once its load has settled.
     *               Every list posted is a copy, so a caller may change it (shuffle, filter).
     */
    public MutableLiveData<List<ArtistID3>> getStarredArtists(boolean random, int size) {
        MediatorLiveData<List<ArtistID3>> starredArtists = new MediatorLiveData<>();
        starredArtists.setValue(new ArrayList<>());

        StarredRepository starred = LibraryGraph.getStarredRepository();
        if (random) {
            starredArtists.addSource(starred.starredArtistsSampleLiveData(size, new Random().nextLong()), state -> {
                if (state.getSettled()) starredArtists.setValue(new ArrayList<>(state.getItems()));
            });
        } else {
            starredArtists.addSource(starred.starredArtistsLiveData(), items -> starredArtists.setValue(new ArrayList<>(items)));
        }
        return starredArtists;
    }

    public MutableLiveData<List<ArtistID3>> getArtists(boolean random, int size) {
        return loadArtists(random, size, null, false);
    }

    /**
     * Reporting mode: like {@link #getArtists(boolean, int)}, except that a failed call posts
     * nothing (so a caller keeps the list it has) and a valid answer always posts, an empty list
     * when there are no artists.
     *
     * @param onOutcome called once, on the main thread, when the artist list call ends: true if it
     *                  failed (transport, non-2xx, no body, no envelope, status other than ok),
     *                  false if the server answered (also with an empty list). The per artist
     *                  detail calls that follow are not part of it. May be null.
     */
    public MutableLiveData<List<ArtistID3>> getArtists(boolean random, int size, @Nullable Consumer<Boolean> onOutcome) {
        return loadArtists(random, size, onOutcome, true);
    }

    private MutableLiveData<List<ArtistID3>> loadArtists(boolean random, int size, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<ArtistID3>> listLiveArtists = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtists()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        boolean failure = reporting && LoadOutcome.isFailure(response, null);
                        if (!failure && response.isSuccessful() && response.body() != null) {
                            List<ArtistID3> artists = new ArrayList<>();

                            if(response.body().getSubsonicResponse().getArtists() != null && response.body().getSubsonicResponse().getArtists().getIndices() != null) {
                                for (IndexID3 index : response.body().getSubsonicResponse().getArtists().getIndices()) {
                                    if(index.getArtists() != null) {
                                        artists.addAll(index.getArtists());
                                    }
                                }
                            }

                            if (random) {
                                Collections.shuffle(artists);
                                getArtistInfo(artists.subList(0, artists.size() / size > 0 ? size : artists.size()), listLiveArtists);
                            } else {
                                listLiveArtists.setValue(artists);
                            }
                        }
                        LoadOutcome.report(onOutcome, response, null);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return listLiveArtists;
    }

    /*
     * Method that returns essential artist information (cover, album number, etc.)
     */
    public void getArtistInfo(List<ArtistID3> artists, MutableLiveData<List<ArtistID3>> list) {
        List<ArtistID3> liveArtists = list.getValue();
        if (liveArtists == null) liveArtists = new ArrayList<>();
        list.setValue(liveArtists);

        for (ArtistID3 artist : artists) {
            App.getSubsonicClientInstance(false)
                    .getBrowsingClient()
                    .getArtist(artist.getId())
                    .enqueue(new Callback<ApiResponse>() {
                        @Override
                        public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                            if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getArtist() != null) {
                                addToMutableLiveData(list, response.body().getSubsonicResponse().getArtist());
                            }
                        }

                        @Override
                        public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {

                        }
                    });
        }
    }

    public MutableLiveData<ArtistID3> getArtistInfo(String id) {
        MutableLiveData<ArtistID3> artist = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        ApiResponse apiResponse = response.body();
                        if (response.isSuccessful() && apiResponse != null && apiResponse.getSubsonicResponse() != null) {
                            var subsonicResponse = apiResponse.getSubsonicResponse();
                            ArtistID3 result = subsonicResponse.getArtist();
                            if (ResponseStatus.OK.equals(subsonicResponse.getStatus()) && result != null) {
                                artist.setValue(result);
                            } else {
                                artist.setValue(null);
                            }
                        } else {
                            artist.setValue(null);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        artist.setValue(null);
                    }
                });

        return artist;
    }

    public MutableLiveData<ArtistInfo2> getArtistFullInfo(String id) {
        return loadArtistFullInfo(id, null, false);
    }

    /**
     * Reporting mode: like {@link #getArtistFullInfo(String)}, except that only an answer that may
     * replace the saved copy is posted ({@link LoadOutcome#savable}), a failed call posts nothing,
     * and the outcome is reported.
     *
     * @param onOutcome called once, on the main thread, after the info was posted: true if the call
     *                  failed (transport, non-2xx, "not supported" included, no body, no envelope,
     *                  status other than ok, an answer from the HTTP cache, no {@code artistInfo2},
     *                  or its similar artists sent as null), false if the server answered. May be null.
     */
    public MutableLiveData<ArtistInfo2> getArtistFullInfo(String id, @Nullable Consumer<Boolean> onOutcome) {
        return loadArtistFullInfo(id, onOutcome, true);
    }

    private MutableLiveData<ArtistInfo2> loadArtistFullInfo(String id, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<ArtistInfo2> artistFullInfo = new MutableLiveData<>(null);

        com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient client = App.getSubsonicClientInstance(false).getBrowsingClient();
        // The reporting mode may replace the saved copy: it asks the server, whatever the cache holds.
        (reporting ? client.getArtistInfo2ForRefresh(id) : client.getArtistInfo2(id))
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        ArtistInfo2 info;
                        if (reporting) {
                            info = LoadOutcome.savable(response, SubsonicResponse::getArtistInfo2, "similarArtist");
                        } else {
                            info = response.isSuccessful() && response.body() != null
                                    && response.body().getSubsonicResponse() != null
                                    ? response.body().getSubsonicResponse().getArtistInfo2() : null;
                        }
                        if (info != null) artistFullInfo.setValue(info);
                        if (info != null) LoadOutcome.report(onOutcome, false);
                        else LoadOutcome.reportNoItem(onOutcome, response);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return artistFullInfo;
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

    public MutableLiveData<ArtistID3> getArtist(String id) {
        MutableLiveData<ArtistID3> artist = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getArtist() != null) {
                            artist.setValue(response.body().getSubsonicResponse().getArtist());
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {

                    }
                });

        return artist;
    }

    /** {@link #lookupArtist(String, String)} for a caller that does not know the artist's name. */
    public MutableLiveData<AssetLookup<ArtistID3>> lookupArtist(String id) {
        return lookupArtist(id, null);
    }

    /**
     * For every link to an artist (the asset link navigator, the album page, "Go to artist" in a
     * song's or album's menu): always delivers exactly one outcome, unlike {@link #getArtist}
     * which stays silent when the artist is gone or the call fails. The rule is
     * {@link ArtistLinkLookup}: offline the server is not asked; online it is, and an artist that
     * is gone (error 70) is {@link AssetLookup.Status#NOT_FOUND}; without a usable answer the saved
     * artist is used, then a minimal artist (id and name) when {@code name} is known, and only then
     * {@link AssetLookup.Status#UNREACHABLE}.
     *
     * @param name the artist's name when the caller knows it, else null.
     */
    public MutableLiveData<AssetLookup<ArtistID3>> lookupArtist(String id, @Nullable String name) {
        MutableLiveData<AssetLookup<ArtistID3>> result = new MutableLiveData<>();
        linkLookup.lookup(id, name, result::setValue);
        return result;
    }

    /** The server half of {@link #lookupArtist(String, String)}: one request, always one classified answer. */
    private void askServerForArtist(String id, Consumer<AssetLookup<ArtistID3>> deliver) {
        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        deliver.accept(AssetLookup.classify(response, null, sr -> sr.getArtist()));
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        deliver.accept(AssetLookup.unreachable());
                    }
                });
    }

    /** The saved half of {@link #lookupArtist(String, String)}: the stored artist of the active server, or null. */
    private static void readSavedArtist(String id, Consumer<ArtistID3> deliver) {
        LibraryGraph.getArtistRepository().cachedArtistAsync(id, deliver);
    }

    public MutableLiveData<List<Child>> getInstantMix(ArtistID3 artist, int count) {
        // Delegate to the centralized SongRepository
        return new SongRepository().getInstantMix(artist.getId(), SeedType.ARTIST, count);
    }

    /**
     * Reporting mode of {@link #getInstantMix(ArtistID3, int)}: ends once, as
     * {@link SongRepository#getInstantMixReporting} does.
     */
    public MutableLiveData<List<Child>> getInstantMixReporting(ArtistID3 artist, int count, @Nullable Consumer<Boolean> onOutcome) {
        return new SongRepository().getInstantMixReporting(artist.getId(), SeedType.ARTIST, count, onOutcome);
    }

    /**
     * Every song of the artist, for an action that must say why nothing happened. {@code onSongs} gets
     * the songs (the saved ones when the server cannot be reached and some are saved) and
     * {@code onFailed} runs instead when there are none to give; one of them runs once, on the
     * main thread.
     */
    public void getArtistAllSongsReporting(String artistId, Consumer<List<Child>> onSongs, Runnable onFailed) {
        getArtistAllSongs(artistId, new ArtistSongsCallback() {
            @Override public void onSongsCollected(List<Child> songs) {
                onSongs.accept(songs);
            }

            @Override public void onFailed(List<Child> songs) {
                if (songs == null || songs.isEmpty()) onFailed.run();
                else onSongs.accept(songs);
            }
        });
    }

    public MutableLiveData<List<Child>> getRandomSong(ArtistID3 artist, int count) {
        return loadRandomSong(artist, count, null, false);
    }

    /**
     * Reporting mode of {@link #getRandomSong(ArtistID3, int)}: ends once. {@code onOutcome} runs on
     * the main thread after the list was posted: true when there is nothing to play because the
     * server could not be asked and no songs are saved (nothing is posted), false when songs, or an
     * answer with none (an empty list is posted), came.
     */
    public MutableLiveData<List<Child>> getRandomSong(ArtistID3 artist, int count, @Nullable Consumer<Boolean> onOutcome) {
        return loadRandomSong(artist, count, onOutcome, true);
    }

    private MutableLiveData<List<Child>> loadRandomSong(ArtistID3 artist, int count, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<Child>> randomSongs = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getArtist(artist.getId())
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (ArtistCacheFallback.shouldFallBack(response, null)) {
                            fallBackToCachedRandomSongs(artist, count, randomSongs, onOutcome);
                            return;
                        }
                        if (response.isSuccessful() && response.body() != null &&
                                response.body().getSubsonicResponse().getArtist() != null &&
                                response.body().getSubsonicResponse().getArtist().getAlbums() != null) {

                            List<AlbumID3> albums = response.body().getSubsonicResponse().getArtist().getAlbums();
                            Log.d("ArtistRepository", "Got albums directly: " + albums.size());
                            if (albums.isEmpty()) {
                                Log.d("ArtistRepository", "No albums found in artist response");
                                if (reporting) {
                                    randomSongs.setValue(new ArrayList<>());
                                    LoadOutcome.report(onOutcome, false);
                                }
                                return;
                            }

                            Collections.shuffle(albums);
                            int[] counts = albums.stream().mapToInt(AlbumID3::getSongCount).toArray();
                            Arrays.parallelPrefix(counts, Integer::sum);
                            int albumLimit = 0;
                            int multiplier = 4; // get more than the limit so we can shuffle them
                            while (albumLimit < albums.size() && counts[albumLimit] < count * multiplier)
                                albumLimit++;
                            Log.d("ArtistRepository", String.format("Retaining %d/%d albums", albumLimit, albums.size()));

                            fetchAllAlbumSongsWithCallback(albums.stream().limit(albumLimit).collect(Collectors.toList()), artist.getId(), artist.getName(), songs -> {
                                Collections.shuffle(songs);
                                randomSongs.setValue(songs.stream().limit(count).collect(Collectors.toList()));
                                LoadOutcome.report(onOutcome, false);
                            });
                        } else {
                            Log.d("ArtistRepository", "Failed to get artist info");
                            LoadOutcome.report(onOutcome, true);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.d("ArtistRepository", "Error getting artist info: " + t.getMessage());
                        fallBackToCachedRandomSongs(artist, count, randomSongs, onOutcome);
                    }
                });

        return randomSongs;
    }

    /** By name only: for a caller that has no artist id. */
    public MutableLiveData<List<Child>> getTopSongs(String artistName, int count) {
        return getTopSongs(null, artistName, count);
    }

    /**
     * Sends the artist id when the active server declares topSongsByArtistId v1 and an id is known,
     * the name otherwise (EXT-007, OS-EXT-004).
     */
    public MutableLiveData<List<Child>> getTopSongs(@Nullable String artistId, String artistName, int count) {
        return loadTopSongs(artistId, artistName, count, null, false);
    }

    /**
     * Reporting mode: like {@link #getTopSongs(String, String, int)}, except that the LiveData has
     * no value until the call ends, a failed call posts nothing (so a caller keeps the list it
     * has) and an answer that may replace the saved list ({@link LoadOutcome#savable}) posts, an
     * empty list when the artist has no top songs.
     *
     * @param onOutcome called once, on the main thread, after the list was posted: true if the
     *                  call failed (transport, non-2xx, "not supported" included, no body, no
     *                  envelope, status other than ok, an answer from the HTTP cache, no
     *                  {@code topSongs}, or its songs sent as null), false if the server answered
     *                  (also with no songs). May be null.
     */
    public MutableLiveData<List<Child>> getTopSongs(@Nullable String artistId, String artistName, int count, @Nullable Consumer<Boolean> onOutcome) {
        return loadTopSongs(artistId, artistName, count, onOutcome, true);
    }

    private MutableLiveData<List<Child>> loadTopSongs(@Nullable String artistId, String artistName, int count, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<Child>> topSongs = reporting ? new MutableLiveData<>() : new MutableLiveData<>(new ArrayList<>());

        // The reporting mode may replace the saved list: it asks the server, whatever the cache holds.
        topSongsCall(App.getSubsonicClientInstance(false).getBrowsingClient(), artistId, artistName, count,
                OpenSubsonicExtensionsUtil.supports(TOP_SONGS_BY_ARTIST_ID, 1), reporting)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call,
                                           @NonNull Response<ApiResponse> response) {
                        TopSongs answered;
                        if (reporting) {
                            answered = LoadOutcome.savable(response, SubsonicResponse::getTopSongs, "song");
                            // Songs of which none has an id would replace the saved ones with entries that name nothing.
                            if (answered != null && LibraryRemoteDataSource.noneHasAnId(answered.getSongs(), Child::getId)) {
                                answered = null;
                            }
                        } else {
                            answered = response.isSuccessful()
                                    && response.body() != null
                                    && response.body().getSubsonicResponse() != null
                                    ? response.body().getSubsonicResponse().getTopSongs() : null;
                        }
                        // The plain call posts an empty list for whatever is not an answer with songs.
                        if (!reporting || answered != null) {
                            List<Child> fetched = answered == null ? null : answered.getSongs();
                            topSongs.setValue(fetched != null ? fetched : new ArrayList<>());
                        }
                        if (answered != null) LoadOutcome.report(onOutcome, false);
                        else LoadOutcome.reportNoItem(onOutcome, response);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call,
                                          @NonNull Throwable t) {
                        if (!reporting) topSongs.setValue(new ArrayList<>());
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return topSongs;
    }

    /**
     * The choice rule: the id variant when the server declares the extension and the id is not
     * blank, the name variant otherwise. The decision is a parameter so a test need not depend on
     * the app's active server.
     */
    @VisibleForTesting
    public static Call<ApiResponse> topSongsCall(BrowsingClient client, @Nullable String artistId, String artistName,
                                                 int count, boolean serverDeclaresTopSongsByArtistId) {
        return topSongsCall(client, artistId, artistName, count, serverDeclaresTopSongsByArtistId, false);
    }

    /** {@code fromServer} takes the variant the HTTP cache never answers. */
    private static Call<ApiResponse> topSongsCall(BrowsingClient client, @Nullable String artistId, String artistName,
                                                  int count, boolean serverDeclaresTopSongsByArtistId, boolean fromServer) {
        if (serverDeclaresTopSongsByArtistId && artistId != null && !artistId.trim().isEmpty()) {
            return fromServer ? client.getTopSongsByArtistIdForRefresh(artistId, count) : client.getTopSongsByArtistId(artistId, count);
        }
        return fromServer ? client.getTopSongsForRefresh(artistName, count) : client.getTopSongs(artistName, count);
    }

    private void addToMutableLiveData(MutableLiveData<List<ArtistID3>> liveData, ArtistID3 artist) {
        List<ArtistID3> liveArtists = liveData.getValue();
        if (liveArtists != null) liveArtists.add(artist);
        liveData.setValue(liveArtists);
    }
}
