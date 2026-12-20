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
import com.gesaracino.cithara.model.Queue;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.PlayQueue;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class QueueRepository {
    private static final String TAG = "QueueRepository";
    private static final ExecutorService dbExecutor = Executors.newSingleThreadExecutor();

    private final QueueDao queueDao;
    private final Supplier<String> activeServer;

    public QueueRepository() {
        this(AppDatabase.getInstance().queueDao(), com.gesaracino.cithara.library.server.ActiveServer::current);
    }

    /** For tests: the DAO and the way the active server is read. */
    QueueRepository(QueueDao queueDao, Supplier<String> activeServer) {
        this.queueDao = queueDao;
        this.activeServer = activeServer;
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
     * DONE with a queue, EMPTY when the server answered that it has none saved, NOT_SUPPORTED, or
     * FAILED (no answer). Main thread.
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
        if (ids.size() <= max) return ids;
        int currentIndex = current == null ? -1 : ids.indexOf(current);
        int start = currentIndex < 0 ? 0 : Math.max(0, Math.min(currentIndex - max / 2, ids.size() - max));
        return new ArrayList<>(ids.subList(start, start + max));
    }

    /** Null when the playing item does not belong to this local queue. */
    @Nullable
    public static List<String> automaticQueueWindow(@NonNull List<String> ids, @Nullable String current) {
        return ids.contains(current) ? windowAround(ids, current, MAX_SAVED_ENTRIES) : null;
    }

    public void savePlayQueue(List<String> ids, String current, long position) {
        String server = com.gesaracino.cithara.library.server.ActiveServer.current();
        if (server == null) return;
        long epoch = com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().current(server);
        List<String> window = new ArrayList<>(windowAround(ids, current, MAX_SAVED_ENTRIES));
        dbExecutor.execute(() -> com.gesaracino.cithara.library.queue.QueueSnapshotBridge.submit(server, epoch, window, current, position));
    }

    /**
     * Reads the current queue on the DB executor and pushes it (with the given
     * current song + position) to the server. Used for the automatic saves (pause, track
     * change, seek and the playback timer) so the resume point is always current without a UI
     * button press.
     * <p>
     * Nothing is sent when the current item is not part of the local queue. Radio and podcasts
     * played from the Podcast tab or a channel page do not update the local queue, so saving
     * would pair the old song list with the station or episode as the current item.
     */
    public void savePlayQueueToServer(String current, long position) {
        if (!Preferences.isSyncronizationEnabled()) return;
        String server = com.gesaracino.cithara.library.server.ActiveServer.current();
        if (server == null) return;
        long epoch = com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().current(server);
        dbExecutor.execute(() -> {
            if (!server.equals(com.gesaracino.cithara.library.server.ActiveServer.current())) return;
            List<String> ids = queueDao.getAllSimple(server).stream()
                    .map(Queue::getId)
                    .collect(Collectors.toList());
            if (!server.equals(com.gesaracino.cithara.library.server.ActiveServer.current())) return;
            List<String> window = automaticQueueWindow(ids, current);
            if (window == null) {
                Log.d(TAG, "Skipping queue save: current item is not in the local queue");
                return;
            }
            com.gesaracino.cithara.library.queue.QueueSnapshotBridge.submit(server, epoch, new ArrayList<>(window), current, position);
        });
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
     * outcome of the bookmark read instead of whether it answered.
     */
    public void syncBookmarksFromServerOutcome(boolean force, @Nullable java.util.function.Consumer<com.gesaracino.cithara.library.sync.SyncOutcome> onDone) {
        ResumeBookmarkSync.INSTANCE.syncOutcome(force, onDone);
    }

    public void insert(Child media, boolean reset, int afterIndex) {
        final String server = server();
        if (server == null) return;
        dbExecutor.execute(() -> {
            List<Queue> mediaList = new ArrayList<>();
            int insertionIndex = afterIndex;

            if (!reset) {
                mediaList = queueDao.getAllSimple(server);
            } else {
                insertionIndex = 0;
            }

            if (insertionIndex < 0) {
                insertionIndex = 0;
            } else if (insertionIndex > mediaList.size()) {
                insertionIndex = mediaList.size();
            }

            Queue queueItem = new Queue(media);
            mediaList.add(insertionIndex, queueItem);

            for (int i = 0; i < mediaList.size(); i++) {
                mediaList.get(i).setTrackOrder(i);
                mediaList.get(i).setServerId(server);
            }

            queueDao.replaceQueue(server, mediaList);
        });
    }

    private boolean isMediaInQueue(List<Queue> queue, Child media) {
        if (queue == null || media == null) return false;
        return queue.stream().anyMatch(queueItem ->
                queueItem != null && media.getId() != null &&
                        queueItem.getId().equals(media.getId())
        );
    }

    public void insertAll(List<Child> toAdd, boolean reset, int afterIndex) {
        final String server = server();
        if (server == null) return;
        dbExecutor.execute(() -> {
            List<Queue> media = new ArrayList<>();
            int insertionIndex = afterIndex;

            if (!reset) {
                media = queueDao.getAllSimple(server);
            } else {
                insertionIndex = 0;
            }

            if (insertionIndex < 0) {
                insertionIndex = 0;
            } else if (insertionIndex > media.size()) {
                insertionIndex = media.size();
            }

            final List<Queue> finalMedia = media;
            List<Child> toAddCopy = new ArrayList<>(toAdd);
            List<Child> filteredToAdd = toAddCopy.stream()
                    .filter(child -> !isMediaInQueue(finalMedia, child))
                    .collect(Collectors.toList());

            for (int i = 0; i < filteredToAdd.size(); i++) {
                int idx = insertionIndex + i;
                Queue queueItem = new Queue(filteredToAdd.get(i));
                finalMedia.add(idx, queueItem);
            }

            for (int i = 0; i < finalMedia.size(); i++) {
                finalMedia.get(i).setTrackOrder(i);
                finalMedia.get(i).setServerId(server);
            }

            queueDao.replaceQueue(server, finalMedia);
        });
    }

    public void delete(int position) {
        final String server = server();
        if (server == null) return;
        dbExecutor.execute(() -> queueDao.delete(server, position));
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
        dbExecutor.execute(() -> queueDao.deleteAll(serverId));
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
        final String server = server();
        if (server == null) return;
        dbExecutor.execute(() -> queueDao.setLastPlay(server, id, System.currentTimeMillis()));
    }

    /**
     * Marks a song as the one to come back to, and stores how far into it playback had got.
     * This write moves both columns together, so a pause cannot leave the pointer on one row
     * and the position on another. setLastPlayedTimestamp moves last_play on its own, so a
     * song reached by a track change can still carry a position from an earlier pause.
     */
    public void setResumePoint(String id, long positionMs) {
        // Update the queue row for the launch-restore path which reads it back from the DB.
        // (MediaManager.setResumePoint also writes the durable per-song store with metadata.)
        final String server = server();
        if (server == null) return;
        dbExecutor.execute(() -> queueDao.setResumePoint(server, id, System.currentTimeMillis(), positionMs));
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

    public void deleteRange(int fromIndex, int toIndex) {
        final String server = server();
        if (server == null) return;
        dbExecutor.execute(() -> {
            List<Queue> media = queueDao.getAllSimple(server);
            if (fromIndex < 0 || toIndex > media.size() || fromIndex >= toIndex) return;
            media.subList(fromIndex, toIndex).clear();
            for (int i = 0; i < media.size(); i++) {
                media.get(i).setTrackOrder(i);
                media.get(i).setServerId(server);
            }
            queueDao.replaceQueue(server, media);
        });
    }
}