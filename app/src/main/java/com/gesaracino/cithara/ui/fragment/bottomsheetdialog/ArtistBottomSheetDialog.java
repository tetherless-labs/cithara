package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ToggleButton;

import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.dialog.PlaylistChooserDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.itemmenu.ItemActions;
import com.gesaracino.cithara.ui.itemmenu.ServerActions;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.ArtistDownload;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.viewmodel.ArtistBottomSheetViewModel;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.common.util.concurrent.ListenableFuture;


@UnstableApi
public class ArtistBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private static final String TAG = "AlbumBottomSheetDialog";

    private ArtistBottomSheetViewModel artistBottomSheetViewModel;
    private ArtistID3 artist;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    // Guard to prevent concurrent taps that register multiple observers on the cached LiveData
    private boolean isLoadingTracks = false;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_artist_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (artist = args.getParcelable(Constants.ARTIST_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }
        artist = artist.strippedForNav();

        artistBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(ArtistBottomSheetViewModel.class);
        artistBottomSheetViewModel.setArtist(artist);

        init(view);

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (artist != null) {
            initializeMediaBrowser();
        }
    }

    @Override
    public void onStop() {
        if (mediaBrowserListenableFuture != null) {
            releaseMediaBrowser();
        }
        super.onStop();
    }

    // TODO Use the viewmodel as a conduit and avoid direct calls
    private void init(View view) {
        CustomGlideRequest.Builder
                .from(requireContext(), artistBottomSheetViewModel.getArtist().getCoverArtId(), CustomGlideRequest.ResourceType.Artist)
                .build()
                .into(ItemMenu.cover(view));

        int albumCount = artistBottomSheetViewModel.getArtist().getAlbumCount();
        ItemMenu.bindHeader(view,
                artistBottomSheetViewModel.getArtist().getName(),
                albumCount > 0 ? getResources().getQuantityString(R.plurals.item_menu_album_count, albumCount, albumCount) : null,
                true);

        ItemMenu.bindCopyLink(this, view.findViewById(R.id.copy_link_text_view), AssetLinkUtil.TYPE_ARTIST, artist.getId());

        ToggleButton favoriteToggle = view.findViewById(R.id.button_favorite);
        favoriteToggle.setChecked(FavoriteRegistry.resolve(FavoriteRegistry.Kind.ARTIST, artistBottomSheetViewModel.getArtist().getId(), artistBottomSheetViewModel.getArtist().getStarred() != null));
        com.gesaracino.cithara.library.favorites.SavedFavorite.observe(FavoriteRegistry.Kind.ARTIST, artistBottomSheetViewModel.getArtist().getId())
                .observe(getViewLifecycleOwner(), saved -> favoriteToggle.setChecked(
                        com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(FavoriteRegistry.Kind.ARTIST, artistBottomSheetViewModel.getArtist().getId(), saved, artistBottomSheetViewModel.getArtist().getStarred() != null)));
        favoriteToggle.setOnClickListener(v -> {
            artistBottomSheetViewModel.setFavorite(requireContext(), !favoriteToggle.isChecked(), OfflineNotice.likeTapped(favoriteToggle, favoriteToggle.isChecked()));
        });

        View playRadio = view.findViewById(R.id.play_radio_text_view);
        playRadio.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) getActivity();
            if (activity == null) return;

            // The sheet stays open until the mix starts: the messages show inside it.
            ItemActions.instantMix(activity, view, artistBottomSheetViewModel::getArtistInstantMix, true, () -> {
                if (isAdded()) {
                    dismissBottomSheet();
                }
            });
        });

        // Every action of this sheet that loads songs behaves alike: the sheet stays open until the
        // songs are known, closes when the action starts, and says why inside itself when it cannot.
        View playRandom = view.findViewById(R.id.play_random_text_view);
        playRandom.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) getActivity();
            if (activity == null) return;

            ServerActions.withSongs(activity, view, ServerActions.loader(onOutcome -> artistBottomSheetViewModel.getArtistRandomSongs(50, onOutcome)),
                    (onSongs, onFailed) -> artistBottomSheetViewModel.loadSavedArtistRandomSongs(50, onSongs, onFailed), loaded -> {
                if (!isAdded()) return;
                List<Child> songs = new ArrayList<>(loaded);
                MusicUtil.ratingFilter(songs);
                if (!songs.isEmpty()) {
                    MediaManager.startQueue(mediaBrowserListenableFuture, songs, 0);
                    activity.setBottomSheetInPeek(true);
                }
                dismissBottomSheet();
            });
        });

        View playNext = view.findViewById(R.id.play_next_text_view);
        View addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        View addToPlaylist = view.findViewById(R.id.add_to_playlist_text_view);

        // The three buttons that load every song of the artist wait for the same answer.
        View[] loadingButtons = {playNext, addToQueue, addToPlaylist};

        playNext.setOnClickListener(v -> withArtistTracks(loadingButtons, songs -> {
            List<Child> filtered = new ArrayList<>(songs);
            MusicUtil.ratingFilter(filtered);
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, filtered, true);
            activity.setBottomSheetInPeek(true);
            dismissBottomSheet();
            ActionFeedback.queued(activity, filtered.size(), true);
        }));

        addToQueue.setOnClickListener(v -> withArtistTracks(loadingButtons, songs -> {
            List<Child> filtered = new ArrayList<>(songs);
            MusicUtil.ratingFilter(filtered);
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, filtered, false);
            activity.setBottomSheetInPeek(true);
            dismissBottomSheet();
            ActionFeedback.queued(activity, filtered.size(), false);
        }));

        addToPlaylist.setOnClickListener(v -> withArtistTracks(loadingButtons, songs -> {
            Bundle bundle = new Bundle();
            bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(songs));

            PlaylistChooserDialog dialog = new PlaylistChooserDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
        }));

        View downloadAll = view.findViewById(R.id.download_all_text_view);
        downloadAll.setOnClickListener(v -> {
            // Locked after the Play trial: the unlock dialog, and no "Loading tracks" or "already downloaded".
            if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
            ArtistDownload.start(requireActivity(), artist.getId());
            dismissBottomSheet();
        });
    }

    /**
     * Loads every song of the artist for one of the three buttons: they are disabled and "Loading
     * tracks" shows inside the sheet, which stays open. With songs the action runs (and closes the
     * sheet); with none to give (offline and nothing saved, or a failure) the message shows inside
     * the sheet and the buttons come back. A sheet that is gone by the answer drops the action.
     */
    private void withArtistTracks(View[] buttons, Consumer<List<Child>> action) {
        View sheet = getView();
        MainActivity activity = (MainActivity) getActivity();
        if (isLoadingTracks || sheet == null || activity == null) return;
        isLoadingTracks = true;
        for (View button : buttons) button.setEnabled(false);
        Runnable restore = () -> {
            isLoadingTracks = false;
            for (View button : buttons) button.setEnabled(true);
        };

        ActionFeedback.showInSheet(sheet, R.string.artist_bottom_sheet_loading_tracks);

        ServerActions.withSongs(activity, sheet, (onSongs, onFailed) ->
                artistBottomSheetViewModel.loadArtistAllTracks(songs -> {
                    restore.run();
                    onSongs.accept(songs);
                }, () -> {
                    restore.run();
                    onFailed.run();
                }), (onSongs, onFailed) ->
                artistBottomSheetViewModel.loadSavedArtistAllTracks(songs -> {
                    restore.run();
                    onSongs.accept(songs);
                }, () -> {
                    restore.run();
                    onFailed.run();
                }), songs -> {
            if (isAdded()) action.accept(songs);
        });
    }

    @Override
    public void onClick(View v) {
        dismissBottomSheet();
    }

    private void dismissBottomSheet() {
        dismiss();
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

}
