package com.gesaracino.cithara.viewmodel;

import static java.util.stream.Collectors.groupingBy;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.artist.AlbumsState;
import com.gesaracino.cithara.library.artist.ArtistExtrasStore;
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository;
import com.gesaracino.cithara.library.artist.ArtistPlayOrder;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.FavoriteRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.ArtistInfo2;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.SimilarArtistID3;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionAvailability;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StarredSync;
import com.gesaracino.cithara.util.FavoriteRegistry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Iterator;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public class ArtistPageViewModel extends AndroidViewModel {
    private final AlbumRepository albumRepository;
    private final ArtistRepository artistRepository;
    private final FavoriteRepository favoriteRepository;

    private ArtistID3 artist;

    private final MutableLiveData<List<AlbumID3>> appearsOn = new MutableLiveData<>();
    private final MutableLiveData<Map<String, List<AlbumID3>>> mapOfAlbums = new MutableLiveData<>();
    private final MutableLiveData<AlbumsState> albumsState = new MutableLiveData<>();

    // Albums and Appears on, by the section rule (SectionAvailability). Both come from the one
    // artist load: its data is the artist's own albums and the albums it appears on (null while
    // there is nothing to show), its outcome follows AlbumsState (LOADING: null, AVAILABLE: false,
    // UNAVAILABLE: true).
    private final MutableLiveData<List<AlbumID3>> ownAlbumsData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> albumsFailed = new MutableLiveData<>(null);
    private final MediatorLiveData<SectionState> albumsSectionState = new MediatorLiveData<>();
    private final SectionStateLiveData appearsOnSectionState;
    // The artist could not be loaded and Albums shows the saved albums of this artist (OUX-2.04):
    // always the "saved on this phone" notice, offline or not, as they are part of the artist's albums only (D-3).
    private final MutableLiveData<Boolean> albumsSavedOnly = new MutableLiveData<>(false);

    /** The artist's own albums, as the page last loaded them: what the Play button walks through. */
    private List<AlbumID3> ownAlbums = Collections.emptyList();

    // The biography and similar artists the page observes: the saved copy first, then the last
    // getArtistInfo() answer, which a refresh feeds again.
    private MutableLiveData<ArtistInfo2> artistInfo;
    private String artistInfoId;
    // The outcome of the getArtistInfo2 call: null until it ended, true when it failed, false when the server answered.
    private MutableLiveData<Boolean> artistInfoFailed;
    // The data of More like this and About, taken from the answer: null until there is one, a
    // (possibly empty) list after.
    private LiveData<List<SimilarArtistID3>> similarArtists;
    private LiveData<List<String>> biography;

    // The top songs the page observes: the saved copy first, then the last getArtistTopSongList()
    // answer, which a refresh feeds again. No value until one of them (a failed call posts nothing).
    private MutableLiveData<List<Child>> topSongs;
    // The outcome of the top songs call, as above.
    private MutableLiveData<Boolean> topSongsFailed;

    // What Top songs, More like this and About show (see SectionAvailability): each belongs to the
    // data and outcome above, so it is dropped with them.
    private SectionStateLiveData topSongsState;
    private SectionStateLiveData biographyState;
    private SectionStateLiveData similarArtistsState;

    // The library repository, read when needed: it is not ready before the app has started.
    private final Supplier<ArtistLibraryRepository> libraryRepository;

    // The saved copy of the top songs, similar artists and biography, read when needed for the same reason.
    private final Supplier<ArtistExtrasStore> extrasStore;

    // NetworkGraph.offlineMode's state: no usable network, or the server is unreachable.
    private final LiveData<Boolean> offline;

    // Tells when the app left offline mode, so the two loads that failed are made again.
    private final ReconnectGate reconnectGate;
    private ServerChangeGate serverChangeGate = new ServerChangeGate(null, java.util.Collections.emptyMap());
    private final ServerChangeLoadQueue infoChangeQueue = new ServerChangeLoadQueue();
    private int infoSequence;
    private int serverChangeEpoch;
    private final ServerChangeLoadQueue songsChangeQueue = new ServerChangeLoadQueue();
    private int songsSequence;


    // True while a pull-to-refresh runs.
    private final MutableLiveData<Boolean> refreshing = new MutableLiveData<>(false);

    // Counts the pages shown (setArtist). A refresh that ends after the page moved on, to another
    // artist or to a new view of the same one, must not touch the page that is shown now.
    private int page;

    // The step before a pull (ManualRefresh.prepareThen), and whether the model was cleared: the
    // quiet refresh after a background probe does nothing then.
    private final BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;

    public ArtistPageViewModel(@NonNull Application application) {
        this(application, new AlbumRepository(), new ArtistRepository(), new FavoriteRepository(), LibraryGraph::getArtistRepository,
                LibraryGraph::getArtistExtrasStore, NetworkGraph.getOfflineMode().isOfflineLiveData(), NetworkGraph.getOfflineMode().currentReconnects());
        serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
        infoChangeQueue.setActiveServerProvider(ActiveServer::current);
        songsChangeQueue.setActiveServerProvider(ActiveServer::current);
    }

    @VisibleForTesting
    ArtistPageViewModel(@NonNull Application application, @NonNull AlbumRepository albumRepository, @NonNull ArtistRepository artistRepository,
                        @NonNull FavoriteRepository favoriteRepository, @NonNull Supplier<ArtistLibraryRepository> libraryRepository,
                        @NonNull Supplier<ArtistExtrasStore> extrasStore, @NonNull LiveData<Boolean> offline, long reconnectsAtStart) {
        this(application, albumRepository, artistRepository, favoriteRepository, libraryRepository, extrasStore, offline, reconnectsAtStart,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    ArtistPageViewModel(@NonNull Application application, @NonNull AlbumRepository albumRepository, @NonNull ArtistRepository artistRepository,
                        @NonNull FavoriteRepository favoriteRepository, @NonNull Supplier<ArtistLibraryRepository> libraryRepository,
                        @NonNull Supplier<ArtistExtrasStore> extrasStore, @NonNull LiveData<Boolean> offline, long reconnectsAtStart,
                        @NonNull BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.prepare = prepare;

        this.albumRepository = albumRepository;
        this.artistRepository = artistRepository;
        this.favoriteRepository = favoriteRepository;
        this.libraryRepository = libraryRepository;
        this.extrasStore = extrasStore;
        this.offline = offline;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        SectionStateLiveData albumsBase = new SectionStateLiveData(ownAlbumsData, albumsFailed, offline);
        Runnable updateAlbumsState = () -> {
            SectionState base = albumsBase.getValue();
            SectionState state = Boolean.TRUE.equals(albumsSavedOnly.getValue()) && base != null ? SectionState.DATA_SAVED_ONLY : base;
            if (state != null && state != albumsSectionState.getValue()) albumsSectionState.setValue(state);
        };
        albumsSectionState.addSource(albumsBase, s -> updateAlbumsState.run());
        albumsSectionState.addSource(albumsSavedOnly, s -> updateAlbumsState.run());
        this.appearsOnSectionState = new SectionStateLiveData(appearsOn, albumsFailed, offline);
    }

    public void fetchCategorizedAlbums(androidx.lifecycle.LifecycleOwner owner) {
        // The view model outlives the page: drop the previous page's state, or a REMOVED left by
        // another artist would close this one as soon as the fragment observes it.
        albumsState.setValue(null);
        ownAlbums = Collections.emptyList();
        // Albums and Appears on start the new page with nothing and no outcome ("Loading…").
        albumsSavedOnly.setValue(false);
        ownAlbumsData.setValue(null);
        appearsOn.setValue(null);
        albumsFailed.setValue(null);

        libraryRepository.get().artistDetailLiveData(artist.getId()).observe(owner, detail -> {
            if (detail == null) return;

            applyCachedArtist(detail.getArtist());
            AlbumsState state = detail.getAlbumsState();
            albumsState.setValue(state);

            // Never fetched and the load failed: the saved albums of this artist, if the phone has any.
            // They are shown as what is saved (never as the artist's list, D-3), so Play walks them only.
            boolean savedOnly = detail.getSavedOnly();
            if (!java.util.Objects.equals(albumsSavedOnly.getValue(), savedOnly)) albumsSavedOnly.setValue(savedOnly);
            if (savedOnly) {
                List<AlbumID3> savedAlbums = detail.getSavedAlbums();
                ownAlbums = savedAlbums;
                mapOfAlbums.setValue(categorize(savedAlbums, artist.getId()).sections);
                ownAlbumsData.setValue(savedAlbums);
                appearsOn.setValue(null);
                albumsFailed.setValue(true);
                return;
            }

            List<AlbumID3> albums = detail.getAlbums();
            switch (state) {
                case LOADING:
                    // The first load has not finished: no outcome yet.
                    albumsFailed.setValue(null);
                    // Nothing cached yet: publish nothing, so the page keeps its placeholders.
                    if (albums == null || albums.isEmpty()) return;
                    break;
                case UNAVAILABLE:
                    // Never fetched, and the last attempt failed: no albums, and the load failed.
                    ownAlbums = Collections.emptyList();
                    mapOfAlbums.setValue(Collections.emptyMap());
                    ownAlbumsData.setValue(null);
                    appearsOn.setValue(null);
                    albumsFailed.setValue(true);
                    return;
                case REMOVED:
                    // The page closes itself (ArtistPageFragment); its sections are of no matter now.
                    ownAlbums = Collections.emptyList();
                    mapOfAlbums.setValue(Collections.emptyMap());
                    ownAlbumsData.setValue(null);
                    appearsOn.setValue(null);
                    return;
                case AVAILABLE:
                    // The server answered (an artist may have no albums, or only some it appears on).
                    albumsFailed.setValue(false);
                    break;
                default:
                    break;
            }

            Categorized categorized = categorize(albums, artist.getId());
            ownAlbums = albums == null ? Collections.emptyList() : albums.stream()
                    .filter(a -> Objects.equals(a.getArtistId(), artist.getId()))
                    .collect(Collectors.toList());
            mapOfAlbums.setValue(categorized.sections);
            ownAlbumsData.setValue(ownAlbums);
            appearsOn.setValue(categorized.appearsOn);
        });
    }

    /**
     * Refreshes the header fields from the cached artist. The navigation object stays the same
     * instance; the starred flag is left alone, since the favorite toggle changes it locally.
     */
    private void applyCachedArtist(ArtistID3 cached) {
        if (cached == null || artist == null) return;
        artist.setAlbumCount(cached.getAlbumCount());
        String coverArtId = cached.getCoverArtId();
        if (coverArtId != null && !coverArtId.trim().isEmpty()) artist.setCoverArtId(coverArtId);
    }

    /** The albums of an artist split in the sections of the page, see {@link #categorize}. */
    static final class Categorized {
        final Map<String, List<AlbumID3>> sections;
        final List<AlbumID3> appearsOn;

        Categorized(Map<String, List<AlbumID3>> sections, List<AlbumID3> appearsOn) {
            this.sections = sections;
            this.appearsOn = appearsOn;
        }
    }

    /**
     * Sorts the albums by descending year, then splits them in the artist's own albums, grouped by
     * {@link #sectionType}, and the albums the artist only appears on. The input list belongs to
     * the repository and is never modified: a sorted copy is used.
     */
    static Categorized categorize(List<AlbumID3> albums, String artistId) {
        if (albums == null) return new Categorized(Collections.emptyMap(), Collections.emptyList());

        java.util.function.Predicate<AlbumID3> sameArtist = a -> Objects.equals(a.getArtistId(), Objects.requireNonNull(artistId));
        List<AlbumID3> sorted = new ArrayList<>(albums);
        sorted.sort(Comparator.comparing(AlbumID3::getYear).reversed());

        Map<String, List<AlbumID3>> sections = sorted.stream()
                .filter(sameArtist)
                .collect(groupingBy(ArtistPageViewModel::sectionType));
        List<AlbumID3> others = sorted.stream()
                .filter(a -> !sameArtist.test(a))
                .collect(Collectors.toList());
        return new Categorized(sections, others);
    }

    /**
     * The section an album is filed under, never blank: AlbumSectionsAdapter titles a
     * section outside its own list from the first character of this value.
     */
    static String sectionType(AlbumID3 album) {
        List<String> releaseTypes = album.getReleaseTypes();

        if (releaseTypes != null && !releaseTypes.isEmpty() && releaseTypes.get(0) != null) {
            String releaseType = releaseTypes.get(0).trim().toLowerCase();
            if (!releaseType.isEmpty()) {
                return releaseType;
            }
        }

        return getAutoType(album);
    }

    private static String getAutoType(AlbumID3 album) {
        // Fallback to song count if releaseTypes is not available
        int songCount = album.getSongCount() != null ? album.getSongCount() : 0;
        if (songCount >= 8) {
            return "album";
        } else if (songCount <= 2) {
            return "single";
        } else {
            return "ep";
        }
    }

    public LiveData<Map<String, List<AlbumID3>>> getMapOfAlbums() { return mapOfAlbums; }
    public LiveData<List<AlbumID3>> getAppearsOn() { return appearsOn; }

    /** The state of the artist's album list, for the page to close itself on {@link AlbumsState#REMOVED}. What Albums shows is {@link #getAlbumsSectionState()}. */
    public LiveData<AlbumsState> getAlbumsState() { return albumsState; }

    /**
     * Albums: what the section shows, by {@link SectionAvailability}. Offline with nothing saved
     * it is "You're offline, and nothing is saved on your device yet", online and failed "Couldn't update", an answer with no albums of the artist's
     * own "No content", the first load "Loading…".
     */
    public LiveData<SectionState> getAlbumsSectionState() { return albumsSectionState; }

    /** Appears on: like {@link #getAlbumsSectionState()}, for the albums the artist only appears on (same load). */
    public LiveData<SectionState> getAppearsOnSectionState() { return appearsOnSectionState; }

    /**
     * One getArtistInfo2 request per artist: the page's bio and similar-artists views share it. The
     * LiveData first has the saved copy of the artist (if there is one, read off the main thread),
     * and then the server's answer, which replaces it and is saved. A copy that arrives after an
     * answer, or after the page moved on, is dropped.
     */
    public LiveData<ArtistInfo2> getArtistInfo(String id) {
        if (artistInfo == null || !Objects.equals(artistInfoId, id)) {
            MutableLiveData<Boolean> failed = new MutableLiveData<>(null);
            artistInfoFailed = failed;
            artistInfoId = id;
            // What the page observes: no value until the saved copy or the answer. Not the repository's own LiveData.
            MutableLiveData<ArtistInfo2> info = new MutableLiveData<>(null);
            artistInfo = info;
            similarArtists = Transformations.map(info, answer -> answer == null ? null
                    : answer.getSimilarArtists() != null ? answer.getSimilarArtists() : Collections.<SimilarArtistID3>emptyList());
            biography = Transformations.map(info, answer -> answer == null ? null
                    : isBlank(answer.getBiography()) ? Collections.<String>emptyList() : Collections.singletonList(answer.getBiography()));
            biographyState = null;
            similarArtistsState = null;

            ArtistExtrasStore store = extrasStore.get();
            String serverId = store.serverIdForRequest();
            showSavedInfo(store, serverId, id, info);
            askArtistInfo(store, serverId, id, info, failed);
        }
        return artistInfo;
    }

    /** Puts the saved info of the artist into {@code target}, unless an answer is already there or the page moved on. */
    private void showSavedInfo(ArtistExtrasStore store, @Nullable String serverId, String artistId, MutableLiveData<ArtistInfo2> target) {
        if (serverId == null) return;
        int startedOn = page;
        int epoch = serverChangeEpoch;
        store.readInfoAsync(serverId, artistId, saved -> {
            if (saved != null && epoch == serverChangeEpoch && startedOn == page && artistInfo == target && target.getValue() == null) target.setValue(saved);
        });
    }

    /**
     * Asks the server for the artist info and gives the answer to {@code target} (the LiveData the
     * page observes) and to the store. A failed call posts nothing, saves nothing and says "failed";
     * a page that moved on drops the report and the answer, but the answer is still saved for its
     * artist, under the server the request was sent for.
     */
    private void askArtistInfo(ArtistExtrasStore store, @Nullable String serverId, String artistId,
                               MutableLiveData<ArtistInfo2> target, MutableLiveData<Boolean> failed) {
        int sequence = ++infoSequence;
        int epoch = serverChangeEpoch;
        long count = serverId == null ? 0L : store.changeCount(serverId);
        infoChangeQueue.select(serverId);
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token infoChangeQueueToken = infoChangeQueue.started();
        MutableLiveData<ArtistInfo2> fresh = artistRepository.getArtistFullInfo(artistId, outcome -> {
            store.deliverIfCurrent(serverId, count, () -> { if (artistInfo == target && sequence == infoSequence) failed.setValue(outcome); });
            if (infoChangeQueue.finished(infoChangeQueueToken) && artist != null) reloadArtistInfo(artist.getId());
        });
        PageRefresh.forwardAnswer(fresh, target, () -> store.isCurrent(serverId, count) && artistInfo == target && sequence == infoSequence, answer -> {
            if (serverId != null && store.isCurrent(serverId, count) && epoch == serverChangeEpoch && (sequence == infoSequence || artistInfo != target)) store.saveInfoAsync(serverId, artistId, answer, count);
        }, work -> store.deliverIfCurrent(serverId, count, work));
    }

    /**
     * About: what the section shows, by {@link SectionAvailability}. Its data is one item (the
     * biography) or none, from the {@link #getArtistInfo} of the shown artist; the outcome is that
     * call's. A server that has no such operation gave no answer: a failure, and a saved copy stays.
     */
    public LiveData<SectionState> getBiographyState() {
        getArtistInfo(artist.getId());
        if (biographyState == null) {
            biographyState = new SectionStateLiveData(biography, artistInfoFailed, offline);
        }
        return biographyState;
    }

    /** More like this: like {@link #getBiographyState()}, for the similar artists of the same answer. */
    public LiveData<SectionState> getSimilarArtistsState() {
        getArtistInfo(artist.getId());
        if (similarArtistsState == null) {
            similarArtistsState = new SectionStateLiveData(similarArtists, artistInfoFailed, offline);
        }
        return similarArtistsState;
    }

    /** True when there is no biography to show: none, or one that is empty once readable (the page shows it that way). */
    private static boolean isBlank(@Nullable String text) {
        return text == null || text.trim().isEmpty() || MusicUtil.forceReadableString(text).trim().isEmpty();
    }

    /**
     * The top songs. No value until the saved copy (if there is one) or the server's answer: a
     * failed call (a server without the operation included) posts nothing, and an artist with no
     * top songs gets an empty list, so "not answered" and "answered with nothing" differ, see
     * {@link #getTopSongsState()}. The answer replaces the saved copy and is saved; a copy that
     * arrives after the answer, or after the page moved on, is dropped. Asks the server on each call.
     */
    public LiveData<List<Child>> getArtistTopSongList() {
        MutableLiveData<Boolean> failed = new MutableLiveData<>(null);
        topSongsFailed = failed;
        topSongsState = null;
        // What the page observes: no value until the saved copy or the answer. Not the repository's own LiveData.
        MutableLiveData<List<Child>> songs = new MutableLiveData<>();
        topSongs = songs;

        ArtistExtrasStore store = extrasStore.get();
        String serverId = store.serverIdForRequest();
        showSavedTopSongs(store, serverId, artist.getId(), songs);
        askTopSongs(store, serverId, artist.getId(), songs, failed);
        return songs;
    }

    /** Puts the saved top songs of the artist into {@code target}, unless an answer is already there or the page moved on. */
    private void showSavedTopSongs(ArtistExtrasStore store, @Nullable String serverId, String artistId, MutableLiveData<List<Child>> target) {
        if (serverId == null) return;
        int startedOn = page;
        int epoch = serverChangeEpoch;
        store.readTopSongsAsync(serverId, artistId, saved -> {
            if (saved != null && epoch == serverChangeEpoch && startedOn == page && topSongs == target && target.getValue() == null) target.setValue(saved);
        });
    }

    /** As {@link #askArtistInfo}, for the top songs. */
    private void askTopSongs(ArtistExtrasStore store, @Nullable String serverId, String artistId,
                             MutableLiveData<List<Child>> target, MutableLiveData<Boolean> failed) {
        int sequence = ++songsSequence;
        int epoch = serverChangeEpoch;
        long count = serverId == null ? 0L : store.changeCount(serverId);
        songsChangeQueue.select(serverId);
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token songsChangeQueueToken = songsChangeQueue.started();
        // The reporting overload: a failed call posts nothing and reports it.
        MutableLiveData<List<Child>> fresh = artistRepository.getTopSongs(artistId, artist.getName(), 20, outcome -> {
            store.deliverIfCurrent(serverId, count, () -> { if (topSongs == target && sequence == songsSequence) failed.setValue(outcome); });
            if (songsChangeQueue.finished(songsChangeQueueToken) && artist != null) reloadTopSongs(artist.getId());
        });
        PageRefresh.forwardAnswer(fresh, target, () -> store.isCurrent(serverId, count) && topSongs == target && sequence == songsSequence, answer -> {
            if (serverId != null && store.isCurrent(serverId, count) && epoch == serverChangeEpoch && (sequence == songsSequence || topSongs != target)) store.saveTopSongsAsync(serverId, artistId, answer, count);
        }, work -> store.deliverIfCurrent(serverId, count, work));
    }

    /**
     * Top songs: what the section shows, by {@link SectionAvailability}, for the list the last
     * {@link #getArtistTopSongList()} returned (which it asks for if the page has not yet).
     */
    public LiveData<SectionState> getTopSongsState() {
        if (topSongs == null) getArtistTopSongList();
        if (topSongsState == null) {
            topSongsState = new SectionStateLiveData(topSongs, topSongsFailed, offline);
        }
        return topSongsState;
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode, a load of the page that failed (top songs, or the artist
     * info that gives More like this and About) is made again, for the artist on screen, with no
     * spinner and no message. A load that went well is left alone. Main thread only.
     *
     * The state of each section follows the offline mode by itself (see SectionStateLiveData);
     * this is only the trigger that makes the data catch up.
     */
    public void onServerChanges(java.util.Map<String, Long> counts) {
        onServerChanges(ActiveServer.current(), counts);
    }

    @VisibleForTesting
    void onServerChanges(String serverId, java.util.Map<String, Long> counts) {
        boolean selectionChanged = !java.util.Objects.equals(serverChangeGate.getServer(), serverId);
        infoChangeQueue.select(serverId);
        songsChangeQueue.select(serverId);
        boolean changed = serverChangeGate.changed(serverId, counts);
        if (!changed && !selectionChanged) return;
        serverChangeEpoch++;
        if (artist == null) return;
        if (artistInfo != null) {
            infoSequence++;
            if (changed && infoChangeQueue.request()) reloadArtistInfo(artist.getId());
        }
        if (topSongs != null) {
            songsSequence++;
            if (changed && songsChangeQueue.request()) reloadTopSongs(artist.getId());
        }
    }

    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects) || artist == null) return;

        String artistId = artist.getId();
        if (topSongs != null && Boolean.TRUE.equals(topSongsFailed.getValue())) {
            topSongsFailed.setValue(null);
            reloadTopSongs(artistId);
        }
        if (artistInfo != null && Boolean.TRUE.equals(artistInfoFailed.getValue())) {
            artistInfoFailed.setValue(null);
            reloadArtistInfo(artistId);
        }
    }

    /**
     * Pull-to-refresh: asks the server for the artist again, whatever its age and the failure
     * cool-down. The albums update by themselves through the flow the page observes; a failed call
     * keeps what is shown (the repository keeps its rows). Does nothing while a refresh runs. Main
     * thread only.
     *
     * <p>The biography and similar artists, and the top songs, are asked again too, and the
     * LiveData the page observes get the new values. An extra whose call fails keeps its content
     * and its section reports the failure (see {@link SectionAvailability}: "Couldn't update" when
     * online, nothing more offline); one that answers replaces its content and clears the failure.
     * The message bar of {@code onFailed} is the artist refresh's alone.
     *
     * <ul>
     *   <li>{@link #getRefreshing()} is true until the artist refresh ended. The extras do not hold it.</li>
     *   <li>{@code onFailed} runs once, on the main thread, after the spinner went off, when the
     *   artist refresh failed. Not for an artist the server says is gone (the page closes itself on
     *   {@link AlbumsState#REMOVED}), and not for a refresh that was skipped.</li>
     *   <li>A refresh that ends after the page moved to another artist does nothing.</li>
     * </ul>
     *
     * @param onFailed what to do when the refresh failed; it may outlive the screen, so it must not
     *                 touch a view that can be gone. May be null.
     */
    public void refresh(@Nullable Runnable onFailed) {
        if (artist == null || Boolean.TRUE.equals(refreshing.getValue())) return;

        refreshing.setValue(true);
        int startedOn = page;
        String artistId = artist.getId();

        // ManualRefresh waits up to 1.5 s for the probe when the server is marked unreachable. Not online: the pull ends here with the offline message
        // (onFailed reads the offline state) and the probe it keeps running asks again, quietly,
        // if the server answers.
        prepare.accept(online -> {
            if (startedOn != page) return;

            if (!online) {
                refreshing.setValue(false);
                if (onFailed != null) onFailed.run();
            } else {
                forceRefresh(startedOn, artistId, onFailed, true);
            }
        }, () -> {
            if (cleared || startedOn != page) return;
            forceRefresh(startedOn, artistId, null, false);
        });
    }

    /** The pull's request: the extras and the artist, whatever their age. Quiet: no spinner to end and no message. */
    private void forceRefresh(int startedOn, String artistId, @Nullable Runnable onFailed, boolean loud) {
        reloadExtras(artistId);
        libraryRepository.get().refreshArtistForcedAsync(artistId, outcome -> {
            if (startedOn != page) return;

            if (!loud) return;
            refreshing.setValue(false);
            if (onFailed != null && PageRefresh.isAnnouncedFailure(outcome)) onFailed.run();
        });
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }

    /** True from the start of a pull-to-refresh until the artist refresh ended. Drives the spinner. */
    public LiveData<Boolean> getRefreshing() {
        return refreshing;
    }

    /**
     * Asks the extras the page has asked for again and gives each answer to the LiveData the page
     * observes. A failed call posts nothing, so the section on screen stays; an answer for a page
     * that is gone is dropped.
     */
    private void reloadExtras(String artistId) {
        if (artistInfo != null) reloadArtistInfo(artistId);
        if (topSongs != null) reloadTopSongs(artistId);
    }

    /**
     * Asks the artist info again. An answer replaces the data and says "not failed"; a failed call
     * posts nothing, keeps the data and says "failed", so the section shows what it had with
     * "Couldn't update" (online) or alone (offline). The report of a page that moved on is dropped.
     */
    private void reloadArtistInfo(String artistId) {
        ArtistExtrasStore store = extrasStore.get();
        askArtistInfo(store, store.serverIdForRequest(), artistId, artistInfo, artistInfoFailed);
    }

    /** The top songs again, as {@link #reloadArtistInfo}. */
    private void reloadTopSongs(String artistId) {
        ArtistExtrasStore store = extrasStore.get();
        askTopSongs(store, store.serverIdForRequest(), artistId, topSongs, topSongsFailed);
    }

    /** A random sample of the artist's songs, in reporting mode: {@code onOutcome} says whether there was nothing to play because the songs could not be had. */
    public LiveData<List<Child>> getArtistShuffleList(Consumer<Boolean> onOutcome) {
        return artistRepository.getRandomSong(artist, 50, onOutcome);
    }

    /**
     * All the songs of the artist, as the shuffle fetches them (every album's tracks, with the
     * cached fallback) but not shuffled: the oldest album first, the tracks in disc and track
     * order, see {@link ArtistPlayOrder}. {@code onSongs} gets them, or {@code onFailed} runs when
     * there are none to give.
     */
    public void loadArtistPlayList(Consumer<List<Child>> onSongs, Runnable onFailed) {
        // The albums are read when the songs arrive, so the latest list of the page is the one used.
        artistRepository.getArtistAllSongsReporting(artist.getId(),
                songs -> onSongs.accept(ArtistPlayOrder.order(ownAlbums, songs)), onFailed);
    }

    /** As {@link #loadArtistPlayList}, from the phone's copy only: no request is sent. */
    public void loadSavedArtistPlayList(Consumer<List<Child>> onSongs, Runnable onFailed) {
        artistRepository.getSavedArtistSongs(artist.getId(), null, 0,
                songs -> onSongs.accept(ArtistPlayOrder.order(ownAlbums, songs)), onFailed);
    }

    /** As the shuffle of {@link #getArtistShuffleList}, from the phone's copy only: no request is sent. */
    public void loadSavedArtistShuffleList(Consumer<List<Child>> onSongs, Runnable onFailed) {
        artistRepository.getSavedArtistSongs(artist.getId(), artist.getName(), 50, onSongs, onFailed);
    }

    /** The instant mix of the artist, in reporting mode: {@code onOutcome} says whether it failed. */
    public LiveData<List<Child>> getArtistInstantMix(Consumer<Boolean> onOutcome) {
        return artistRepository.getInstantMixReporting(artist, 30, onOutcome);
    }

    public ArtistID3 getArtist() {
        return artist;
    }

    public void setArtist(ArtistID3 artist) {
        this.artist = artist;
        // A new page view starts with a fresh request, so a failed one is not kept for good.
        this.artistInfo = null;
        this.artistInfoId = null;
        this.artistInfoFailed = null;
        this.similarArtists = null;
        this.biography = null;
        this.topSongs = null;
        this.topSongsFailed = null;
        this.topSongsState = null;
        this.biographyState = null;
        this.similarArtistsState = null;
        // A new page:a refresh of the earlier one has nothing left to end here.
        page++;
        refreshing.setValue(false);
    }

    public void setFavorite(Context context) {
        setFavorite(context, null);
    }

    /** Favourites are saved locally before delivery. */
    public void setFavorite(Context context, Runnable onSavedForLater) {
        setFavorite(context, FavoriteRegistry.resolve(FavoriteRegistry.Kind.ARTIST, artist.getId(), artist.getStarred() != null), onSavedForLater);
    }

    public void setFavorite(Context context, boolean currentlyStarred, Runnable onSavedForLater) {
        if (currentlyStarred) {
            // The app's offline state, as the "Offline" chip shows it: a server on the local network
            // answers also without validated internet, and a server known to be down is not tried.
            if (NetworkGraph.getOfflineMode().current()) {
                removeFavoriteOffline(onSavedForLater);
            } else {
                removeFavoriteOnline(onSavedForLater);
            }
        } else {
            if (NetworkGraph.getOfflineMode().current()) {
                setFavoriteOffline(onSavedForLater);
            } else {
                setFavoriteOnline(context, onSavedForLater);
            }
        }
    }

    private void removeFavoriteOffline(Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });
        artist.setStarred(null);
    }

    private void removeFavoriteOnline(Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });

        artist.setStarred(null);
    }

        private void setFavoriteOffline(Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onArtistStarred(getApplication(), favoriteTarget.getId());
        });
        artist.setStarred(new Date());
    }

    private void setFavoriteOnline(Context context, Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onArtistStarred(context, favoriteTarget.getId());
        });

        artist.setStarred(new Date());

    }

}
