package com.gesaracino.cithara.service;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionResult;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.dao.QueueDao;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.util.OfflinePlayability;
import com.gesaracino.cithara.lan.LanRemoteSession;
import com.gesaracino.cithara.interfaces.MediaIndexCallback;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.model.Chronology;
import com.gesaracino.cithara.model.Queue;
import com.gesaracino.cithara.repository.ChronologyRepository;
import com.gesaracino.cithara.repository.QueueRepository;
import com.gesaracino.cithara.repository.SongRepository;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.ConnectionUtil;
import com.gesaracino.cithara.util.LockedPrompt;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.PlaybackViewModel;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

public class MediaManager {
    private static final String TAG = "MediaManager";
    private static WeakReference<MediaBrowser> attachedBrowserRef = new WeakReference<>(null);
    public static AtomicBoolean justStarted = new AtomicBoolean(false);
    public static AtomicBoolean continuousPlayIsRunning = new AtomicBoolean(false);

    private static final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();

    /**
     * Moves on every time something starts, replaces or clears the queue, and whenever the current item
     * changes. A tap that waits for a slow answer remembers it and drops its late outcome when it moved
     * (Continue listening: a late answer never replaces what the user chose meanwhile).
     */
    private static final AtomicLong queueGeneration = new AtomicLong();

    public static long queueGeneration() {
        return queueGeneration.get();
    }

    /** Marks a new start or replacement of the queue; returns the new generation. */
    public static long nextQueueGeneration() {
        return queueGeneration.incrementAndGet();
    }

    /**
     * Where a queue edit is applied: the service's own player, or a session controller.
     * The service returns null from livePlayer() once it is destroyed, so an edit that
     * arrives after that is dropped instead of reaching a released player; the check and the
     * edit both run on the app's main thread, which is also where the service is destroyed.
     * A controller always returns itself, which leaves the browser paths exactly as they
     * were: nothing on them was ever guarded by a release check.
     */
    public interface QueueTarget {
        @Nullable
        Player livePlayer();

        void requestPlayNextFixup(int insertPos, int count, int targetCount);
    }

    private static QueueTarget queueTargetFor(MediaBrowser browser) {
        return new QueueTarget() {
            @Override
            public Player livePlayer() {
                return browser;
            }

            @Override
            public void requestPlayNextFixup(int insertPos, int count, int targetCount) {
                Bundle args = new Bundle();
                args.putInt(Constants.PLAY_NEXT_INSERT_POS, insertPos);
                args.putInt(Constants.PLAY_NEXT_COUNT, count);
                args.putInt(Constants.PLAY_NEXT_TARGET_COUNT, targetCount);
                ListenableFuture<SessionResult> fixup = browser.sendCustomCommand(
                        new SessionCommand(Constants.CUSTOM_COMMAND_PLAY_NEXT, Bundle.EMPTY), args);
                Futures.addCallback(fixup, new FutureCallback<SessionResult>() {
                    @Override
                    public void onSuccess(SessionResult result) {
                        if (result.resultCode != SessionResult.RESULT_SUCCESS) {
                            Log.e(TAG, "insertPlayNext: play-next fixup rejected with code " + result.resultCode);
                        }
                    }

                    @Override
                    public void onFailure(Throwable t) {
                        Log.e(TAG, "insertPlayNext: play-next fixup command failed", t);
                    }
                }, MoreExecutors.directExecutor());
            }
        };
    }

    public static void registerPlaybackObserver(
            ListenableFuture<MediaBrowser> browserFuture,
            PlaybackViewModel playbackViewModel
    ) {
        if (browserFuture == null) return;

        Futures.addCallback(browserFuture, new FutureCallback<MediaBrowser>() {
            @Override
            public void onSuccess(MediaBrowser browser) {
                MediaBrowser current = attachedBrowserRef.get();
                if (current != browser) {
                    browser.addListener(new Player.Listener() {
                        @Override
                        public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
                            // Not the timeline: a streamed song's length arriving is no choice of the user.
                            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                                nextQueueGeneration();
                            }
                            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
                                    || events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                                    || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
                                    || events.contains(Player.EVENT_IS_PLAYING_CHANGED)
                                    || events.contains(Player.EVENT_POSITION_DISCONTINUITY)) {

                                String mediaId = player.getCurrentMediaItem() != null
                                        ? player.getCurrentMediaItem().mediaId
                                        : null;
                                int itemIndex = player.getCurrentMediaItemIndex();
                                boolean playing = player.isPlaying();

                                playbackViewModel.update(mediaId, itemIndex, playing);
                            }
                        }
                    });

                    String mediaId = browser.getCurrentMediaItem() != null
                            ? browser.getCurrentMediaItem().mediaId
                            : null;
                    int itemIndex = browser.getCurrentMediaItemIndex();
                    boolean playing = browser.isPlaying();
                    playbackViewModel.update(mediaId, itemIndex, playing);

                    attachedBrowserRef = new WeakReference<>(browser);
                } else {
                    String mediaId = browser.getCurrentMediaItem() != null
                            ? browser.getCurrentMediaItem().mediaId
                            : null;
                    int itemIndex = browser.getCurrentMediaItemIndex();
                    boolean playing = browser.isPlaying();
                    playbackViewModel.update(mediaId, itemIndex, playing);
                }
            }

            @Override
            public void onFailure(@NonNull Throwable t) {
                Log.e(TAG, "Failed to get MediaBrowser instance", t);
            }
        }, MoreExecutors.directExecutor());
    }

    public static void onBrowserReleased(@Nullable MediaBrowser released) {
        MediaBrowser attached = attachedBrowserRef.get();
        if (attached == released) {
            attachedBrowserRef.clear();
        }
    }

    /** Resets the music session and clears the saved queue of the server active now. */
    public static void reset(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture) {
        reset(mediaBrowserListenableFuture, com.gesaracino.cithara.library.server.ActiveServer.current());
    }

    /**
     * Resets the music session and clears the saved queue of [serverId]. Sign-out passes the server
     * it is leaving, because the server preference is cleared before this runs.
     */
    public static void reset(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, @Nullable String serverId) {
        nextQueueGeneration();
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (mediaBrowserListenableFuture.get().isPlaying()) {
                            mediaBrowserListenableFuture.get().pause();
                        }

                        mediaBrowserListenableFuture.get().stop();
                        mediaBrowserListenableFuture.get().clearMediaItems();
                        clearDatabase(serverId);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void hide(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture) {
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (mediaBrowserListenableFuture.get().isPlaying()) {
                            mediaBrowserListenableFuture.get().pause();
                        }
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void check(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture) {
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (mediaBrowserListenableFuture.get().getMediaItemCount() < 1) {
                            // The service restores this same queue and waits for the pings first,
                            // and reaching a browser means that restore is already in flight.
                            if (ConnectionUtil.pingsOutstanding()) return;

                            List<Child> media = getQueueRepository().getMedia();
                            if (media != null && media.size() >= 1) {
                                init(mediaBrowserListenableFuture, media);
                            }
                        }
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void init(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media) {
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        final MediaBrowser browser = mediaBrowserListenableFuture.get();

                        backgroundExecutor.execute(() -> {
                            final List<MediaItem> items = MappingUtil.mapMediaItems(media);
                            final Queue lastPlayed = getQueueRepository().getLastPlayedMedia();
                            final int found = lastPlayed != null
                                    ? MappingUtil.indexOfMediaId(items, lastPlayed.getId())
                                    : -1;

                            final int index = found >= 0 ? found : 0;
                            final long position = found >= 0 ? resumePosition(lastPlayed) : 0;

                            new Handler(Looper.getMainLooper()).post(() -> {
                                if (LanRemoteSession.isActive()) return;
                                // The user can start something while we map, and check() only
                                // tested this before the mapping began. Do not stomp their pick.
                                if (browser.getMediaItemCount() > 0) return;
                                browser.clearMediaItems();
                                browser.setMediaItems(items);
                                browser.seekTo(index, position);
                                browser.prepare();
                            });
                        });
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    @OptIn(markerClass = UnstableApi.class)
    public static void startQueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int startIndex) {
        startQueue(mediaBrowserListenableFuture, media, startIndex, 0L);
    }

    @OptIn(markerClass = UnstableApi.class)
    public static void startQueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int startIndex, long startPositionMs) {
        // Locked: ask for the unlock dialog and leave the user's queue alone.
        if (LockedPrompt.playbackBlocked()) return;
        nextQueueGeneration();
        if (LanRemoteSession.routeSongs(media, "replace", startIndex, startPositionMs)) return;
        if (mediaBrowserListenableFuture != null) {

            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        final MediaBrowser browser = mediaBrowserListenableFuture.get();

                        // Map off the caller thread. getUri does a blocking DB lookup per song
                        // (each one spawns a Thread and joins it), and this listener runs via
                        // directExecutor on the click thread, so a large list froze the UI.
                        // Only the player calls go back to main.
                        backgroundExecutor.execute(() -> {
                            final List<MediaItem> items = MappingUtil.mapMediaItems(media);
                            // Offline, the queue keeps every song but starts where music can play (OUX-3.03).
                            // It reads Room and the caches, so it runs here and not on the main thread.
                            final int effectiveIndex = offlineStartIndex(media, startIndex);
                            final long effectivePositionMs = effectiveIndex == startIndex ? startPositionMs : 0L;

                            new Handler(Looper.getMainLooper()).post(() -> {
                                if (LanRemoteSession.isActive()) return;
                                // Playback starts below, once the new timeline is in.
                                replaceQueue(browser, items, effectiveIndex, effectivePositionMs, false);

                                Player.Listener timelineListener = new Player.Listener() {
                                    @Override
                                    public void onTimelineChanged(Timeline timeline, int reason) {
                                        int itemCount = browser.getMediaItemCount();
                                        if (itemCount > 0 && effectiveIndex >= 0 && effectiveIndex < itemCount) {
                                            if (LanRemoteSession.isActive()) { browser.removeListener(this); return; }
                                            browser.seekTo(effectiveIndex, effectivePositionMs);
                                            browser.play();
                                            browser.removeListener(this);
                                        } else {
                                            Log.d(TAG, "Cannot start playback: itemCount=" + itemCount + ", startIndex=" + effectiveIndex);
                                        }
                                    }
                                };

                                browser.addListener(timelineListener);
                            });

                            if (!LanRemoteSession.isActive()) enqueueDatabase(media, true, 0);
                        });
                    }
                } catch (ExecutionException | InterruptedException e) {
                    Log.e(TAG, "Error in startQueue: " + e.getMessage(), e);
                }
            }, MoreExecutors.directExecutor());
        }
    }

    /**
     * The index a queue starts at: the chosen one online, and offline the first that can play (see
     * {@link QueueStartIndex}). Blocking (Room, Media3's index, the cache): call it off the main thread. Any failure of
     * the lookup keeps the chosen index.
     */
    @OptIn(markerClass = UnstableApi.class)
    private static int offlineStartIndex(List<Child> media, int startIndex) {
        try {
            if (media.isEmpty() || !OfflineNotice.isOffline()) return startIndex;
            String serverId = ActiveServer.current();
            if (serverId == null) return startIndex;
            Set<String> playable = OfflinePlayability.create(App.getContext()).playableOffline(serverId, media);
            List<String> ids = new ArrayList<>(media.size());
            for (Child song : media) ids.add(song.getId());
            return QueueStartIndex.choose(true, startIndex, ids, playable);
        } catch (RuntimeException e) {
            Log.w(TAG, "offlineStartIndex: lookup failed, keeping the chosen index: " + e.getClass().getSimpleName());
            return startIndex;
        }
    }

    public static void startQueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, Child media) {
        if (LockedPrompt.playbackBlocked()) return;
        nextQueueGeneration();
        if (LanRemoteSession.routeSongs(Collections.singletonList(media), "replace", 0)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        MediaBrowser browser = mediaBrowserListenableFuture.get();
                        MediaItem item = MappingUtil.mapMediaItem(media);
                        replaceQueue(browser, Collections.singletonList(item), 0, C.TIME_UNSET, true);
                        enqueueDatabase(media, true, 0);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    /**
     * Told, on the main thread, that something the user started replaced a queue that was not empty
     * and different from the new one. The replacement carries the queue to put back for songs
     * ({@link QueueSnapshot.Replacement#getUndo}), and none when the queue held a radio station or a
     * podcast episode. Only the app's screens start queues through {@link #startQueue}, {@link #startRadio}
     * and {@link #startPodcast} (a station or an episode that replaces anything is announced too): Android Auto,
     * voice, the widget and the notification have their own paths and the restore at start-up uses
     * {@link #init}, so none of them reaches this. The main activity sets it while it is alive.
     */
    public interface QueueReplacedListener {
        void onQueueReplaced(@NonNull QueueSnapshot.Replacement replacement);
    }

    private static volatile QueueReplacedListener queueReplacedListener;

    public static void setQueueReplacedListener(@Nullable QueueReplacedListener listener) {
        queueReplacedListener = listener;
    }

    /** Clears the listener, but only if it is still {@code listener}: a newer activity may have set its own. */
    public static void clearQueueReplacedListener(@NonNull QueueReplacedListener listener) {
        if (queueReplacedListener == listener) queueReplacedListener = null;
    }

    private static void notifyQueueReplaced(@NonNull QueueSnapshot.Replacement replaced) {
        QueueReplacedListener listener = queueReplacedListener;
        if (replaced.isAnnounced() && listener != null) listener.onQueueReplaced(replaced);
    }

    /**
     * The one way the app's screens put something in place of the queue (songs, a station, an
     * episode): it decides how the replacement is announced ({@link QueueSnapshot#decideReplacement},
     * which keeps what the queue held), replaces it, and announces it, so the screen offers "Undo"
     * when a queue of songs was replaced and says "Queue replaced" alone when a station or an episode
     * was. Main thread.
     *
     * @param startPositionMs where to start, or {@link C#TIME_UNSET} for the item's default position
     * @param playNow         false when the caller starts playback itself once the new timeline is in
     */
    private static void replaceQueue(@NonNull Player player, @NonNull List<MediaItem> items, int startIndex,
                                     long startPositionMs, boolean playNow) {
        QueueSnapshot.Replacement replaced = QueueSnapshot.decideReplacement(player, items);
        justStarted.set(true);
        player.setMediaItems(items, startIndex, startPositionMs);
        player.prepare();
        if (playNow) player.play();
        notifyQueueReplaced(replaced);
    }

    /**
     * Puts back the queue that {@link QueueSnapshot} kept: the songs, the current one at the position
     * it was, playing or paused as it was, and the saved queue (the one that survives a restart).
     */
    public static void restoreQueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, @NonNull QueueSnapshot snapshot) {
        nextQueueGeneration();
        if (mediaBrowserListenableFuture == null) return;
        mediaBrowserListenableFuture.addListener(() -> {
            try {
                if (!mediaBrowserListenableFuture.isDone()) return;
                if (LanRemoteSession.isActive()) return;
                final MediaBrowser browser = mediaBrowserListenableFuture.get();
                backgroundExecutor.execute(() -> {
                    // The stream addresses carry a token: build them again, as the saved queue does.
                    final List<MediaItem> items = new ArrayList<>(snapshot.items.size());
                    final List<Child> children = new ArrayList<>(snapshot.items.size());
                    for (MediaItem old : snapshot.items) {
                        try {
                            items.add(MappingUtil.mapMediaItem(old));
                            Child child = MappingUtil.mapToChild(old);
                            if (child != null) children.add(child);
                        } catch (Exception e) {
                            Log.e(TAG, "restoreQueue: skipping a song that cannot be mapped: " + old.mediaId, e);
                        }
                    }
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (LanRemoteSession.isActive()) return;
                        restoreOnPlayer(browser, items, snapshot);
                    });
                    if (!LanRemoteSession.isActive()) enqueueDatabase(children, true, 0);
                });
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error in restoreQueue: " + e.getMessage(), e);
            }
        }, MoreExecutors.directExecutor());
    }

    @VisibleForTesting
    static void restoreOnPlayer(@NonNull Player player, @NonNull List<MediaItem> items, @NonNull QueueSnapshot snapshot) {
        if (items.isEmpty()) return;
        int index = Math.max(0, Math.min(snapshot.index, items.size() - 1));
        long position = index == snapshot.index ? snapshot.positionMs : 0L;
        justStarted.set(true);
        player.setMediaItems(items, index, position);
        player.prepare();
        player.setPlayWhenReady(snapshot.playWhenReady);
    }

    public static void playDownloadedMediaItem(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, MediaItem mediaItem) {
        if (LockedPrompt.playbackBlocked()) return;
        nextQueueGeneration();
        if (mediaItem != null && LanRemoteSession.routeSongs(Collections.singletonList(MappingUtil.mapToChild(mediaItem)), "replace", 0)) return;
        if (mediaBrowserListenableFuture != null && mediaItem != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();
                        justStarted.set(true);
                        mediaBrowser.setMediaItem(mediaItem);
                        mediaBrowser.prepare();
                        mediaBrowser.play();
                        clearDatabase();
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void startRadio(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, InternetRadioStation internetRadioStation) {
        if (LockedPrompt.playbackBlocked()) return;
        nextQueueGeneration();
        if (LanRemoteSession.rejectUnsupported()) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        MediaBrowser browser = mediaBrowserListenableFuture.get();
                        // A station replaces a queue of songs as a song does: Undo brings the songs back.
                        replaceQueue(browser, Collections.singletonList(MappingUtil.mapInternetRadioStation(internetRadioStation)), 0, C.TIME_UNSET, true);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void startPodcast(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, PodcastEpisode podcastEpisode) {
        if (LockedPrompt.playbackBlocked()) return;
        nextQueueGeneration();
        if (LanRemoteSession.rejectUnsupported()) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        MediaBrowser browser = mediaBrowserListenableFuture.get();
                        // An episode replaces a queue of songs as a song does: Undo brings the songs back.
                        replaceQueue(browser, Collections.singletonList(MappingUtil.mapMediaItem(podcastEpisode)), 0, C.TIME_UNSET, true);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void enqueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, boolean playImmediatelyAfter) {
        if (LanRemoteSession.routeSongs(media, playImmediatelyAfter ? "next" : "append", 0)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        enqueue(queueTargetFor(mediaBrowserListenableFuture.get()), media, playImmediatelyAfter);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void enqueue(QueueTarget queueTarget, List<Child> media, boolean playImmediatelyAfter) {
        Player player = queueTarget.livePlayer();
        if (player == null) {
            Log.d(TAG, "enqueue: queue target gone, dropping " + media.size() + " items");
            return;
        }

        Log.d(TAG, "enqueue");
        int current = player.getCurrentMediaItemIndex();
        if (playImmediatelyAfter && current != C.INDEX_UNSET) {
            enqueueDatabase(media, false, current + 1);
            insertPlayNext(queueTarget, player, MappingUtil.mapMediaItems(media));
        } else {
            enqueueDatabase(media, false, player.getMediaItemCount());
            player.addMediaItems(MappingUtil.mapMediaItems(media));
        }
    }

    /**
     * Puts songs back at a position of the queue, for an undo. The index is clamped to the queue
     * as it is now, because it can have changed since the songs left. The saved queue takes the
     * same index, QueueRepository.insertAll reads it as the position to insert at.
     */
    public static void insert(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int index) {
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        insert(queueTargetFor(mediaBrowserListenableFuture.get()), media, index);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void insert(QueueTarget queueTarget, List<Child> media, int index) {
        insert(queueTarget, media, index, (items, at) -> enqueueDatabase(items, false, at));
    }

    @VisibleForTesting
    static void insert(QueueTarget queueTarget, List<Child> media, int index, BiConsumer<List<Child>, Integer> database) {
        Player player = queueTarget.livePlayer();
        if (player == null) {
            Log.d(TAG, "insert: queue target gone, dropping " + media.size() + " items");
            return;
        }
        if (media.isEmpty()) return;

        int at = Math.max(0, Math.min(index, player.getMediaItemCount()));
        database.accept(media, at);
        player.addMediaItems(at, MappingUtil.mapMediaItems(media));
    }

    public static void enqueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, Child media, boolean playImmediatelyAfter) {
        if (LanRemoteSession.routeSongs(Collections.singletonList(media), playImmediatelyAfter ? "next" : "append", 0)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        if (LanRemoteSession.isActive()) return;
                        Log.e(TAG, "enqueue");
                        MediaBrowser browser = mediaBrowserListenableFuture.get();
                        int current = browser.getCurrentMediaItemIndex();
                        if (playImmediatelyAfter && current != C.INDEX_UNSET) {
                            enqueueDatabase(media, false, current + 1);
                            insertPlayNext(queueTargetFor(browser), browser, Collections.singletonList(MappingUtil.mapMediaItem(media)));
                        } else {
                            enqueueDatabase(media, false, mediaBrowserListenableFuture.get().getMediaItemCount());
                            mediaBrowserListenableFuture.get().addMediaItem(MappingUtil.mapMediaItem(media));
                        }
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    // "Play next": insert the items right after the current item on the timeline, then —
    // once the insert has actually applied — ask the service to move them next in the
    // ExoPlayer shuffle order too. The shuffle order fixup must run on the service (only it
    // can setShuffleOrder), and it cannot run until the insert is visible on the timeline
    // (from a controller, addMediaItems updates the controller optimistically before the
    // session's async onAddMediaItems even runs), so the service stashes the request and
    // applies it from its own onTimelineChanged once the target count is reached, otherwise
    // the fixup would be clobbered by addMediaItems' own internal shuffle insert. The fixup
    // is a no-op when shuffle is off.
    private static void insertPlayNext(QueueTarget queueTarget, Player player, List<MediaItem> items) {
        if (items.isEmpty()) return;
        int insertPos = player.getCurrentMediaItemIndex() + 1;
        int targetCount = player.getMediaItemCount() + items.size();
        queueTarget.requestPlayNextFixup(insertPos, items.size(), targetCount);
        player.addMediaItems(insertPos, items);
    }

    public static void requestPlayNextFixup(MediaBrowser browser, int insertPos, int count, int targetCount) {
        queueTargetFor(browser).requestPlayNextFixup(insertPos, count, targetCount);
    }

    public static void shuffle(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int startIndex, int endIndex) {
        if (LanRemoteSession.routeSongs(media, "reorder", 0)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        Log.e(TAG, "shuffle");
                        final MediaBrowser browser = mediaBrowserListenableFuture.get();

                        backgroundExecutor.execute(() -> {
                            final List<MediaItem> mapped = MappingUtil.mapMediaItems(media);

                            new Handler(Looper.getMainLooper()).post(() -> {
                                browser.removeMediaItems(startIndex, endIndex + 1);
                                browser.addMediaItems(mapped.subList(startIndex, endIndex + 1));
                            });

                            swapDatabase(media);
                        });
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void swap(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int from, int to) {
        if (LanRemoteSession.routeEdit("move", from, to)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        Log.e(TAG, "swap");
                        mediaBrowserListenableFuture.get().moveMediaItem(from, to);
                        swapDatabase(media);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void remove(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int toRemove) {
        if (LanRemoteSession.routeEdit("remove", toRemove, toRemove + 1)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        Log.e(TAG, "remove");
                        if (mediaBrowserListenableFuture.get().getMediaItemCount() > 1 && mediaBrowserListenableFuture.get().getCurrentMediaItemIndex() != toRemove) {
                            mediaBrowserListenableFuture.get().removeMediaItem(toRemove);
                            removeDatabase(media, toRemove);
                        } else {
                            removeDatabase(media, -1);
                        }
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void removeRange(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int fromItem, int toItem) {
        if (LanRemoteSession.routeEdit("remove", fromItem, toItem)) return;
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        Log.e(TAG, "remove range");
                        mediaBrowserListenableFuture.get().removeMediaItems(fromItem, toItem);
                        removeRangeDatabase(media, fromItem, toItem);
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void removeRange(QueueTarget queueTarget, int fromItem, int toItem) {
        Player player = queueTarget.livePlayer();
        if (player == null) {
            Log.d(TAG, "removeRange: queue target gone");
            return;
        }

        player.removeMediaItems(fromItem, toItem);
        getQueueRepository().deleteRange(fromItem, toItem);
    }

    public static void getCurrentIndex(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, MediaIndexCallback callback) {
        if (LanRemoteSession.isActive()) { callback.onRecovery(LanRemoteSession.current().getIndex()); return; }
        if (mediaBrowserListenableFuture != null) {
            mediaBrowserListenableFuture.addListener(() -> {
                try {
                    if (mediaBrowserListenableFuture.isDone()) {
                        callback.onRecovery(mediaBrowserListenableFuture.get().getCurrentMediaItemIndex());
                    }
                } catch (ExecutionException | InterruptedException e) {
                    e.printStackTrace();
                }
            }, MoreExecutors.directExecutor());
        }
    }

    public static void setLastPlayedTimestamp(MediaItem mediaItem) {
        if (mediaItem != null) getQueueRepository().setLastPlayedTimestamp(mediaItem.mediaId);
    }

    public static void setResumePoint(MediaItem mediaItem, long ms) {
        if (mediaItem == null) return;
        MediaMetadata metadata = mediaItem.mediaMetadata;
        String type = metadata.extras != null ? metadata.extras.getString("type") : null;
        long durationMs = (metadata.extras != null ? metadata.extras.getInt("duration") : 0) * 1000L;

        // Radio/video are live or non-addressable - never write a position for them.
        if (Constants.MEDIA_TYPE_RADIO.equals(type) || Constants.MEDIA_TYPE_VIDEO.equals(type)) {
            return;
        }

        // Queue-row restore (#1055): the position that brings a song back where it stopped on
        // the next play-from-queue. Applies to every ordinary track, short or long.
        getQueueRepository().setResumePoint(mediaItem.mediaId, ms);

        // DSub model: don't auto-bookmark radio/video; the durable Continue-listening surface
        // (store + server bookmark) is scoped to podcasts, audiobooks, and long music tracks
        // (>10 min). No position cutoff here - the point is re-persisted periodically during
        // playback (see BaseMediaService) and cleared when the track plays to completion.
        if (!isResumable(type, durationMs)) {
            return;
        }

        String title = metadata.title != null ? metadata.title.toString() : null;
        String album = metadata.albumTitle != null ? metadata.albumTitle.toString() : null;
        String artist = metadata.artist != null ? metadata.artist.toString() : null;
        String albumId = metadata.extras != null ? metadata.extras.getString("albumId") : null;
        String coverArtId = metadata.extras != null ? metadata.extras.getString("coverArtId") : null;
        QueueRepository.saveServerResumePoint(mediaItem.mediaId, ms, title, album, artist, albumId,
                coverArtId, type, durationMs, bookmarkIdOf(mediaItem));
    }

    @VisibleForTesting
    static void createServerBookmark(MediaItem mediaItem, long ms, BiConsumer<String, Long> repository) {
        String id = bookmarkIdOf(mediaItem);
        if (id != null) repository.accept(id, ms);
    }

    @VisibleForTesting
    static void deleteServerBookmark(MediaItem mediaItem, Consumer<String> repository) {
        String id = bookmarkIdOf(mediaItem);
        if (id != null) repository.accept(id);
    }

    /**
     * The id a server bookmark is made, read and deleted with: the id of a media file. A song's is its
     * media id; a podcast episode's is its {@code streamId} (the id it is streamed by, which is not
     * always the episode id). An episode restored from the saved session carries no streamId extra
     * and keeps its own id (on every supported server the two are the same value). A radio station
     * is no media file: null, no bookmark.
     */
    @VisibleForTesting
    @Nullable
    static String bookmarkIdOf(MediaItem mediaItem) {
        String type = mediaTypeOf(mediaItem);
        if (Constants.MEDIA_TYPE_RADIO.equals(type)) return null;
        if (Constants.MEDIA_TYPE_PODCAST.equals(type)) {
            String streamId = mediaItem.mediaMetadata.extras.getString("streamId");
            if (streamId != null && !streamId.isEmpty()) return streamId;
        }
        return mediaItem.mediaId;
    }

    @Nullable
    private static String mediaTypeOf(@Nullable MediaItem mediaItem) {
        if (mediaItem == null || mediaItem.mediaMetadata.extras == null) return null;
        return mediaItem.mediaMetadata.extras.getString("type");
    }

    static boolean isResumable(String type, long durationMs) {
        if (Constants.MEDIA_TYPE_PODCAST.equals(type) || Constants.MEDIA_TYPE_AUDIOBOOK.equals(type)) {
            return true;
        }
        // Only long music tracks; radio/video are live or not resumable.
        return Constants.MEDIA_TYPE_MUSIC.equals(type) && durationMs > 10L * 60L * 1000L;
    }

    /**
     * Clears the resume point + server bookmark for a song that played to completion, so a
     * fully-finished track no longer appears in "Continue listening".
     */
    public static void deleteResumePoint(MediaItem mediaItem) {
        if (mediaItem == null) return;
        MediaMetadata metadata = mediaItem.mediaMetadata;
        String type = metadata.extras != null ? metadata.extras.getString("type") : null;
        long durationMs = (metadata.extras != null ? metadata.extras.getInt("duration") : 0) * 1000L;

        getQueueRepository().completeResumePoint(mediaItem.mediaId, bookmarkIdOf(mediaItem),
                shouldDeleteServerBookmark(type, durationMs, false));
    }

    /**
     * Whether a finished track needs a deleteBookmark request. Bookmarks are only created for
     * resumable items (see {@link #setResumePoint}), and bookmarks made on another device reach
     * this phone as local resume points (syncBookmarksFromServer), so a request is needed only
     * for a resumable item or when a local resume point existed.
     * <p>
     * Accepted edge: a bookmark made on another device for a short track, not yet synced to this
     * phone, stays on the server.
     */
    static boolean shouldDeleteServerBookmark(String type, long durationMs, boolean hadLocalResumePoint) {
        return isResumable(type, durationMs) || hadLocalResumePoint;
    }

    /**
     * Saved resume position for a song, falling back to the legacy queue-row position
     * (playing_changed) so an upgrade from a pre-resume-point build keeps its spot.
     */
    public static long resumePosition(Queue lastPlayed) {
        long saved = Preferences.getResumePoint(lastPlayed.getId());
        return saved != 0 ? saved : Math.max(0L, lastPlayed.getPlayingChanged());
    }

    public static void scrobble(MediaItem mediaItem, boolean submission) {
        if (mediaItem != null && mediaItem.mediaMetadata.extras != null && Preferences.isScrobblingEnabled()) {
            scrobble(mediaItem, submission, scrobbleSender(
                    id -> LibraryGraph.getPlaySubmitter().submit(id),
                    id -> getSongRepository().nowPlaying(id)));
        }
    }

    /**
     * Where a scrobble goes (SYNC-003). A play ({@code submission=true}) goes to the submitter, which
     * saves it with the time of the call before delivery. "Now playing"
     * ({@code submission=false}) goes straight to the server: it is never queued and never carries a time.
     */
    @VisibleForTesting
    static BiConsumer<String, Boolean> scrobbleSender(Consumer<String> play, Consumer<String> nowPlaying) {
        return (id, submission) -> {
            if (submission) play.accept(id);
            else nowPlaying.accept(id);
        };
    }

    /**
     * Whether "now playing" and play scrobbles may be sent for the item: only for media files that
     * a server counts plays of. A radio station is no file at all, and no supported server records a
     * podcast episode as a play (Gonic only touches a timestamp, Nextcloud Music and LMS skip or
     * refuse an id that is not a track), so neither is sent. An item with no type extra is a song.
     */
    public static boolean isScrobbleable(@Nullable MediaItem mediaItem) {
        if (mediaItem == null || mediaItem.mediaMetadata.extras == null) return false;
        String type = mediaTypeOf(mediaItem);
        return !Constants.MEDIA_TYPE_RADIO.equals(type) && !Constants.MEDIA_TYPE_PODCAST.equals(type);
    }

    @VisibleForTesting
    static void scrobble(MediaItem mediaItem, boolean submission, BiConsumer<String, Boolean> sender) {
        if (!isScrobbleable(mediaItem)) return;
        sender.accept(mediaItem.mediaMetadata.extras.getString("id"), submission);
    }

    // Last.fm rule: a play counts once it has passed half the track or 4 minutes, whichever comes first; never under 30 seconds.
    public static boolean meetsScrobbleThreshold(long positionMs, long durationMs) {
        if (durationMs <= 30_000L) return false;
        return positionMs >= Math.min(durationMs / 2, 240_000L);
    }

    @OptIn(markerClass = UnstableApi.class)
    public static void continuousPlay(MediaItem mediaItem,
                                      QueueTarget queueTarget) {
        continuousPlay(mediaItem, queueTarget, null);
    }
    @OptIn(markerClass = UnstableApi.class)
    public static void continuousPlay(MediaItem mediaItem,
                                      QueueTarget queueTarget,
                                      @Nullable Runnable onComplete) {
        // Not offline (nothing to ask), not twice, and every end resets the flag (OUX-3.03).
        ContinuousPlayRun run = continuousPlayRun();
        if (!run.tryStart()) {
            Log.d(TAG, "Continuous Play: already running, offline or not usable");
            if (onComplete != null) onComplete.run();
            return;
        }
        Player player = queueTarget.livePlayer();
        if (player == null) {
            Log.d(TAG, "Continuous Play: queue target gone");
            run.finish();
            if (onComplete != null) onComplete.run();
            return;
        }
        Log.d(TAG, "Continuous Play");

        Preferences.setLastInstantMix();

        // keep only NUMBER_TRACKS_KEEP_IN_QUEUE items in queue before starting continuous play
        int numberOfTracksKeepInQueue = Preferences.getNumberOfTracksKeepInQueue();
        int currentIndex = player.getCurrentMediaItem() != null
                ? player.getCurrentMediaItemIndex()
                : 0;
        int firstToKeep = Math.max(0, currentIndex - numberOfTracksKeepInQueue);
        if (firstToKeep > 0) {
            Log.d(TAG, "Continuous Play: purging " + firstToKeep + " old items from queue");
            removeRange(queueTarget, 0, firstToKeep);
        }
        String trackId = mediaItem.mediaId;
        String artistId = mediaItem.mediaMetadata.extras != null
                ? mediaItem.mediaMetadata.extras.getString("artistId")
                : null;

        LiveData<List<Child>> instantMix =
                getSongRepository().getContinuousMix(trackId, artistId, 25);

        instantMix.observeForever(new Observer<List<Child>>() {
            @Override
            public void onChanged(List<Child> media) {
                instantMix.removeObserver(this);

                // Filter against current queue before deciding if we need fallback.
                // getSimilarSongs2 doesn't know what's already queued, so it may
                // return tracks we already have. Filter first, then decide.
                if (media != null && !media.isEmpty()) {
                    // Continuous play is a mix: the minimum star rating setting applies. A fully filtered answer
                    // counts as "no new similar tracks" and goes on to the random fallback.
                    List<Child> filtered = dedupAgainstQueue(com.gesaracino.cithara.util.MusicUtil.ratingFiltered(media), queueTarget);
                    if (!filtered.isEmpty()) {
                        Log.d(TAG, "Continuous Play: adding " + filtered.size() + " similar tracks");
                        enqueue(queueTarget, filtered, true);
                        run.finish();
                        return;
                    }
                }

                if (Preferences.isFallbackToRandomTracksEnabled()) {
                    Log.w(TAG, "Continuous Play: no new similar tracks, falling back to random songs");
                    // The reporting overload posts nothing on a failure: its outcome is what ends the run then.
                    LiveData<List<Child>> randomSongs = getSongRepository().getRandomSample(25, null, null, run.onOutcome());
                    randomSongs.observeForever(new Observer<List<Child>>() {
                        @Override
                        public void onChanged(List<Child> random) {
                            randomSongs.removeObserver(this);
                            if (random != null && !random.isEmpty()) {
                                List<Child> filtered = dedupAgainstQueue(com.gesaracino.cithara.util.MusicUtil.ratingFiltered(random), queueTarget);
                                if (!filtered.isEmpty()) {
                                    Log.d(TAG, "Continuous Play: adding " + filtered.size() + " random tracks");
                                    enqueue(queueTarget, filtered, true);
                                } else {
                                    Log.w(TAG, "Continuous Play: random tracks already in queue");
                                }
                            } else {
                                Log.w(TAG, "Continuous Play: random fallback also empty");
                            }
                            run.finish();
                        }
                    });
                } else {
                    Log.w(TAG, "Continuous Play: no new similar tracks, random fallback disabled");
                    run.finish();
                }
            }
        });
    }

    private static ContinuousPlayRun continuousPlayRun() {
        return new ContinuousPlayRun(continuousPlayIsRunning, () -> OfflineNotice.isOffline(), () -> Preferences.isInstantMixUsable());
    }

    /**
     * The notification and car instant-mix button (OUX-3.03): asks for the mix first and replaces the upcoming songs
     * only when it arrived, in one main-thread step, so a failed or empty answer never leaves a shorter queue. The
     * caller keeps the offline case away (it sends the offline error and does not call this).
     *
     * @param onFailed runs when the request failed and the queue was left as it was
     * @param onComplete runs once, after the queue changed or the run ended, so the button can be redrawn
     */
    @OptIn(markerClass = UnstableApi.class)
    public static void instantMixReplacingUpcoming(MediaItem current,
                                                   QueueTarget queueTarget,
                                                   Runnable onFailed,
                                                   @Nullable Runnable onComplete) {
        ContinuousPlayRun run = continuousPlayRun();
        if (current == null || !run.tryStart()) {
            Log.d(TAG, "Instant mix: nothing to mix from, already running, offline or not usable");
            if (onComplete != null) onComplete.run();
            return;
        }
        Preferences.setLastInstantMix();

        String artistId = current.mediaMetadata.extras != null
                ? current.mediaMetadata.extras.getString("artistId")
                : null;
        boolean byArtist = artistId != null && !artistId.isEmpty();
        LiveData<List<Child>> mix = getSongRepository().getInstantMixReporting(
                byArtist ? artistId : current.mediaId,
                byArtist ? Constants.SeedType.ARTIST : Constants.SeedType.TRACK,
                25,
                failed -> {
                    // A failed request posts nothing: this is the only end it has.
                    if (failed) {
                        run.finish();
                        onFailed.run();
                        if (onComplete != null) onComplete.run();
                    }
                });

        mix.observeForever(new Observer<List<Child>>() {
            @Override
            public void onChanged(List<Child> songs) {
                mix.removeObserver(this);
                try {
                    replaceUpcoming(queueTarget, songs);
                } finally {
                    run.finish();
                    if (onComplete != null) onComplete.run();
                }
            }
        });
    }

    /** Removes the songs after the current one and adds [songs] (minus those already before it), or changes nothing. */
    private static void replaceUpcoming(QueueTarget queueTarget, @Nullable List<Child> songs) {
        Player player = queueTarget.livePlayer();
        if (player == null || songs == null || songs.isEmpty()) return;
        int currentIndex = player.getCurrentMediaItemIndex();
        int count = player.getMediaItemCount();
        Set<String> kept = new HashSet<>();
        for (int i = 0; i <= currentIndex && i < count; i++) kept.add(player.getMediaItemAt(i).mediaId);
        List<Child> fresh = new ArrayList<>();
        // The minimum star rating setting applies to every mix; an all-filtered mix leaves the queue as it was.
        for (Child song : songs) {
            if (!kept.contains(song.getId()) && com.gesaracino.cithara.util.MusicUtil.isRatingAccepted(song)) fresh.add(song);
        }
        if (fresh.isEmpty()) return;

        Log.d(TAG, "Instant mix: replacing the upcoming songs with " + fresh.size());
        if (currentIndex >= 0 && currentIndex < count - 1) removeRange(queueTarget, currentIndex + 1, count);
        enqueue(queueTarget, fresh, true);
    }

    private static List<Child> dedupAgainstQueue(List<Child> candidates,
                                                  QueueTarget queueTarget) {
        Player player = queueTarget.livePlayer();
        if (player == null) return new ArrayList<>(candidates);

        Set<String> currentIds = new HashSet<>();
        for (int i = 0; i < player.getMediaItemCount(); i++) {
            currentIds.add(player.getMediaItemAt(i).mediaId);
        }

        return candidates.stream()
                .filter(child -> !currentIds.contains(child.getId()))
                .collect(Collectors.toList());
    }

    public static void saveChronology(MediaItem mediaItem) {
        if (mediaItem != null) {
            getChronologyRepository().insert(new Chronology(mediaItem));
        }
    }

    private static QueueRepository getQueueRepository() {
        return new QueueRepository();
    }

    private static SongRepository getSongRepository() {
        return new SongRepository();
    }

    private static ChronologyRepository getChronologyRepository() {
        return new ChronologyRepository();
    }

    private static void enqueueDatabase(List<Child> media, boolean reset, int afterIndex) {
        getQueueRepository().insertAll(media, reset, afterIndex);
    }

    private static void enqueueDatabase(Child media, boolean reset, int afterIndex) {
        getQueueRepository().insert(media, reset, afterIndex);
    }

    private static void swapDatabase(List<Child> media) {
        getQueueRepository().insertAll(media, true, 0);
    }

    private static void removeDatabase(List<Child> media, int toRemove) {
        if (toRemove != -1) {
            media.remove(toRemove);
            getQueueRepository().insertAll(media, true, 0);
        }
    }

    private static void removeRangeDatabase(List<Child> media, int fromItem, int toItem) {
        List<Child> toRemove = media.subList(fromItem, toItem);

        media.removeAll(toRemove);

        getQueueRepository().insertAll(media, true, 0);
    }

    /** Clears the saved queue of the active server. */
    public static void clearDatabase() {
        getQueueRepository().deleteAll();
    }

    /** Clears the saved queue of [serverId]; null clears nothing. */
    public static void clearDatabase(@Nullable String serverId) {
        getQueueRepository().deleteAll(serverId);
    }
}
