package com.gesaracino.cithara.repository;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.QueueDao;
import com.gesaracino.cithara.library.queue.QueueSnapshot;
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox;
import com.gesaracino.cithara.model.Queue;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.PlayQueue;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class QueueRepository {
    private static final String TAG = "QueueRepository";
    private static final ExecutorService dbExecutor = Executors.newSingleThreadExecutor();
    // Counts the requests to change which songs are saved, so that a reader knows that what it read is out of date.
    private static final AtomicLong changeRequests = new AtomicLong();

    private final QueueDao queueDao;
    private final Supplier<String> activeServer;
    // False for a test with its own DAO: only the rows are then written.
    private final boolean writesOutbox;

    public QueueRepository() {
        this(AppDatabase.getInstance().queueDao(), com.gesaracino.cithara.library.server.ActiveServer::current, true);
    }

    /** For tests: the DAO and the way the active server is read. */
    QueueRepository(QueueDao queueDao, Supplier<String> activeServer) {
        this(queueDao, activeServer, false);
    }

    private QueueRepository(QueueDao queueDao, Supplier<String> activeServer, boolean writesOutbox) {
        this.queueDao = queueDao;
        this.activeServer = activeServer;
        this.writesOutbox = writesOutbox;
    }

    /**
     * The saved queue is one per server. Every call reads the active server on the calling thread,
     * before any work goes to {@code dbExecutor}, so a write is stamped for the server that was
     * active when it was asked for. Null (signed out) means no queue and no write.
     */
    @Nullable
    private String server() {
        String id = activeServer.get();
        return id == null || id.isEmpty() ? null : id;
    }

    /** The active server's queue; it follows a server switch. Empty while no server is active. */
    public LiveData<List<Queue>> getLiveQueue() {
        return Transformations.switchMap(com.gesaracino.cithara.library.server.ActiveServer.serverIdLiveData(), id -> {
            if (id == null || id.isEmpty()) return new MutableLiveData<>(new ArrayList<>());
            return queueDao.getAll(id);
        });
    }

    public static long changeRequests() {
        return changeRequests.get();
    }

    /** Returns once the writes asked for so far have run. Not for the main thread. */
    public static void awaitWrites() {
        try {
            dbExecutor.submit(() -> { }).get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Child> getMedia() {
        List<Child> media = new ArrayList<>();
        String server = server();
        if (server == null) return media;

        GetMediaThreadSafe getMedia = new GetMediaThreadSafe(queueDao, server);
        Thread thread = new Thread(getMedia);
        thread.start();

        try {
            thread.join();
            media = getMedia.getMedia().stream()
                    .map(Child.class::cast)
                    .collect(Collectors.toList());

        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return media;
    }

    public MutableLiveData<PlayQueue> getPlayQueue() {
        return getPlayQueue(null);
    }

    /**
     * As {@link #getPlayQueue()}, and reports how the call ended before the value is posted:
     * DONE with a queue, EMPTY when the server answered that it has none saved, or FAILED (no
     * answer, or an error answer). Main thread.
     */
    public MutableLiveData<PlayQueue> getPlayQueue(@Nullable Consumer<ActionResult> onOutcome) {
        MutableLiveData<PlayQueue> playQueue = new MutableLiveData<>();

        Log.d(TAG, "Getting play queue from server...");

        // The server and its epoch are captured with the request: the answer of a server that was left (or whose library
        // was replaced) meanwhile is not a queue to load into the player.
        String server = server();
        long epoch = server == null ? 0L : com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().current(server);

        App.getSubsonicClientInstance(false)
                .getBookmarksClient()
                .getPlayQueue()
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!stillCurrent(server, epoch, () -> deliver(response))) {
                            Log.d(TAG, "Play queue answer of a replaced server dropped");
                            if (onOutcome != null) onOutcome.accept(ActionResult.FAILED);
                            playQueue.setValue(null);
                        }
                    }

                    private void deliver(Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null
                                && response.body().getSubsonicResponse() != null
                                && response.body().getSubsonicResponse().getPlayQueue() != null) {
                            PlayQueue serverQueue = response.body().getSubsonicResponse().getPlayQueue();
                            Log.d(TAG, "Server returned play queue with " +
                                    (serverQueue.getEntries() != null ? serverQueue.getEntries().size() : 0) + " items");
                            boolean empty = serverQueue.getEntries() == null || serverQueue.getEntries().isEmpty();
                            if (onOutcome != null) onOutcome.accept(ActionResults.of(response, null, empty));
                            playQueue.setValue(serverQueue);
                        } else {
                            Log.d(TAG, "Server returned no play queue");
                            // An ok answer with no queue in it is "nothing saved"; anything else did not answer.
                            if (onOutcome != null) onOutcome.accept(ActionResults.of(response, null, true));
                            playQueue.setValue(null);
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        Log.e(TAG, "Failed to get play queue", t);
                        if (onOutcome != null) onOutcome.accept(ActionResult.FAILED);
                        playQueue.setValue(null);
                    }
                });

        return playQueue;
    }

    /** Runs [action] only when [server] is still the active one and its epoch is [epoch]; false otherwise. No server: it runs. */
    private boolean stillCurrent(@Nullable String server, long epoch, Runnable action) {
        if (server == null) { action.run(); return true; }
        if (!server.equals(activeServer.get())) return false;
        return com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().deliverIfCurrent(server, epoch, action);
    }

    /**
     * The most entries one save sends (PLAYLIST-003, F-07). The whole queue is sent every 30 s,
     * and a very long one is a large request for no gain: a resume only needs the songs around
     * the current one.
     */
    public static final int MAX_SAVED_ENTRIES = 1000;

    /**
     * The entries a save sends. Up to {@code max} ids go as they are. A longer queue is cut to a
     * window of exactly {@code max} consecutive ids, in queue order, that always holds the
     * current one: {@code max / 2} ids before it and the rest after it, moved to stay inside the
     * queue (so near the start the window is the first {@code max} ids, near the end the last
     * {@code max}). {@code current} and {@code position} are sent unchanged, so they stay
     * consistent with the window: the position is within the current song, not the queue. When
     * {@code current} is not in the queue the first {@code max} ids are sent.
     */
    @NonNull
    public static List<String> windowAround(@NonNull List<String> ids, @Nullable String current, int max) {
        return windowAt(ids, current == null ? -1 : ids.indexOf(current), max);
    }

    /** As {@link #windowAround}, with the place of the current entry given: the song can be in the queue more than once. */
    @NonNull
    static List<String> windowAt(@NonNull List<String> ids, int currentIndex, int max) {
        if (ids.size() <= max) return ids;
        int start = currentIndex < 0 ? 0 : Math.max(0, Math.min(currentIndex - max / 2, ids.size() - max));
        return new ArrayList<>(ids.subList(start, start + max));
    }

    /** Sends {@code ids}, which are not the saved queue of this device (a queue shown by remote control). */
    public void savePlayQueue(List<String> ids, String current, long position) {
        String server = com.gesaracino.cithara.library.server.ActiveServer.current();
        if (server == null) return;
        long epoch = epochOf(server);
        List<String> window = new ArrayList<>(windowAround(ids, current, MAX_SAVED_ENTRIES));
        run(() -> snapshotOutbox().saveBlocking(server, epoch, false, () -> new QueueSnapshot(window, current, position, null)));
    }

    /**
     * "Save queue": the saved rows, read in the transaction that queues them, with the current song and position. A song
     * that is not in them (an episode the screen shows, say) is not named: the rows' own song and position are.
     */
    public void saveStoredQueue(String current, long position) {
        String server = com.gesaracino.cithara.library.server.ActiveServer.current();
        if (server == null) return;
        long epoch = epochOf(server);
        run(() -> snapshotOutbox().saveBlocking(server, epoch, false, () -> {
            List<Queue> rows = queueDao.getAllSimple(server);
            if (rows.isEmpty()) return null;
            int at = SavedQueueRows.occurrence(rows, current, -1);
            return at < 0 ? SavedQueueRows.snapshot(rows) : SavedQueueRows.snapshot(rows, current, at, position);
        }));
    }

    public void savePlayQueueToServer(String current, long position) {
        savePlayQueueToServer(current, position, -1);
    }

    /**
     * Reads the saved queue and queues it for the server with the given current song and position, in one transaction,
     * so that a save never replaces a newer edit. Used for the automatic saves (pause, track change, seek and the
     * playback timer) so the resume point is always current without a UI button press. {@code index} is the place of
     * the current song in the player, or -1. The request names the current song by its id alone, so for a song that is
     * in the queue more than once the server cannot tell which occurrence is current; the saved queue here does.
     * <p>
     * Nothing is sent when the current item is not part of the local queue. A station does not become
     * part of it, nor in Libre an episode played from the Podcast tab or a channel page, so saving
     * would pair the old song list with the station or episode as the current item.
     */
    public void savePlayQueueToServer(String current, long position, int index) {
        if (!Preferences.isSyncronizationEnabled()) return;
        String server = com.gesaracino.cithara.library.server.ActiveServer.current();
        if (server == null) return;
        long epoch = epochOf(server);
        run(() -> snapshotOutbox().saveBlocking(server, epoch, false, () -> {
            if (!server.equals(com.gesaracino.cithara.library.server.ActiveServer.current())) return null;
            List<Queue> rows = queueDao.getAllSimple(server);
            int at = SavedQueueRows.occurrence(rows, current, index);
            if (at < 0) {
                Log.d(TAG, "Skipping queue save: current item is not in the local queue");
                return null;
            }
            return SavedQueueRows.snapshot(rows, current, at, position);
        }));
    }

    public void createServerBookmark(Preferences.ResumePoint point) {
        ResumeBookmarkSync.INSTANCE.upload(point);
    }

    public static void saveServerResumePoint(String id, long position, String title, String album,
                                             String artist, String albumId, String coverArtId, String type,
                                             long durationMs, String bookmarkId) {
        ResumeBookmarkSync.INSTANCE.savePosition(id, position, title, album, artist, albumId,
                coverArtId, type, durationMs, bookmarkId);
    }

    public static void loadContinueListening(java.util.function.Consumer<java.util.List<com.gesaracino.cithara.util.Preferences.ResumePoint>> callback) {
        ResumeBookmarkSync.INSTANCE.loadVisible(callback);
    }

    public void completeResumePoint(String mediaId, String bookmarkId, boolean alwaysDelete) {
        ResumeBookmarkSync.INSTANCE.complete(mediaId, bookmarkId, alwaysDelete);
    }

    public void syncBookmarksFromServer(@Nullable Runnable onSynced) {
        ResumeBookmarkSync.INSTANCE.sync(onSynced);
    }

    /**
     * Like {@link #syncBookmarksFromServer(Runnable)}; {@code onDone} is told on the main thread
     * whether the server answered the bookmark read, exactly once.
     */
    public void syncBookmarksFromServerReporting(@Nullable java.util.function.Consumer<Boolean> onDone) {
        ResumeBookmarkSync.INSTANCE.syncReporting(onDone);
    }

    /**
     * Like {@link #syncBookmarksFromServerReporting(java.util.function.Consumer)}; {@code force}
     * asks the bookmark synchronizer to ignore its freshness window (it still skips while offline).
     */
    public void syncBookmarksFromServerReporting(boolean force, @Nullable java.util.function.Consumer<Boolean> onDone) {
        ResumeBookmarkSync.INSTANCE.syncReporting(force, onDone);
    }

    /**
     * Like {@link #syncBookmarksFromServerReporting(boolean, java.util.function.Consumer)}, with the
     * outcome of the bookmark read instead of whether it answered. {@code origin} says who asked: a
     * read the user asked for goes out whenever the device has a network.
     */
    public void syncBookmarksFromServerOutcome(boolean force, @NonNull com.gesaracino.cithara.library.sync.RefreshOrigin origin,
                                               @Nullable java.util.function.Consumer<com.gesaracino.cithara.library.sync.SyncOutcome> onDone) {
        ResumeBookmarkSync.INSTANCE.syncOutcome(force, origin, onDone);
    }

    public void insert(Child media, boolean reset, int afterIndex) {
        final String server = server();
        if (server == null) return;
        change(server, () -> {
            List<Queue> mediaList = reset ? new ArrayList<>() : queueDao.getAllSimple(server);
            int insertionIndex = reset ? 0 : Math.max(0, Math.min(afterIndex, mediaList.size()));
            mediaList.add(insertionIndex, new Queue(media));
            replace(server, mediaList);
        });
    }

    /** Puts {@code toAdd} into the saved queue at {@code afterIndex}, or in its place with {@code reset}. A song can repeat. */
    public void insertAll(List<Child> toAdd, boolean reset, int afterIndex) {
        final String server = server();
        if (server == null) return;
        List<Child> added = new ArrayList<>(toAdd);
        change(server, () -> {
            List<Queue> media = reset ? new ArrayList<>() : queueDao.getAllSimple(server);
            addAt(media, reset ? 0 : afterIndex, added);
            replace(server, media);
        });
    }

    /**
     * "Play next": puts {@code toAdd} after the row of the current song, which is the row at {@code playerIndex} when it
     * holds {@code currentId}, else a row of that song; without one, after {@code playerIndex}.
     */
    public void insertAfterCurrent(List<Child> toAdd, @Nullable String currentId, int playerIndex) {
        final String server = server();
        if (server == null) return;
        List<Child> added = new ArrayList<>(toAdd);
        change(server, () -> {
            List<Queue> media = queueDao.getAllSimple(server);
            int row = SavedQueueRows.occurrence(media, currentId, playerIndex);
            addAt(media, (row < 0 ? playerIndex : row) + 1, added);
            replace(server, media);
        });
    }

    /**
     * The list {@code shown} was edited into {@code edited} (removed, moved or reordered entries): the saved queue
     * becomes {@code edited}, each row keeping its own times. See {@link SavedQueueRows#edited}.
     */
    public void edit(List<Child> shown, List<Child> edited) {
        final String server = server();
        if (server == null) return;
        List<Child> before = new ArrayList<>(shown);
        List<Child> after = new ArrayList<>(edited);
        change(server, () -> queueDao.replaceQueue(server,
                SavedQueueRows.edited(queueDao.getAllSimple(server), before, after, System.currentTimeMillis(), server)));
    }

    /** A new queue, to be played from the song at {@code startIndex} at {@code positionMs} (negative: from the start). */
    public void replaceWith(List<Child> media, int startIndex, long positionMs) {
        final String server = server();
        if (server == null) return;
        List<Child> songs = new ArrayList<>(media);
        change(server, true, () -> {
            List<Queue> rows = new ArrayList<>();
            addAt(rows, 0, songs);
            if (!rows.isEmpty()) {
                Queue start = rows.get(startIndex >= 0 && startIndex < rows.size() ? startIndex : 0);
                start.setLastPlay(System.currentTimeMillis());
                start.setPlayingChanged(Math.max(0, positionMs));
            }
            replace(server, rows);
        });
    }

    public void delete(int position) {
        final String server = server();
        if (server == null) return;
        change(server, () -> queueDao.delete(server, position));
    }

    /**
     * Removes the rows from {@code fromIndex} that hold {@code ids}. Nothing is removed when those rows hold other
     * songs: the saved queue is then not the list the ids were read from.
     */
    public void deleteRange(int fromIndex, List<String> ids) {
        final String server = server();
        if (server == null) return;
        change(server, () -> {
            List<Queue> media = queueDao.getAllSimple(server);
            int toIndex = fromIndex + ids.size();
            if (fromIndex < 0 || ids.isEmpty() || toIndex > media.size()) return;
            for (int i = fromIndex; i < toIndex; i++) {
                if (!media.get(i).getId().equals(ids.get(i - fromIndex))) return;
            }
            List<Child> before = new ArrayList<>(media);
            List<Child> after = new ArrayList<>(before);
            after.subList(fromIndex, toIndex).clear();
            queueDao.replaceQueue(server, SavedQueueRows.edited(media, before, after, System.currentTimeMillis(), server));
        });
    }

    /** Clears the active server's saved queue. */
    public void deleteAll() {
        deleteAll(server());
    }

    /**
     * Clears the saved queue of [serverId], which sign-out captures before it clears the server
     * preference. Null means no server: nothing is cleared.
     */
    public void deleteAll(@Nullable String serverId) {
        if (serverId == null || serverId.isEmpty()) return;
        change(serverId, () -> queueDao.deleteAll(serverId));
    }

    /** The person emptied the queue: as {@link #deleteAll()}, and a change still waiting to be sent is dropped. */
    public void clearByUser() {
        final String server = server();
        if (server == null) return;
        changeRequests.incrementAndGet();
        long epoch = epochOf(server);
        run(() -> {
            if (!writesOutbox) queueDao.deleteAll(server);
            else snapshotOutbox().clearBlocking(server, epoch, () -> queueDao.deleteAll(server));
        });
    }

    private static void addAt(List<Queue> rows, int index, List<Child> songs) {
        int at = Math.max(0, Math.min(index, rows.size()));
        for (int i = 0; i < songs.size(); i++) rows.add(at + i, new Queue(songs.get(i)));
    }

    private void replace(String server, List<Queue> rows) {
        for (int i = 0; i < rows.size(); i++) {
            rows.get(i).setTrackOrder(i);
            rows.get(i).setServerId(server);
        }
        queueDao.replaceQueue(server, rows);
    }

    private void change(@NonNull String server, @NonNull Runnable write) {
        change(server, false, write);
    }

    /**
     * A change of which songs are saved: the rows and, where it is for the server, its outbox entry, or neither.
     * The entry follows a change of the songs or their order, or any {@code newQueue}.
     */
    private void change(@NonNull String server, boolean newQueue, @NonNull Runnable write) {
        changeRequests.incrementAndGet();
        long epoch = epochOf(server);
        run(() -> {
            if (!writesOutbox) {
                write.run();
                return;
            }
            snapshotOutbox().saveBlocking(server, epoch, true, () -> {
                List<String> before = idsOf(queueDao.getAllSimple(server));
                write.run();
                List<Queue> rows = queueDao.getAllSimple(server);
                return !newQueue && before.equals(idsOf(rows)) ? null : SavedQueueRows.snapshot(rows);
            });
        });
    }

    private static List<String> idsOf(List<Queue> rows) {
        return rows.stream().map(Queue::getId).collect(Collectors.toList());
    }

    private long epochOf(String server) {
        return writesOutbox ? com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().current(server) : 0L;
    }

    private static QueueSnapshotOutbox snapshotOutbox() {
        return com.gesaracino.cithara.library.LibraryGraph.INSTANCE.getQueueSnapshotOutbox();
    }

    // Every write of the saved queue runs on one thread, in the order asked for. A failed one changes nothing.
    private static void run(Runnable write) {
        dbExecutor.execute(() -> {
            try {
                write.run();
            } catch (RuntimeException e) {
                Log.e(TAG, "saved queue not written: " + e.getClass().getSimpleName());
            }
        });
    }

    public int count() {
        int count = 0;
        String server = server();
        if (server == null) return count;

        CountThreadSafe countThread = new CountThreadSafe(queueDao, server);
        Thread thread = new Thread(countThread);
        thread.start();

        try {
            thread.join();
            count = countThread.getCount();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        return count;
    }

    public void setLastPlayedTimestamp(String id) {
        setLastPlayedTimestamp(id, -1);
    }

    /** {@code index}: the place of the song in the player, which names one occurrence of it; -1 when not known. */
    public void setLastPlayedTimestamp(String id, int index) {
        final String server = server();
        if (server == null) return;
        run(() -> {
            long now = System.currentTimeMillis();
            if (index < 0 || queueDao.setLastPlayAt(server, index, id, now) == 0) queueDao.setLastPlay(server, id, now);
        });
    }

    public void setResumePoint(String id, long positionMs) {
        setResumePoint(id, positionMs, -1);
    }

    /**
     * Marks a song as the one to come back to, and stores how far into it playback had got.
     * This write moves both columns together, so a pause cannot leave the pointer on one row
     * and the position on another. setLastPlayedTimestamp moves last_play on its own, so a
     * song reached by a track change can still carry a position from an earlier pause.
     * {@code index} as for {@link #setLastPlayedTimestamp(String, int)}.
     */
    public void setResumePoint(String id, long positionMs, int index) {
        // Update the queue row for the launch-restore path which reads it back from the DB.
        // (MediaManager.setResumePoint also writes the durable per-song store with metadata.)
        final String server = server();
        if (server == null) return;
        run(() -> {
            long now = System.currentTimeMillis();
            if (index < 0 || queueDao.setResumePointAt(server, index, id, now, positionMs) == 0) {
                queueDao.setResumePoint(server, id, now, positionMs);
            }
        });
    }

    public Queue getLastPlayedMedia() {
        String server = server();
        if (server == null) return null;
        GetLastPlayedMediaThreadSafe getLastPlayedMediaThreadSafe = new GetLastPlayedMediaThreadSafe(queueDao, server);
        Thread thread = new Thread(getLastPlayedMediaThreadSafe);
        thread.start();

        try {
            thread.join();
            return getLastPlayedMediaThreadSafe.getQueueItem();
        } catch (InterruptedException e) {
            e.printStackTrace();
            return null;
        }
    }

    private static class GetMediaThreadSafe implements Runnable {
        private final QueueDao queueDao;
        private final String serverId;
        private List<Queue> media;

        public GetMediaThreadSafe(QueueDao queueDao, String serverId) {
            this.queueDao = queueDao;
            this.serverId = serverId;
        }

        @Override
        public void run() {
            media = queueDao.getAllSimple(serverId);
        }

        public List<Queue> getMedia() {
            return media;
        }
    }

    private static class CountThreadSafe implements Runnable {
        private final QueueDao queueDao;
        private final String serverId;
        private int count = 0;

        public CountThreadSafe(QueueDao queueDao, String serverId) {
            this.queueDao = queueDao;
            this.serverId = serverId;
        }

        @Override
        public void run() {
            count = queueDao.count(serverId);
        }

        public int getCount() {
            return count;
        }
    }

    private static class GetLastPlayedMediaThreadSafe implements Runnable {
        private final QueueDao queueDao;
        private final String serverId;
        private Queue lastMediaPlayed;

        public GetLastPlayedMediaThreadSafe(QueueDao queueDao, String serverId) {
            this.queueDao = queueDao;
            this.serverId = serverId;
        }

        @Override
        public void run() {
            lastMediaPlayed = queueDao.getLastPlayed(serverId);
        }

        public Queue getQueueItem() {
            return lastMediaPlayed;
        }
    }
}
