package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.SharingRepository;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Playlist;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.ui.feedback.PlaylistEditText;
import com.gesaracino.cithara.util.Preferences;
import com.google.common.collect.Lists;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public class PlaylistEditorViewModel extends AndroidViewModel {
    private static final String TAG = "PlaylistEditorViewModel";

    private final PlaylistRepository playlistRepository;
    private final SharingRepository sharingRepository;

    private ArrayList<Child> toAdd;
    private Playlist toEdit;

    private MutableLiveData<List<Child>> songLiveList = new MutableLiveData<>();
    private final MutableLiveData<Integer> saveResult = new MutableLiveData<>();
    private boolean savePending;

    private Integer loadedSongCount;
    private Observer<List<Child>> loadedCountObserver;
    // The song ids in the order the server first sent them for this playlist. It lives here so a
    // rotation keeps it, and it is never touched by an edit.
    private List<String> loadedSongIds;

    public PlaylistEditorViewModel(@NonNull Application application) {
        this(application, new PlaylistRepository(), new SharingRepository());
    }

    @VisibleForTesting
    PlaylistEditorViewModel(@NonNull Application application, PlaylistRepository playlistRepository, SharingRepository sharingRepository) {
        super(application);

        this.playlistRepository = playlistRepository;
        this.sharingRepository = sharingRepository;
    }

    public void createPlaylist(String name, PlaylistRepository.PlaylistActionCallback callback) {
        playlistRepository.createPlaylist(null, name, new ArrayList(Lists.transform(toAdd, Child::getId)), callback);
    }

    @OptIn(markerClass = UnstableApi.class)
    public void replaceExisting(Playlist existing, PlaylistRepository.PlaylistActionCallback callback) {
        playlistRepository.enqueueTrackReplacement(existing.getId(), null, new ArrayList<>(toAdd), "replace", callback);
    }

    /**
     * PLAYLIST-005 (F-18): the playlist the server would reuse and refill if a playlist called
     * {@code name} were created now, or null for none. The repository answers on a worker thread;
     * where the server does no such thing it answers null at once.
     */
    public void findPlaylistTheServerWouldReuse(String name, Consumer<Playlist> callback) {
        playlistRepository.findPlaylistTheServerWouldReuse(name, callback);
    }

    /**
     * "Add the songs to the existing playlist": adds the songs the dialog was opened with to
     * {@code existing} instead of creating a playlist. Songs the playlist already has are left out
     * unless the user allows duplicates, as the chooser does; with all of them left out the callback
     * gets {@code onAllSkipped}. Call it on the main thread.
     */
    @OptIn(markerClass = UnstableApi.class)
    public void addSongsToExisting(Playlist existing, PlaylistRepository.AddToPlaylistCallback callback) {
        playlistRepository.addSongsToPlaylistModels(existing.getId(), new ArrayList<>(toAdd), null, callback);
    }

    @OptIn(markerClass = UnstableApi.class)
    public void updatePlaylist(String name, PlaylistRepository.PlaylistActionCallback callback) {
        ArrayList<String> songsId = getPlaylistSongIds();

        if (songsId == null) {
            if (callback != null) callback.onFailure();
            return;
        }

        if (songsId.isEmpty() && loadedSongCount != null && loadedSongCount > 0) {
            if (callback != null) callback.onEmptied();
            return;
        }

        playlistRepository.updatePlaylist(toEdit.getId(), name, songsId, callback);
    }

    /**
     * Renames without touching the contents. A null song list makes the repository skip the
     * replace, so a rename never resends the playlist.
     */
    @OptIn(markerClass = UnstableApi.class)
    public void renamePlaylist(String name, PlaylistRepository.PlaylistActionCallback callback) {
        com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueue(toEdit.getId(), name, null, null, saved -> {
            if (callback != null) {
                if (saved) callback.onQueued(); else callback.onFailure();
            }
        });
    }

    public void setSongsToAdd(ArrayList<Child> songs) {
        toAdd = songs;
    }

    public ArrayList<Child> getSongsToAdd() {
        return toAdd;
    }

    public Playlist getPlaylistToEdit() {
        return toEdit;
    }

    @OptIn(markerClass = UnstableApi.class)
    public void setPlaylistToEdit(Playlist playlist) {
        this.toEdit = playlist;

        // Detach before reassigning, while songLiveList still points at the list being observed.
        detachLoadedCountObserver();
        loadedSongCount = null;
        loadedSongIds = null;

        if (playlist != null) {
            this.songLiveList = playlistRepository.getPlaylistSongsForEditing(toEdit.getId());
            attachLoadedCountObserver();
        } else {
            this.songLiveList = new MutableLiveData<>();
        }
    }

    private void attachLoadedCountObserver() {
        loadedCountObserver = songs -> {
            if (songs == null) return;

            recordLoaded(songs);
            detachLoadedCountObserver();
        };

        songLiveList.observeForever(loadedCountObserver);
    }

    // Runs when the first non-null list arrives, before the editor can change it.
    private void recordLoaded(List<Child> songs) {
        loadedSongCount = songs.size();
        loadedSongIds = idsOf(songs);
    }

    private static ArrayList<String> idsOf(List<Child> songs) {
        ArrayList<String> ids = new ArrayList<>(songs.size());
        for (Child song : songs) {
            ids.add(song.getId());
        }
        return ids;
    }

    /**
     * True when the tracks on screen are not in the order the server sent them: something was
     * removed or moved and not put back. The editor's adapter and this view model share one list,
     * so a remove, an undo and a drag all edit the list read here, and comparing it with the
     * first loaded order covers every edit with no change counter to keep in step. False until
     * a list has loaded.
     */
    public boolean hasUnsavedChanges() {
        List<Child> songs = songLiveList.getValue();
        if (songs == null || loadedSongIds == null) return false;

        return !loadedSongIds.equals(idsOf(songs));
    }

    /** Stands in for the server's answer, so the editing rules can run without a network. */
    @VisibleForTesting
    void loadSongsForTest(List<Child> songs) {
        songLiveList.setValue(songs);
        recordLoaded(songs);
    }

    private void detachLoadedCountObserver() {
        if (loadedCountObserver == null) return;

        songLiveList.removeObserver(loadedCountObserver);
        loadedCountObserver = null;
    }

    @Override
    protected void onCleared() {
        detachLoadedCountObserver();
    }

    public LiveData<List<Child>> getPlaylistSongLiveList() {
        return songLiveList;
    }

    /**
     * Edits the loaded list in place. The editor's adapter holds the same list, so nothing is
     * posted back, and a save reads the list as it stands.
     */
    public Child removeFromPlaylistSongLiveList(int position) {
        List<Child> songs = songLiveList.getValue();
        return Objects.requireNonNull(songs).remove(position);
    }

    /**
     * Puts a removed track back at its old index, clamped to the list size because a drag can move
     * rows while the undo is still on offer. Returns the index used, or minus one when there is no
     * list to put it in, so the caller can tell the adapter which row appeared.
     */
    public int restoreToPlaylistSongLiveList(int position, Child song) {
        List<Child> songs = songLiveList.getValue();
        if (songs == null || song == null) return -1;

        int at = Math.min(Math.max(position, 0), songs.size());
        songs.add(at, song);
        return at;
    }

    /**
     * Sends the loaded list under the playlist's current name. The outcome arrives through
     * {@link #getSaveResult()} instead of a callback.
     */
    @OptIn(markerClass = UnstableApi.class)
    public void saveTracks() {
        // One save at a time. Two in flight would race on the server, and the later list could
        // lose to the earlier one.
        if (savePending) return;
        savePending = true;
        saveTracksOnly(new PlaylistRepository.PlaylistActionCallback() {
            @Override
            public void onSuccess() {
                saveResult.postValue(R.string.playlist_editor_dialog_action_save_success);
            }

            @Override
            public void onFailure() {
                saveResult.postValue(R.string.playlist_editor_dialog_action_save_failure);
            }

            @Override
            public void onQueued() {
                PlaylistEditText.after(R.string.playlist_editor_dialog_action_save_success, R.string.playlist_tracks_pending,
                        toEdit.getId(), "replace", Collections.emptyList(), false, saveResult::postValue);
            }

            @Override
            public void onEmptied() {
                saveResult.postValue(R.string.playlist_editor_dialog_action_save_empty);
            }
        });
    }

    @OptIn(markerClass = UnstableApi.class)
    private void saveTracksOnly(PlaylistRepository.PlaylistActionCallback callback) {
        ArrayList<String> songsId = getPlaylistSongIds();
        if (songsId == null) { callback.onFailure(); return; }
        if (songsId.isEmpty() && loadedSongCount != null && loadedSongCount > 0) { callback.onEmptied(); return; }
        List<Child> observed = new ArrayList<>();
        if (loadedSongIds != null) for (String id : loadedSongIds) observed.add(new Child(id));
        List<Child> desired = songLiveList.getValue() != null ? new ArrayList<>(songLiveList.getValue()) : null;
        playlistRepository.enqueueTrackReplacement(toEdit.getId(), loadedSongIds != null ? observed : null, desired, "replace", callback);
    }

    /**
     * True from the moment Save is tapped until the editor has shown the user its outcome.
     * The list is read once, synchronously, so any later edit is silently dropped, and the editor
     * is read only for as long as this holds. It is not "a save is running", the outcome is posted
     * to the looper, so there is a window where the request is done and the user has not been told
     * yet, and a tap in that window would edit a list that has already gone. It lives here and not
     * on the fragment, so a rotation mid save does not hand the list back.
     */
    public boolean isSavePending() {
        return savePending;
    }

    /** Called by the editor once it has shown the outcome, whichever it was. */
    public void clearSavePending() {
        savePending = false;
    }

    /** A string resource id naming the outcome of the last {@link #saveTracks()}, null once handled. */
    public LiveData<Integer> getSaveResult() {
        return saveResult;
    }

    public void clearSaveResult() {
        saveResult.setValue(null);
    }

    /**
     * The ids of the tracks the user has arranged, or null when the list is not known. A null
     * list means the load has not finished or has failed, and a save is refused because the
     * editor is not showing the playlist. An empty list means nothing is on screen, which is a
     * removal only if the editor loaded tracks in the first place.
     */
    private ArrayList<String> getPlaylistSongIds() {
        List<Child> songs = songLiveList.getValue();

        if (songs == null) return null;

        ArrayList<String> ids = idsOf(songs);

        return ids;
    }

    public MutableLiveData<Share> sharePlaylist(@androidx.annotation.Nullable java.util.function.Consumer<com.gesaracino.cithara.repository.ActionResult> onOutcome) {
        return sharingRepository.createShare(toEdit.getId(), toEdit.getName(), null, onOutcome);
    }
}
