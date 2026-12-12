package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.FavoriteRepository;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StarredSync;
import com.gesaracino.cithara.util.FavoriteRegistry;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

public class ArtistBottomSheetViewModel extends AndroidViewModel {
    private final ArtistRepository artistRepository;
    private final FavoriteRepository favoriteRepository;

    private ArtistID3 artist;

    public ArtistBottomSheetViewModel(@NonNull Application application) {
        super(application);

        artistRepository = new ArtistRepository();
        favoriteRepository = new FavoriteRepository();
    }

    public ArtistID3 getArtist() {
        return artist;
    }

    public void setArtist(ArtistID3 artist) {
        this.artist = artist;
    }

    public void setFavorite(Context context) {
        setFavorite(context, null);
    }

    /** Favourites are saved locally before delivery. */
    public void setFavorite(Context context, Runnable onSavedForLater) {
        setFavorite(context, FavoriteRegistry.resolve(FavoriteRegistry.Kind.ARTIST, artist.getId(), artist.getStarred() != null), onSavedForLater);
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
                setFavoriteOffline(context, onSavedForLater);
            } else {
                setFavoriteOnline(context, onSavedForLater);
            }
        }
    }

    private void removeFavoriteOffline(Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });
        artist.setStarred(null);
    }

    private void removeFavoriteOnline(Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), false, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());

        });

        artist.setStarred(null);
    }

    private void setFavoriteOffline(Context context, Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onArtistStarred(context, favoriteTarget.getId());
        });
        artist.setStarred(new Date());
    }

    private void setFavoriteOnline(Context context, Runnable onSavedForLater) {
        ArtistID3 favoriteTarget = artist;
        Date previousStarred = favoriteTarget.getStarred();
        favoriteRepository.enqueueWithStatus(null, null, favoriteTarget.getId(), true, result -> {
            if (!result.getCurrent()) return;
            if (!result.getSaved()) { favoriteTarget.setStarred(previousStarred); }
            com.gesaracino.cithara.ui.feedback.OfflineNotice.reportLikeResult(onSavedForLater, result.getSaved());
            if (result.getSaved()) com.gesaracino.cithara.util.StarredAutoDownload.onArtistStarred(context, favoriteTarget.getId());
        });

        artist.setStarred(new Date());
    }

    /** The instant mix of the artist, in reporting mode: {@code onOutcome} says whether it failed. */
    public LiveData<List<Child>> getArtistInstantMix(Consumer<Boolean> onOutcome) {
        return artistRepository.getInstantMixReporting(artist, 30, onOutcome);
    }

    /** A random sample of the artist's songs, in reporting mode: {@code onOutcome} says whether there was nothing to play because the songs could not be had. */
    public LiveData<List<Child>> getArtistRandomSongs(int count, Consumer<Boolean> onOutcome) {
        return artistRepository.getRandomSong(artist, count, onOutcome);
    }

    /** Every song of the artist for an action that must say why nothing happened: {@code onSongs}, or {@code onFailed} when there are none to give. */
    public void loadArtistAllTracks(Consumer<List<Child>> onSongs, Runnable onFailed) {
        artistRepository.getArtistAllSongsReporting(artist.getId(), onSongs, onFailed);
    }

    /** As {@link #loadArtistAllTracks}, from the phone's copy only: no request is sent. */
    public void loadSavedArtistAllTracks(Consumer<List<Child>> onSongs, Runnable onFailed) {
        artistRepository.getSavedArtistSongs(artist.getId(), null, 0, onSongs, onFailed);
    }

    /** As the random sample of {@link #getArtistRandomSongs}, from the phone's copy only: no request is sent. */
    public void loadSavedArtistRandomSongs(int count, Consumer<List<Child>> onSongs, Runnable onFailed) {
        artistRepository.getSavedArtistSongs(artist.getId(), artist.getName(), count, onSongs, onFailed);
    }
}
