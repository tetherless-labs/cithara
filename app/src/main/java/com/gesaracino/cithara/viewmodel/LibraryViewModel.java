package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.Transformations;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.album.AlbumSample;
import com.gesaracino.cithara.library.artist.ArtistSample;
import com.gesaracino.cithara.library.sync.RefreshOrigin;
import com.gesaracino.cithara.repository.DirectoryRepository;
import com.gesaracino.cithara.repository.ListAnswer;
import com.gesaracino.cithara.repository.ListOutcome;
import com.gesaracino.cithara.repository.NoListReason;
import com.gesaracino.cithara.library.catalogue.CatalogueState;
import com.gesaracino.cithara.library.sync.SyncOutcome;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.subsonic.models.Indexes;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Preferences;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.function.Function;

public class LibraryViewModel extends AndroidViewModel {
    private static final String TAG = "LibraryViewModel";
    private static final String ALBUMS = "albums";
    private static final String ARTISTS = "artists";
    private static final String GENRES = "genres";
    private static final String PLAYLISTS = "playlists";
    private static final String FOLDERS = "folders";

    private static final int ALBUM_SAMPLE_SIZE = 10;
    private static final int ARTIST_SAMPLE_SIZE = 10;
    private static final int PLAYLIST_SAMPLE_SIZE = 10;
    private static final int GENRE_SAMPLE_SIZE = 15;

    // The saved playlists come out of the table in no fixed order: they are put in one before the pick.
    private static final Comparator<Playlist> PLAYLIST_BY_ID =
            Comparator.<Playlist, String>comparing(playlist -> playlist.getId() == null ? "" : playlist.getId());

    private final DirectoryRepository directoryRepository;
    private final Consumer<Consumer<SyncOutcome>> genreRefresh;
    private final Consumer<Consumer<SyncOutcome>> playlistRefresh;
    private final PullController pull;
    // The order of the folder reads: an older answer never replaces a newer list, and only the newest says whether it failed.
    private int folderRequest;
    private int folderShown;

    private final MutableLiveData<List<MusicFolder>> musicFolders = new MutableLiveData<>(null);
    private final MutableLiveData<Indexes> indexes = new MutableLiveData<>(null);

    // Outcome of the last network load of each section: null until one has finished, true when it
    // failed, false when the server answered. See SectionStateLiveData.
    private final MutableLiveData<Boolean> musicFoldersFailed = new MutableLiveData<>(null);

    // The albums and the artists come from the library cache. Every change of a seed makes the
    // repository flow start again (which re-reads the music folder and reshuffles); a superseded
    // flow is dropped by switchMap, so it cannot overwrite the new one.
    private final MutableLiveData<Long> albumSampleSeed = new MutableLiveData<>(new Random().nextLong());
    private final LiveData<AlbumSample> albumSample;
    private final LiveData<List<AlbumID3>> albumSampleItems;
    private final LiveData<Boolean> albumSampleFailed;

    private final MutableLiveData<Long> artistSampleSeed = new MutableLiveData<>(new Random().nextLong());
    private final LiveData<ArtistSample> artistSample;
    private final LiveData<List<ArtistID3>> artistSampleItems;
    private final LiveData<Boolean> artistSampleFailed;

    // The playlists and the genres are read from their saved tables, which are also what the
    // Playlists screen, Home and the Genres screen show; the server request only refreshes the
    // table and gives the outcome. The pick is made again only when its seed or the table content
    // changes, so a rewrite of the table with the same rows does not shuffle the section.
    private final MutableLiveData<Long> playlistSampleSeed = new MutableLiveData<>(new Random().nextLong());
    private final LiveData<List<Playlist>> playlistSample;

    private final MutableLiveData<Long> genreSampleSeed = new MutableLiveData<>(new Random().nextLong());
    private final LiveData<List<Genre>> sampleGenres;

    private final ReconnectGate reconnectGate;

    private final SectionStateLiveData musicFolderState;
    private final SectionStateLiveData albumState;
    private final SectionStateLiveData artistState;
    private final LiveData<SectionState> genreState;
    private final LiveData<SectionState> playlistState;

    private String cachedMusicFolderId = Preferences.getActiveMusicFolderId();
    private final LiveData<Boolean> isOffline;
    private boolean folderRefreshPending;
    private final BooleanSupplier musicFoldersVisible;

    public LibraryViewModel(@NonNull Application application) {
        this(application, new DirectoryRepository(),
                NetworkGraph.getOfflineMode().isOfflineLiveData(), NetworkGraph.getOfflineMode().currentReconnects(),
                seed -> LibraryGraph.getAlbumRepository().catalogueSampleLiveData(ALBUM_SAMPLE_SIZE, seed),
                seed -> LibraryGraph.getArtistRepository().indexSampleLiveData(ARTIST_SAMPLE_SIZE, seed),
                LibraryGraph.getGenreCatalogueRepository().stateLiveData(),
                callback -> LibraryGraph.getGenreCatalogueRepository().refreshAsync(RefreshOrigin.USER, callback),
                LibraryGraph.getPlaylistCatalogueRepository().stateLiveData(),
                callback -> LibraryGraph.getPlaylistCatalogueRepository().refreshAsync(RefreshOrigin.USER, callback),
                Preferences::isMusicDirectorySectionVisible, PullEnvironment.production());
    }

    /**
     * @param albumSamples the album sample for a seed, from the library cache
     * @param artistSamples the artist sample for a seed, from the library cache
     * @param musicFoldersVisible whether the "Show music directories" setting is on, read each time it matters
     * @param environment what the pull needs from the app
     */
    @VisibleForTesting
    LibraryViewModel(@NonNull Application application, @NonNull DirectoryRepository directoryRepository,
                     @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart,
                     @NonNull Function<Long, LiveData<AlbumSample>> albumSamples,
                     @NonNull Function<Long, LiveData<ArtistSample>> artistSamples,
                     @NonNull LiveData<CatalogueState<Genre>> genreCatalogue,
                     @NonNull Consumer<Consumer<SyncOutcome>> genreRefresh,
                     @NonNull LiveData<CatalogueState<Playlist>> playlistCatalogue,
                     @NonNull Consumer<Consumer<SyncOutcome>> playlistRefresh,
                     @NonNull BooleanSupplier musicFoldersVisible,
                     @NonNull PullEnvironment environment) {
        super(application);
        this.musicFoldersVisible = musicFoldersVisible;

        this.isOffline = isOffline;
        this.directoryRepository = directoryRepository;
        this.genreRefresh = genreRefresh;
        this.playlistRefresh = playlistRefresh;
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);

        musicFolderState = new SectionStateLiveData(musicFolders, musicFoldersFailed, isOffline);

        albumSample = Transformations.switchMap(albumSampleSeed, albumSamples::apply);
        // Until the first load of an empty cache has an answer there is nothing to report.
        albumSampleItems = Transformations.map(albumSample, sample -> sample.getSettled() ? sample.getAlbums() : null);
        albumSampleFailed = Transformations.map(albumSample, sample -> sample.getSettled() ? sample.getLoadFailed() : null);
        albumState = new SectionStateLiveData(albumSampleItems, albumSampleFailed, isOffline);

        artistSample = Transformations.switchMap(artistSampleSeed, artistSamples::apply);
        artistSampleItems = Transformations.map(artistSample, sample -> sample.getSettled() ? sample.getArtists() : null);
        artistSampleFailed = Transformations.map(artistSample, sample -> sample.getSettled() ? sample.getLoadFailed() : null);
        artistState = new SectionStateLiveData(artistSampleItems, artistSampleFailed, isOffline);

        LiveData<List<Playlist>> savedPlaylists = Transformations.map(playlistCatalogue, CatalogueState::getRows);
        playlistSample = Transformations.switchMap(playlistSampleSeed, seed ->
                Transformations.map(savedPlaylists, all -> SavedSample.pick(all, seed, PLAYLIST_SAMPLE_SIZE, PLAYLIST_BY_ID)));
        playlistState = SectionStateLiveData.catalogue(playlistCatalogue, isOffline);

        LiveData<List<Genre>> savedGenres = Transformations.map(genreCatalogue, CatalogueState::getRows);
        sampleGenres = Transformations.switchMap(genreSampleSeed, seed ->
                Transformations.map(savedGenres, all -> SavedSample.pick(all, seed, GENRE_SAMPLE_SIZE, null)));
        genreState = SectionStateLiveData.catalogue(genreCatalogue, isOffline);

        pull = new PullController(Arrays.asList(
                new PullPart(ALBUMS, ended -> LibraryGraph.getAlbumRepository().refreshCatalogueAsync(true, RefreshOrigin.USER,
                        outcome -> ended.accept(PullControllerKt.pullEndOf(outcome)))),
                new PullPart(ARTISTS, ended -> LibraryGraph.getArtistRepository().refreshArtistIndexAsync(true, RefreshOrigin.USER,
                        outcome -> ended.accept(PullControllerKt.pullEndOf(outcome)))),
                new PullPart(GENRES, ended -> genreRefresh.accept(outcome -> ended.accept(PullControllerKt.pullEndOf(outcome)))),
                new PullPart(PLAYLISTS, ended -> playlistRefresh.accept(outcome -> ended.accept(PullControllerKt.pullEndOf(outcome)))),
                // A hidden section is neither asked nor counted.
                new PullPart(FOLDERS, ended -> loadMusicFolders(true, ended), musicFoldersVisible)),
                environment, () -> cachedMusicFolderId);
    }

    /** The tab's pull to refresh: the five sections, the music folders only while they are shown. */
    public PullController getPull() {
        return pull;
    }

    /**
     * Same reasoning as HomeViewModel. Genres, playlists and the folder list take no folder id, so
     * they stay.
     */
    public boolean clearCacheIfMusicFolderChanged() {
        String activeMusicFolderId = Preferences.getActiveMusicFolderId();
        if (Objects.equals(activeMusicFolderId, cachedMusicFolderId)) return false;

        cachedMusicFolderId = activeMusicFolderId;
        pull.checkScope();

        // Not cleared: the album and artist samples read the new folder's own snapshot once
        // re-subscribed.
        albumSampleSeed.setValue(new Random().nextLong());
        artistSampleSeed.setValue(new Random().nextLong());

        return true;
    }

    /**
     * Same reasoning as HomeViewModel.reloadIfMusicFolderChanged.
     */
    public void reloadIfMusicFolderChanged(LifecycleOwner owner) {
        if (!clearCacheIfMusicFolderChanged()) return;
        if (Boolean.TRUE.equals(isOffline.getValue())) {
            folderRefreshPending = true;
            return;
        }
        refreshFolderSections();
    }

    private void refreshFolderSections() {
        folderRefreshPending = false;
        LibraryGraph.getAlbumRepository().refreshCatalogueAsync(true);
        LibraryGraph.getArtistRepository().refreshArtistIndexAsync(true);
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`). When the app leaves offline mode, each network
     * section that failed is loaded again, so a section does not stay on the offline message
     * (or "Couldn't update") after the server is back. The albums are re-read from the cache and
     * the catalogue sync is forced once, which also lifts the failure cool-down. Sections that
     * loaded fine are left alone. Main thread only.
     *
     * The decision of each section follows the offline mode by itself (see SectionStateLiveData);
     * this is only the trigger that makes the data catch up.
     */
    public void onReconnects(LifecycleOwner owner, long reconnects) {
        if (!reconnectGate.backOnline(reconnects)) return;

        pull.forgetProblem();
        boolean refreshedFolder = folderRefreshPending;
        if (refreshedFolder) refreshFolderSections();
        // A section that the pull asks for, or has got since that reconnect, is not loaded a second time.
        // A hidden Music folders section is never loaded (Settings > Home & lists).
        if (Boolean.TRUE.equals(musicFoldersFailed.getValue()) && musicFoldersVisible.getAsBoolean()
                && !pull.covers(FOLDERS, reconnects)) {
            musicFoldersFailed.setValue(null);
            loadMusicFolders(false, null);
        }
        if (!refreshedFolder && Boolean.TRUE.equals(albumSampleFailed.getValue()) && !pull.covers(ALBUMS, reconnects)) {
            albumSampleSeed.setValue(albumSampleSeed.getValue());
            LibraryGraph.getAlbumRepository().refreshCatalogueAsync(true);
        }
        if (!refreshedFolder && Boolean.TRUE.equals(artistSampleFailed.getValue()) && !pull.covers(ARTISTS, reconnects)) {
            artistSampleSeed.setValue(artistSampleSeed.getValue());
            LibraryGraph.getArtistRepository().refreshArtistIndexAsync(true);
        }
    }

    public LiveData<List<MusicFolder>> getMusicFolders(LifecycleOwner owner) {
        if (musicFolders.getValue() == null) {
            loadMusicFolders(false, null);
        }

        return musicFolders;
    }

    /**
     * Reads the music folders; the list on screen is kept on a failure and when a newer read has delivered.
     * {@code fromServer} is true for a pull: the HTTP cache's answer is then a failure. {@code onEnded} is the pull's.
     */
    private void loadMusicFolders(boolean fromServer, @Nullable Consumer<PullEnd> onEnded) {
        int number = ++folderRequest;
        NoListReason[] why = new NoListReason[1];
        LiveData<List<MusicFolder>> answer = directoryRepository.getMusicFolders(fromServer,
                new ListOutcome(reason -> why[0] = reason, ended -> {
                    if (number == folderRequest) musicFoldersFailed.setValue(ended != ListAnswer.LIST);
                    // A folder read that brought no list is a failed part, whatever the server said.
                    if (onEnded != null) {
                        onEnded.accept(ended == ListAnswer.NO_LIST
                                ? PullEnd.Error.INSTANCE : PullControllerKt.pullEndOf(ended, why[0]));
                    }
                }));
        answer.observeForever(new Observer<List<MusicFolder>>() {
            @Override
            public void onChanged(List<MusicFolder> list) {
                if (list == null) return;
                answer.removeObserver(this);
                if (number < folderShown) return;
                folderShown = number;
                musicFolders.setValue(list);
            }
        });
    }

    public LiveData<Indexes> getIndexes(LifecycleOwner owner) {
        if (indexes.getValue() == null) {
            directoryRepository.getIndexes("0", null).observe(owner, indexes::postValue);
        }

        return indexes;
    }

    // The owner is unused: the sample is read from the library cache, and the caller's own
    // observer keeps it active. The parameter keeps the signature of the other getters.
    public LiveData<List<AlbumID3>> getAlbumSample(LifecycleOwner owner) {
        return albumSampleItems;
    }

    public LiveData<SectionState> getMusicFolderState() {
        return musicFolderState;
    }

    public LiveData<SectionState> getAlbumState() {
        return albumState;
    }

    public LiveData<SectionState> getArtistState() {
        return artistState;
    }

    public LiveData<SectionState> getGenreState() {
        return genreState;
    }

    public LiveData<SectionState> getPlaylistState() {
        return playlistState;
    }

    // The owner is unused, like in getAlbumSample.
    public LiveData<List<ArtistID3>> getArtistSample(LifecycleOwner owner) {
        return artistSampleItems;
    }

    /** A random pick of the shared saved genre catalogue. The owner is unused. */
    public LiveData<List<Genre>> getGenreSample(LifecycleOwner owner) {
        return sampleGenres;
    }

    /** Same, for the playlists. */
    public LiveData<List<Playlist>> getPlaylistSample(LifecycleOwner owner) {
        return playlistSample;
    }

    /** Forces the active server and folder's album catalogue and artist index to refresh. */
    public void refreshCatalogueAndArtistIndex() {
        LibraryGraph.getAlbumRepository().refreshCatalogueAsync(true);
        LibraryGraph.getArtistRepository().refreshArtistIndexAsync(true);
    }

    /**
     * The gesture: another random sample of every section from the saved data at once, then {@link #getPull()} asks the
     * server.
     */
    public void refreshAll() {
        shuffle();
        pull.pull();
    }

    /** The same, asked with the Retry of the empty tab. */
    public void retryAll() {
        shuffle();
        pull.pullByTap();
    }

    private void shuffle() {
        albumSampleSeed.setValue(new Random().nextLong());
        artistSampleSeed.setValue(new Random().nextLong());
        genreSampleSeed.setValue(new Random().nextLong());
        playlistSampleSeed.setValue(new Random().nextLong());
    }

    @Override
    protected void onCleared() {
        pull.clear();
    }

    /** The pull to refresh: picks another random sample of the saved genres and asks the server to refresh them. */
    public void refreshGenreSample(LifecycleOwner owner) {
        genreSampleSeed.setValue(new Random().nextLong());
        genreRefresh.accept(null);
    }

    /** The pull to refresh: picks another random sample of the saved playlists and asks the server to refresh them. */
    public void refreshPlaylistSample(LifecycleOwner owner) {
        playlistSampleSeed.setValue(new Random().nextLong());
        playlistRefresh.accept(null);
    }

}
