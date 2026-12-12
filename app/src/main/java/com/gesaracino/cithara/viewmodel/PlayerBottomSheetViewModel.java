package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.model.LyricsCache;
import com.gesaracino.cithara.model.Queue;
import com.gesaracino.cithara.repository.FavoriteRepository;
import com.gesaracino.cithara.repository.LyricsRepository;
import com.gesaracino.cithara.repository.OpenRepository;
import com.gesaracino.cithara.repository.QueueRepository;
import com.gesaracino.cithara.repository.SongRepository;
import com.gesaracino.cithara.subsonic.lyrics.LyricsChoice;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.LyricsList;
import com.gesaracino.cithara.subsonic.models.PlayQueue;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.OpenSubsonicExtensionsUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.gson.Gson;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

@OptIn(markerClass = UnstableApi.class)
public class PlayerBottomSheetViewModel extends AndroidViewModel {
    private static final String TAG = "PlayerBottomSheetViewModel";

    private final SongRepository songRepository;
    private final QueueRepository queueRepository;
    private final FavoriteRepository favoriteRepository;
    private final OpenRepository openRepository;
    private final LyricsRepository lyricsRepository;
    private final PlayerLyricsRequests lyricsRequests;
    private final Observer<Long> reconnectsObserver = this::onReconnects;
    /** The song and screen of the last lyrics request, for the re-request after a reconnect. */
    private Child requestingMedia;
    private java.lang.ref.WeakReference<LifecycleOwner> requestingOwner;
    private final MutableLiveData<String> lyricsLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<LyricsList> lyricsListLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> lyricsCachedLiveData = new MutableLiveData<>(false);
    private final MutableLiveData<String> descriptionLiveData = new MutableLiveData<>(null);
    private final MutableLiveData<Child> liveMedia = new MutableLiveData<>(null);
    private final PlayerInstantMix instantMix;
    private final Gson gson = new Gson();
    private boolean lyricsSyncState = true;
    private LiveData<LyricsCache> cachedLyricsSource;
    private volatile String currentSongId;
    /** The server that was active when the current song's lyrics were requested; null when none was. */
    private volatile String lyricsServer;
    private Child postedSong;
    private final Observer<LyricsCache> cachedLyricsObserver = this::onCachedLyricsChanged;


    public PlayerBottomSheetViewModel(@NonNull Application application) {
        super(application);

        songRepository = new SongRepository();
        queueRepository = new QueueRepository();
        favoriteRepository = new FavoriteRepository();
        openRepository = new OpenRepository();
        lyricsRepository = new LyricsRepository();
        lyricsRequests = new PlayerLyricsRequests(
                () -> NetworkGraph.getOfflineMode().current(),
                (songId, owner, answered) -> sendLyricsRequest(songId, answered),
                NetworkGraph.getOfflineMode().currentReconnects());
        NetworkGraph.getOfflineMode().reconnectsLiveData().observeForever(reconnectsObserver);
        instantMix = new PlayerInstantMix(
                OfflineNotice::isOffline,
                (song, onOutcome) -> songRepository.getInstantMixReporting(song.getId(), Constants.SeedType.TRACK, 20, onOutcome));
    }

    public LiveData<List<Queue>> getQueueSong() {
        return queueRepository.getLiveQueue();
    }

    public void setFavorite(Context context, Child media) {
        setFavorite(context, media, null);
    }

    /** Favourites are saved locally before delivery. */
    public void setFavorite(Context context, Child media, Runnable onSavedForLater) {
        if (media != null) setFavorite(context, media, FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, media.getId(), media.getStarred() != null), onSavedForLater);
    }

    public void setFavorite(Context context, Child media, boolean currentlyStarred, Runnable onSavedForLater) {
        if (media != null) {
            if (currentlyStarred) {
                // The app's offline state, as the "Offline" chip shows it: a server on the local network
                // answers also without validated internet, and a server known to be down is not tried.
                if (NetworkGraph.getOfflineMode().current()) {
                    removeFavoriteOffline(media, onSavedForLater);
                } else {
                    removeFavoriteOnline(media, onSavedForLater);
                }
            } else {
                if (NetworkGraph.getOfflineMode().current()) {
                    setFavoriteOffline(media, onSavedForLater);
                } else {
                    setFavoriteOnline(context, media, onSavedForLater);
                }
            }
        }
    }

    private void removeFavoriteOffline(Child media, Runnable onSavedForLater) {
        Date previousStarred = media.getStarred();
        favoriteRepository.enqueueWithStatus(media.getId(), null, null, false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { media.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });
        media.setStarred(null);
    }

    private void removeFavoriteOnline(Child media, Runnable onSavedForLater) {
        Date previousStarred = media.getStarred();
        favoriteRepository.enqueueWithStatus(media.getId(), null, null, false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { media.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });
        media.setStarred(null);
    }

    private void setFavoriteOffline(Child media, Runnable onSavedForLater) {
        Date previousStarred = media.getStarred();
        favoriteRepository.enqueueWithStatus(media.getId(), null, null, true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { media.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            // Starred offline: the download waits in the queue until the network is back.
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onSongStarred(getApplication(), media);
        });
        media.setStarred(new Date());
    }

    private void setFavoriteOnline(Context context, Child media, Runnable onSavedForLater) {
        Date previousStarred = media.getStarred();
        favoriteRepository.enqueueWithStatus(media.getId(), null, null, true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { media.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onSongStarred(context, media);
        });

        media.setStarred(new Date());

    }

     public LiveData<String> getLiveLyrics() {
        return lyricsLiveData;
    }

    public LiveData<LyricsList> getLiveLyricsList() {
        return lyricsListLiveData;
    }

    public void refreshMediaInfo(LifecycleOwner owner, Child media) {
        // The lyrics of this song were already asked of the server for this screen and nothing
        // cleared them since: the lyrics on show belong to it, so keep them and ask nothing.
        if (media != null && lyricsRequests.isCovered(media.getId(), owner)) return;
        lyricsRequests.cancel();

        lyricsLiveData.postValue(null);
        lyricsListLiveData.postValue(null);
        lyricsCachedLiveData.postValue(false);

        clearCachedLyricsObserver();

        String songId = media != null ? media.getId() : currentSongId;

        if (TextUtils.isEmpty(songId) || owner == null) {
            return;
        }

        currentSongId = songId;

        // The lyrics cache is keyed by server: read, observe and save with the server active now.
        final String server = com.gesaracino.cithara.library.server.ActiveServer.current();
        lyricsServer = server;
        boolean hasSaved = false;
        if (server != null) {
            observeCachedLyrics(owner, server, songId);

            LyricsCache cachedLyrics = lyricsRepository.getLyrics(server, songId);
            if (cachedLyrics != null) {
                hasSaved = true;
                onCachedLyricsChanged(cachedLyrics);
            }
        }

        if (media == null) {
            return;
        }

        requestingMedia = media;
        requestingOwner = new java.lang.ref.WeakReference<>(owner);
        // The gate is the app's offline state; the answer (not the asking) marks the song as asked.
        lyricsRequests.start(songId, owner, hasSaved);
    }

    /** Sends the lyrics request of {@link #requestingMedia}: the extension first, getLyrics when it gave nothing (F-25). */
    private void sendLyricsRequest(String songId, java.util.function.Consumer<LyricsAnswer> answered) {
        final Child media = requestingMedia;
        final String server = lyricsServer;
        if (media == null || !songId.equals(media.getId())) {
            answered.accept(LyricsAnswer.FAILED);
            return;
        }

        // PlayerLyricsFetch decides the order and the answer: an empty getLyrics after a failed
        // extension request is a failure, never "no lyrics" (COR-04).
        PlayerLyricsFetch.<LyricsList>run(
                OpenSubsonicExtensionsUtil.isSongLyricsExtensionAvailable(),
                !TextUtils.isEmpty(media.getTitle()),
                done -> openRepository.getLyricsBySongId(media.getId(), (lyricsList, failed) -> {
                    if (!java.util.Objects.equals(currentSongId, media.getId())) return;
                    done.accept(lyricsList, failed);
                }),
                done -> songRepository.getSongLyrics(media, (lyrics, failed) -> {
                    if (!java.util.Objects.equals(currentSongId, media.getId())) return;
                    done.accept(lyrics, failed);
                }),
                this::hasStructuredLyrics,
                lyricsList -> {
                    lyricsListLiveData.postValue(lyricsList);
                    lyricsLiveData.postValue(null);
                    if (shouldAutoDownloadLyrics()) {
                        saveLyricsToCache(server, media, null, lyricsList);
                    }
                },
                lyrics -> {
                    lyricsLiveData.postValue(lyrics);
                    lyricsListLiveData.postValue(null);
                    if (shouldAutoDownloadLyrics()) {
                        saveLyricsToCache(server, media, lyrics, null);
                    }
                },
                answered);
    }

    /** What the lyrics pane says when it has no lyrics or description to show. */
    public LiveData<LyricsState> getLyricsState() {
        return lyricsRequests.getState();
    }

    /** The app came back online: ask again for the current song's lyrics when its last attempt did not get them. */
    private void onReconnects(Long reconnects) {
        if (reconnects == null || !lyricsRequests.onReconnects(reconnects)) return;
        LifecycleOwner owner = requestingOwner == null ? null : requestingOwner.get();
        Child media = requestingMedia;
        if (owner == null || media == null || !java.util.Objects.equals(currentSongId, media.getId())) return;
        refreshMediaInfo(owner, media);
    }

    @Override
    protected void onCleared() {
        NetworkGraph.getOfflineMode().reconnectsLiveData().removeObserver(reconnectsObserver);
        super.onCleared();
    }

    public LiveData<Child> getLiveMedia() {
        return liveMedia;
    }

    public void setLiveMedia(LifecycleOwner owner, String mediaType, String mediaId, @Nullable Child queuedSong) {
        boolean sameSong = java.util.Objects.equals(currentSongId, mediaId);
        currentSongId = mediaId;

        if (!TextUtils.isEmpty(mediaId)) {
            // The same song reloaded (a reconnect refreshes it) while its lyrics are asked or answered:
            // keep them and the request in flight, or the follow-up refresh would ask a second time.
            if (!(sameSong && lyricsRequests.isSongCovered(mediaId))) refreshMediaInfo(owner, null);
        } else {
            lyricsRequests.cancel();
            clearCachedLyricsObserver();
            lyricsLiveData.postValue(null);
            lyricsListLiveData.postValue(null);
            lyricsCachedLiveData.postValue(false);
        }

        if (mediaType != null) {
            switch (mediaType) {
                case Constants.MEDIA_TYPE_MUSIC:
                    if (!TextUtils.isEmpty(mediaId)) {
                        if (queuedSong != null && (postedSong == null || !mediaId.equals(postedSong.getId()))) postLiveMedia(queuedSong);
                        (com.gesaracino.cithara.library.server.ActiveServer.current() == null
                                ? songRepository.getSong(mediaId)
                                : com.gesaracino.cithara.library.favorites.PlaybackSongRefresh.load(mediaId,
                                        () -> java.util.Objects.equals(currentSongId, mediaId))).observe(owner, song -> {
                            if (!java.util.Objects.equals(currentSongId, mediaId)) return;
                            postLiveMedia(song);
                        });
                    }
                    else postLiveMedia(null);
                    descriptionLiveData.postValue(null);
                    break;
                case Constants.MEDIA_TYPE_PODCAST:
                    postLiveMedia(null);
                    break;
                default:
                    postLiveMedia(null);
                    break;
            }
        } else {
            postLiveMedia(null);
        }
    }

    private void postLiveMedia(Child media) {
        postedSong = media;
        liveMedia.postValue(media);
    }

    public void setLiveDescription(String description) {
        descriptionLiveData.postValue(description);
    }

    public LiveData<String> getLiveDescription() {
        return descriptionLiveData;
    }

    /**
     * Starts the instant mix of {@code media}: its result when the request ends, or null when a mix
     * is already being generated (nothing starts). See {@link PlayerInstantMix}.
     */
    @Nullable
    public LiveData<InstantMixResult> startInstantMix(@NonNull Child media) {
        return instantMix.start(media);
    }

    public LiveData<PlayQueue> getPlayQueue() {
        return queueRepository.getPlayQueue();
    }

    /** As {@link #getPlayQueue()}, reporting how the request ended before the value is posted. */
    public LiveData<PlayQueue> getPlayQueue(@androidx.annotation.Nullable java.util.function.Consumer<com.gesaracino.cithara.repository.ActionResult> onOutcome) {
        return queueRepository.getPlayQueue(onOutcome);
    }

    public boolean savePlayQueue() {
        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) {
            com.gesaracino.cithara.lan.LanRemoteState state = com.gesaracino.cithara.lan.LanRemoteSession.current();
            if (!com.gesaracino.cithara.lan.LanRemoteSession.queueIsCurrent() || state.getMediaId().isEmpty()) return false;
            List<String> ids = com.gesaracino.cithara.lan.LanRemoteSession.queueItems().stream().map(Child::getId).collect(Collectors.toList());
            queueRepository.savePlayQueue(ids, state.getMediaId(), state.positionAt(android.os.SystemClock.elapsedRealtime()));
            return true;
        }
        Child media = getLiveMedia().getValue();
        List<Child> queue = queueRepository.getMedia();
        List<String> ids = queue.stream().map(Child::getId).collect(Collectors.toList());

        if (media != null) {
            long position = Preferences.getResumePoint(media.getId());
            Log.d(TAG, "Saving play queue - Current: " + media.getId() + ", Items: " + ids.size() + ", Position: " + position);
            queueRepository.savePlayQueue(ids, media.getId(), position);
            return true;
        }
        return false;
    }
    private void observeCachedLyrics(LifecycleOwner owner, String serverId, String songId) {
        if (TextUtils.isEmpty(songId) || TextUtils.isEmpty(serverId)) {
            return;
        }

        cachedLyricsSource = lyricsRepository.observeLyrics(serverId, songId);
        cachedLyricsSource.observe(owner, cachedLyricsObserver);
    }

    private void clearCachedLyricsObserver() {
        if (cachedLyricsSource != null) {
            cachedLyricsSource.removeObserver(cachedLyricsObserver);
            cachedLyricsSource = null;
        }
    }

    private void onCachedLyricsChanged(LyricsCache lyricsCache) {
        if (lyricsCache == null) {
            lyricsCachedLiveData.postValue(false);
            return;
        }

        lyricsCachedLiveData.postValue(true);

        if (!TextUtils.isEmpty(lyricsCache.getStructuredLyrics())) {
            try {
                LyricsList cachedList = gson.fromJson(lyricsCache.getStructuredLyrics(), LyricsList.class);
                lyricsListLiveData.postValue(cachedList);
                lyricsLiveData.postValue(null);
            } catch (Exception exception) {
                lyricsListLiveData.postValue(null);
                lyricsLiveData.postValue(lyricsCache.getLyrics());
            }
        } else {
            lyricsListLiveData.postValue(null);
            lyricsLiveData.postValue(lyricsCache.getLyrics());
        }
    }

    private void saveLyricsToCache(@Nullable String server, Child media, String lyrics, LyricsList lyricsList) {
        if (media == null || TextUtils.isEmpty(server)) {
            return;
        }

        // The server changed since the lyrics were requested: they belong to the other one.
        if (!server.equals(com.gesaracino.cithara.library.server.ActiveServer.current())) {
            return;
        }

        if ((lyricsList == null || !hasStructuredLyrics(lyricsList)) && TextUtils.isEmpty(lyrics)) {
            return;
        }

        LyricsCache lyricsCache = new LyricsCache(server, media.getId());
        lyricsCache.setArtist(media.getArtist());
        lyricsCache.setTitle(media.getTitle());
        lyricsCache.setUpdatedAt(System.currentTimeMillis());

        if (lyricsList != null && hasStructuredLyrics(lyricsList)) {
            lyricsCache.setStructuredLyrics(gson.toJson(lyricsList));
            lyricsCache.setLyrics(null);
        } else {
            lyricsCache.setLyrics(lyrics);
            lyricsCache.setStructuredLyrics(null);
        }

        lyricsRepository.insert(lyricsCache);
        lyricsCachedLiveData.postValue(true);
    }

    private boolean hasStructuredLyrics(LyricsList lyricsList) {
        // The same test as the screen's: some variant has lines to show.
        return LyricsChoice.choose(lyricsList) != null;
    }

    private boolean shouldAutoDownloadLyrics() {
        return Preferences.isAutoDownloadLyricsEnabled();
    }

    public boolean downloadCurrentLyrics() {
        Child media = getLiveMedia().getValue();
        if (media == null) {
            return false;
        }

        LyricsList lyricsList = lyricsListLiveData.getValue();
        String lyrics = lyricsLiveData.getValue();

        if ((lyricsList == null || !hasStructuredLyrics(lyricsList)) && TextUtils.isEmpty(lyrics)) {
            return false;
        }

        String server = lyricsServer;
        if (TextUtils.isEmpty(server) || !server.equals(com.gesaracino.cithara.library.server.ActiveServer.current())) {
            return false;
        }

        saveLyricsToCache(server, media, lyrics, lyricsList);
        return true;
    }

    public LiveData<Boolean> getLyricsCachedState() {
        return lyricsCachedLiveData;
    }

    public void changeSyncLyricsState() {
        lyricsSyncState = !lyricsSyncState;
    }

    public boolean getSyncLyricsState() {
        return lyricsSyncState;
    }
}
