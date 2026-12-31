package com.gesaracino.cithara.viewmodel;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.PlaylistWriteAccess;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.PlaylistEditText;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Preferences;
import com.google.common.collect.Lists;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.IntConsumer;

public class PlaylistChooserViewModel extends AndroidViewModel {
    private final PlaylistRepository playlistRepository;
    // Null until the user touches the switch. A false default went out on the wire and changed
    // the visibility of a playlist the user only meant to add a song to.
    private final MutableLiveData<Boolean> playlistIsPublic = new MutableLiveData<>(null);

    public Boolean getIsPlaylistPublic() {
        return playlistIsPublic.getValue();
    }

    public void setIsPlaylistPublic(boolean isPublic) {
        playlistIsPublic.setValue(isPublic);
    }

    /**
     * Clears the visibility the user picked last time. This view model belongs to the activity, so
     * it outlives the dialog, while the switch is inflated unchecked every time. Without this the
     * two disagree and a later add sends a visibility the switch is not showing.
     */
    public void forgetVisibility() {
        playlistIsPublic.setValue(null);
    }

    private ArrayList<Child> toAdd = new ArrayList<>();

    public PlaylistChooserViewModel(@NonNull Application application) {
        super(application);

        playlistRepository = new PlaylistRepository();
    }

    /**
     * The playlists a song can be added to: the ones the signed-in user may change. A read-only
     * playlist (a smart one, a file-synced one) and another user's playlist are left out, because
     * a write to them is refused or, on some servers, answered ok and silently dropped
     * (PlaylistWriteAccess).
     */
    @OptIn(markerClass = UnstableApi.class)
    public LiveData<List<Playlist>> getPlaylistList() {
        String sortOrder = Preferences.getHomeSortPlaylists();
        return onlyChangeable(CataloguePlaylistOrder.ordered(
                com.gesaracino.cithara.library.LibraryGraph.getPlaylistCatalogueRepository().stateLiveData(),
                playlistRepository.getSortedPlaylists(sortOrder), Integer.MAX_VALUE));
    }

    /** {@code playlists} without the ones the signed-in user may not change, as they change. */
    @VisibleForTesting
    static LiveData<List<Playlist>> onlyChangeable(LiveData<List<Playlist>> playlists) {
        return Transformations.map(playlists, PlaylistWriteAccess::changeable);
    }

    /**
     * @param activity     where the answer is shown: the chooser closes with the tap, so the answer
     *                     belongs to the main activity underneath it and not to the dialog.
     * @param playlistName for the message, "Added to Road trip".
     */
    @OptIn(markerClass = UnstableApi.class)
    public void addSongsToPlaylist(LifecycleOwner owner, Dialog dialog, Activity activity, String playlistId, String playlistName) {
        Boolean isPublic = getIsPlaylistPublic();
        playlistRepository.addSongsToPlaylistModels(playlistId, new ArrayList<>(toAdd), isPublic,
                feedback(activity, playlistId, playlistName, Boolean.TRUE.equals(isPublic)));
        dialog.dismiss();
    }

    /** The answer to an add: what was done and where, with a way to open that playlist, or why nothing was. */
    @VisibleForTesting
    @OptIn(markerClass = UnstableApi.class)
    public static PlaylistRepository.AddToPlaylistCallback feedback(Activity activity, String playlistId, String playlistName) {
        return feedback(activity, playlistId, playlistName, false);
    }

    /** As above; {@code makePublic} when the songs are added with "Mark the playlist as public". */
    @OptIn(markerClass = UnstableApi.class)
    private static PlaylistRepository.AddToPlaylistCallback feedback(Activity activity, String playlistId, String playlistName,
                                                                     boolean makePublic) {
        return new PlaylistRepository.AddToPlaylistCallback() {
            /** The text of this add, then {@code say}; see {@link PlaylistEditText}. */
            private void whenQueued(int success, IntConsumer say) {
                PlaylistEditText.after(success, R.string.playlist_tracks_pending, playlistId, "append",
                        Collections.emptyList(), makePublic, say);
            }

            /** {@code message} with the way to open the playlist. */
            private void showWithView(String message) {
                ActionFeedback.show(
                        activity,
                        message,
                        R.string.action_feedback_view,
                        () -> {
                            if (activity instanceof MainActivity) {
                                ((MainActivity) activity).openAssetLink(AssetLinkUtil.buildAssetLink(AssetLinkUtil.TYPE_PLAYLIST, playlistId));
                            }
                        });
            }

            @Override
            public void onSuccess() {
                if (activity == null) return;
                showWithView(activity.getString(R.string.action_feedback_added_to_playlist, playlistName));
            }

            @Override
            public void onQueued() {
                if (activity == null) return;
                // The add is in the outbox. Online it goes out at once: "Added to ..." with View.
                // Offline, or while a sign-in is needed, it says it is kept on this phone.
                // An add that will probably wait for the user's choice says so, with View to get to the question.
                whenQueued(R.string.action_feedback_added_to_playlist, text -> {
                    if (text == R.string.action_feedback_added_to_playlist) onSuccess();
                    else if (text == R.string.playlist_saved_may_ask) showWithView(activity.getString(text));
                    else ActionFeedback.show(activity, text);
                });
            }

            @Override
            public void onQueuedUnchecked() {
                if (activity == null) return;
                // The playlist could not be read first, so it does not claim the songs were added. If the connection
                // dropped meanwhile, the usual "kept on this phone" text applies.
                whenQueued(R.string.playlist_chooser_dialog_toast_queued_unchecked, text -> {
                    if (text == R.string.playlist_chooser_dialog_toast_queued_unchecked) {
                        ActionFeedback.show(activity, activity.getString(text, playlistName));
                    } else if (text == R.string.playlist_saved_may_ask) showWithView(activity.getString(text));
                    else ActionFeedback.show(activity, text);
                });
            }

            @Override
            public void onPartlySkipped(int added, int asked) {
                if (activity == null) return;
                // Same online/offline split as onQueued, with the counts when the add goes out at once.
                whenQueued(R.string.playlist_chooser_dialog_toast_partly_skipped, text -> {
                    if (text == R.string.playlist_chooser_dialog_toast_partly_skipped) {
                        showWithView(activity.getString(text, added, asked, playlistName));
                    } else if (text == R.string.playlist_saved_may_ask) showWithView(activity.getString(text));
                    else ActionFeedback.show(activity, text);
                });
            }

            @Override
            public void onFailure() {
                if (activity == null) return;
                ActionFeedback.show(activity, R.string.playlist_chooser_dialog_toast_add_failure);
            }

            @Override
            public void onAllSkipped() {
                if (activity == null) return;
                ActionFeedback.show(activity, activity.getString(R.string.playlist_chooser_dialog_toast_all_skipped));
            }
        };
    }

    public void setSongsToAdd(ArrayList<Child> songs) {
        toAdd = songs;
    }

    public ArrayList<Child> getSongsToAdd() {
        return toAdd;
    }
}
