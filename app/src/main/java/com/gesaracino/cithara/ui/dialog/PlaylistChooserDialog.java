package com.gesaracino.cithara.ui.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.DialogPlaylistChooserBinding;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.repository.PlaylistWriteAccess;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.adapter.PlaylistDialogHorizontalAdapter;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.viewmodel.PlaylistChooserViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class PlaylistChooserDialog extends DialogFragment implements ClickCallback {
    private DialogPlaylistChooserBinding bind;
    private PlaylistChooserViewModel playlistChooserViewModel;
    private PlaylistDialogHorizontalAdapter playlistDialogHorizontalAdapter;

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        DialogPlaylistChooserBinding.inflate(getLayoutInflater());
        bind = DialogPlaylistChooserBinding.inflate(getLayoutInflater());

        playlistChooserViewModel = new ViewModelProvider(requireActivity()).get(PlaylistChooserViewModel.class);

        playlistChooserViewModel.forgetVisibility();

        bind.playlistDialogChooserVisibilitySwitch.setOnCheckedChangeListener(
                (buttonView,
                 isChecked) -> playlistChooserViewModel.setIsPlaylistPublic(isChecked)
        );
        bind.playlistChooserDialogCreateButton.setOnClickListener(v -> launchPlaylistEditor());
        bind.playlistChooserDialogCancelButton.setOnClickListener(v -> dismiss());

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext())
                .setView(bind.getRoot())
                .setTitle(R.string.playlist_chooser_dialog_title);
        return builder.create();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    @Override
    public void onStart() {
        super.onStart();

        initPlaylistView();
        setSongInfo();
    }

    private void setSongInfo() {
        playlistChooserViewModel.setSongsToAdd(requireArguments().getParcelableArrayList(Constants.TRACKS_OBJECT));
    }

    // The chooser stays open over the screen and would cover a snackbar: a toast, the only one of this dialog.
    private void say(@StringRes int text) {
        Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show();
    }

    private void launchPlaylistEditor() {
        Bundle bundle = new Bundle();
        bundle.putParcelableArrayList(
                Constants.TRACKS_OBJECT,
                playlistChooserViewModel.getSongsToAdd()
        );

        PlaylistEditorDialog editorDialog = new PlaylistEditorDialog(null);
        editorDialog.setArguments(bundle);
        editorDialog.show(
                requireActivity().getSupportFragmentManager(),
                null);

        dismiss();
    }

    private void initPlaylistView() {
        bind.playlistDialogRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.playlistDialogRecyclerView.setHasFixedSize(true);

        playlistDialogHorizontalAdapter = new PlaylistDialogHorizontalAdapter(this);
        bind.playlistDialogRecyclerView.setAdapter(playlistDialogHorizontalAdapter);

        playlistChooserViewModel.getPlaylistList().observe(this, playlists -> {
            if (playlists != null) {
                if (!playlists.isEmpty()) {
                    if (bind != null) bind.noPlaylistsCreatedTextView.setVisibility(View.GONE);
                    if (bind != null) bind.playlistDialogRecyclerView.setVisibility(View.VISIBLE);
                    playlistDialogHorizontalAdapter.setItems(playlists);
                } else {
                    if (bind != null) bind.noPlaylistsCreatedTextView.setVisibility(View.VISIBLE);
                    if (bind != null) bind.playlistDialogRecyclerView.setVisibility(View.GONE);
                }
            }
        });
    }

    @Override
    public void onPlaylistClick(Bundle bundle) {
        // Offline the add is saved in the outbox like the other playlist changes.
        if (playlistChooserViewModel.getSongsToAdd() != null && !playlistChooserViewModel.getSongsToAdd().isEmpty()) {
            Playlist playlist = bundle.getParcelable(Constants.PLAYLIST_OBJECT);
            // The list leaves such playlists out; this is for one that reaches here anyway.
            if (!PlaylistWriteAccess.canChange(playlist)) {
                say(R.string.playlist_read_only);
                return;
            }
            playlistChooserViewModel.addSongsToPlaylist(this, getDialog(), requireActivity(), playlist.getId(), playlist.getName());
        } else {
            say(R.string.playlist_chooser_dialog_toast_add_failure);
        }
    }
}
