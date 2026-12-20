package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.section.ServerChangeGate;
import com.gesaracino.cithara.ui.section.ServerChangeLoadQueue;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.section.ReconnectGate;
import com.gesaracino.cithara.ui.section.SectionAvailability;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.ArrayList;
import java.util.List;

@UnstableApi
public class PlaylistPageViewModel extends AndroidViewModel {
    private final PlaylistRepository playlistRepository;
    private final androidx.lifecycle.Observer<Boolean> playlistUpdateObserver;

    private Playlist playlist;
    private boolean metadataPending;
    @Nullable private String pendingMetadataName;
    private long metadataGeneration;
    private boolean tracksPending;
    @Nullable private List<Child> pendingTracks;

    @Nullable private String pendingTrackRevision;
    @Nullable private String pendingMetadataRevision;

    public void setPendingTracks(@Nullable List<Child> tracks, boolean pending) {
        setPendingTracks(tracks, pending, null);
    }

    public void setPendingTracks(@Nullable List<Child> tracks, boolean pending, @Nullable String revision) {
        boolean changed = pending && (!tracksPending || !java.util.Objects.equals(pendingTrackRevision, revision));
        if (changed) trackEditGeneration++;
        if (changed && resolvedServerSongs != null) {
            resolvedServerSongs = null;
            resolvedServerPlaylist = null;
        }
        tracksPending = pending;
        pendingTrackRevision = revision;
        pendingTracks = tracks == null ? null : new ArrayList<>(tracks);
        if (!pending) publishResolvedServerVersion();
        if (pending && pendingTracks != null) {
            publishedSequence = ++fetchSequence;
            songLiveList.setValue(new ArrayList<>(pendingTracks));
        }
    }

    public void setPendingMetadata(@Nullable String name, boolean pending) {
        setPendingMetadata(name, pending, null);
    }

    public void setPendingMetadata(@Nullable String name, boolean pending, @Nullable String revision) {
        if (pending && (!metadataPending || !java.util.Objects.equals(pendingMetadataRevision, revision))) {
            metadataEditGeneration++;
            resolvedServerName = null;
        }
        if (metadataPending != pending || !java.util.Objects.equals(pendingMetadataName, name)) metadataGeneration++;
        metadataPending = pending;
        pendingMetadataRevision = revision;
        pendingMetadataName = name;
        if (pending && name != null && playlist != null) playlist.setName(name);
        if (!pending && resolvedServerName != null && playlist != null) {
            playlist.setName(resolvedServerName);
            resolvedServerName = null;
        }
    }
    private String writingPlaylistId;
    private String reportedGonePlaylistId;
    private int fetchSequence;
    private int publishedSequence;

    // The sequence of the opening fetch (refreshSongs) that has not ended yet, or 0: the page asks
    // for its list from several places while it is built, and one fetch is enough.
    private int openingSequence;

    // Counts the writes (removeSong, restoreSong) started on this page. A saved copy that was read
    // before a write started is older than what the write works on, so it is dropped.
    private int writeCount;

    // The saved songs the page shows while the opening load waits for the server, or null. It is
    // the very list on screen only until another list replaces it.
    private List<Child> savedCopy;

    private final MutableLiveData<List<Child>> songLiveList = new MutableLiveData<>();
    private final MutableLiveData<Boolean> playlistMissingEvent = new MutableLiveData<>();

    // The outcome of the last load of the songs (the opening one, a pull, a reconnect reload): null
    // until one ended, true when it got no usable answer, false when the server answered.
    private final MutableLiveData<Boolean> loadFailed = new MutableLiveData<>(null);

    // What the song list shows, by the screen rule (SectionAvailability): the songs on screen, the
    // outcome of the last load and the offline mode.
    private final SectionStateLiveData songsSectionState;

    // Tells when the app left offline mode, so a load that failed is made again.
    private final ReconnectGate reconnectGate;
    private ServerChangeGate serverChangeGate = new ServerChangeGate(null, java.util.Collections.emptyMap());
    private final ServerChangeLoadQueue serverChangeQueue = new ServerChangeLoadQueue();
    private int serverChangeEpoch;
    @Nullable private com.gesaracino.cithara.library.sync.ServerChangeCounter changeCounter;
    @Nullable private java.util.function.Supplier<String> activeServer;

    // True while a pull-to-refresh runs.
    private final MutableLiveData<Boolean> refreshing = new MutableLiveData<>(false);

    // Counts the playlists shown (setPlaylist with another playlist). A refresh that ends after the
    // page moved to another playlist must not touch the page that is shown now.
    private int page;

    // The step before a pull (ManualRefresh.prepareThen), and whether the model was cleared: the
    // quiet refresh after a background probe does nothing then.
    private final java.util.function.BiConsumer<java.util.function.Consumer<Boolean>, Runnable> prepare;
    private boolean cleared;

    public PlaylistPageViewModel(@NonNull Application application) {
        this(application, new PlaylistRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
        serverChangeGate = new ServerChangeGate(ActiveServer.current(), LibraryGraph.getServerChangeCounter().getCounts().getValue());
        serverChangeQueue.setActiveServerProvider(ActiveServer::current);
        activeServer = ActiveServer::current;
        changeCounter = LibraryGraph.getServerChangeCounter();
    }

    @VisibleForTesting
    PlaylistPageViewModel(@NonNull Application application, @NonNull PlaylistRepository playlistRepository,
                          @NonNull LiveData<Boolean> offline, long reconnectsAtStart) {
        this(application, playlistRepository, offline, reconnectsAtStart,
                (done, backOnline) -> NetworkGraph.getManualRefresh().prepareThen(done, backOnline));
    }

    /** @param prepare the step before a pull ({@code ManualRefresh.prepareThen}) */
    @VisibleForTesting
    PlaylistPageViewModel(@NonNull Application application, @NonNull PlaylistRepository playlistRepository,
                          @NonNull LiveData<Boolean> offline, long reconnectsAtStart,
                          @NonNull java.util.function.BiConsumer<java.util.function.Consumer<Boolean>, Runnable> prepare) {
        super(application);
        this.prepare = prepare;

        this.playlistRepository = playlistRepository;
        this.songsSectionState = new SectionStateLiveData(songLiveList, loadFailed, offline);
        this.reconnectGate = new ReconnectGate(reconnectsAtStart);
        playlistUpdateObserver = needsRefresh -> {
            if (needsRefresh != null && needsRefresh && playlist != null) {
                refreshSongs();
            }
        };
        playlistRepository.getPlaylistUpdateTrigger().observeForever(playlistUpdateObserver);
    }

    @VisibleForTesting
    void setWorkflowFence(java.util.function.Supplier<String> server,
                          com.gesaracino.cithara.library.sync.ServerChangeCounter counter) {
        activeServer = server;
        changeCounter = counter;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        cleared = true;
        playlistRepository.getPlaylistUpdateTrigger().removeObserver(playlistUpdateObserver);
    }

    public LiveData<Boolean> getPlaylistMissingEvent() {
        return playlistMissingEvent;
    }

    public void clearPlaylistMissingEvent() {
        playlistMissingEvent.setValue(false);
    }

    /**
     * The songs, starting the opening fetch when the page has no list yet and none is out.
     */
    public LiveData<List<Child>> getPlaylistSongLiveList() {
        if (songLiveList.getValue() == null && playlist != null && openingSequence == 0) {
            refreshSongs();
        }
        return songLiveList;
    }

    /** The list as it stands, without starting a fetch. */
    public LiveData<List<Child>> songs() {
        return songLiveList;
    }

    /**
     * What the song list shows, by {@link SectionAvailability}: the songs, with "Couldn't update"
     * over them when the last load got no usable answer and the app is online; offline with nothing
     * saved "You're offline, and nothing is saved on your device yet"; online with no usable answer and nothing saved "Couldn't
     * update"; a playlist the server answered with no songs EMPTY (the page's own line); the first
     * load LOADING, unless saved songs are on screen already (then DATA). Never stays LOADING:
     * every load ends with an outcome.
     */
    public LiveData<SectionState> getSongsSectionState() {
        return songsSectionState;
    }

    /**
     * The outcome of the last load of the songs, for the screen: null until one ended, true when it
     * got no usable answer, false when the server answered.
     */
    public LiveData<Boolean> getSongsLoadFailed() {
        return loadFailed;
    }

    /**
     * True while the list on screen is the saved copy and no load has ended: the server has not
     * confirmed it yet, so the page does not act on it (the kept-synced download).
     */
    public boolean isShowingSavedCopy() {
        return savedCopy != null && songLiveList.getValue() == savedCopy && loadFailed.getValue() == null;
    }

    /** True from the start of the opening fetch until its outcome came (or the page moved on). */
    public boolean isOpeningFetchOut() {
        return openingSequence != 0;
    }

    private long trackEditGeneration;
    private long metadataEditGeneration;
    private String resolvedServerName;
    public int getPageGeneration() { return page; }
    public long getTrackEditGeneration() { return trackEditGeneration; }
    public long getMetadataEditGeneration() { return metadataEditGeneration; }
    private List<Child> resolvedServerSongs;
    private String resolvedServerPlaylist;

    /** Publish the committed answer once the old pending state has retired. */
    public void showResolvedServerVersion(String id, @Nullable com.gesaracino.cithara.library.playlist.PlaylistResolvedSnapshot snapshot,
                                          long trackGeneration, long metadataGenerationAtChoice, int pageAtChoice) {
        if (page != pageAtChoice || playlist == null || !id.equals(playlist.getId()) || snapshot == null) return;
        if (metadataEditGeneration == metadataGenerationAtChoice) {
            resolvedServerName = snapshot.getName();
            if (!metadataPending && resolvedServerName != null) {
                playlist.setName(resolvedServerName);
                resolvedServerName = null;
            }
        }
        if (trackEditGeneration == trackGeneration) {
            resolvedServerPlaylist = id;
            resolvedServerSongs = new ArrayList<>(snapshot.getTracks());
            publishResolvedServerVersion();
        }
    }

    private void publishResolvedServerVersion() {
        if (tracksPending || resolvedServerSongs == null || playlist == null ||
                !playlist.getId().equals(resolvedServerPlaylist)) return;
        publishedSequence = ++fetchSequence;
        songLiveList.setValue(resolvedServerSongs);
        resolvedServerSongs = null;
        resolvedServerPlaylist = null;
    }

    /**
     * The opening fetch (stale-while-revalidate): the saved songs are shown as soon as they are
     * read, when the page has no list yet, while the server is asked; the server's answer replaces
     * them, and no usable answer keeps them. The outcome of the load goes to
     * {@link #getSongsSectionState()}. The "Playlist not found" flow runs only when the server
     * answered error 70 (the repository calls it then), never for a load that got no answer.
     */
    public void refreshSongs() {
        if (playlist == null) return;
        int startedOn = page;
        long metadataAtStart = metadataGeneration;
        int sequence = ++fetchSequence;
        openingSequence = sequence;
        String forPlaylist = playlist.getId();
        int writesAtStart = writeCount;
        int publishedAtStart = publishedSequence;
        boolean[] published = new boolean[1];
        Playlist[] answered = new Playlist[1];
        int epoch = serverChangeEpoch;
        ServerChangeLoadQueue.Token token = serverChangeQueue.started();
        LiveData<List<Child>> remoteData = playlistRepository.getPlaylistSongsOrSaved(forPlaylist, () -> { if (epoch == serverChangeEpoch && startedOn == page) playlistMissing(forPlaylist); },
                saved -> { if (epoch == serverChangeEpoch) publishSaved(startedOn, forPlaylist, writesAtStart, publishedAtStart, saved); },
                fresh -> answered[0] = fresh,
                failed -> {
                    if (openingSequence == sequence) openingSequence = 0;
                    if (epoch == serverChangeEpoch) settle(startedOn, forPlaylist, sequence, published[0], failed);
                    finishServerChange(token);
                });
        remoteData.observeForever(new androidx.lifecycle.Observer<List<Child>>() {
            @Override
            public void onChanged(List<Child> songs) {
                remoteData.removeObserver(this);
                // An answer for a playlist the page has left is dropped. While a write to this
                // playlist is out, and when a newer fetch has been issued or a write has started
                // or published since, the answer can be a list the page has moved past, so it is
                // dropped too, unless the page has no list at all, where a list beats none until
                // the newest fetch or the write's own answer lands. A null is the server saying the
                // playlist is gone, which the repository's callback has already reported.
                if (epoch != serverChangeEpoch || startedOn != page || playlist == null || !forPlaylist.equals(playlist.getId()) || songs == null) return;
                boolean movedPast = forPlaylist.equals(writingPlaylistId) || sequence != fetchSequence;
                if (movedPast && songLiveList.getValue() != null) return;
                published[0] = publishRefreshed(forPlaylist, sequence, songs, answered[0], metadataAtStart);
            }
        });
    }

    /**
     * Shows the saved songs the opening fetch read, only while that is still right: the page holds
     * the playlist the read was for, still holds no list (an answer, a pull, a reconnect reload or
     * a write that published has put a newer one there, and a saved copy is never put over it), no
     * write is out, none has started and nothing has been published since the read began. Their
     * outcome is not decided here: the load reports it, and the state is DATA until it does.
     * The read is not a fetch, so it neither moves the sequences nor ends the load.
     */
    private void publishSaved(int startedOn, String forPlaylist, int writesAtStart, int publishedAtStart,
                              @Nullable List<Child> saved) {
        if (startedOn != page || playlist == null || !forPlaylist.equals(playlist.getId())) return;
        if (saved == null || saved.isEmpty() || songLiveList.getValue() != null) return;
        if (forPlaylist.equals(writingPlaylistId) || writeCount != writesAtStart || publishedSequence != publishedAtStart) return;
        savedCopy = saved;
        songLiveList.setValue(saved);
    }

    /**
     * Gives the list's section the outcome of a load, after the songs it carried were published.
     * A load that ended after the page moved on says nothing. A load whose list was dropped (a
     * newer fetch or a write has taken over) says nothing either: the one that took over will.
     */
    private void settle(int startedOn, String forPlaylist, int sequence, boolean published, boolean failed) {
        if (startedOn != page || playlist == null || !forPlaylist.equals(playlist.getId())) return;
        if (!published && (sequence != fetchSequence || forPlaylist.equals(writingPlaylistId))) return;
        loadFailed.setValue(failed);
    }

    /**
     * Feed it every value of the offline mode reconnect count (`OfflineMode.reconnectsLiveData()`).
     * When the app leaves offline mode and the last load of the songs failed, they are asked again,
     * for the playlist on screen, with no spinner and no message: an answer replaces the list, a
     * failure keeps it. A load that went well is left alone, and so is a page with a pull or a
     * write out. Main thread only.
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
        serverChangeEpoch++;
        ++fetchSequence;
        if (changed && playlist != null && serverChangeQueue.request()) ask(false, null);
    }

    private void finishServerChange(ServerChangeLoadQueue.Token token) {
        if (serverChangeQueue.finished(token) && playlist != null) ask(false, null);
    }

    public void onReconnects(long reconnects) {
        if (!reconnectGate.backOnline(reconnects) || playlist == null) return;
        if (!Boolean.TRUE.equals(loadFailed.getValue())) return;
        if (Boolean.TRUE.equals(refreshing.getValue()) || writingPlaylistId != null) return;

        loadFailed.setValue(null);
        ask(false, null);
    }

    /**
     * Pull-to-refresh: asks the server for the playlist, whatever the app thinks of its
     * connection, through the same guards as {@link #refreshSongs()}: an answer is dropped when a
     * write to the playlist is out or a newer fetch was issued, so the list on screen is never
     * replaced by an older one. Never serves the saved copy. Does nothing while a refresh runs.
     * Main thread only.
     *
     * <ul>
     *   <li>{@link #getRefreshing()} is true until the call ended, in any way. A dropped answer
     *   ends it too, with no message.</li>
     *   <li>The server answered with the playlist: the songs are published as by
     *   {@link #refreshSongs()}, and the name, song count and duration of the playlist the page
     *   holds become the server's (the page shows them from the songs and from {@link #getPlaylist()}).</li>
     *   <li>The server answered that the playlist is gone: the missing flow runs, as for
     *   {@link #refreshSongs()}. That is not a failure.</li>
     *   <li>No usable answer: the list stays, no dialog opens, and {@code onFailed} runs once, on
     *   the main thread, after the spinner went off.</li>
     *   <li>A refresh that ends after the page moved to another playlist does nothing there.</li>
     * </ul>
     *
     * @param onFailed what to do when the refresh failed; it may outlive the screen, so it must not
     *                 touch a view that can be gone. May be null.
     */
    public void refresh(@Nullable Runnable onFailed) {
        if (playlist == null || Boolean.TRUE.equals(refreshing.getValue())) return;

        refreshing.setValue(true);
        int startedOn = page;
        // ManualRefresh waits up to 1.5 s for the probe when the server is marked unreachable. Not online: the pull ends here with the offline message
        // (onFailed reads the offline state) and the probe it keeps running asks again, quietly,
        // if the server answers.
        prepare.accept(online -> {
            if (startedOn != page || playlist == null) return;

            if (!online) {
                refreshing.setValue(false);
                if (onFailed != null) onFailed.run();
            } else {
                ask(true, onFailed);
            }
        }, () -> {
            if (cleared || startedOn != page || playlist == null || writingPlaylistId != null) return;
            ask(false, null);
        });
    }

    /**
     * Asks the server for the playlist, never serving the saved copy, through the guards of
     * {@link #refreshSongs()}. The outcome goes to {@link #getSongsSectionState()}: an answer says
     * "not failed" and replaces the list, a failure says "failed" and keeps it. Used by the pull
     * ({@code spinner}, whose end it reports) and by the reload after a reconnect (no spinner, no
     * message).
     */
    private void ask(boolean spinner, @Nullable Runnable onFailed) {
        int startedOn = page;
        long metadataAtStart = metadataGeneration;
        int sequence = ++fetchSequence;
        String forPlaylist = playlist.getId();
        Playlist[] answered = new Playlist[1];
        boolean[] published = new boolean[1];
        // Set after the call returns: the repository answers later, from a callback.
        @SuppressWarnings("unchecked")
        LiveData<List<Child>>[] remote = (LiveData<List<Child>>[]) new LiveData<?>[1];
        int epoch = serverChangeEpoch;
        androidx.lifecycle.Observer<List<Child>> publisher = new androidx.lifecycle.Observer<List<Child>>() {
            @Override
            public void onChanged(List<Child> songs) {
                remote[0].removeObserver(this);
                if (epoch == serverChangeEpoch && startedOn == page) published[0] = publishRefreshed(forPlaylist, sequence, songs, answered[0], metadataAtStart);
            }
        };
        ServerChangeLoadQueue.Token token = serverChangeQueue.started();
        remote[0] = playlistRepository.getPlaylistSongs(forPlaylist, () -> { if (epoch == serverChangeEpoch && startedOn == page) playlistMissing(forPlaylist); },
                fresh -> answered[0] = fresh,
                failed -> {
                    // A failure posts nothing, so the observer is still on the LiveData: it goes with it.
                    if (startedOn == page) {
                        if (spinner) refreshing.setValue(false);
                        if (epoch == serverChangeEpoch) {
                            settle(startedOn, forPlaylist, sequence, published[0], failed);
                            if (failed && onFailed != null) onFailed.run();
                        }
                    }
                    finishServerChange(token);
                });
        remote[0].observeForever(publisher);
    }

    /** True from the start of a pull-to-refresh until it ended. Drives the spinner. */
    public LiveData<Boolean> getRefreshing() {
        return refreshing;
    }

    /**
     * Gives the list a pull-to-refresh got to the page, by the rule of {@link #refreshSongs()}.
     * The playlist the answer carried is taken only together with the list, so a dropped answer
     * changes nothing. A null list is the server saying the playlist is gone: the missing flow
     * runs by the repository's callback, and the list on screen stays until the dialog is closed.
     */
    private boolean publishRefreshed(String forPlaylist, int sequence, List<Child> songs, @Nullable Playlist fresh, long metadataAtStart) {
        if (playlist == null || !forPlaylist.equals(playlist.getId()) || songs == null) return false;
        boolean movedPast = forPlaylist.equals(writingPlaylistId) || sequence != fetchSequence;
        if (movedPast && songLiveList.getValue() != null) return false;
        if (fresh != null) {
            if (metadataPending && pendingMetadataName != null) playlist.setName(pendingMetadataName);
            else if (!metadataPending && metadataGeneration == metadataAtStart && fresh.getName() != null) playlist.setName(fresh.getName());
            playlist.setSongCount(fresh.getSongCount());
            playlist.setDuration(fresh.getDuration());
        }
        publishedSequence = sequence;
        if (tracksPending && pendingTracks == null && songs.isEmpty() && songLiveList.getValue() != null
                && !songLiveList.getValue().isEmpty()) {
            // Track changes are queued but their saved projection has not reached the page yet: an empty answer is
            // not what the person's changes leave, so the list on screen stays until the projection emits.
            return true;
        }
        songLiveList.setValue(tracksPending && pendingTracks != null ? new ArrayList<>(pendingTracks) : songs);
        return true;
    }

    /**
     * Removes the song at index on the server and drops it from the list at once, so a remove
     * that follows before the refetch lands sends an index the server agrees with. On failure
     * the row comes back, if the list is still the one it left, and the server is asked for the
     * list, since a lost answer can follow a delete the server did apply. A remove that succeeds
     * while a read has replaced the list drops the row again when that read is the list it
     * started from, and asks the server otherwise. This view model runs one write at a time,
     * since a second request could reach the server first.
     */
    public void removeSong(String playlistId, int index, PlaylistRepository.AddToPlaylistCallback callback) {
        List<Child> songs = songLiveList.getValue();
        if (writingPlaylistId != null || playlist == null || !playlist.getId().equals(playlistId) || songs == null || index < 0 || index >= songs.size()) {
            callback.onFailure();
            return;
        }
        writingPlaylistId = playlistId;
        writeCount++;
        publishedSequence = ++fetchSequence;
        List<Child> shorter = new ArrayList<>(songs);
        Child removed = shorter.remove(index);
        songLiveList.setValue(shorter);

        int writeEpoch = serverChangeEpoch;
        String writeServer = activeServer == null ? serverChangeGate.getServer() : activeServer.get();
        long writeChange = changeCounter == null || writeServer == null ? 0 : changeCounter.current(writeServer);
        ServerChangeLoadQueue.Token token = serverChangeQueue.started();
        playlistRepository.enqueueRemovePlaylistTrack(playlistId, songs, index, new PlaylistRepository.AddToPlaylistCallback() {
            @Override
            public void onSuccess() {
                // A read issued meanwhile can have replaced the list with one from before the
                // delete, which is dropped again here; any other list gets a fresh read, with
                // the flag up until it lands. The server answered the write: a failure of an
                // earlier load is stale.
                writeAnswered(playlistId);
                List<Child> current = songLiveList.getValue();
                if (current == shorter || playlist == null || !playlist.getId().equals(playlistId)) {
                    writingPlaylistId = null;
                } else if (sameIds(current, songs)) {
                    writingPlaylistId = null;
                    publishedSequence = ++fetchSequence;
                    List<Child> again = new ArrayList<>(current);
                    again.remove(index);
                    songLiveList.setValue(again);
                } else {
                    reconcileSongs(playlistId, true, writeEpoch, token);
                    callback.onSuccess();
                    return;
                }
                callback.onSuccess();
                finishServerChange(token);
            }

            @Override
            public void onQueued() {
                writingPlaylistId = null;
                if (workflowCurrent(writeEpoch, writeServer, writeChange)) callback.onQueued(); else callback.onFailure();
                finishServerChange(token);
            }

            @Override
            public void onFailure() {
                List<Child> current = songLiveList.getValue();
                if (current == shorter) {
                    current = new ArrayList<>(shorter);
                    current.add(index, removed);
                    songLiveList.setValue(current);
                }
                reconcileSongs(playlistId, true, writeEpoch, token);
                callback.onFailure();
            }

            @Override
            public void onAllSkipped() {
                writingPlaylistId = null;
                callback.onAllSkipped();
                finishServerChange(token);
            }
        });
    }

    /**
     * Puts song back at index by replacing the playlist's contents with the server's current
     * list plus the song, since the updatePlaylist call can only add a song at the end. The list
     * is fetched fresh, never from the cache, so nothing added since is written over. Refused
     * while another write is out, for the reason removeSong gives.
     */
    public void restoreSong(String playlistId, Child song, int index, PlaylistRepository.PlaylistActionCallback callback) {
        List<Child> current = songLiveList.getValue();
        if (writingPlaylistId != null || playlist == null || !playlistId.equals(playlist.getId()) || current == null) {
            callback.onFailure();
            return;
        }
        List<Child> base = new ArrayList<>(current);
        List<Child> desired = new ArrayList<>(base);
        desired.add(Math.max(0, Math.min(index, desired.size())), song);
        writingPlaylistId = playlistId;
        writeCount++;
        invalidateFetches(playlistId);
        int epoch = serverChangeEpoch;
        String writeServer = activeServer == null ? serverChangeGate.getServer() : activeServer.get();
        long writeChange = changeCounter == null || writeServer == null ? 0 : changeCounter.current(writeServer);
        ServerChangeLoadQueue.Token token = serverChangeQueue.started();
        playlistRepository.enqueueTrackReplacement(playlistId, base, desired, "undo", new PlaylistRepository.PlaylistActionCallback() {
            @Override public void onSuccess() { callback.onSuccess(); }
            @Override public void onQueued() {
                writingPlaylistId = null;
                if (workflowCurrent(epoch, writeServer, writeChange) && playlist != null && playlistId.equals(playlist.getId())) {
                    publishedSequence = ++fetchSequence;
                    songLiveList.setValue(desired);
                    callback.onQueued();
                } else callback.onFailure();
                finishServerChange(token);
            }
            @Override public void onFailure() {
                writingPlaylistId = null;
                callback.onFailure();
                finishServerChange(token);
            }
        });
    }

    private boolean workflowCurrent(int epoch, @Nullable String serverId, long count) {
        return epoch == serverChangeEpoch
                && java.util.Objects.equals(serverId, activeServer == null ? serverChangeGate.getServer() : activeServer.get())
                && (changeCounter == null || serverId == null || changeCounter.current(serverId) == count);
    }

    private boolean commitWorkflow(int epoch, @Nullable String serverId, long count, Runnable action) {
        if (!workflowCurrent(epoch, serverId, count)) return false;
        if (changeCounter == null || serverId == null) {
            action.run();
            return true;
        }
        boolean[] ran = {false};
        changeCounter.deliverIfCurrent(serverId, count, () -> {
            if (workflowCurrent(epoch, serverId, count)) {
                ran[0] = true;
                action.run();
            }
        });
        return ran[0];
    }

    /**
     * A write to the playlist succeeded, so the server answered: a failed load of the songs (saved
     * songs shown with "Couldn't update") is stale and becomes "not failed". A load that has not
     * ended, or went well, is left alone, and so is a write that failed (it never comes here).
     */
    private void writeAnswered(String playlistId) {
        if (playlist != null && playlist.getId().equals(playlistId) && Boolean.TRUE.equals(loadFailed.getValue())) {
            loadFailed.setValue(false);
        }
    }

    public boolean isWriting() {
        return writingPlaylistId != null;
    }

    /**
     * Advances the fetch sequence, so every fetch out lands as stale, when the page still holds
     * playlistId, and says whether it does.
     */
    private boolean invalidateFetches(String playlistId) {
        if (playlist == null || !playlist.getId().equals(playlistId)) return false;
        ++fetchSequence;
        return true;
    }

    /**
     * Asks the server for the list after a write whose outcome the page cannot show from what it
     * has, twice at most, holding the write flag until a list comes, the read fails twice, or
     * the page has moved on, and takes the list whenever the page still holds the playlist and
     * nothing from a fetch issued after this read has been published.
     */
    private void reconcileSongs(String playlistId, boolean retry, int epoch, ServerChangeLoadQueue.Token token) {
        if (epoch != serverChangeEpoch) {
            writingPlaylistId = null;
            finishServerChange(token);
            return;
        }
        String serverId = activeServer == null ? serverChangeGate.getServer() : activeServer.get();
        long changeCount = changeCounter == null || serverId == null ? 0 : changeCounter.current(serverId);
        LiveData<List<Child>> remote = playlistRepository.getPlaylistSongs(playlistId, false, () -> { if (epoch == serverChangeEpoch) playlistMissing(playlistId); });
        int sequence = fetchSequence;
        remote.observeForever(new androidx.lifecycle.Observer<List<Child>>() {
            @Override
            public void onChanged(List<Child> songs) {
                remote.removeObserver(this);
                if (!workflowCurrent(epoch, serverId, changeCount)) {
                    writingPlaylistId = null;
                    finishServerChange(token);
                    return;
                }
                if (songs == null && retry && playlist != null && playlist.getId().equals(playlistId)) {
                    reconcileSongs(playlistId, false, epoch, token);
                    return;
                }
                writingPlaylistId = null;
                if (songs != null) commitWorkflow(epoch, serverId, changeCount, () -> {
                    if (publishedSequence <= sequence && invalidateFetches(playlistId)) {
                        publishedSequence = fetchSequence;
                        songLiveList.setValue(songs);
                    }
                });
                finishServerChange(token);
            }
        });
    }

    private static boolean sameIds(List<Child> a, List<Child> b) {
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).getId().equals(b.get(i).getId())) return false;
        }
        return true;
    }

    /**
     * The server said playlistId is gone (error 70). A load that got no usable answer never comes
     * here. Raised only while this view model still holds the playlist, since the read that learned it
     * may have been sent before the user opened another playlist, and only once per setPlaylist
     * call, since a page opened for a gone playlist learns it from each fetch it issued, some
     * after the dialog's OK has cleared the event.
     */
    private void playlistMissing(String playlistId) {
        if (playlist != null && playlist.getId().equals(playlistId) && !playlistId.equals(reportedGonePlaylistId)) {
            reportedGonePlaylistId = playlistId;
            playlistMissingEvent.setValue(true);
        }
    }

    public Playlist getPlaylist() {
        return playlist;
    }

    public void setPlaylist(Playlist playlist) {
        setPlaylist(playlist, false);
    }

    /** A fresh navigation revalidates a retained same-id page; recreating a view does not. */
    public void setPlaylist(Playlist playlist, boolean freshOpen) {
        boolean isDifferentPlaylist = this.playlist == null || !this.playlist.getId().equals(playlist.getId());
        boolean changedSummary = !isDifferentPlaylist && (this.playlist.getSongCount() != playlist.getSongCount()
                || this.playlist.getDuration() != playlist.getDuration()
                || !java.util.Objects.equals(this.playlist.getChanged(), playlist.getChanged()));
        // The argument can be a repository-emitted model; the page owns the copy it updates.
        if (isDifferentPlaylist || freshOpen) this.playlist = copyPlaylist(playlist);
        reportedGonePlaylistId = null;

        if (isDifferentPlaylist) {
            resolvedServerSongs = null;
            resolvedServerPlaylist = null;
            resolvedServerName = null;
            setPendingMetadata(null, false);
            setPendingTracks(null, false);
            // A new page: a refresh of the earlier playlist has nothing left to end here.
            page++;
            refreshing.setValue(false);
            openingSequence = 0;
            savedCopy = null;
            loadFailed.setValue(null); // before the list, so the new page starts loading and not failed
            this.songLiveList.setValue(null); // Clear old data immediately
            playlistMissingEvent.setValue(false);
        } else if (freshOpen && writingPlaylistId == null && !Boolean.TRUE.equals(refreshing.getValue())
                && (openingSequence == 0 || changedSummary)) {
            // Treat a new navigation as a new page, even when a prior read is still in flight.
            // Re-read Room while the new network request runs; an earlier response cannot win.
            page++;
            refreshing.setValue(false);
            openingSequence = 0;
            savedCopy = null;
            loadFailed.setValue(null);
            songLiveList.setValue(null);
            refreshSongs();
        }
    }

    private static Playlist copyPlaylist(Playlist source) {
        Playlist copy = new Playlist(source.getId(), source.getName(), source.getDuration(), source.getCoverArtId());
        copy.setComment(source.getComment());
        copy.setOwner(source.getOwner());
        copy.setUniversal(source.isUniversal());
        copy.setReadonly(source.getReadonly());
        copy.setSongCount(source.getSongCount());
        copy.setCreated(source.getCreated());
        copy.setChanged(source.getChanged());
        copy.setLastPlayed(source.getLastPlayed());
        copy.setAllowedUsers(source.getAllowedUsers() == null ? null : new ArrayList<>(source.getAllowedUsers()));
        if (source.getServerId() != null) copy.setServerId(source.getServerId());
        return copy;
    }

    public LiveData<Boolean> isKeptSynced() {
        if (playlist == null) return new MutableLiveData<>(false);
        return playlistRepository.isKeptSynced(playlist.getId());
    }

    public void updateLastPlayed(String playlistId) {
        playlistRepository.updateLastPlayed(playlistId);
    }
}
