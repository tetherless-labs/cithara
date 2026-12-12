package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.AssetLookup;
import com.gesaracino.cithara.repository.FavoriteRepository;
import com.gesaracino.cithara.repository.SharingRepository;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StarredSync;
import com.gesaracino.cithara.util.FavoriteRegistry;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class AlbumBottomSheetViewModel extends AndroidViewModel {
    private final AlbumRepository albumRepository;
    private final ArtistRepository artistRepository;
    private final FavoriteRepository favoriteRepository;
    private final SharingRepository sharingRepository;
    private final BooleanSupplier offline;
    private AlbumID3 album;

    public AlbumBottomSheetViewModel(@NonNull Application application) {
        this(application, new ArtistRepository());
    }

    @VisibleForTesting
    AlbumBottomSheetViewModel(@NonNull Application application, @NonNull ArtistRepository artistRepository) {
        this(application, artistRepository, new AlbumRepository(), () -> NetworkGraph.getOfflineMode().current());
    }

    @VisibleForTesting
    AlbumBottomSheetViewModel(@NonNull Application application, @NonNull ArtistRepository artistRepository,
                              @NonNull AlbumRepository albumRepository, @NonNull BooleanSupplier offline) {
        super(application);

        this.albumRepository = albumRepository;
        this.artistRepository = artistRepository;
        this.offline = offline;
        favoriteRepository = new FavoriteRepository();
        sharingRepository = new SharingRepository();
    }

    public AlbumID3 getAlbum() {
        return album;
    }

    public void setAlbum(AlbumID3 album) {
        this.album = album;
    }

    /**
     * The album's artist, to open its page: always one answer ({@link AssetLookup}), also when the
     * server cannot answer, from the saved artist or, when none is saved, from the album's artist id
     * and name.
     */
    public LiveData<AssetLookup<ArtistID3>> getArtist() {
        return artistRepository.lookupArtist(album.getArtistId(), album.getArtist());
    }

    /**
     * The album's tracks, read when the sheet opens. Offline (no network, or the server unreachable)
     * no request is sent: the saved tracks are read and posted, an empty list when none is saved.
     */
    public MutableLiveData<List<Child>> getAlbumTracks() {
        return albumRepository.getAlbumTracks(album.getId(), offline.getAsBoolean());
    }

    public void setFavorite(Context context) {
        setFavorite(context, null);
    }

    /** Favourites are saved locally before delivery. */
    public void setFavorite(Context context, Runnable onSavedForLater) {
        setFavorite(context, FavoriteRegistry.resolve(FavoriteRegistry.Kind.ALBUM, album.getId(), album.getStarred() != null), onSavedForLater);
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

    public MutableLiveData<Share> shareAlbum(@androidx.annotation.Nullable java.util.function.Consumer<com.gesaracino.cithara.repository.ActionResult> onOutcome) {
        return sharingRepository.createShare(album.getId(), album.getName(), null, onOutcome);
    }

    private void removeFavoriteOffline(Runnable onSavedForLater) {
        AlbumID3 favoriteTarget = album;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, favoriteTarget.getId(), null, false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });
        album.setStarred(null);
    }

    private void removeFavoriteOnline(Runnable onSavedForLater) {
        AlbumID3 favoriteTarget = album;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, favoriteTarget.getId(), null, false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });

        album.setStarred(null);
    }

    private void setFavoriteOffline(Runnable onSavedForLater) {
        AlbumID3 favoriteTarget = album;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, favoriteTarget.getId(), null, true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onAlbumStarred(getApplication(), favoriteTarget.getId());
        });
        album.setStarred(new Date());
    }

    private void setFavoriteOnline(Context context, Runnable onSavedForLater) {
        AlbumID3 favoriteTarget = album;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, favoriteTarget.getId(), null, true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onAlbumStarred(context, favoriteTarget.getId());
        });

        album.setStarred(new Date());
    }

    /** The instant mix of the album, in reporting mode: {@code onOutcome} says whether it failed (see {@link AlbumRepository#getInstantMixReporting}). */
    public LiveData<List<Child>> getAlbumInstantMix(Consumer<Boolean> onOutcome) {
        return albumRepository.getInstantMixReporting(album, 30, onOutcome);
    }

    /**
     * The album's tracks for an action that must say why nothing happened: {@code onSongs} gets them
     * (the saved ones when the server cannot be reached), {@code onFailed} runs when there are none to give.
     */
    public void loadAlbumTracks(Consumer<List<Child>> onSongs, Runnable onFailed) {
        albumRepository.getAlbumTracks(album.getId(), onSongs, onFailed);
    }

    /** As {@link #loadAlbumTracks}, from the phone's copy only: no request is sent. */
    public void loadSavedAlbumTracks(Consumer<List<Child>> onSongs, Runnable onFailed) {
        albumRepository.getSavedAlbumTracks(album.getId(), onSongs, onFailed);
    }
}
