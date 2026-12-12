package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Switch;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.fragment.NavHostFragment;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.PlaylistWriteAccess;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.feedback.QueuedActionText;
import com.gesaracino.cithara.ui.dialog.PlaylistEditorDialog;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.ui.itemmenu.ServerActions;
import com.gesaracino.cithara.util.MusicUtil;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

@UnstableApi
public class PlaylistRowBottomSheetDialog extends BottomSheetDialogFragment {
    /** Set on the activity's fragment manager once a playlist is deleted from this sheet, with its id. */
    public static final String DELETED_REQUEST_KEY = "PlaylistRowBottomSheetDialog.deleted";
    public static final String KEY_PLAYLIST_ID = "playlist_id";

    private final PlaylistRepository playlistRepository = new PlaylistRepository();

    private Playlist playlist;
    private AlertDialog deleteDialog;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_playlist_row_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (playlist = args.getParcelable(Constants.PLAYLIST_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        init(view);

        return view;
    }

    private void init(View view) {
        CustomGlideRequest.Builder
                .from(view.getContext(), playlist.getCoverArtId(), CustomGlideRequest.ResourceType.Playlist)
                .build()
                .into(ItemMenu.cover(view));

        ItemMenu.bindHeader(view,
                playlist.getName(),
                view.getContext().getResources().getQuantityString(R.plurals.playlist_counted_tracks_plural, playlist.getSongCount(), playlist.getSongCount(), MusicUtil.getReadableDurationString(playlist.getDuration(), false)),
                false);

        ItemMenu.bindCopyLink(this, view.findViewById(R.id.copy_link_row), AssetLinkUtil.TYPE_PLAYLIST, playlist.getId());

        view.findViewById(R.id.play_row).setOnClickListener(v -> withSongs((activity, songs) -> {
            MediaManager.startQueue(activity.getMediaBrowserListenableFuture(), songs, 0);
            activity.setBottomSheetInPeek(true);
        }));

        view.findViewById(R.id.play_shuffle_row).setOnClickListener(v -> withSongs((activity, songs) -> {
            // The minimum star rating applies to a shuffle (Play does not). If every song is filtered
            // out nothing starts and the queue is left alone.
            List<Child> shuffled = MusicUtil.ratingFiltered(songs);
            if (shuffled.isEmpty()) return;
            Collections.shuffle(shuffled);

            MediaManager.startQueue(activity.getMediaBrowserListenableFuture(), shuffled, 0);
            activity.setBottomSheetInPeek(true);
        }));

        view.findViewById(R.id.play_next_row).setOnClickListener(v -> withSongs((activity, songs) -> {
            MediaManager.enqueue(activity.getMediaBrowserListenableFuture(), songs, true);
            activity.setBottomSheetInPeek(true);
            ActionFeedback.queued(activity, songs.size(), true);
        }));

        view.findViewById(R.id.add_to_queue_row).setOnClickListener(v -> withSongs((activity, songs) -> {
            MediaManager.enqueue(activity.getMediaBrowserListenableFuture(), songs, false);
            ActionFeedback.queued(activity, songs.size(), false);
        }));

        // Only the songs not yet on the device, and the answer says how many, or that there are none.
        view.findViewById(R.id.download_all_row).setOnClickListener(v -> withSongs((activity, songs) -> {
            if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
            DownloadUtil.downloadMissing(activity, songs, playlist.getId(), playlist.getName(), missing -> {
                if (missing > 0) {
                    ActionFeedback.downloading(activity, missing);
                } else if (missing == 0) {
                    ActionFeedback.show(activity, R.string.player_queue_all_downloaded);
                }
            });
        }));

        bindKeepSynced(view.findViewById(R.id.keep_synced_row), view.findViewById(R.id.keep_synced_switch));

        view.findViewById(R.id.edit_playlist_row).setOnClickListener(v -> openTrackEditor());

        view.findViewById(R.id.edit_playlist_details_row).setOnClickListener(v -> {
            PlaylistEditorDialog dialog = new PlaylistEditorDialog(null);
            dialog.setArguments(playlistBundle());
            dialog.show(requireActivity().getSupportFragmentManager(), null);
            dismiss();
        });

        // Edit, Edit details and Delete are not offered for a playlist the server marks read-only or that
        // belongs to another user; a note says why. Playing, downloading, pinning and Keep synced stay.
        bindWriteActions(view);

        View pin = view.findViewById(R.id.pin_row);
        View unpin = view.findViewById(R.id.unpin_row);

        playlistRepository.getPinnedPlaylists().observe(getViewLifecycleOwner(), pinned -> {
            boolean isPinned = pinned.stream().anyMatch(each -> each.getPlaylistId().equals(playlist.getId()));

            pin.setVisibility(isPinned ? View.GONE : View.VISIBLE);
            unpin.setVisibility(isPinned ? View.VISIBLE : View.GONE);
        });

        pin.setOnClickListener(v -> setPinned(true));
        unpin.setOnClickListener(v -> setPinned(false));

        view.findViewById(R.id.delete_row).setOnClickListener(v -> {
            deleteDialog = new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.playlist_editor_dialog_neutral_button)
                .setMessage(playlist.getName())
                .setPositiveButton(R.string.playlist_editor_dialog_neutral_button, (dialog, which) -> {
                    // The sheet is dismissed at the confirmation, so the request's result is
                    // reported on the activity underneath it.
                    FragmentActivity feedbackActivity = requireActivity();
                    String deletedId = playlist.getId();

                    dismiss();

                    playlistRepository.deletePlaylist(deletedId, new PlaylistRepository.PlaylistActionCallback() {
                        @Override
                        public void onSuccess() {
                            ActionFeedback.show(feedbackActivity, R.string.playlist_editor_dialog_action_delete_success);
                            closePage();
                        }

                        @Override
                        public void onQueued() {
                            // The playlist is gone from every list at once and its page closes. Online the delete
                            // goes out at once: "Playlist deleted". Offline it is kept for later. Undo takes the
                            // deletion back while it has not been sent.
                            // Online it is sent about a second later, too soon for an Undo: only the plain text.
                            com.gesaracino.cithara.core.network.ConnectionStatus status = QueuedActionText.currentStatus();
                            int text = QueuedActionText.choose(status, R.string.playlist_editor_dialog_action_delete_success,
                                    R.string.playlist_delete_pending, R.string.sign_in_needed_saved);
                            if (QueuedActionText.offersUndo(status)) {
                                ActionFeedback.showUndo(feedbackActivity, text,
                                        () -> com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.undoDelete(deletedId, undone ->
                                                ActionFeedback.show(feedbackActivity,
                                                        undone ? R.string.playlist_delete_undone : R.string.playlist_delete_undo_failed)),
                                        // A never-sent playlist stays restorable for as long as this bar is on screen,
                                        // also when the accessibility settings stretch it.
                                        new ActionFeedback.UndoBarWatcher() {
                                            @Override public void onPending() {
                                                com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.holdUndo(deletedId, null);
                                            }
                                            @Override public void onShown(long durationMillis) {
                                                com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.holdUndo(deletedId, durationMillis);
                                            }
                                            @Override public void onGone() {
                                                com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.releaseUndoHold(deletedId);
                                            }
                                        });
                            } else {
                                ActionFeedback.show(feedbackActivity, text);
                            }
                            closePage();
                        }

                        // The playlist's page, when the sheet was opened from it, closes.
                        private void closePage() {
                            if (!feedbackActivity.isDestroyed()) {
                                Bundle result = new Bundle();
                                result.putString(KEY_PLAYLIST_ID, deletedId);
                                feedbackActivity.getSupportFragmentManager().setFragmentResult(DELETED_REQUEST_KEY, result);
                            }
                        }

                        @Override
                        public void onFailure() {
                            ActionFeedback.show(feedbackActivity, R.string.playlist_editor_dialog_action_delete_failure);
                        }
                    });
                })
                .setNegativeButton(R.string.playlist_editor_dialog_negative_button, null)
                .show();
        });
    }

    /** The rows that change the playlist are shown for one the signed-in user may change, the note for any other. */
    private void bindWriteActions(View view) {
        boolean writable = PlaylistWriteAccess.canChange(playlist);
        int writeRows = writable ? View.VISIBLE : View.GONE;
        view.findViewById(R.id.edit_playlist_row).setVisibility(writeRows);
        view.findViewById(R.id.edit_playlist_details_row).setVisibility(writeRows);
        view.findViewById(R.id.delete_row).setVisibility(writeRows);
        view.findViewById(R.id.playlist_read_only_note).setVisibility(writable ? View.GONE : View.VISIBLE);
    }

    /**
     * Keep synced: the switch shows whether the playlist is kept, and a tap on the row turns it on or off.
     * Turning it on downloads the songs not yet on the device at once, as the playlist's page does; after
     * that the page and each app start fetch the new ones.
     */
    private void bindKeepSynced(View row, MaterialSwitch keepSyncedSwitch) {
        playlistRepository.isKeptSynced(playlist.getId()).observe(getViewLifecycleOwner(),
                kept -> keepSyncedSwitch.setChecked(Boolean.TRUE.equals(kept)));

        // The row is what is tapped, so it is what a screen reader announces as a switch, with its state.
        ViewCompat.setAccessibilityDelegate(row, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(keepSyncedSwitch.isChecked());
            }
        });

        row.setOnClickListener(v -> {
            boolean turnOn = !keepSyncedSwitch.isChecked();
            playlistRepository.insertIfAbsent(playlist);
            if (!playlistRepository.setKeptSynced(playlist.getId(), turnOn)) {
                dismiss();
                return;
            }
            keepSyncedSwitch.setChecked(turnOn);
            if (!turnOn) {
                dismiss();
                return;
            }
            withSongs((activity, songs) -> {
                if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
                DownloadUtil.downloadMissing(activity, songs, playlist.getId(), playlist.getName(),
                        missing -> {
                            if (missing != DownloadUtil.LOCKED) ActionFeedback.downloading(activity, missing);
                        });
            });
        });
    }

    /**
     * Opens the track editor. Online it opens at once. Offline it opens only when the phone holds
     * the playlist's tracks (a saved copy or a pending change); a playlist never opened online has
     * nothing to edit, so the sheet says so, stays open and nothing navigates.
     */
    private void openTrackEditor() {
        if (!OfflineNotice.isOffline()) {
            NavHostFragment.findNavController(this).navigate(R.id.playlistEditorFragment, playlistBundle());
            dismiss();
            return;
        }
        playlistRepository.hasSavedOrPendingTracks(playlist.getId(), hasTracks -> {
            if (!isAdded() || getView() == null) return;
            int blocked = LegacyActionMessages.editorBlockedTextFor(OfflineNotice.isOffline(), hasTracks);
            if (blocked != 0) {
                ActionFeedback.showInSheet(requireView(), blocked);
                return;
            }
            NavHostFragment.findNavController(this).navigate(R.id.playlistEditorFragment, playlistBundle());
            dismiss();
        });
    }

    private Bundle playlistBundle() {
        Bundle bundle = new Bundle();
        bundle.putParcelable(Constants.PLAYLIST_OBJECT, playlist);
        return bundle;
    }

    // The sheet is dismissed at the tap and the songs arrive afterward, so the observer lives on the
    // destination fragment's view and navigating away drops the action. Browser and context come from the activity.
    private void withSongs(BiConsumer<MainActivity, List<Child>> action) {
        MainActivity activity = (MainActivity) getActivity();
        if (activity == null) return;

        // A dialog destination never takes the primary navigation fragment role, so the parent
        // manager's primary navigation fragment is the current destination fragment underneath this sheet.
        Fragment listScreen = getParentFragmentManager().getPrimaryNavigationFragment();
        if (listScreen == null || listScreen.getView() == null) return;

        dismiss();

        // The sheet is gone, so what cannot be done is said on the activity: the offline sentence, or
        // that the songs could not be loaded. The saved songs stand in when the server cannot answer.
        String playlistId = playlist.getId();
        AtomicReference<List<Child>> saved = new AtomicReference<>();
        ServerActions.Source source = onOutcome -> playlistRepository.getPlaylistSongsOrSaved(playlistId, null, saved::set, onOutcome);
        ServerActions.withSongs(activity, null, (onSongs, onFailed) ->
                ServerActions.loader(source).load(onSongs, () -> {
                    List<Child> savedSongs = saved.get();
                    if (savedSongs != null && !savedSongs.isEmpty()) onSongs.accept(savedSongs);
                    else onFailed.run();
                }), (onSongs, onFailed) -> playlistRepository.getSavedPlaylistSongs(playlistId, onSongs, onFailed), songs -> {
            // Navigated away meanwhile: the action is dropped, as when the list screen's view is gone.
            if (listScreen.getView() != null) action.accept(activity, songs);
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (deleteDialog != null && deleteDialog.isShowing()) deleteDialog.dismiss();
        deleteDialog = null;
    }

    private void setPinned(boolean isNowPinned) {
        playlistRepository.insertIfAbsent(playlist);

        if (isNowPinned) {
            playlistRepository.pin(playlist.getId());
        } else {
            playlistRepository.unpin(playlist.getId());
        }

        dismiss();
    }
}
