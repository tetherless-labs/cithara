package com.gesaracino.cithara.ui.dialog;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.DialogPlaylistEditorBinding;
import com.gesaracino.cithara.interfaces.PlaylistCallback;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.PlaylistWriteAccess;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.PlaylistEditText;
import com.gesaracino.cithara.ui.feedback.QueuedActionText;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.PlaylistChooserViewModel;
import com.gesaracino.cithara.viewmodel.PlaylistEditorViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Collections;
import java.util.Objects;

public class PlaylistEditorDialog extends DialogFragment {
    public static final String REQUEST_KEY = "PlaylistEditorDialog";
    public static final String KEY_PLAYLIST_ID = "playlist_id";
    public static final String KEY_PLAYLIST_NAME = "playlist_name";

    private DialogPlaylistEditorBinding bind;
    private PlaylistEditorViewModel playlistEditorViewModel;

    private PlaylistCallback playlistCallback;

    private String playlistName;
    private boolean isRestored = false;
    private boolean choiceInFlight = false;

    public PlaylistEditorDialog() {
        this.playlistCallback = null;
    }

    public PlaylistEditorDialog(PlaylistCallback playlistCallback) {
        this.playlistCallback = playlistCallback;
    }

    public void setPlaylistCallback(PlaylistCallback playlistCallback) {
        this.playlistCallback = playlistCallback;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        isRestored = savedInstanceState != null;
        bind = DialogPlaylistEditorBinding.inflate(getLayoutInflater());

        playlistEditorViewModel = new ViewModelProvider(requireActivity()).get(PlaylistEditorViewModel.class);

        // A playlist handed in is renamed; songs handed in start a new playlist.
        Bundle args = getArguments();
        boolean renaming = args != null && args.getParcelable(Constants.PLAYLIST_OBJECT) != null;

        return new MaterialAlertDialogBuilder(getActivity())
                .setView(bind.getRoot())
                .setTitle(renaming ? R.string.playlist_details_dialog_title : R.string.playlist_new_dialog_title)
                .setPositiveButton(R.string.playlist_editor_dialog_positive_button, (dialog, id) -> { })
                .setNegativeButton(R.string.playlist_editor_dialog_negative_button, (dialog, id) -> dialog.cancel())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();

        setParameterInfo();
        setButtonAction();
        bind.playlistNameTextView.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (bind != null) bind.playlistNameConflictCard.setVisibility(View.GONE);
            }
            public void afterTextChanged(android.text.Editable s) { }
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void setParameterInfo() {
        Bundle args = getArguments();
        if (args == null) return;

        if (args.getParcelableArrayList(Constants.TRACKS_OBJECT) != null) {
            playlistEditorViewModel.setSongsToAdd(args.getParcelableArrayList(Constants.TRACKS_OBJECT));
            playlistEditorViewModel.setPlaylistToEdit(null);
        } else if (args.getParcelable(Constants.PLAYLIST_OBJECT) != null) {
            playlistEditorViewModel.setSongsToAdd(null);
            playlistEditorViewModel.setPlaylistToEdit(args.getParcelable(Constants.PLAYLIST_OBJECT));

            if (!isRestored && playlistEditorViewModel.getPlaylistToEdit() != null) {
                bind.playlistNameTextView.setText(playlistEditorViewModel.getPlaylistToEdit().getName());
            }
        }
    }

    private void setButtonAction() {
        androidx.appcompat.app.AlertDialog alertDialog = (androidx.appcompat.app.AlertDialog) Objects.requireNonNull(getDialog());

        alertDialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (choiceInFlight) return;
            // The menus do not offer the editor for a read-only playlist or another user's; if it is
            // reached anyway (a stale sheet, a link) nothing is sent and the dialog says why.
            if (isReadOnlyPlaylist()) {
                showFailure(R.string.playlist_read_only);
                return;
            }
            if (validateInput()) {
                // The dialog closes when the server answers, so a new playlist is announced on the
                // activity underneath it, with the name as it was typed now.
                boolean creating = playlistEditorViewModel.getSongsToAdd() != null;
                Activity feedbackActivity = requireActivity();
                String typedName = playlistName;
                PlaylistRepository.PlaylistActionCallback callback = new PlaylistRepository.PlaylistActionCallback() {
                    @Override
                    public void onSuccess() {
                        if (isAdded() && getContext() != null) {
                            requireActivity().runOnUiThread(() -> {
                                if (creating) {
                                    ActionFeedback.show(feedbackActivity, getString(R.string.action_feedback_playlist_created, typedName));
                                } else {
                                    ActionFeedback.show(feedbackActivity, R.string.playlist_editor_dialog_action_save_success);
                                }
                                if (playlistCallback != null && playlistEditorViewModel.getPlaylistToEdit() != null) {
                                    playlistCallback.onRenamed(playlistName);
                                } else if (playlistEditorViewModel.getPlaylistToEdit() != null) {
                                    Bundle args = getArguments();
                                    Playlist edited = args != null ? args.getParcelable(Constants.PLAYLIST_OBJECT) : null;
                                    Bundle result = new Bundle();
                                    result.putString(KEY_PLAYLIST_ID, edited != null ? edited.getId() : null);
                                    result.putString(KEY_PLAYLIST_NAME, playlistName);
                                    getParentFragmentManager().setFragmentResult(REQUEST_KEY, result);
                                }
                                dialogDismiss();
                            });
                        }
                    }

                    @Override
                    public void onQueued() {
                        if (isAdded() && getContext() != null) {
                            // Online the change goes out at once: the success text, or for a rename that will probably
                            // wait for the user's choice, that. Offline: kept on this phone.
                            if (creating) {
                                int text = QueuedActionText.now(R.string.action_feedback_playlist_created, R.string.playlist_create_pending);
                                if (text == R.string.action_feedback_playlist_created) {
                                    ActionFeedback.show(feedbackActivity, getString(text, typedName));
                                } else {
                                    ActionFeedback.show(feedbackActivity, text);
                                }
                            } else {
                                Playlist renamed = playlistEditorViewModel.getPlaylistToEdit();
                                PlaylistEditText.after(R.string.playlist_editor_dialog_action_save_success, R.string.playlist_metadata_pending,
                                        renamed != null ? renamed.getId() : null, "append", Collections.emptyList(), false,
                                        text -> ActionFeedback.show(feedbackActivity, text));
                            }
                            if (playlistCallback != null) playlistCallback.onRenamed(typedName);
                            else {
                                Bundle args = getArguments();
                                Playlist edited = args != null ? args.getParcelable(Constants.PLAYLIST_OBJECT) : null;
                                Bundle result = new Bundle();
                                result.putString(KEY_PLAYLIST_ID, edited != null ? edited.getId() : null);
                                result.putString(KEY_PLAYLIST_NAME, typedName);
                                getParentFragmentManager().setFragmentResult(REQUEST_KEY, result);
                            }
                            dialogDismiss();
                        }
                    }

                    @Override
                    public void onFailure() {
                        if (isAdded() && getContext() != null) {
                            requireActivity().runOnUiThread(() -> showFailure(R.string.playlist_editor_dialog_action_save_failure));
                        }
                    }
                };

                if (playlistEditorViewModel.getSongsToAdd() != null) {
                    createOrAskFirst(callback, feedbackActivity, v);
                } else if (playlistEditorViewModel.getPlaylistToEdit() != null) {
                    playlistEditorViewModel.renamePlaylist(playlistName, callback);
                }
            }
        });

        bind.playlistShareButton.setOnClickListener(view -> {
            java.util.concurrent.atomic.AtomicReference<com.gesaracino.cithara.repository.ActionResult> outcome = new java.util.concurrent.atomic.AtomicReference<>();
            playlistEditorViewModel.sharePlaylist(outcome::set).observe(requireActivity(), sharedPlaylist -> {
                if (sharedPlaylist == null) {
                    // The dialog stays open over the screen: its own failure toast, not a snackbar behind it.
                    showFailure(com.gesaracino.cithara.ui.feedback.LegacyActionMessages.shareText(outcome.get()));
                    return;
                }
                ClipboardManager clipboardManager = (ClipboardManager) requireActivity().getSystemService(Context.CLIPBOARD_SERVICE);
                copyShareUrl(clipboardManager, getString(R.string.app_name), sharedPlaylist);
            });
        });

        bind.playlistShareButton.setVisibility(Preferences.isSharingEnabled() ? View.VISIBLE : View.GONE);
    }

    /**
     * PLAYLIST-005 (F-18): the one place a playlist is created (the chooser's "New playlist", the
     * song, album, artist and player menus, "Save queue as a playlist" all end here). On a server
     * that reuses and refills the playlist a create with an existing name names, a name that is one
     * of the user's own public playlists is asked about first; anywhere else, or with no such
     * playlist, the playlist is created at once, as before. The button is off while the check runs.
     */
    private void createOrAskFirst(PlaylistRepository.PlaylistActionCallback callback, Activity feedbackActivity, View button) {
        String name = playlistName;
        if (com.gesaracino.cithara.core.network.NetworkGraph.getOfflineMode().current()) {
            playlistEditorViewModel.createPlaylist(name, callback);
            return;
        }
        String serverId = com.gesaracino.cithara.library.server.ActiveServer.current();
        com.gesaracino.cithara.library.sync.ServerChangeCounter changes = com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter();
        long count = changes.current(serverId == null ? "" : serverId);
        button.setEnabled(false);
        playlistEditorViewModel.findPlaylistTheServerWouldReuse(name, existing -> {
            if (!isAdded() || getContext() == null) return;
            requireActivity().runOnUiThread(() -> {
                runForRequest(changes, serverId, count, com.gesaracino.cithara.library.server.ActiveServer::current, () -> {
                    if (!isAdded() || getContext() == null || bind == null) return;
                    button.setEnabled(true);
                    if (!name.equals(Objects.requireNonNull(bind.playlistNameTextView.getText()).toString().trim())) return;
                    if (existing == null) {
                        playlistEditorViewModel.createPlaylist(name, callback);
                    } else {
                        askWhatToDoWithTheSameName(existing, name, feedbackActivity, changes, serverId, count);
                    }
                });
            });
        });
    }

    @androidx.annotation.VisibleForTesting
    static void runForRequest(com.gesaracino.cithara.library.sync.ServerChangeCounter changes, String serverId, long count,
                              java.util.function.Supplier<String> active, Runnable action) {
        changes.deliverIfCurrent(serverId == null ? "" : serverId, count, () -> {
            if (java.util.Objects.equals(serverId, active.get())) action.run();
        });
    }

    /** The question: add the songs to the existing playlist, replace its songs (what the server would do), or cancel. */
    @OptIn(markerClass = UnstableApi.class)
    private void askWhatToDoWithTheSameName(Playlist existing, String name, Activity feedbackActivity,
                                            com.gesaracino.cithara.library.sync.ServerChangeCounter changes,
                                            String serverId, long count) {
        bind.playlistNameConflictCard.bind(getString(R.string.playlist_name_exists_title),
                getString(R.string.playlist_name_exists_message, existing.getName()),
                new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_name_exists_add), () -> runForRequest(changes, serverId, count, com.gesaracino.cithara.library.server.ActiveServer::current, () -> {
                    if (bind == null || !isAdded() || !name.equals(Objects.requireNonNull(bind.playlistNameTextView.getText()).toString().trim())) return;
                    if (choiceInFlight) return;
                    choiceInFlight = true;
                    getDialogButton().setEnabled(false);
                    bind.playlistNameConflictCard.setVisibility(View.GONE);
                    // The editor closes when the answer is in, so the answer is shown on the activity underneath it.
                    playlistEditorViewModel.addSongsToExisting(existing, new PlaylistRepository.AddToPlaylistCallback() {
                        private final PlaylistRepository.AddToPlaylistCallback feedback =
                                PlaylistChooserViewModel.feedback(feedbackActivity, existing.getId(), existing.getName());

                        @Override
                        public void onSuccess() {
                            feedback.onSuccess();
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onQueued() {
                            feedback.onQueued();
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onQueuedUnchecked() {
                            feedback.onQueuedUnchecked();
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onPartlySkipped(int added, int asked) {
                            feedback.onPartlySkipped(added, asked);
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onFailure() {
                            feedback.onFailure();
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onAllSkipped() {
                            feedback.onAllSkipped();
                            closeAfterTheAnswer();
                        }
                    });
                })),
                new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_name_exists_replace), () -> runForRequest(changes, serverId, count, com.gesaracino.cithara.library.server.ActiveServer::current, () -> {
                    if (bind == null || !isAdded() || !name.equals(Objects.requireNonNull(bind.playlistNameTextView.getText()).toString().trim())) return;
                    if (choiceInFlight) return;
                    choiceInFlight = true;
                    bind.playlistNameConflictCard.setVisibility(View.GONE);
                    // What the server does with the create: the existing playlist now holds the new songs.
                    getDialogButton().setEnabled(false);
                    playlistEditorViewModel.replaceExisting(existing, new PlaylistRepository.PlaylistActionCallback() {
                        @Override
                        public void onSuccess() {
                            ActionFeedback.show(feedbackActivity, R.string.playlist_editor_dialog_action_save_success);
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onQueued() {
                            PlaylistEditText.after(R.string.playlist_editor_dialog_action_save_success, R.string.playlist_tracks_pending,
                                    existing.getId(), "replace", Collections.emptyList(), false,
                                    text -> ActionFeedback.show(feedbackActivity, text));
                            closeAfterTheAnswer();
                        }

                        @Override
                        public void onFailure() {
                            if (isAdded() && getContext() != null) {
                                requireActivity().runOnUiThread(() -> {
                                    choiceInFlight = false;
                                    getDialogButton().setEnabled(true);
                                    showFailure(R.string.playlist_editor_dialog_action_save_failure);
                                });
                            }
                        }
                    });
                })),
                new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(getString(R.string.playlist_name_exists_cancel), () -> {
                    if (bind != null) bind.playlistNameConflictCard.setVisibility(View.GONE);
                }));
    }

    private void closeAfterTheAnswer() {
        if (isAdded() && getContext() != null) requireActivity().runOnUiThread(this::dialogDismiss);
    }

    private View getDialogButton() {
        return ((androidx.appcompat.app.AlertDialog) Objects.requireNonNull(getDialog()))
                .getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE);
    }

    /** Puts the link of the share on the clipboard; a failed share (null) or one without a link copies nothing. */
    static void copyShareUrl(ClipboardManager clipboardManager, String label, Share sharedPlaylist) {
        if (sharedPlaylist == null || TextUtils.isEmpty(sharedPlaylist.getUrl())) return;

        ClipData clipData = ClipData.newPlainText(label, sharedPlaylist.getUrl());
        clipboardManager.setPrimaryClip(clipData);
    }

    /** True when this dialog edits an existing playlist the signed-in user may not change. A new playlist is never read-only. */
    private boolean isReadOnlyPlaylist() {
        if (playlistEditorViewModel.getSongsToAdd() != null) return false;
        Playlist editing = playlistEditorViewModel.getPlaylistToEdit();
        return editing != null && !PlaylistWriteAccess.canChange(editing);
    }

    // The dialog stays open on a failure and would cover a snackbar: a toast, the only one of this dialog.
    private void showFailure(@StringRes int text) {
        if (getContext() == null) return;
        // The offline sentence is long enough to need the longer time.
        int duration = text == R.string.share_offline ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT;
        Toast.makeText(getContext(), text, duration).show();
    }

    private boolean validateInput() {
        playlistName = Objects.requireNonNull(bind.playlistNameTextView.getText()).toString().trim();

        if (TextUtils.isEmpty(playlistName)) {
            bind.playlistNameTextView.setError(getString(R.string.error_required));
            return false;
        }

        return true;
    }

    private void dialogDismiss() {
        Dialog dialog = getDialog();
        if (dialog != null) {
            dialog.dismiss();
        }
    }
}
