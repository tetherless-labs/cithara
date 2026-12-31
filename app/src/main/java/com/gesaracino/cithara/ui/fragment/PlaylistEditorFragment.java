package com.gesaracino.cithara.ui.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.FragmentPlaylistEditorBinding;
import com.gesaracino.cithara.repository.PlaylistWriteAccess;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.adapter.PlaylistDialogSongHorizontalAdapter;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.viewmodel.PlaylistEditorViewModel;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;

/**
 * Reorders and removes the tracks of one playlist, then sends the whole list on Save through
 * PlaylistEditorViewModel.updatePlaylist, a rename followed by a full replace, since Subsonic has
 * no reorder call. Leaving the screen discards every change, after asking when there are any.
 * <p>
 * The view model belongs to this fragment, not the activity, so the edited list survives rotation
 * and is dropped with the screen or on process death. The adapter and the view model share one
 * list, so a remove or a move edits it in place and nothing is posted back through LiveData.
 */
@UnstableApi
public class PlaylistEditorFragment extends Fragment implements PlaylistDialogSongHorizontalAdapter.Listener {
    private FragmentPlaylistEditorBinding bind;
    private PlaylistEditorViewModel playlistEditorViewModel;
    private PlaylistDialogSongHorizontalAdapter adapter;
    private ItemTouchHelper itemTouchHelper;
    private Snackbar undoSnackbar;
    private OnBackPressedCallback discardGuard;
    private androidx.appcompat.app.AlertDialog discardDialog;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        bind = FragmentPlaylistEditorBinding.inflate(inflater, container, false);
        playlistEditorViewModel = new ViewModelProvider(this).get(PlaylistEditorViewModel.class);

        Bundle args = getArguments();
        Playlist playlist = args != null ? args.getParcelable(Constants.PLAYLIST_OBJECT) : null;
        if (playlist == null) {
            NavHostFragment.findNavController(this).navigateUp();
            return bind.getRoot();
        }
        // The menus do not offer this editor for a read-only playlist or another user's: if it is
        // reached anyway, nothing can be saved here, so it closes and says why.
        if (!PlaylistWriteAccess.canChange(playlist)) {
            NavHostFragment.findNavController(this).navigateUp();
            ActionFeedback.show(requireActivity(), R.string.playlist_read_only);
            return bind.getRoot();
        }

        // Only on the first creation. A rotation recreates the view and keeps the edited list.
        if (playlistEditorViewModel.getPlaylistToEdit() == null) {
            playlistEditorViewModel.setSongsToAdd(null);
            playlistEditorViewModel.setPlaylistToEdit(playlist);
        }

        initToolbar();
        initDiscardGuard();
        initSongsView();
        observeSaveResult();

        return bind.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        // The snackbar is shown on the activity's view, not on this screen's own, and its action
        // reaches the adapter that is nulled just below.
        if (undoSnackbar != null) undoSnackbar.dismiss();
        undoSnackbar = null;
        if (discardDialog != null && discardDialog.isShowing()) discardDialog.dismiss();
        discardDialog = null;
        discardGuard = null;
        bind = null;
        adapter = null;
        itemTouchHelper = null;
    }

    private void initToolbar() {
        bind.toolbar.setNavigationOnClickListener(v -> leave());
        bind.toolbar.getMenu().findItem(R.id.action_save_playlist).setEnabled(!playlistEditorViewModel.isSavePending());
        bind.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_save_playlist) {
                item.setEnabled(false);
                if (undoSnackbar != null) undoSnackbar.dismiss();
                playlistEditorViewModel.saveTracks();
                syncDiscardGuard();
                return true;
            }
            return false;
        });
    }

    // The back gesture and the toolbar's close icon share one rule: with edits that were not
    // saved, and no save in flight, they ask first. The callback is on only then, so with nothing
    // to lose the system back, and its predictive animation, behave as they always did.
    private void initDiscardGuard() {
        discardGuard = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                // This callback is the newest on the dispatcher, so it is asked before the
                // ones that close the expanded player and the Up next and Lyrics sheets over
                // it. While the player covers the editor the press is theirs: step aside for
                // this one dispatch and let it reach them.
                MainActivity main = (MainActivity) requireActivity();
                if (main.isBottomSheetExpanded()) {
                    setEnabled(false);
                    try {
                        main.getOnBackPressedDispatcher().onBackPressed();
                    } finally {
                        syncDiscardGuard();
                    }
                    return;
                }
                confirmDiscard();
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), discardGuard);
    }

    private boolean shouldAskBeforeLeaving() {
        return playlistEditorViewModel.hasUnsavedChanges() && !playlistEditorViewModel.isSavePending();
    }

    private void syncDiscardGuard() {
        if (discardGuard != null) discardGuard.setEnabled(shouldAskBeforeLeaving());
    }

    private void leave() {
        if (shouldAskBeforeLeaving()) {
            confirmDiscard();
        } else {
            NavHostFragment.findNavController(this).navigateUp();
        }
    }

    private void confirmDiscard() {
        if (discardDialog != null && discardDialog.isShowing()) return;

        discardDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.playlist_editor_discard_title)
                .setMessage(R.string.playlist_editor_discard_message)
                .setNegativeButton(R.string.playlist_editor_discard_keep, null)
                .setPositiveButton(R.string.playlist_editor_discard_confirm, (dialog, which) -> {
                    if (bind != null) NavHostFragment.findNavController(this).navigateUp();
                })
                .show();
    }

    /**
     * Observed with the view lifecycle, so a result that lands while the app is in the background
     * is delivered when the screen is back on top. Navigating up from a callback in that window is
     * dropped by the navigation library, which refuses to pop once the fragment manager has saved
     * its state.
     */
    private void observeSaveResult() {
        playlistEditorViewModel.getSaveResult().observe(getViewLifecycleOwner(), message -> {
            if (message == null) return;
            playlistEditorViewModel.clearSaveResult();
            ActionFeedback.show(getActivity(), message);
            playlistEditorViewModel.clearSavePending();
            bind.toolbar.getMenu().findItem(R.id.action_save_playlist).setEnabled(true);
            syncDiscardGuard();
            if (message == R.string.playlist_editor_dialog_action_save_success || message == R.string.playlist_tracks_pending
                    || message == R.string.sign_in_needed_saved || message == R.string.playlist_saved_may_ask) {
                NavHostFragment.findNavController(this).navigateUp();
            }
        });
    }

    private void initSongsView() {
        bind.playlistSongRecyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
        bind.playlistSongRecyclerView.setHasFixedSize(true);

        adapter = new PlaylistDialogSongHorizontalAdapter(this);
        bind.playlistSongRecyclerView.setAdapter(adapter);

        playlistEditorViewModel.getPlaylistSongLiveList().observe(getViewLifecycleOwner(), songs -> {
            if (songs != null) {
                adapter.setItems(songs);
                syncDiscardGuard();
            } else {
                // With the allowCache false the view model passes, the repository publishes null
                // when the fetch fails or the playlist is gone, so there is nothing to edit and a
                // blank list would read as an empty playlist.
                ActionFeedback.show(getActivity(), R.string.playlist_editor_load_failure);
                NavHostFragment.findNavController(this).navigateUp();
            }
        });

        itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder, @NonNull RecyclerView.ViewHolder target) {
                if (playlistEditorViewModel.isSavePending()) return false;

                int from = viewHolder.getBindingAdapterPosition();
                int to = target.getBindingAdapterPosition();
                // The drop target can be more than one row away, and notifyItemMoved means the
                // rows in between shift by one, so the list has to move, not swap.
                List<Child> items = adapter.getItems();
                items.add(to, items.remove(from));
                adapter.notifyItemMoved(from, to);
                syncDiscardGuard();
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) { }
        });
        itemTouchHelper.attachToRecyclerView(bind.playlistSongRecyclerView);
    }

    @Override
    public void onRemove(int position) {
        if (playlistEditorViewModel.isSavePending()) return;

        Child removed = playlistEditorViewModel.removeFromPlaylistSongLiveList(position);
        adapter.notifyItemRemoved(position);
        syncDiscardGuard();

        MainActivity activity = (MainActivity) requireActivity();
        if (activity.bind == null) return;

        boolean[] undone = {false};
        undoSnackbar = ActionFeedback.undo(activity.bind.playerBottomSheet, R.string.playlist_editor_removed_track, v -> {
                    if (adapter == null || undone[0] || playlistEditorViewModel.isSavePending()) return;
                    undone[0] = true;

                    int at = playlistEditorViewModel.restoreToPlaylistSongLiveList(position, removed);
                    if (at >= 0) adapter.notifyItemInserted(at);
                    syncDiscardGuard();
                })
                .setAnchorView(activity.getSnackbarAnchor());
        undoSnackbar.show();
    }

    @Override
    public void onStartDrag(@NonNull RecyclerView.ViewHolder viewHolder) {
        if (playlistEditorViewModel.isSavePending()) return;

        itemTouchHelper.startDrag(viewHolder);
    }
}
