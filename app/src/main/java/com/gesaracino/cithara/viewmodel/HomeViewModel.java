package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.album.AlbumListState;
import com.gesaracino.cithara.library.album.AlbumListSynchronizer;
import com.gesaracino.cithara.library.artist.ArtistExtrasStore;
import com.gesaracino.cithara.library.starred.StarredState;
import com.gesaracino.cithara.library.sync.RefreshOrigin;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import com.gesaracino.cithara.library.sync.SyncScopes;
import com.gesaracino.cithara.repository.ListAnswer;
import com.gesaracino.cithara.repository.ListOutcome;
import com.gesaracino.cithara.repository.NoListReason;
import com.gesaracino.cithara.repository.QueueRepository;
import com.gesaracino.cithara.model.Chronology;
import com.gesaracino.cithara.model.HomeSector;
import com.gesaracino.cithara.model.HomeSectorLayout;
import com.gesaracino.cithara.model.HomeSectorSelection;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.ChronologyRepository;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.SharingRepository;
import com.gesaracino.cithara.repository.SongRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.ui.section.KnownEmpty;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Constants.SeedType;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.function.Consumer;

public class HomeViewModel extends AndroidViewModel {
    private static final String TAG = "HomeViewModel";

    private static final String ALBUM_LIST_MOST_PLAYED = "frequent";
    private static final String ALBUM_LIST_RECENTLY_PLAYED = "recent";
    private static final String ALBUM_LIST_RECENTLY_ADDED = "newest";
    // This year's albums, newest first: not a getAlbumList2 type but a saved list like the others.
    private static final String ALBUM_LIST_NEW_RELEASES = AlbumListSynchronizer.NEW_RELEASES;

    private final BookmarkSync bookmarkSync;

    private final SongRepository songRepository;
    private final AlbumRepository albumRepository;
    private final ArtistRepository artistRepository;
    private final ChronologyRepository chronologyRepository;
    private final PlaylistRepository playlistRepository;
    private final SharingRepository sharingRepository;

    private final StarredAlbumsSyncViewModel albumsSyncViewModel;
    private final StarredArtistsSyncViewModel artistSyncViewModel;

    // Discovery: the last random pick saved, shown at once, and a new one asked of the server when
    // the saved one is older than an hour (see DiscoverySection).
    private final DiscoverySection discovery;
    // The four album lists below come from the library cache (Room first, revalidated in the
    // background). They are re-subscribed, which re-reads the music folder, whenever
    // albumListReload changes.
    private final MutableLiveData<Integer> albumListReload = new MutableLiveData<>(0);
    private final AlbumListSection mostPlayedAlbums;
    private final AlbumListSection recentlyPlayedAlbums;
    private final AlbumListSection recentlyAddedAlbums;
    private final AlbumListSection newReleasedAlbums;
    private final MutableLiveData<List<Integer>> years = new MutableLiveData<>(null);

    // Your top songs: one query at a time, over the chosen period (see TopSongsSection).
    private final TopSongsSection topSongs;
    // What a tap on Best of, Discovery or Made for you does: plays, or says why nothing plays.
    private final HomeMixes mixes;
    // The Playlists row: the saved playlists at once, refreshed from the server (see the class).
    private final PinnedPlaylistsSection pinnedPlaylists;
    private final MutableLiveData<List<Share>> shares = new MutableLiveData<>(null);
    // Read from the device, not the network: the saved resume points.
    private final ContinueListeningLiveData continueListening = ContinueListeningLiveData.create();

    // Outcome of the last network load of each section: null until one has finished, true when it
    // failed, false when the server answered. The four album lists and the five starred sections
    // carry theirs in the state of their repository flow, the Playlists row and Discovery in their
    // own section. A "failed" section is what the reconnect reloads. See SectionStateLiveData.
    private final MutableLiveData<Boolean> yearsFailed = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> sharesFailed = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> sharesWithoutList = new MutableLiveData<>(false);
    private final LatestSectionLoad<List<Integer>> yearLoad = new LatestSectionLoad<>(years, yearsFailed);
    private final LatestSectionLoad<List<Share>> sharesLoad = new LatestSectionLoad<>(shares, sharesFailed);
    private final LiveData<Boolean> isOffline = NetworkGraph.getOfflineMode().isOfflineLiveData();
    private final ServerChangeGate serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
    private final ReconnectGate reconnectGate = new ReconnectGate(NetworkGraph.getOfflineMode().currentReconnects());

    // The five starred sections, each a random sample of the cached starred items (see
    // StarredSection). Subscribing loads them; the repository revalidates once for all of them.
    private final StarredSection<Child> similarTracks = new StarredSection<>(10,
            (size, seed) -> LibraryGraph.getStarredRepository().starredSongsSampleLiveData(size, seed));
    private final StarredSection<ArtistID3> bestOfArtists = new StarredSection<>(20,
            (size, seed) -> LibraryGraph.getStarredRepository().starredArtistsSampleLiveData(size, seed));
    private final StarredSection<Child> starredTracks = new StarredSection<>(20,
            (size, seed) -> LibraryGraph.getStarredRepository().starredSongsSampleLiveData(size, seed));
    private final StarredSection<AlbumID3> starredAlbums = new StarredSection<>(20,
            (size, seed) -> LibraryGraph.getStarredRepository().starredAlbumsSampleLiveData(size, seed));
    private final StarredSection<ArtistID3> starredArtists = new StarredSection<>(20,
            (size, seed) -> LibraryGraph.getStarredRepository().starredArtistsSampleLiveData(size, seed));

    // Continue listening merges the phone's resume points with the server's bookmarks (synced at
    // most every five minutes), so it follows the offline rule; its source never reports a failure.
    // Your top songs reads only the phone's chronology: it is SectionStateLiveData.local, "No
    // content" when empty, also offline.
    private final LiveData<Boolean> neverFailed = new MutableLiveData<>(false);
    // True once a bookmark request was answered for the active server in this run: with no local
    // resume point either, the section is known empty and says "No content" offline.
    private final MutableLiveData<Boolean> bookmarksAnswered = new MutableLiveData<>(false);
    private final SectionStateLiveData continueListeningState = new SectionStateLiveData(continueListening, neverFailed, isOffline, bookmarksAnswered);
    private final SectionStateLiveData topSongsState;
    private final SectionStateLiveData flashbackState = new SectionStateLiveData(years, yearsFailed, isOffline);
    private final SectionStateLiveData sharesState = new SectionStateLiveData(shares, sharesFailed, isOffline);

    private List<HomeSector> sectors;

    private String cachedMusicFolderId = Preferences.getActiveMusicFolderId();
    private boolean folderRefreshPending;

    private static final String PLAYLISTS_PART = "playlists";
    private static final String DISCOVERY_PART = "discovery";
    private static final String SHARES_PART = "shares";
    private static final String FLASHBACK_PART = "flashback";
    private static final String STARRED_PART = "starred";
    private static final String BOOKMARKS_PART = "bookmarks";

    private final PullController pull;
    private LifecycleOwner pullOwner;

    @OptIn(markerClass = UnstableApi.class)
    public HomeViewModel(@NonNull Application application) {
        this(application, new PlaylistRepository(), LibraryGraph.getPlaylistCatalogueRepository().stateLiveData(),
                callback -> LibraryGraph.getPlaylistCatalogueRepository().refreshAsync(RefreshOrigin.USER, callback),
                (force, origin, done) -> new QueueRepository().syncBookmarksFromServerOutcome(force, origin, done),
                PullEnvironment.production());
    }

    /**
     * One bookmark request. The synchronizer behind it decides whether it goes out (offline rule,
     * freshness window, cool-down, single flight); {@code force} only asks it to ignore the window,
     * and {@code origin} says who asked: a pull's read is held back only without a device network.
     */
    @androidx.annotation.VisibleForTesting
    interface BookmarkSync {
        void run(boolean force, RefreshOrigin origin, Consumer<SyncOutcome> onDone);
    }

    /**
     * @param refreshPlaylists a forced pass of the playlist catalogue; the callback, when not null, gets its outcome
     * @param bookmarkSync one bookmark request, forced or not; the callback gets the outcome of the read
     */
    @androidx.annotation.VisibleForTesting
    @OptIn(markerClass = UnstableApi.class)
    HomeViewModel(@NonNull Application application, @NonNull PlaylistRepository playlists,
                  @NonNull LiveData<com.gesaracino.cithara.library.catalogue.CatalogueState<Playlist>> playlistSnapshot,
                  @NonNull Consumer<Consumer<SyncOutcome>> refreshPlaylists,
                  @NonNull BookmarkSync bookmarkSync,
                  @NonNull PullEnvironment pullEnvironment) {
        super(application);
        this.bookmarkSync = bookmarkSync;

        setHomeSectorList();

        songRepository = new SongRepository();
        albumRepository = new AlbumRepository();
        artistRepository = new ArtistRepository();
        chronologyRepository = new ChronologyRepository();
        topSongs = new TopSongsSection(
                chronologyRepository::getChronology,
                () -> {
                    String serverId = Preferences.getServerId();
                    return serverId != null ? serverId : "";
                });
        topSongsState = SectionStateLiveData.local(topSongs.getItems());
        playlistRepository = playlists;
        sharingRepository = new SharingRepository();

        albumsSyncViewModel = new StarredAlbumsSyncViewModel(application);
        artistSyncViewModel = new StarredArtistsSyncViewModel(application);

        mostPlayedAlbums = new AlbumListSection(ALBUM_LIST_MOST_PLAYED);
        recentlyPlayedAlbums = new AlbumListSection(ALBUM_LIST_RECENTLY_PLAYED);
        recentlyAddedAlbums = new AlbumListSection(ALBUM_LIST_RECENTLY_ADDED);
        newReleasedAlbums = new AlbumListSection(ALBUM_LIST_NEW_RELEASES);

        // The store is resolved when first used, so building the view model touches no database.
        discovery = new DiscoverySection(
                // The answer is saved as a new pick: it has to be the server's, also when no pull asked.
                onOutcome -> songRepository.getRandomSample(10, null, null, true, onOutcome),
                LibraryGraph::getSavedSongListStore,
                () -> SyncScopes.INSTANCE.folder(Preferences.getActiveMusicFolderId()),
                isOffline);

        pinnedPlaylists = new PinnedPlaylistsSection(playlistRepository, playlistSnapshot, isOffline,
                Preferences.getHomeSortPlaylists(), callback -> { refreshPlaylists.accept(callback); return kotlin.Unit.INSTANCE; });

        // The saved top songs are resolved when a tap needs them, so building the view model touches no database.
        mixes = new HomeMixes(
                OfflineNotice::isOffline,
                (track, onOutcome) -> songRepository.getInstantMixReporting(track.getId(), SeedType.TRACK, 20, onOutcome),
                (artist, onOutcome) -> artistRepository.getTopSongs(artist.getId(), artist.getName(), HomeMixes.SAVED_COUNT, onOutcome),
                HomeViewModel::readSavedTopSongs,
                HomeViewModel::ratingFiltered);

        pull = new PullController(pullParts(), pullEnvironment, Preferences::getActiveMusicFolderId);
    }

    /**
     * The last random pick of Discovery, saved: shown at once, and a new pick is asked of the
     * server only when the saved one is missing or older than an hour (see DiscoverySection). The
     * owner is unused, as in the other getters. The list is null until a pick was delivered.
     */
    public LiveData<List<Child>> getDiscoverSongSample(LifecycleOwner owner) {
        discovery.loadIfEmpty();

        return discovery.getItems();
    }

    /** The songs of the Discovery title shuffle, in reporting mode: {@code onOutcome} says whether the request failed. */
    public LiveData<List<Child>> getRandomShuffleSample(Consumer<Boolean> onOutcome) {
        return songRepository.getRandomSample(100, null, null, onOutcome);
    }

    /**
     * The songs played in the chosen period, most played first. The window and the server are taken
     * again each time the view asks. The owner is unused, as in the other getters; the caller observes the list once.
     */
    public LiveData<List<Chronology>> getChronologySample(LifecycleOwner owner) {
        topSongs.reload();
        return topSongs.getItems();
    }

    /** The period of Your top songs ({@link TopSongsSection#PERIOD_WEEK}, {@link TopSongsSection#PERIOD_MONTH} or {@link TopSongsSection#PERIOD_YEAR}); the chip shows it. */
    public LiveData<Integer> getTopSongsPeriod() {
        return topSongs.getPeriod();
    }

    /** The start of the window of Your top songs, in milliseconds. */
    public long getTopSongsSince() {
        return topSongs.getSince();
    }

    // The owner is unused: the new releases are read from the library cache, like the other album
    // lists below, and the caller's own observer keeps them active.
    public LiveData<List<AlbumID3>> getRecentlyReleasedAlbums(LifecycleOwner owner) {
        return newReleasedAlbums.items;
    }

    // The owner is unused: the starred sections are read from the library cache, and the caller's
    // own observer keeps them active. The parameter keeps the signature of the other getters. The
    // list is null until the first load of an empty cache has an answer.
    public LiveData<List<Child>> getStarredTracksSample(LifecycleOwner owner) {
        return similarTracks.items;
    }

    public LiveData<List<ArtistID3>> getBestOfArtists(LifecycleOwner owner) {
        return bestOfArtists.items;
    }

    public LiveData<List<Child>> getStarredTracks(LifecycleOwner owner) {
        return starredTracks.items;
    }

    public LiveData<List<AlbumID3>> getStarredAlbums(LifecycleOwner owner) {
        return starredAlbums.items;
    }

    public LiveData<List<Child>> getAllStarredAlbumSongs() {
        return albumsSyncViewModel.getAllStarredAlbumSongs();
    }

    public LiveData<List<Child>> getAllStarredArtistSongs() {
        return artistSyncViewModel.getAllStarredArtistSongs();
    }

    public LiveData<List<ArtistID3>> getStarredArtists(LifecycleOwner owner) {
        return starredArtists.items;
    }

    public LiveData<List<Integer>> getYearList(LifecycleOwner owner) {
        // Not while the pull asks for them.
        if (years.getValue() == null && !pull.isRunning(FLASHBACK_PART)) {
            yearLoad.load(albumRepository::getDecades, null, null, false);
        }

        return years;
    }

    // The owner is unused: these lists are read from the library cache, and the caller's own
    // observer keeps them active. The parameter keeps the signature of the other getters. The
    // list is null until the first load of an empty cache has an answer.
    public LiveData<List<AlbumID3>> getMostPlayedAlbums(LifecycleOwner owner) {
        return mostPlayedAlbums.items;
    }

    public LiveData<List<AlbumID3>> getMostRecentlyAddedAlbums(LifecycleOwner owner) {
        return recentlyAddedAlbums.items;
    }

    public LiveData<List<AlbumID3>> getRecentlyPlayedAlbumList(LifecycleOwner owner) {
        return recentlyPlayedAlbums.items;
    }

    /**
     * One of the four cached album lists (Most played, Recently played, Recently added, New
     * releases), with the outcome of its load. Every change of
     * [albumListReload] makes the repository flow start again, which reads the music folder that
     * is active then. A superseded flow is dropped by switchMap, so it cannot overwrite the new
     * one: that is what setIfCurrentGeneration did for the network calls these lists used to make.
     * The failure is the list's sync state having an error with no sync running (see
     * AlbumLibraryRepository.observeAlbumListState); until the first load of an empty cache has an
     * answer there is nothing to report.
     */
    private final class AlbumListSection {
        final String type;
        final LiveData<List<AlbumID3>> items;
        final LiveData<Boolean> failed;
        final SectionStateLiveData state;

        AlbumListSection(String type) {
            this.type = type;
            LiveData<AlbumListState> source = Transformations.switchMap(albumListReload,
                    reload -> LibraryGraph.getAlbumRepository().albumListStateLiveData(type));
            items = Transformations.map(source, list -> list.getSettled() ? list.getAlbums() : null);
            failed = Transformations.map(source, list -> list.getSettled() ? list.getLoadFailed() : null);
            // The saved list was settled, empty and not failed: its last answer was empty.
            state = new SectionStateLiveData(items, failed, isOffline, Transformations.map(source, KnownEmpty::of));
        }
    }

    /** Where a starred section gets its sample: one of the sample bridges of StarredRepository. */
    private interface StarredSampleSource<T> {
        LiveData<StarredState<T>> sample(int size, long seed);
    }

    /**
     * One of the five starred sections, with the outcome of its load: a random sample of the cached
     * starred items of one kind. It is built like {@link AlbumListSection} and like the album and artist
     * samples of LibraryViewModel. Every change of {@code seed} makes the repository flow start again,
     * which reshuffles; a superseded flow is dropped by switchMap, so it cannot overwrite the new
     * one. The seed is stable for the life of the ViewModel, so a section keeps its picks when
     * its screen is created again, and a user refresh picks another one.
     *
     * The pick only changes when the set of starred ids changes (see StarredRepository), so
     * starring an item, or a background revalidation, updates the section without reshuffling it.
     * The failure is the starred sync state having an error with no sync running; until the first
     * load of an empty cache has an answer there is nothing to report. The sections of one screen
     * share a single getStarred2 while the data is stale, and none while it is fresh.
     */
    private final class StarredSection<T> {
        final MutableLiveData<Long> seed = new MutableLiveData<>(new Random().nextLong());
        final LiveData<List<T>> items;
        final LiveData<Boolean> failed;
        final SectionStateLiveData state;

        StarredSection(int size, StarredSampleSource<T> source) {
            LiveData<StarredState<T>> sample = Transformations.switchMap(seed, s -> source.sample(size, s));
            items = Transformations.map(sample, picked -> picked.getSettled() ? picked.getItems() : null);
            failed = Transformations.map(sample, picked -> picked.getSettled() ? picked.getLoadFailed() : null);
            // The saved starred state was settled, empty and not failed: its last answer was empty.
            state = new SectionStateLiveData(items, failed, isOffline, Transformations.map(sample, KnownEmpty::of));
        }

        /** Picks another sample of the same starred items. Main thread only. */
        void reshuffle() {
            seed.setValue(new Random().nextLong());
        }
    }

    // What each section shows: its data, its notice, or its absence. See SectionAvailability.
    public LiveData<SectionState> getDiscoverState() {
        return discovery.getState();
    }

    public LiveData<SectionState> getContinueListeningState() {
        return continueListeningState;
    }

    public LiveData<SectionState> getSimilarTracksState() {
        return similarTracks.state;
    }

    public LiveData<SectionState> getBestOfArtistsState() {
        return bestOfArtists.state;
    }

    public LiveData<SectionState> getTopSongsState() {
        return topSongsState;
    }

    public LiveData<SectionState> getStarredTracksState() {
        return starredTracks.state;
    }

    public LiveData<SectionState> getStarredAlbumsState() {
        return starredAlbums.state;
    }

    public LiveData<SectionState> getStarredArtistsState() {
        return starredArtists.state;
    }

    public LiveData<SectionState> getNewReleasesState() {
        return newReleasedAlbums.state;
    }

    public LiveData<SectionState> getFlashbackState() {
        return flashbackState;
    }

    public LiveData<SectionState> getMostPlayedAlbumsState() {
        return mostPlayedAlbums.state;
    }

    public LiveData<SectionState> getRecentlyPlayedAlbumsState() {
        return recentlyPlayedAlbums.state;
    }

    public LiveData<SectionState> getRecentlyAddedAlbumsState() {
        return recentlyAddedAlbums.state;
    }

    public LiveData<SectionState> getPinnedPlaylistsState() {
        return pinnedPlaylists.getState();
    }

    public LiveData<SectionState> getSharesState() {
        return sharesState;
    }

    /** The saved resume points, updated while Home observes them. */
    public LiveData<List<Preferences.ResumePoint>> getContinueListening() {
        return continueListening;
    }

    public void reloadContinueListening() {
        continueListening.reload();
    }

    /**
     * Asks for the server's bookmarks and calls {@code onSynced} (may be null) on the main thread
     * when the request ended. Whether a request really goes out is the bookmark synchronizer's
     * decision (not while offline, not within its freshness window or after a recent failure,
     * never two at once); {@code force} (pull to refresh, a reconnect, a server change) only asks
     * it to ignore the freshness window. Held here so it outlives the Home view. Main thread only.
     */
    public void syncBookmarks(boolean force, @Nullable Runnable onSynced) {
        bookmarkSync.run(force, RefreshOrigin.AUTOMATIC, outcome -> {
            if (serverAnswered(outcome)) bookmarksAnswered.setValue(true);
            if (onSynced != null) onSynced.run();
        });
    }

    /** The server answered the bookmark read: a success, or a skip because an answer is still fresh. */
    private static boolean serverAnswered(SyncOutcome outcome) {
        return outcome == SyncOutcome.Success.INSTANCE
                || (outcome instanceof SyncOutcome.Skipped && "fresh".equals(((SyncOutcome.Skipped) outcome).getReason()));
    }

    /**
     * A tap on a Discovery or Made for you song: its instant mix, or the reason it cannot play (see
     * {@link HomeMixes}). The result is already set when no request is needed. Main thread only.
     */
    public LiveData<MixStart> startMix(Child track) {
        return mixes.startMix(track);
    }

    /**
     * A tap on a Best of artist: the artist's top songs from the server, the ones the artist page
     * saved when the server cannot give any, or the reason nothing plays (see {@link HomeMixes}).
     * Main thread only.
     */
    public LiveData<MixStart> startBestOf(ArtistID3 artist) {
        return mixes.startBestOf(artist);
    }

    /** Reads the top songs the artist page saved for {@code artistId} on the active server; null when none are saved. */
    private static void readSavedTopSongs(String artistId, Consumer<List<Child>> callback) {
        ArtistExtrasStore store = LibraryGraph.getArtistExtrasStore();
        String serverId = store.serverIdForRequest();
        if (serverId == null) {
            callback.accept(null);
            return;
        }
        store.readTopSongsAsync(serverId, artistId, callback);
    }

    /** The rating filter on a copy: the repository's list is shared and never changed. */
    private static List<Child> ratingFiltered(List<Child> songs) {
        List<Child> copy = new ArrayList<>(songs);
        MusicUtil.ratingFilter(copy);
        return copy;
    }

    /** Saved playlists from the shared catalogue. The owner is unused. */
    public LiveData<List<Playlist>> getPinnedPlaylists(LifecycleOwner owner) {

        return pinnedPlaylists.getItems();
    }

    /** Reads the saved playlists again in the order now chosen. It never asks the server. */
    public void refreshPinnedPlaylists() {
        pinnedPlaylists.reloadSort(Preferences.getHomeSortPlaylists());
    }

    public LiveData<List<Share>> getShares(LifecycleOwner owner) {
        if (shares.getValue() == null) {
            refreshSharesOnReturn(owner);
        }

        return shares;
    }

    public LiveData<List<Child>> getAllStarredTracks() {
        return songRepository.getStarredSongs(false, -1);
    }

    /** The menu's choice for Your top songs: replaces the query that was running; the fragment keeps its single observer. */
    public void changeChronologyPeriod(int period) {
        topSongs.setPeriod(period);
    }

    /**
     * The cached samples were fetched under whichever library was active then, so they go stale
     * when it changes. Clearing them lets the getters' null guards refetch on the next view
     * creation, and every observer of these treats null as "hide this section".
     *
     * Returns whether the library actually changed, so the caller can decide whether the screen it
     * is on needs refetching now as well.
     *
     * Starred data stays by choice, not because it cannot be filtered: getStarred2 does take
     * musicFolderId. getPlaylists does not, and scoping one hand built collection but not the other
     * would behave differently for no reason a user can see.
     */
    public boolean clearCacheIfMusicFolderChanged() {
        String activeMusicFolderId = Preferences.getActiveMusicFolderId();
        if (Objects.equals(activeMusicFolderId, cachedMusicFolderId)) return false;

        cachedMusicFolderId = activeMusicFolderId;
        pull.checkScope();

        // A pick, or an answer on its way, of the old folder is dropped; the new folder's saved pick is read by the next load.
        discovery.clear();
        yearLoad.invalidate();
        years.setValue(null);
        yearsFailed.setValue(null);
        // Not cleared: the album lists (the new releases too) read the new folder's own snapshot once re-subscribed.
        albumListReload.setValue(albumListReload.getValue() + 1);

        return true;
    }

    /**
     * The same staleness, for a screen already on display that will not create its views again.
     * Clearing alone would leave it blank until the user navigated away and back, so this clears
     * and then refetches into the same LiveData the screen is already observing.
     */
    public void reloadIfMusicFolderChanged(LifecycleOwner owner) {
        if (!clearCacheIfMusicFolderChanged()) return;

        if (isHomeSectorEnabled(Constants.HOME_SECTOR_DISCOVERY)) discovery.loadForFolderSwitch();
        if (Boolean.TRUE.equals(isOffline.getValue())) {
            folderRefreshPending = true;
            return;
        }
        refreshFolderSections(owner);
    }

    private void refreshFolderSections(LifecycleOwner owner) {
        folderRefreshPending = false;
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_MOST_PLAYED)) LibraryGraph.getAlbumRepository().refreshAlbumListCachedAsync(ALBUM_LIST_MOST_PLAYED);
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_LAST_PLAYED)) LibraryGraph.getAlbumRepository().refreshAlbumListCachedAsync(ALBUM_LIST_RECENTLY_PLAYED);
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_RECENTLY_ADDED)) LibraryGraph.getAlbumRepository().refreshAlbumListCachedAsync(ALBUM_LIST_RECENTLY_ADDED);
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_NEW_RELEASES)) LibraryGraph.getAlbumRepository().refreshAlbumListCachedAsync(ALBUM_LIST_NEW_RELEASES);
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_FLASHBACK)) refreshYearList(owner);
    }

    public void refreshYearList(LifecycleOwner owner) {
        yearLoad.load(albumRepository::getDecades);
    }

    /** The pull's load: the server is asked. */
    private void pullYearList(LifecycleOwner owner, Consumer<PullEnd> onEnded) {
        NoListReason[] why = {null};
        yearLoad.load(onOutcome -> albumRepository.getDecades(true, new ListOutcome(reason -> why[0] = reason, answer -> {
            onOutcome.accept(answer != ListAnswer.LIST);
            onEnded.accept(PullControllerKt.pullEndOf(answer, why[0]));
        })), null, null, false);
    }

    private java.util.List<com.gesaracino.cithara.library.shares.PendingShareEdit> confirmedShareEdits = java.util.Collections.emptyList();

    /** What a read after a confirmed share edit does with its row. */
    @androidx.annotation.VisibleForTesting
    java.util.function.BiConsumer<java.util.List<com.gesaracino.cithara.library.shares.PendingShareEdit>, List<Share>> confirmShares =
            com.gesaracino.cithara.library.shares.ShareRevocationBridge::refreshConfirmed;

    public void setConfirmedShareEdits(java.util.List<com.gesaracino.cithara.library.shares.PendingShareEdit> edits) {
        confirmedShareEdits = edits == null ? java.util.Collections.emptyList() : new java.util.ArrayList<>(edits);
    }

    /** The read a screen makes by itself when it is shown again: none while the pull asks for the shares. */
    public void refreshSharesOnReturn(LifecycleOwner owner) {
        if (!pull.isRunning(SHARES_PART)) refreshShares(owner);
    }

    public void refreshShares(LifecycleOwner owner) {
        if (confirmedShareEdits.isEmpty()) sharesLoad.loadList(sharingRepository::getShares, sharesWithoutList, null, null);
        else readShares(null, null);
    }

    /**
     * The user's Retry of the shares: one read from the server, none while a share request is on its way. It only
     * reads: waiting and confirmed share changes are left as they are.
     */
    public void retryShares(LifecycleOwner owner) {
        if (sharesLoad.isBusy()) return;
        sharesFailed.setValue(null);
        sharesLoad.loadList(sharingRepository::getSharesForRefresh, sharesWithoutList, null, null);
    }

    /** True when the server answered the last share request, but without a usable list. */
    public LiveData<Boolean> getSharesAnsweredWithoutList() {
        return sharesWithoutList;
    }

    /** A read that must come from the server: after a share was created, edited or removed. */
    public void refreshSharesAfterWrite(LifecycleOwner owner) {
        // An answer asked for before the change is not shown.
        sharesLoad.invalidate();
        readShares(null, null);
    }

    /** One read from the server that also accounts for the confirmed share edits. */
    private void readShares(@Nullable Consumer<ListAnswer> onEnded, @Nullable Consumer<NoListReason> why) {
        java.util.List<com.gesaracino.cithara.library.shares.PendingShareEdit> snapshot = new java.util.ArrayList<>(confirmedShareEdits);
        sharesLoad.loadList(sharingRepository::getSharesForRefresh, sharesWithoutList, freshShares ->
                confirmShares.accept(snapshot, freshShares), onEnded, why);
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`). When the app leaves offline mode, each network
     * section that failed is loaded again, so a section does not stay on the offline message
     * (or "Couldn't update") after the server is back. Sections that loaded fine, sections the
     * user turned off (they never load, so they never failed) and the sections read from the
     * device are left alone. The playlist catalogue revalidates itself. Discovery asks for a new pick only when its last request failed. The album lists
     * (the new releases too) are refreshed in the cache, forcing past the failure
     * cool-down; they update themselves when it finishes. Main thread only.
     *
     * The state of each section follows the offline mode by itself (see SectionStateLiveData);
     * this is only the trigger that makes the data catch up.
     */
    /** Reload the read-once server sections; cached flows revalidate independently. */
    public boolean onServerChanges(LifecycleOwner owner, java.util.Map<String, Long> counts) {
        String serverId = ActiveServer.current();
        if (!serverChangeGate.changed(serverId, counts)) return false;
        // Another server's bookmarks are not known yet.
        bookmarksAnswered.setValue(false);
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_DISCOVERY)) discovery.refresh();
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_FLASHBACK)) refreshYearList(owner);
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_SHARED) && Preferences.isSharingEnabled()) {
            // An answer asked for before the change is not shown.
            sharesLoad.invalidate();
            refreshShares(owner);
        }
        return isHomeSectorEnabled(Constants.HOME_SECTOR_CONTINUE_LISTENING);
    }

    public void onReconnects(LifecycleOwner owner, long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;

        pull.forgetProblem();
        boolean refreshedFolder = folderRefreshPending;
        if (refreshedFolder) refreshFolderSections(owner);
        // Continue listening merges the server's bookmarks: one forced request per reconnect.
        // Not when the pull that ended the offline state reads them, or has read them.
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_CONTINUE_LISTENING) && !pull.covers(BOOKMARKS_PART, reconnects)) {
            syncBookmarks(true, this::reloadContinueListening);
        }
        // Asks for a new pick only if the last request failed; the pick on screen, if any, stays until it arrives.
        if (!pull.covers(DISCOVERY_PART, reconnects)) discovery.reloadIfFailed();
        if (!refreshedFolder && hasFailed(yearsFailed) && !pull.covers(FLASHBACK_PART, reconnects)) {
            yearsFailed.setValue(null);
            yearLoad.load(albumRepository::getDecades, null, null, false);
        }
        if (hasFailed(sharesFailed) && !pull.covers(SHARES_PART, reconnects)) {
            sharesFailed.setValue(null);
            refreshShares(owner);
        }
        // The starred sections update themselves when the starred data does, so there is no reload
        // and no new sample here, only one forced revalidation for all of them (their seeds stay).
        for (StarredSection<?> section : new StarredSection<?>[]{similarTracks, bestOfArtists, starredTracks, starredAlbums, starredArtists}) {
            if (hasFailed(section.failed) && !pull.covers(STARRED_PART, reconnects)) {
                LibraryGraph.getStarredRepository().refreshAsync(true);
                break;
            }
        }
        for (AlbumListSection list : new AlbumListSection[]{mostPlayedAlbums, recentlyPlayedAlbums, recentlyAddedAlbums, newReleasedAlbums}) {
            if (!refreshedFolder && hasFailed(list.failed) && !pull.covers(list.type, reconnects)) {
                LibraryGraph.getAlbumRepository().refreshAlbumListAsync(list.type, true);
            }
        }
    }

    private static boolean hasFailed(LiveData<Boolean> outcome) {
        return Boolean.TRUE.equals(outcome.getValue());
    }

    private void setHomeSectorList() {
        // A saved layout that still names the removed Radio stations section is read without it.
        sectors = HomeSectorLayout.parse(Preferences.getHomeSectorList());
        // Migrate saved layouts that predate the Continue listening sector.
        if (sectors != null && sectors.stream().noneMatch(s -> Constants.HOME_SECTOR_CONTINUE_LISTENING.equals(s.getId()))) {
            sectors.add(new HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, getApplication().getString(R.string.home_title_continue_listening), true, 2));
            Preferences.setHomeSectorList(sectors);
        }
    }

    public List<HomeSector> getHomeSectorList() {
        return sectors;
    }

    private Map<String, StarredSection<?>> starredSectionsBySector() {
        Map<String, StarredSection<?>> bySector = new LinkedHashMap<>();
        bySector.put(Constants.HOME_SECTOR_MADE_FOR_YOU, similarTracks);
        bySector.put(Constants.HOME_SECTOR_BEST_OF, bestOfArtists);
        bySector.put(Constants.HOME_SECTOR_STARRED_TRACKS, starredTracks);
        bySector.put(Constants.HOME_SECTOR_STARRED_ALBUMS, starredAlbums);
        bySector.put(Constants.HOME_SECTOR_STARRED_ARTISTS, starredArtists);
        return bySector;
    }

    /**
     * Pull to refresh on the Music tab. The sections read from the device change at once (Your top songs moves its
     * window, the starred sections pick another sample); every enabled section that has a request of its own is a
     * part of the pull. Main thread only.
     */
    public void refreshAll(LifecycleOwner owner) {
        refreshDeviceSections(owner);
        pull.pull();
    }

    /** What a pull does before it asks: the sections of the device, and the view that takes the shares. */
    @androidx.annotation.VisibleForTesting
    void refreshDeviceSections(LifecycleOwner owner) {
        pullOwner = owner;
        if (isHomeSectorEnabled(Constants.HOME_SECTOR_TOP_SONGS)) topSongs.refresh();
        for (Map.Entry<String, StarredSection<?>> entry : starredSectionsBySector().entrySet()) {
            if (isHomeSectorEnabled(entry.getKey())) entry.getValue().reshuffle();
        }
    }

    /** The view whose sections the pull fills: told by each new view, so a retry after a rotation reaches it. */
    public void setPullOwner(LifecycleOwner owner) {
        pullOwner = owner;
    }

    public PullController getPull() {
        return pull;
    }

    private List<PullPart> pullParts() {
        return java.util.Arrays.asList(
                new PullPart(PLAYLISTS_PART, ended -> pinnedPlaylists.refresh(outcome -> ended.accept(PullControllerKt.pullEndOf(outcome))),
                        () -> isHomeSectorEnabled(Constants.HOME_SECTOR_PINNED_PLAYLISTS)),
                new PullPart(DISCOVERY_PART, discovery::refresh, () -> isHomeSectorEnabled(Constants.HOME_SECTOR_DISCOVERY)),
                albumListPart(ALBUM_LIST_NEW_RELEASES, Constants.HOME_SECTOR_NEW_RELEASES),
                // With a saved catalogue the decades come from it and nothing is sent; without one the server is asked.
                new PullPart(FLASHBACK_PART, ended -> pullYearList(pullOwner, ended),
                        () -> isHomeSectorEnabled(Constants.HOME_SECTOR_FLASHBACK)),
                new PullPart(SHARES_PART, this::pullShares,
                        () -> isHomeSectorEnabled(Constants.HOME_SECTOR_SHARED) && Preferences.isSharingEnabled()),
                // One forced revalidation serves every section built on the starred data.
                new PullPart(STARRED_PART, ended -> LibraryGraph.getStarredRepository().refreshForcedAsync(
                        outcome -> ended.accept(PullControllerKt.pullEndOf(outcome))),
                        () -> starredSectionsBySector().keySet().stream().anyMatch(this::isHomeSectorEnabled)),
                new PullPart(BOOKMARKS_PART, this::pullBookmarks,
                        () -> isHomeSectorEnabled(Constants.HOME_SECTOR_CONTINUE_LISTENING)),
                albumListPart(ALBUM_LIST_MOST_PLAYED, Constants.HOME_SECTOR_MOST_PLAYED),
                albumListPart(ALBUM_LIST_RECENTLY_PLAYED, Constants.HOME_SECTOR_LAST_PLAYED),
                albumListPart(ALBUM_LIST_RECENTLY_ADDED, Constants.HOME_SECTOR_RECENTLY_ADDED));
    }

    /** An album list's part is named by the list's type. */
    private PullPart albumListPart(String type, String sector) {
        return new PullPart(type, ended -> LibraryGraph.getAlbumRepository().refreshAlbumListAsync(type, true, RefreshOrigin.USER,
                outcome -> ended.accept(PullControllerKt.pullEndOf(outcome))),
                () -> isHomeSectorEnabled(sector));
    }

    /** As the read after a write: a pull asks the server, and accounts for a confirmed edit. */
    private void pullShares(Consumer<PullEnd> ended) {
        NoListReason[] why = {null};
        readShares(answer -> ended.accept(PullControllerKt.pullEndOf(answer, why[0])),
                reason -> why[0] = reason);
    }

    private void pullBookmarks(Consumer<PullEnd> ended) {
        String server = ActiveServer.current();
        long removals = server == null ? 0L : Preferences.serverResumeInvalidation(server);
        bookmarkSync.run(true, RefreshOrigin.USER, outcome -> {
            boolean answered = serverAnswered(outcome);
            if (answered) bookmarksAnswered.setValue(true);
            // The row shows the merged resume points, as the fragment's callback did.
            reloadContinueListening();
            // A listening position the user finished or removed meanwhile makes the read say "server-changed" too.
            boolean positionRemoved = server != null && server.equals(ActiveServer.current())
                    && Preferences.serverResumeInvalidation(server) != removals
                    && outcome instanceof SyncOutcome.Skipped && "server-changed".equals(((SyncOutcome.Skipped) outcome).getReason());
            if (answered) ended.accept(PullEnd.Success.INSTANCE);
            else ended.accept(positionRemoved ? PullEnd.NotApplied.INSTANCE : PullControllerKt.pullEndOf(outcome));
        });
    }

    @Override
    protected void onCleared() {
        pull.clear();
        yearLoad.clear();
        sharesLoad.clear();
    }

    /**
     * True when the user has the section on in the rearrange dialog (or never customised the
     * layout). A section that is off is not set up, so it is not loaded and has no state.
     */
    public boolean isHomeSectorEnabled(String sectorId) {
        return HomeSectorSelection.isEnabled(sectors, sectorId);
    }
}
