package com.gesaracino.cithara.util;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;

import com.gesaracino.cithara.BuildConfig;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.repository.AssetLookup;
import com.gesaracino.cithara.repository.ArtistRepository;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.SongRepository;
import com.gesaracino.cithara.subsonic.models.Genre;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.fragment.bottomsheetdialog.SongBottomSheetDialog;
import com.gesaracino.cithara.viewmodel.SongBottomSheetViewModel;

import java.util.function.Consumer;

@OptIn(markerClass = UnstableApi.class)
public final class AssetLinkNavigator {
    private final MainActivity activity;
    private final SongRepository songRepository = new SongRepository();
    private final AlbumRepository albumRepository = new AlbumRepository();
    private final ArtistRepository artistRepository = new ArtistRepository();
    private final PlaylistRepository playlistRepository = new PlaylistRepository();

    /** Counts the links opened, so a slow answer to an older one is dropped. Main thread only. */
    private int generation;

    public AssetLinkNavigator(@NonNull MainActivity activity) {
        this.activity = activity;
    }

    public void open(@Nullable AssetLinkUtil.AssetLink assetLink) {
        if (assetLink == null) {
            return;
        }
        generation++;
        switch (assetLink.type) {
            case AssetLinkUtil.TYPE_SONG:
                openSong(assetLink.id);
                break;
            case AssetLinkUtil.TYPE_ALBUM:
                openAlbum(assetLink.id);
                break;
            case AssetLinkUtil.TYPE_ARTIST:
                openArtist(assetLink.id, assetLink.name);
                break;
            case AssetLinkUtil.TYPE_PLAYLIST:
                openPlaylist(assetLink.id);
                break;
            case AssetLinkUtil.TYPE_GENRE:
                openGenre(assetLink.id);
                break;
            case AssetLinkUtil.TYPE_YEAR:
                openYear(assetLink.id);
                break;
            default:
                ActionFeedback.show(activity, R.string.asset_link_error_unsupported);
                break;
        }
    }

    private void openSong(@NonNull String id) {
        // The song that is playing opens the player: its menu is one tap away from there, and no
        // request is needed (it also works offline). Any other song opens its menu and never
        // starts playback, which would replace the queue.
        if (AssetLinkOutcome.isCurrentSong(id, activity.getCurrentMediaId())) {
            activity.expandNowPlaying();
            return;
        }
        lookup(AssetLinkUtil.TYPE_SONG, songRepository.lookupSong(id), child -> {
            if (AssetLinkOutcome.isCurrentSong(id, activity.getCurrentMediaId())) {
                activity.expandNowPlaying();
                return;
            }
            SongBottomSheetViewModel viewModel = new ViewModelProvider(activity).get(SongBottomSheetViewModel.class);
            viewModel.setSong(child);
            SongBottomSheetDialog dialog = new SongBottomSheetDialog();
            Bundle args = new Bundle();
            args.putParcelable(Constants.TRACK_OBJECT, child);
            dialog.setArguments(args);
            dialog.show(activity.getSupportFragmentManager(), null);
        });
    }

    private void openAlbum(@NonNull String id) {
        lookup(AssetLinkUtil.TYPE_ALBUM, albumRepository.lookupAlbum(id), album -> {
            Bundle args = new Bundle();
            args.putParcelable(Constants.ALBUM_OBJECT, album.strippedForNav());
            navigateSafely(R.id.albumPageFragment, args);
        });
    }

    /**
     * The artist page needs only an id and a name, so this opens it when the server cannot answer:
     * with the saved artist, or with {@code name} (the player's line knows it) when none is saved.
     * See {@link ArtistRepository#lookupArtist(String, String)}.
     */
    private void openArtist(@NonNull String id, @Nullable String name) {
        lookup(AssetLinkUtil.TYPE_ARTIST, artistRepository.lookupArtist(id, name), artist -> {
            Bundle args = new Bundle();
            args.putParcelable(Constants.ARTIST_OBJECT, artist.strippedForNav());
            navigateSafely(R.id.artistPageFragment, args);
        });
    }

    private void openPlaylist(@NonNull String id) {
        lookup(AssetLinkUtil.TYPE_PLAYLIST, playlistRepository.lookupPlaylist(id), playlist -> {
            Bundle args = new Bundle();
            args.putParcelable(Constants.PLAYLIST_OBJECT, playlist);
            navigateSafely(R.id.playlistPageFragment, args);
        });
    }

    /**
     * Waits (while the activity is started) for the one outcome of {@code liveData}, then either
     * hands the item to {@code onFound} or says why the link did not open, on the snackbar. The
     * answer is dropped when another link was opened or the user went to another screen meanwhile.
     */
    private <T> void lookup(@NonNull String type, @NonNull MutableLiveData<AssetLookup<T>> liveData, @NonNull Consumer<T> onFound) {
        final int requestGeneration = generation;
        final int destinationAtRequest = settledDestinationId();
        Observer<AssetLookup<T>> observer = new Observer<AssetLookup<T>>() {
            @Override
            public void onChanged(AssetLookup<T> lookup) {
                if (lookup == null) return;
                liveData.removeObserver(this);
                if (!AssetLinkOutcome.shouldDeliver(requestGeneration, generation, destinationAtRequest, settledDestinationId())) {
                    return;
                }
                if (AssetLinkOutcome.navigates(lookup.status) && lookup.value != null) {
                    onFound.accept(lookup.value);
                    return;
                }
                int message = AssetLinkOutcome.message(type, lookup.status);
                ActionFeedback.show(activity, activity.getString(message != 0 ? message : R.string.asset_link_error_unreachable));
            }
        };
        liveData.observe(activity, observer);
    }

    /** The id of the screen the user is on, or 0 while the app is still starting (landing, login, no controller). */
    private int settledDestinationId() {
        NavController navController = activity.navController;
        if (navController == null || navController.getCurrentDestination() == null) return 0;
        int id = navController.getCurrentDestination().getId();
        return id == R.id.landingFragment || id == R.id.loginFragment ? 0 : id;
    }

    private void openGenre(@NonNull String genreName) {
        String trimmed = genreName.trim();
        if (trimmed.isEmpty()) {
            ActionFeedback.show(activity, R.string.asset_link_error_unsupported);
            return;
        }

        Genre genre = new Genre();
        genre.setGenre(trimmed);
        genre.setSongCount(0);
        genre.setAlbumCount(0);
        Bundle args = new Bundle();
        args.putParcelable(Constants.GENRE_OBJECT, genre);
        args.putString(Constants.MEDIA_BY_GENRE, Constants.MEDIA_BY_GENRE);
        navigateSafely(R.id.songListPageFragment, args);
    }

    private void openYear(@NonNull String yearValue) {
        try {
            int year = Integer.parseInt(yearValue.trim());
            Bundle args = new Bundle();
            args.putInt("year_object", year);
            args.putString(Constants.MEDIA_BY_YEAR, Constants.MEDIA_BY_YEAR);
            navigateSafely(R.id.songListPageFragment, args);
        } catch (NumberFormatException ex) {
            ActionFeedback.show(activity, R.string.asset_link_error_unsupported);
        }
    }

    private void navigateSafely(int destinationId, @Nullable Bundle args) {
        activity.runOnUiThread(() -> {
            NavController navController = activity.navController;
            if (navController == null) {
                return;
            }
            if (navController.getCurrentDestination() != null
                    && navController.getCurrentDestination().getId() == destinationId) {
                navController.navigate(destinationId, args, new NavOptions.Builder().setLaunchSingleTop(true).build());
            } else {
                navController.navigate(destinationId, args);
            }
        });
    }
}
