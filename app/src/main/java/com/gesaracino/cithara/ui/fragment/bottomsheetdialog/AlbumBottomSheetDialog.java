package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ComponentName;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ToggleButton;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.LiveData;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;
import androidx.navigation.fragment.NavHostFragment;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.dialog.RatingDialog;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.itemmenu.DownloadAllNotice;
import com.gesaracino.cithara.ui.itemmenu.ItemActions;
import com.gesaracino.cithara.ui.itemmenu.ServerActions;
import com.gesaracino.cithara.ui.offline.ServerWaitText;
import com.gesaracino.cithara.util.Delayer;
import com.gesaracino.cithara.util.DownloadAllStart;
import com.gesaracino.cithara.util.AssetLinkOutcome;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.AlbumBottomSheetViewModel;
import com.gesaracino.cithara.viewmodel.HomeViewModel;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

@UnstableApi
public class AlbumBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private HomeViewModel homeViewModel;
    private AlbumBottomSheetViewModel albumBottomSheetViewModel;
    private AlbumID3 album;

    private View removeAllTextView;
    private View downloadAllView;
    private List<Child> currentAlbumTracks = Collections.emptyList();
    private LiveData<List<Child>> playlistAlbumTracks;
    /** The Download tap that is waiting for the sheet's own request, or null. */
    private DownloadAllStart pendingDownload;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Delayer MAIN_DELAYER = (millis, task) -> MAIN.postDelayed(task, millis);

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private static final String TAG = "AlbumBottomSheetDialog";

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_album_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (album = args.getParcelable(Constants.ALBUM_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        albumBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(AlbumBottomSheetViewModel.class);
        albumBottomSheetViewModel.setAlbum(album);

        init(view);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (album != null) {
            MappingUtil.observeExternalAudioRefresh(getViewLifecycleOwner(), this::updateRemoveAllVisibility);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        if (album != null) {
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
                .from(requireContext(), albumBottomSheetViewModel.getAlbum().getCoverArtId(), CustomGlideRequest.ResourceType.Album)
                .build()
                .into(ItemMenu.cover(view));

        int year = albumBottomSheetViewModel.getAlbum().getYear();
        ItemMenu.bindHeader(view,
                albumBottomSheetViewModel.getAlbum().getName(),
                ItemMenu.join(albumBottomSheetViewModel.getAlbum().getArtist(), year > 0 ? String.valueOf(year) : null),
                true);

        ItemMenu.bindCopyLink(this, view.findViewById(R.id.copy_link_text_view), AssetLinkUtil.TYPE_ALBUM, album.getId());

        ToggleButton favoriteToggle = view.findViewById(R.id.button_favorite);
        favoriteToggle.setChecked(FavoriteRegistry.resolve(FavoriteRegistry.Kind.ALBUM, albumBottomSheetViewModel.getAlbum().getId(), albumBottomSheetViewModel.getAlbum().getStarred() != null));
        com.gesaracino.cithara.library.favorites.SavedFavorite.observe(FavoriteRegistry.Kind.ALBUM, albumBottomSheetViewModel.getAlbum().getId())
                .observe(getViewLifecycleOwner(), saved -> favoriteToggle.setChecked(
                        com.gesaracino.cithara.library.favorites.SavedFavorite.resolve(FavoriteRegistry.Kind.ALBUM, albumBottomSheetViewModel.getAlbum().getId(), saved, albumBottomSheetViewModel.getAlbum().getStarred() != null)));
        favoriteToggle.setOnClickListener(v -> {
            albumBottomSheetViewModel.setFavorite(requireContext(), !favoriteToggle.isChecked(), OfflineNotice.likeTapped(favoriteToggle, favoriteToggle.isChecked()));
        });

        View playRadio = view.findViewById(R.id.play_radio_text_view);
        playRadio.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) getActivity();
            if (activity == null) return;

            // The sheet stays open until the mix starts: the messages show inside it.
            ItemActions.instantMix(activity, view, albumBottomSheetViewModel::getAlbumInstantMix, true, () -> {
                if (isAdded()) {
                    dismissBottomSheet();
                }
            });
        });


        // Play random, Play next and Add to queue: the sheet stays open until the tracks are known, then
        // closes; when there are none the message shows inside it.
        View playRandom = view.findViewById(R.id.play_random_text_view);
        playRandom.setOnClickListener(v -> withTracks(songs -> {
            // The minimum star rating applies to a shuffle (Play does not). If every song is filtered
            // out nothing starts and the queue is left alone.
            List<Child> shuffled = MusicUtil.ratingFiltered(songs);
            if (shuffled.isEmpty()) return;
            Collections.shuffle(shuffled);

            MediaManager.startQueue(mediaBrowserListenableFuture, shuffled, 0);
            ((MainActivity) requireActivity()).setBottomSheetInPeek(true);

            dismissBottomSheet();
        }));

        View playNext = view.findViewById(R.id.play_next_text_view);
        playNext.setOnClickListener(v -> withTracks(songs -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, songs, true);
            activity.setBottomSheetInPeek(true);

            dismissBottomSheet();
            ActionFeedback.queued(activity, songs.size(), true);
        }));

        View addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        addToQueue.setOnClickListener(v -> withTracks(songs -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, songs, false);
            activity.setBottomSheetInPeek(true);

            dismissBottomSheet();
            ActionFeedback.queued(activity, songs.size(), false);
        }));

        LiveData<List<Child>> albumTracks = albumBottomSheetViewModel.getAlbumTracks();
        playlistAlbumTracks = albumTracks;
        downloadAllView = view.findViewById(R.id.download_all_text_view);
        // Set at once, never only when the tracks arrive: a server that drops packets would leave a dead tap
        // (R2-3, P3-D-07).
        downloadAllView.setOnClickListener(v -> downloadAll(view, albumTracks.getValue()));

        View addToPlaylist = view.findViewById(R.id.add_to_playlist_text_view);
        addToPlaylist.setOnClickListener(v -> {
            addToPlaylist.setEnabled(false);
            if (playlistAlbumTracks == null) {
                playlistAlbumTracks = albumBottomSheetViewModel.getAlbumTracks();
            }
            if (playlistAlbumTracks.getValue() == null) {
                ActionFeedback.showInSheet(view, R.string.artist_bottom_sheet_loading_tracks);
            }
            AlbumPlaylistAction.run(playlistAlbumTracks, getViewLifecycleOwner(), songs -> {
                if (songs.isEmpty()) {
                    addToPlaylist.setEnabled(true);
                    playlistAlbumTracks = null;
                    ActionFeedback.showInSheet(view, R.string.album_tracks_load_failed);
                } else {
                    ItemActions.addToPlaylist(requireActivity(), songs);
                    dismissBottomSheet();
                }
            });
        });

        removeAllTextView = view.findViewById(R.id.remove_all_text_view);
        albumTracks.observe(getViewLifecycleOwner(), songs -> {
            currentAlbumTracks = songs != null ? songs : Collections.emptyList();
            // The sheet's one request answered while a Download tap was waiting for it.
            if (pendingDownload != null) pendingDownload.answered(songs);

            removeAllTextView.setOnClickListener(v -> {
                ItemActions.removeDownloads(requireActivity(), currentAlbumTracks);
                dismissBottomSheet();
            });
            updateRemoveAllVisibility();
        });

        View rate = view.findViewById(R.id.rate_text_view);
        rate.setOnClickListener(v -> {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.ALBUM_OBJECT, album);

            RatingDialog dialog = new RatingDialog();
            dialog.setArguments(bundle);
            dialog.show(requireActivity().getSupportFragmentManager(), null);

            dismissBottomSheet();
        });

        View goToArtist = view.findViewById(R.id.go_to_artist_text_view);
        goToArtist.setOnClickListener(v -> albumBottomSheetViewModel.getArtist().observe(getViewLifecycleOwner(), lookup -> {
            ArtistID3 artist = AssetLinkOutcome.navigates(lookup.status) ? lookup.value : null;
            if (artist != null) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.ARTIST_OBJECT, artist);
                NavHostFragment.findNavController(this).navigate(R.id.artistPageFragment, bundle);
            } else {
                // Gone on the server, or no way to open the page at all (the saved artist and the album's name were tried).
                ActionFeedback.show(getActivity(), AssetLinkOutcome.artistFailureMessage(lookup.status, R.string.album_error_retrieving_artist));
            }

            dismissBottomSheet();
        }));

        View share = view.findViewById(R.id.share_text_view);
        share.setOnClickListener(v -> ItemActions.shareAlbum(requireActivity(), getViewLifecycleOwner(),
                albumBottomSheetViewModel, homeViewModel, this::dismissBottomSheet));

        share.setVisibility(Preferences.isSharingEnabled() ? View.VISIBLE : View.GONE);
    }

    /**
     * "Download": queues the album's tracks. With them known it queues them at once. While they have not
     * arrived the sheet says "Loading tracks…" and asks again with a short limit, so a server that drops
     * packets is given up on after a moment: the saved tracks are queued, or the sheet says the server
     * could not be reached. Offline it reads the phone's copy and sends no request.
     */
    private void downloadAll(View sheet, @Nullable List<Child> known) {
        if (known != null) {
            if (known.isEmpty()) {
                // Nothing to queue: the sheet stays open and says why, never a tap that does nothing (R2-3).
                // Offline the saved tracks were read without a request; none saved says so.
                ActionFeedback.showInSheet(sheet, DownloadAllNotice.noSongs(false, OfflineNotice.isOffline()));
                return;
            }
            ItemActions.download(requireActivity(), known);
            dismissBottomSheet();
            return;
        }
        if (pendingDownload != null) return; // a tap is already waiting for the sheet's request
        boolean offline = OfflineNotice.isOffline();
        // No request of its own: the sheet's one request (getAlbumTracks above) delivers through the observer.
        DownloadAllStart start = new DownloadAllStart(
                MAIN_DELAYER,
                () -> ActionFeedback.showInSheet(sheet, DownloadAllNotice.noSongs(true, false)),
                (onTracks, onNone) -> albumBottomSheetViewModel.loadSavedAlbumTracks(onTracks, onNone),
                songs -> {
                    pendingDownload = null;
                    if (!isAdded()) return;
                    ItemActions.download(requireActivity(), songs);
                    dismissBottomSheet();
                },
                () -> ServerWaitText.load(sheet.getContext(), text -> {
                    if (isAdded()) ActionFeedback.showInSheet(sheet, text);
                }),
                noSongsOffline -> {
                    pendingDownload = null;
                    if (isAdded()) {
                        ActionFeedback.showInSheet(sheet, DownloadAllNotice.noSongs(false, noSongsOffline));
                    }
                });
        pendingDownload = start;
        start.start(offline);
    }

    /**
     * Loads the album's tracks and hands them to {@code action}; with none to give (offline and not
     * saved, or a failure) the message shows inside the sheet, which stays open. The action closes
     * the sheet itself. A sheet that is gone by the answer drops the action, as it always did.
     */
    private void withTracks(Consumer<List<Child>> action) {
        View sheet = getView();
        MainActivity activity = (MainActivity) getActivity();
        if (sheet == null || activity == null) return;

        ServerActions.withSongs(activity, sheet, albumBottomSheetViewModel::loadAlbumTracks,
                albumBottomSheetViewModel::loadSavedAlbumTracks, songs -> {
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

    private void updateRemoveAllVisibility() {
        if (removeAllTextView == null) {
            return;
        }

        // The download tile and the remove tile are two faces of one slot: Remove download shows
        // when the album has downloads, and Download goes away once every track is there.
        ItemActions.DownloadState state = ItemActions.downloadState(requireActivity(), currentAlbumTracks);

        removeAllTextView.setVisibility(state.anyDownloaded ? View.VISIBLE : View.GONE);
        if (downloadAllView != null) {
            downloadAllView.setVisibility(state.allDownloaded ? View.GONE : View.VISIBLE);
        }
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void refreshShares() {
        homeViewModel.refreshShares(requireActivity());
    }

}
