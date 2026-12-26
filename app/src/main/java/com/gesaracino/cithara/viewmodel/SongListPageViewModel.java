package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.library.starred.StarredState;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.RoomSavedSongsSource;
import com.gesaracino.cithara.repository.SavedSongsSource;
import com.gesaracino.cithara.repository.SongRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;
import com.gesaracino.cithara.util.Constants;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The song list page: a genre's songs, the songs of the genre filter, of a decade, an artist's "Show
 * all songs" and the starred songs. It is scoped to the activity and reused for the next list, so
 * every load is tied to the list it was started for (the page counter, and a sequence for the loads
 * of one list): an answer that arrives after the page moved on touches nothing.
 *
 * What the list shows is {@link #getSongsSectionState()}, by the screen rule of
 * {@code SectionAvailability}: the songs the page holds (null until a list was delivered), the
 * outcome of the last load (null until one ended, true when it got no usable answer, false when
 * the server answered, also with no songs) and the offline mode.
 */
public class SongListPageViewModel extends AndroidViewModel {
    private final SongRepository songRepository;
    private final LiveData<Boolean> offline;
    @Nullable private String musicFolder;
    private boolean folderChangedBeforeOpen;
    private final ArtistRepository artistRepository;

    public String title;
    public String toolbarTitle;
    public Genre genre;
    public ArtistID3 artist;
    public AlbumID3 album;

    // The songs on screen: null until a load delivered a list. A Mediator so that the starred list
    // can follow the saved copy (a source is only followed while the page observes).
    private final MediatorLiveData<List<Child>> songs = new MediatorLiveData<>();

    // The outcome of the last load (the opening one, a pull, a reload after a reconnect, a later
    // page). Starred: the starred sync state.
    private final MediatorLiveData<Boolean> loadFailed = new MediatorLiveData<>();

    private final SectionStateLiveData songsSectionState;

    // The phone's own songs for the list on screen (downloaded songs of the genre or years, the
    // artist's saved top songs): null until read, and only read when the first page failed with
    // nothing to show. They are shown instead of "nothing saved" (OUX-2.04), see showsSaved().
    private final MutableLiveData<List<Child>> saved = new MutableLiveData<>(null);
    private final SavedSongsSource savedSongsSource;
    private int savedSequence;
    private final MediatorLiveData<SectionState> shownState = new MediatorLiveData<>();
    private final MediatorLiveData<List<Child>> shownSongs = new MediatorLiveData<>();

    // Tells when the app left offline mode, so a load that failed is made again.
    private final ReconnectGate reconnectGate;
    private ServerChangeGate serverChangeGate = new ServerChangeGate(null, java.util.Collections.emptyMap());
    private final ServerChangeLoadQueue serverChangeQueue = new ServerChangeLoadQueue();

    // True while a pull-to-refresh runs.
    private final MutableLiveData<Boolean> refreshing = new MutableLiveData<>(false);

    // The saved starred songs with their sync state, while the page shows the starred list.
    @Nullable
    private LiveData<StarredState<Child>> starredSource;

    // The list the page was opened for (see listKey), and how many lists were opened. A load that
    // ends after the page moved to another list must not touch the page shown now.
    @Nullable
    private String openKey;
    private int page;

    // The step before a pull (ManualRefresh.prepareThen), and whether the model was cleared: the
    // quiet refresh after a background probe does nothing then.
    private final java.util.function.BiConsumer<Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;

    // Counts the loads of the first page of the list (opening, pull, reload after a reconnect): only
    // the newest one may deliver. Counts the later pages the same way.
    private int firstSequence;
    private int moreSequence;

    // The outcome of the last load of the first page: null until it ended.
    @Nullable
    private Boolean firstLoadFailed;

    // Genre list only: a later page is out, the last one failed, and there is nothing more to load.
    // A failed later page is not asked for again by scrolling (that would be a request per scroll
    // event while the server is down): the app coming back online asks for it, and so does a new
    // load of the first page.
    private boolean loadingMore;
    private boolean laterPageFailed;
    private boolean noMorePages;

    public ArrayList<String> filters = new ArrayList<>();
    public ArrayList<String> filterNames = new ArrayList<>();

    public int year = 0;
    public int maxNumberByYear = 500;
    public int maxNumberByGenre = 500;

    public SongListPageViewModel(@NonNull Application application) {
        this(application, new SongRepository(), new ArtistRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects(), new RoomSavedSongsSource());
        musicFolder = com.gesaracino.cithara.util.Preferences.getActiveMusicFolderId();
        serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
        serverChangeQueue.setActiveServerProvider(ActiveServer::current);
    }

    @VisibleForTesting
    SongListPageViewModel(@NonNull Application application, @NonNull SongRepository songRepository, @NonNull ArtistRepository artistRepository,
                          @NonNull LiveData<Boolean> offline, long reconnectsAtStart, @NonNull SavedSongsSource savedSongsSource) {
        this(application, songRepository, artistRepository, offline, reconnectsAtStart, savedSongsSource,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    SongListPageViewModel(@NonNull Application application, @NonNull SongRepository songRepository, @NonNull ArtistRepository artistRepository,
                          @NonNull LiveData<Boolean> offline, long reconnectsAtStart, @NonNull SavedSongsSource savedSongsSource,
                          @NonNull java.util.function.BiConsumer<Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.prepare = prepare;

        this.offline = offline;
        this.songRepository = songRepository;
        this.artistRepository = artistRepository;
        this.savedSongsSource = savedSongsSource;
        this.songsSectionState = new SectionStateLiveData(songs, loadFailed, offline);
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);

        shownState.addSource(songsSectionState, s -> updateShown());
        shownState.addSource(saved, s -> updateShown());
        shownState.addSource(offline, s -> updateShown());
        shownSongs.addSource(songs, s -> updateShown());
        shownSongs.addSource(shownState, s -> updateShown());
    }

    /**
     * The saved songs stand in for the list when the first page has no answer and nothing is on
     * screen: offline (DATA_SAVED_ONLY) or after an online failure (DATA_WITH_NOTICE, "Couldn't
     * update"). Never when the server answered, with songs or none.
     */
    @Nullable
    private SectionState savedState() {
        List<Child> own = saved.getValue();
        if (own == null || own.isEmpty()) return null;
        SectionState base = songsSectionState.getValue();
        if (base == SectionState.UNAVAILABLE_OFFLINE) return SectionState.DATA_SAVED_ONLY;
        if (base == SectionState.NOTICE_ONLY) return SectionState.DATA_WITH_NOTICE;
        return null;
    }

    private void updateShown() {
        SectionState base = songsSectionState.getValue();
        SectionState wanted = savedState() != null ? savedState() : base;
        if (wanted != null && wanted != shownState.getValue()) shownState.setValue(wanted);
        List<Child> list = savedState() != null ? saved.getValue() : songs.getValue();
        if (list != shownSongs.getValue()) shownSongs.setValue(list);
    }

    /**
     * The songs on screen: null until a load delivered a list, or the phone's saved songs while
     * {@link #getSongsSectionState()} says so. It starts no load: {@link #openList()} does.
     */
    public LiveData<List<Child>> getSongList() {
        return shownSongs;
    }

    /**
     * True when the list on screen is the phone's saved songs and not the server's answer, so a
     * page can say so ("Showing the songs downloaded on this phone").
     */
    public boolean isShowingSaved() {
        return savedState() != null;
    }

    /**
     * Reads the saved songs of the list on screen, when the first page failed and there is nothing
     * to show. Answers of an earlier list or load are dropped.
     */
    private void loadSaved() {
        if (hasSongs()) return;
        int startedOn = page;
        int sequence = ++savedSequence;
        Consumer<List<Child>> deliver = list -> {
            if (startedOn == page && sequence == savedSequence) saved.setValue(list);
        };
        String t = title == null ? "" : title;
        switch (t) {
            case Constants.MEDIA_BY_GENRE:
                if (genre != null && genre.getGenre() != null) savedSongsSource.forGenres(java.util.Collections.singletonList(genre.getGenre()), deliver);
                break;
            case Constants.MEDIA_BY_GENRES:
                savedSongsSource.forGenres(new ArrayList<>(filters), deliver);
                break;
            case Constants.MEDIA_BY_YEAR:
                // The same range the server is asked for.
                savedSongsSource.forYears(year, year + 10, deliver);
                break;
            case Constants.MEDIA_BY_ARTIST:
                if (artist != null) savedSongsSource.topSongsOf(artist.getId(), deliver);
                break;
            default:
                break;
        }
    }

    private void clearSaved() {
        savedSequence++;
        if (saved.getValue() != null) saved.setValue(null);
    }

    /**
     * What the song list shows, by {@code SectionAvailability}: the songs, with "Couldn't update"
     * over them when the last load got no usable answer and the app is online; offline with nothing
     * saved "You're offline, and nothing is saved on your device yet"; online with no usable answer and nothing saved "Couldn't
     * update"; a list the server answered with no songs EMPTY ("No content"); the first load
     * LOADING. Every load ends with an outcome, so it never stays LOADING.
     *
     * With nothing from the server and the phone's own songs for the list (downloaded songs of the
     * genre or years, the artist's saved top songs): offline DATA_SAVED_ONLY, online after a failure
     * DATA_WITH_NOTICE ("Couldn't update"), instead of the message with nothing.
     */
    public LiveData<SectionState> getSongsSectionState() {
        return shownState;
    }

    /** True from the start of a pull-to-refresh until it ended. Drives the spinner. */
    public LiveData<Boolean> getRefreshing() {
        return refreshing;
    }

    /**
     * The list the fields describe (title, genre, artist, filters, year), as an identity: opening the
     * same list again is not a new page.
     */
    private String listKey() {
        String t = title == null ? "" : title;
        switch (t) {
            case Constants.MEDIA_BY_GENRE:
                return t + "|" + (genre == null ? "" : genre.getGenre());
            case Constants.MEDIA_BY_ARTIST:
                return t + "|" + (artist == null ? "" : artist.getId());
            case Constants.MEDIA_BY_GENRES:
                return t + "|" + TextUtils.join(",", filters);
            case Constants.MEDIA_BY_YEAR:
                return t + "|" + year;
            default:
                return t;
        }
    }

    /**
     * Opens the list the fields describe and loads it, once per view of the page. Another list than
     * the one on screen starts a new page: the songs and the outcome are cleared at once, so the
     * page shows loading (or "You're offline, and nothing is saved on your device yet") and never the songs of the list before. The
     * same list again keeps what it holds while the load runs, and its outcome says whether the
     * answer replaced it.
     *
     * Starred: nothing is asked here, the list follows the saved copy and its sync state.
     */
    public void openList() {
        String key = listKey();
        if (!key.equals(openKey)) {
            page++;
            openKey = key;
            firstSequence++;
            moreSequence++;
            firstLoadFailed = null;
            loadingMore = false;
            laterPageFailed = false;
            noMorePages = false;
            detachStarred();
            refreshing.setValue(false);
            clearSaved();
            loadFailed.setValue(null); // before the list, so the new page starts loading and not failed
            songs.setValue(null);
        } else if (!hasSongs()) {
            loadFailed.setValue(null);
        }

        if (Constants.MEDIA_STARRED.equals(title)) {
            attachStarred();
        } else if (folderChangedBeforeOpen && Boolean.TRUE.equals(offline.getValue()) && folderDependent()) {
            firstLoadFailed = true;
            loadSaved();
        } else {
            loadFirstPage(false, false, null);
        }
        folderChangedBeforeOpen = false;
    }

    private boolean hasSongs() {
        List<Child> current = songs.getValue();
        return current != null && !current.isEmpty();
    }

    // ---- the starred list: the saved copy and its sync state

    private void attachStarred() {
        detachStarred();
        LiveData<StarredState<Child>> source = songRepository.getStarredSongsState();
        starredSource = source;
        loadFailed.addSource(source, state -> loadFailed.setValue(state.getSettled() ? state.getLoadFailed() : null));
        // The repository's list is shared with its flow and the page may shuffle its own: a copy.
        songs.addSource(source, state -> songs.setValue(state.getSettled() ? new ArrayList<>(state.getItems()) : null));
    }

    private void detachStarred() {
        LiveData<StarredState<Child>> source = starredSource;
        if (source == null) return;
        loadFailed.removeSource(source);
        songs.removeSource(source);
        starredSource = null;
    }

    // ---- the first page

    /**
     * Starts a load of the first page of the list on screen with the repository's reporting overload
     * for its mode: the outcome comes with it. A genre keeps loading more pages as the user scrolls
     * ({@link #getSongsByPage()}), the other lists have one. {@code fromServer} is true for a pull and for its
     * quiet repeat: only an answer of the server counts. {@code pull} is true for the pull with a spinner.
     */
    private void loadFirstPage(boolean fromServer, boolean pull, @Nullable Runnable onFailed) {
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token = serverChangeQueue.started();
        int startedOn = page;
        int sequence = ++firstSequence;
        // A newer first page makes a later page that is out stale.
        moreSequence++;
        loadingMore = false;

        Function<Consumer<Boolean>, LiveData<List<Child>>> start = firstPageCall(fromServer);
        // Set after the call returns: the repository answers later, from a callback.
        LiveData<List<Child>>[] live = newHolder();
        Boolean[] early = {null};
        Consumer<Boolean> onOutcome = failed -> {
            if (live[0] == null) early[0] = failed; else firstPageEnded(startedOn, sequence, live[0], failed, pull, onFailed, token);
        };
        live[0] = start.apply(onOutcome);
        if (early[0] != null) firstPageEnded(startedOn, sequence, live[0], early[0], pull, onFailed, token);
    }

    @SuppressWarnings("unchecked")
    private static LiveData<List<Child>>[] newHolder() {
        return (LiveData<List<Child>>[]) new LiveData<?>[1];
    }

    private Function<Consumer<Boolean>, LiveData<List<Child>>> firstPageCall(boolean fromServer) {
        String t = title == null ? "" : title;
        switch (t) {
            case Constants.MEDIA_BY_GENRE:
                String name = genre.getGenre();
                return onOutcome -> songRepository.getGenreSample(maxNumberByGenre, 3000, name, fromServer, onOutcome);
            case Constants.MEDIA_BY_ARTIST:
                String artistId = artist.getId();
                String artistName = artist.getName();
                return onOutcome -> artistRepository.getTopSongs(artistId, artistName, 50, onOutcome);
            case Constants.MEDIA_BY_GENRES:
                ArrayList<String> asked = new ArrayList<>(filters);
                return onOutcome -> songRepository.getSongsByGenres(asked, fromServer, onOutcome);
            case Constants.MEDIA_BY_YEAR:
                int from = year;
                return onOutcome -> songRepository.getRandomSample(maxNumberByYear, from, from + 10, fromServer, onOutcome);
            default:
                // A list this page does not load (it is never opened): no songs, and nothing failed.
                return onOutcome -> {
                    MutableLiveData<List<Child>> none = new MutableLiveData<>(new ArrayList<>());
                    onOutcome.accept(false);
                    return none;
                };
        }
    }

    /**
     * Gives the page the outcome of a load of its first page, after the songs it carried were
     * delivered (a repository sets the list before it reports). A load for a list the page has left
     * says nothing. A pull always ends its spinner and says that it failed, but only the newest
     * load of the list may change what is on screen.
     */
    private void firstPageEnded(int startedOn, int sequence, LiveData<List<Child>> live, boolean failed, boolean pull, @Nullable Runnable onFailed, com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token) {
        boolean reload = serverChangeQueue.finished(token);
        if (startedOn != page) {
            if (reload) reloadAfterServerChange();
            return;
        }

        if (pull) refreshing.setValue(false);
        if (sequence == firstSequence) {
            List<Child> answered = live.getValue();
            firstLoadFailed = failed;
            if (!failed) {
                laterPageFailed = false;
                noMorePages = false;
                clearSaved();
                if (answered != null) songs.setValue(answered);
            }
            loadFailed.setValue(failed);
            if (failed) loadSaved();
        }
        if (pull && sequence == firstSequence && failed && onFailed != null) onFailed.run();
        if (reload) reloadAfterServerChange();
    }

    // ---- more pages (a genre)

    /**
     * Loads the next page of the genre and appends it. Does nothing for the other lists, while a
     * page is out, after one that failed (see the field), when the last page answered with no
     * songs, or when the list is not a whole number of pages.
     *
     * The page comes with its outcome: an answer appends the songs and says "not failed"; a failure
     * keeps the list and says "failed", so the page shows "Couldn't update" over the songs while
     * online and nothing more while offline.
     */
    public void getSongsByPage() {
        if (!Constants.MEDIA_BY_GENRE.equals(title) || genre == null) return;
        if (loadingMore || laterPageFailed || noMorePages) return;

        List<Child> current = songs.getValue();
        if (current == null) return;
        int songCount = current.size();
        if (songCount > 0 && songCount % maxNumberByGenre != 0) return;

        int pageIndex = songCount / maxNumberByGenre;
        int startedOn = page;
        int sequence = ++moreSequence;
        int first = firstSequence;
        String name = genre.getGenre();
        loadingMore = true;
        com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token = serverChangeQueue.started();

        LiveData<List<Child>>[] live = newHolder();
        Boolean[] early = {null};
        Consumer<Boolean> onOutcome = failed -> {
            if (live[0] == null) early[0] = failed; else morePageEnded(startedOn, sequence, first, live[0], failed, token);
        };
        live[0] = songRepository.getSongsByGenre(name, pageIndex, onOutcome);
        if (early[0] != null) morePageEnded(startedOn, sequence, first, live[0], early[0], token);
    }

    private void morePageEnded(int startedOn, int sequence, int first, LiveData<List<Child>> live, boolean failed, com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token) {
        boolean reload = serverChangeQueue.finished(token);
        // A page that ended after the list was replaced or the page moved on says nothing.
        if (startedOn != page || sequence != moreSequence || first != firstSequence) {
            if (reload) reloadAfterServerChange();
            return;
        }

        loadingMore = false;
        if (failed) {
            laterPageFailed = true;
            loadFailed.setValue(true);
            if (reload) reloadAfterServerChange();
            return;
        }
        laterPageFailed = false;
        List<Child> more = live.getValue();
        if (more == null || more.isEmpty()) {
            noMorePages = true;
        } else {
            List<Child> current = songs.getValue();
            List<Child> extended = new ArrayList<>(current == null ? new ArrayList<>() : current);
            extended.addAll(more);
            songs.setValue(extended);
        }
        loadFailed.setValue(false);
        if (reload) reloadAfterServerChange();
    }

    /** True while a later page of the genre is out: the page does not ask for another. */
    public boolean isLoadingMore() {
        return loadingMore;
    }

    // ---- the pull and the reconnect

    /**
     * Pull-to-refresh: asks the server for the list again, whatever the app thinks of its
     * connection, through the same guards as the opening load. Never serves a saved copy. An answer
     * says "not failed" and replaces the songs; a failure keeps them and says "failed". Does nothing
     * while a refresh runs. Main thread only.
     *
     * <ul>
     *   <li>{@link #getRefreshing()} is true until the call ended, in any way.</li>
     *   <li>No usable answer: {@code onFailed} runs once, on the main thread, after the spinner
     *   went off.</li>
     *   <li>A refresh that ends after the page moved to another list does nothing there.</li>
     *   <li>Starred: the saved copy is asked to bring itself up to date; the list and its outcome
     *   follow it, and only a failure of that call reaches {@code onFailed}.</li>
     * </ul>
     *
     * @param onFailed what to do when the refresh failed; it may outlive the screen, so it must not
     *                 touch a view that can be gone. May be null.
     */
    public void refresh(@Nullable Runnable onFailed) {
        if (openKey == null || Boolean.TRUE.equals(refreshing.getValue())) return;

        refreshing.setValue(true);
        int pulledOn = page;
        // ManualRefresh waits up to 1.5 s for the probe when the server is marked unreachable. Not online: the pull ends here with the offline message
        // (onFailed reads the offline state) and the probe it keeps running asks again, quietly,
        // if the server answers.
        prepare.accept(online -> {
            if (pulledOn != page) return;

            if (!online) {
                refreshing.setValue(false);
                if (onFailed != null) onFailed.run();
            } else {
                forceRefresh(true, onFailed);
            }
        }, () -> {
            if (cleared || pulledOn != page || openKey == null) return;
            forceRefresh(false, null);
        });
    }

    /** The pull's request. Quiet ({@code loud} false): no spinner to end and no message. */
    private void forceRefresh(boolean loud, @Nullable Runnable onFailed) {
        if (Constants.MEDIA_STARRED.equals(title)) {
            int startedOn = page;
            com.gesaracino.cithara.ui.section.ServerChangeLoadQueue.Token token = serverChangeQueue.started();
            songRepository.refreshStarredSongs(outcome -> {
                if (startedOn == page && loud) {
                    refreshing.setValue(false);
                    if (onFailed != null && PageRefresh.isAnnouncedFailure(outcome)) onFailed.run();
                }
                if (serverChangeQueue.finished(token)) reloadAfterServerChange();
            });
            return;
        }
        loadFirstPage(true, loud, loud ? onFailed : null);
    }

    @Override
    protected void onCleared() {
        cleared = true;
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode and the last load of the first page failed, it is asked
     * again, for the list on screen, with no spinner and no message: an answer replaces the songs, a
     * failure keeps them. A load that went well is left alone, and so is a page with a pull out. A
     * later page of the genre that failed is asked for again instead (the first page is fine).
     * Starred: the saved copy is asked to bring itself up to date. Main thread only.
     */
    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects) || openKey == null) return;
        if (Boolean.TRUE.equals(refreshing.getValue())) return;

        if (Constants.MEDIA_STARRED.equals(title)) {
            if (Boolean.TRUE.equals(loadFailed.getValue())) songRepository.reloadStarredSongs();
            return;
        }
        if (Boolean.TRUE.equals(firstLoadFailed)) {
            if (!hasSongs()) loadFailed.setValue(null);
            loadFirstPage(false, false, null);
        } else if (laterPageFailed) {
            laterPageFailed = false;
            getSongsByPage();
        }
    }

    private boolean folderDependent() {
        return Constants.MEDIA_BY_GENRE.equals(title) || Constants.MEDIA_BY_GENRES.equals(title)
                || Constants.MEDIA_BY_YEAR.equals(title);
    }

    /** Called before opening a page, so an offline switch cannot dispatch the old page. */
    public void prepareMusicFolderForOpen(@Nullable String folder) {
        if (java.util.Objects.equals(musicFolder, folder)) return;
        musicFolder = folder;
        folderChangedBeforeOpen = true;
        invalidateFolderPage();
    }

    /** MainViewModel publishes a hint; the caller reads the active server's preference. */
    public void onMusicFolderChanged(@Nullable String folder) {
        if (java.util.Objects.equals(musicFolder, folder)) return;
        musicFolder = folder;
        if (openKey == null || !folderDependent()) return;
        invalidateFolderPage();
        if (!Boolean.TRUE.equals(offline.getValue())) loadFirstPage(false, false, null);
    }

    private void invalidateFolderPage() {
        if (openKey == null || !folderDependent()) return;
        firstSequence++;
        moreSequence++;
        loadingMore = false;
        laterPageFailed = false;
        noMorePages = false;
        refreshing.setValue(false);
        firstLoadFailed = true;
        loadFailed.setValue(null);
        songs.setValue(null);
    }

    public void onServerChanges(java.util.Map<String, Long> counts) {
        onServerChanges(ActiveServer.current(), counts);
    }

    @VisibleForTesting
    void onServerChanges(String serverId, java.util.Map<String, Long> counts) {
        boolean selectionChanged = !java.util.Objects.equals(serverChangeGate.getServer(), serverId);
        serverChangeQueue.select(serverId);
        boolean changed = serverChangeGate.changed(serverId, counts);
        if (!changed && !selectionChanged) return;
        if (openKey == null || Constants.MEDIA_STARRED.equals(title)) return;
        // Any old page must not be appended or published after the change was detected.
        firstSequence++;
        moreSequence++;
        loadingMore = false;
        if (changed && serverChangeQueue.request()) reloadAfterServerChange();
    }

    private void reloadAfterServerChange() {
        if (openKey == null) return;
        if (!Constants.MEDIA_STARRED.equals(title)) loadFirstPage(false, false, null);
    }

    public String getFiltersTitle() {
        return TextUtils.join(", ", filterNames);
    }
}
