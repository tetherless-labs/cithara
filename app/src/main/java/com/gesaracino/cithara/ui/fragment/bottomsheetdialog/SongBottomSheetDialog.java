package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ToggleButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.fragment.NavHostFragment;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.feedback.PlaylistEditText;
import com.gesaracino.cithara.ui.dialog.PlaylistChooserDialog;
import com.gesaracino.cithara.ui.dialog.RatingDialog;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.ui.itemmenu.ItemActions;
import com.gesaracino.cithara.util.AssetLinkOutcome;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.HomeViewModel;
import com.gesaracino.cithara.viewmodel.PlaylistPageViewModel;
import com.gesaracino.cithara.viewmodel.SongBottomSheetViewModel;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.common.util.concurrent.ListenableFuture;

import com.gesaracino.cithara.util.FavoriteRegistry;

import java.util.ArrayList;
import java.util.Collections;

@UnstableApi
public class SongBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private HomeViewModel homeViewModel;
    private SongBottomSheetViewModel songBottomSheetViewModel;
    private Child song;

    private View downloadButton;
    private View removeButton;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private static final String TAG = "SongBottomSheetDialog";

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_song_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (song = args.getParcelable(Constants.TRACK_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        songBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(SongBottomSheetViewModel.class);
        songBottomSheetViewModel.setSong(song);

        init(view);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (song != null) {
            MappingUtil.observeExternalAudioRefresh(getViewLifecycleOwner(), this::updateDownloadButtons);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (song != null) {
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

    private void init(View view) {
        CustomGlideRequest.Builder
                .from(requireContext(), songBottomSheetViewModel.getSong().getCoverArtId(), CustomGlideRequest.ResourceType.Song)
                .build()
                .into(ItemMenu.cover(view));

        ItemMenu.bindHeader(view,
                songBottomSheetViewModel.getSong().getTitle(),
                ItemMenu.join(songBottomSheetViewModel.getSong().getArtist(), songBottomSheetViewModel.getSong().getAlbum()),
                true);

        ItemMenu.bindCopyLink(this, view.findViewById(R.id.copy_link_text_view), AssetLinkUtil.TYPE_SONG, song.getId());

        ToggleButton favoriteToggle = view.findViewById(R.id.button_favorite);
        favoriteToggle.setChecked(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, songBottomSheetViewModel.getSong().getId(), songBottomSheetViewModel.getSong().getStarred() != null));
        com.gesaracino.cithara.library.favorites.SavedFavorite.observe(FavoriteRegistry.Kind.SONG, song.getId())
                .observe(getViewLifecycleOwner(), saved -> favoriteToggle.setChecked(
                        com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(FavoriteRegistry.Kind.SONG, song.getId(), saved, song.getStarred() != null)));
        favoriteToggle.setOnClickListener(v -> {
            songBottomSheetViewModel.setFavorite(requireContext(), !favoriteToggle.isChecked(), OfflineNotice.likeTapped(favoriteToggle, favoriteToggle.isChecked()));
        });
        favoriteToggle.setOnLongClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, song);

            RatingDialog dialog = new RatingDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
            return true;
        });

        View playRadio = view.findViewById(R.id.play_radio_text_view);
        playRadio.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) getActivity();
            if (activity == null) return;

            ListenableFuture<MediaBrowser> activityBrowserFuture = activity.getMediaBrowserListenableFuture();
            if (activityBrowserFuture == null) {
                Log.e(TAG, "MediaBrowser Future is null in MainActivity");
                return;
            }

            // The sheet stays open until the mix starts: the messages show inside it.
            ItemActions.instantMix(activity, view, onOutcome -> songBottomSheetViewModel.getInstantMix(song, onOutcome), true, () -> {
                if (isAdded()) {
                    dismissBottomSheet();
                }
            });
        });

        View playNext = view.findViewById(R.id.play_next_text_view);
        playNext.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, song, true);
            activity.setBottomSheetInPeek(true);
            dismissBottomSheet();
            ActionFeedback.queued(activity, 1, true);
        });

        View addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        addToQueue.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, song, false);
            activity.setBottomSheetInPeek(true);
            dismissBottomSheet();
            ActionFeedback.queued(activity, 1, false);
        });

        View rate = view.findViewById(R.id.rate_text_view);
        rate.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, song);

            RatingDialog dialog = new RatingDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
        });

        Bundle args = getArguments();
        String playlistId = args != null ? args.getString(Constants.PLAYLIST_ID) : null;
        String playlistName = args != null ? args.getString(Constants.PLAYLIST_NAME) : null;
        int itemPosition = args != null ? args.getInt(Constants.ITEM_POSITION, -1) : -1;

        downloadButton = view.findViewById(R.id.download_text_view);
        downloadButton.setOnClickListener(v -> {
            if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) {
                dismissBottomSheet();
                return;
            }
            DownloadUtil.download(requireContext(), Collections.singletonList(song), playlistId, playlistName);
            MainActivity activity = (MainActivity) requireActivity();
            dismissBottomSheet();
            ActionFeedback.downloading(activity, 1);
        });

        removeButton = view.findViewById(R.id.remove_text_view);
        removeButton.setOnClickListener(v -> {
            DownloadUtil.removeDownloads(requireContext(), Collections.singletonList(song));
            dismissBottomSheet();
        });

        updateDownloadButtons();

        View removeFromPlaylist = view.findViewById(R.id.remove_from_playlist_text_view);
        if (playlistId != null && itemPosition != -1) {
            removeFromPlaylist.setVisibility(View.VISIBLE);
            removeFromPlaylist.setOnClickListener(v -> {
                // Locals, so the callbacks below hold the song and the activity and not this
                // dismissed sheet until the answers come.
                Child song = this.song;
                MainActivity activity = (MainActivity) requireActivity();
                // Dismissed now, not on the response, so a rotation while the request is out
                // cannot bring the sheet back holding an index the server has already moved
                // past. Every callback below shows on the activity, whose binding is nulled
                // once it is destroyed. The page's view model owns the remove and the undo,
                // because the page's list has to drop the row at once and one write runs at a
                // time.
                dismissBottomSheet();
                PlaylistPageViewModel pageViewModel = new ViewModelProvider(activity).get(PlaylistPageViewModel.class);
                pageViewModel.removeSong(playlistId, itemPosition, new PlaylistRepository.AddToPlaylistCallback() {
                    @Override
                    public void onSuccess() { }

                    @Override
                    public void onQueued() {
                        if (activity.bind == null) return;
                        PlaylistEditText.after(R.string.playlist_chooser_dialog_toast_remove_success, R.string.playlist_tracks_pending,
                                playlistId, "remove", Collections.singletonList(itemPosition), false, text -> {
                                    if (activity.bind == null) return;
                                    ActionFeedback.undo(activity.bind.playerBottomSheet, text, a -> {
                                        pageViewModel.restoreSong(playlistId, song, itemPosition, new PlaylistRepository.PlaylistActionCallback() {
                                            @Override
                                            public void onSuccess() {
                                            }

                                            @Override
                                            public void onQueued() {
                                                PlaylistEditText.after(R.string.playlist_editor_dialog_action_save_success, R.string.playlist_tracks_pending,
                                                        playlistId, "undo", Collections.emptyList(), false,
                                                        saved -> ActionFeedback.show(activity, saved));
                                            }

                                            @Override
                                            public void onFailure() {
                                                if (activity.bind == null) return;
                                                ActionFeedback.show(activity, R.string.song_bottom_sheet_undo_failure);
                                            }
                                        });
                                    })
                                            .setAnchorView(activity.getSnackbarAnchor())
                                            .show();
                        });
                    }

                    @Override
                    public void onFailure() {
                        if (activity.bind == null) return;
                        ActionFeedback.show(activity, R.string.playlist_chooser_dialog_toast_remove_failure);
                    }

                    @Override
                    public void onListNotConfirmed() {
                        // Nothing was sent: the page shows the saved songs and the server's list is unknown.
                        if (activity.bind == null) return;
                        ActionFeedback.show(activity, R.string.playlist_page_not_updated);
                    }

                    @Override
                    public void onAllSkipped() {
                    }
                });
            });
        }

        View addToPlaylist = view.findViewById(R.id.add_to_playlist_text_view);
        addToPlaylist.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(Collections.singletonList(song)));

            PlaylistChooserDialog dialog = new PlaylistChooserDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
        });

        View goToAlbum = view.findViewById(R.id.go_to_album_text_view);
        goToAlbum.setOnClickListener(v -> songBottomSheetViewModel.getAlbum().observe(getViewLifecycleOwner(), lookup -> {
            // The album page shows its own state, so it opens with the id even when the server could
            // not be asked and no album is saved; only an album the server says is gone is refused.
            AlbumID3 album = AssetLinkOutcome.albumToOpen(lookup, song.getAlbumId(), song.getAlbum());
            if (album != null) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.ALBUM_OBJECT, album.strippedForNav());
                NavHostFragment.findNavController(this).navigate(R.id.albumPageFragment, bundle);
            } else {
                ActionFeedback.show(getActivity(), AssetLinkOutcome.message(AssetLinkUtil.TYPE_ALBUM, lookup.status));
            }

            dismissBottomSheet();
        }));

        goToAlbum.setVisibility(songBottomSheetViewModel.getSong().getAlbumId() != null ? View.VISIBLE : View.GONE);

        View goToArtist = view.findViewById(R.id.go_to_artist_text_view);
        goToArtist.setOnClickListener(v -> songBottomSheetViewModel.getArtist().observe(getViewLifecycleOwner(), lookup -> {
            ArtistID3 artist = AssetLinkOutcome.navigates(lookup.status) ? lookup.value : null;
            if (artist != null) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.ARTIST_OBJECT, artist);
                NavHostFragment.findNavController(this).navigate(R.id.artistPageFragment, bundle);
            } else {
                // Gone on the server, or no way to open the page at all (the saved artist and the song's name were tried).
                ActionFeedback.show(getActivity(), AssetLinkOutcome.artistFailureMessage(lookup.status, R.string.song_bottom_sheet_error_retrieving_artist));
            }

            dismissBottomSheet();
        }));

        goToArtist.setVisibility(songBottomSheetViewModel.getSong().getArtistId() != null ? View.VISIBLE : View.GONE);

        View share = view.findViewById(R.id.share_text_view);
        share.setOnClickListener(v -> {
        java.util.concurrent.atomic.AtomicReference<com.gesaracino.cithara.repository.ActionResult> outcome = new java.util.concurrent.atomic.AtomicReference<>();
        songBottomSheetViewModel.shareTrack(outcome::set).observe(getViewLifecycleOwner(), sharedTrack -> {
            if (sharedTrack != null) {
                ClipboardManager clipboardManager = (ClipboardManager) requireActivity().getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData clipData = ClipData.newPlainText(getString(R.string.app_name), sharedTrack.getUrl());
                clipboardManager.setPrimaryClip(clipData);
                refreshShares();
                dismissBottomSheet();
            } else {
                ActionFeedback.show(getActivity(), LegacyActionMessages.shareText(outcome.get()));
                dismissBottomSheet();
            }
        });
        });

        share.setVisibility(Preferences.isSharingEnabled() ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onClick(View v) {
        dismissBottomSheet();
    }

    private void dismissBottomSheet() {
        dismiss();
    }

    private void updateDownloadButtons() {
        if (downloadButton == null || removeButton == null || song == null) {
            return;
        }

        if (Preferences.getDownloadDirectoryUri() == null) {
            boolean downloaded = DownloadUtil.getDownloadTracker(requireContext()).isDownloaded(song.getId());
            downloadButton.setVisibility(downloaded ? View.GONE : View.VISIBLE);
            removeButton.setVisibility(downloaded ? View.VISIBLE : View.GONE);
        } else {
            boolean hasLocal = ExternalAudioReader.getUri(song) != null;
            downloadButton.setVisibility(hasLocal ? View.GONE : View.VISIBLE);
            removeButton.setVisibility(hasLocal ? View.VISIBLE : View.GONE);
        }
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void refreshShares() {
        homeViewModel.refreshSharesAfterWrite(requireActivity());
    }

}
