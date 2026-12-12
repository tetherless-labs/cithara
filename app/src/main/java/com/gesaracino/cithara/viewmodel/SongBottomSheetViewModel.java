package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.interfaces.MediaCallback;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.AssetLookup;
import com.gesaracino.cithara.repository.FavoriteRepository;
import com.gesaracino.cithara.repository.SharingRepository;
import com.gesaracino.cithara.repository.SongRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.util.Constants.SeedType;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.FavoriteRegistry;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

@UnstableApi
public class SongBottomSheetViewModel extends AndroidViewModel {
    private final SongRepository songRepository;
    private final AlbumRepository albumRepository;
    private final ArtistRepository artistRepository;
    private final FavoriteRepository favoriteRepository;
    private final SharingRepository sharingRepository;

    private Child song;


    public SongBottomSheetViewModel(@NonNull Application application) {
        this(application, new ArtistRepository());
    }

    @VisibleForTesting
    SongBottomSheetViewModel(@NonNull Application application, @NonNull ArtistRepository artistRepository) {
        super(application);

        songRepository = new SongRepository();
        albumRepository = new AlbumRepository();
        this.artistRepository = artistRepository;
        favoriteRepository = new FavoriteRepository();
        sharingRepository = new SharingRepository();
    }

    public Child getSong() {
        return song;
    }

    public void setSong(Child song) {
        this.song = song;
    }

    public void setFavorite(Context context) {
        setFavorite(context, null);
    }

    /** Favourites are saved locally before delivery. */
    public void setFavorite(Context context, Runnable onSavedForLater) {
        setFavorite(context, FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, song.getId(), song.getStarred() != null), onSavedForLater);
    }

    public void setFavorite(Context context, boolean currentlyStarred, Runnable onSavedForLater) {
        if (currentlyStarred) {
            // The app's offline state, as the "Offline" chip shows it: a server on the local network
            // answers also without validated internet, and a server known to be down is not tried.
            if (NetworkGraph.getOfflineMode().current()) {
                removeFavoriteOffline(song, onSavedForLater);
            } else {
                removeFavoriteOnline(song, onSavedForLater);
            }
        } else {
            if (NetworkGraph.getOfflineMode().current()) {
                setFavoriteOffline(song, onSavedForLater);
            } else {
                setFavoriteOnline(context, song, onSavedForLater);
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

    /**
     * The song's album, to open its page: always one answer ({@link AssetLookup}); the saved album
     * stands in when the server cannot answer.
     */
    public LiveData<AssetLookup<AlbumID3>> getAlbum() {
        return albumRepository.lookupAlbum(song.getAlbumId());
    }

    /**
     * The song's artist, to open its page: always one answer ({@link AssetLookup}), also when the
     * server cannot answer, from the saved artist or, when none is saved, from the song's artist id
     * and name.
     */
    public LiveData<AssetLookup<ArtistID3>> getArtist() {
        return artistRepository.lookupArtist(song.getArtistId(), song.getArtist());
    }

    /** The instant mix of the song, in reporting mode: {@code onOutcome} says whether it failed (see {@link SongRepository#getInstantMixReporting}). */
    public LiveData<List<Child>> getInstantMix(Child media, Consumer<Boolean> onOutcome) {
        return songRepository.getInstantMixReporting(media.getId(), SeedType.TRACK, 30, onOutcome);
    }

    public void getInstantMix(Child media, int count, MediaCallback callback) {

        songRepository.getInstantMix(media.getId(), SeedType.TRACK, count, songs -> {
            if (songs != null && !songs.isEmpty()) {
                callback.onLoadMedia(songs);
            } else {
                callback.onLoadMedia(Collections.emptyList());
            }
        });
    }

    public MutableLiveData<Share> shareTrack(@androidx.annotation.Nullable java.util.function.Consumer<com.gesaracino.cithara.repository.ActionResult> onOutcome) {
        return sharingRepository.createShare(song.getId(), song.getTitle(), null, onOutcome);
    }
}
