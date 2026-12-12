package com.gesaracino.cithara.subsonic.api.playlist;

import android.util.Log;

import com.gesaracino.cithara.subsonic.RetrofitClient;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.protocol.WriteTransport;

import java.util.ArrayList;

import retrofit2.Call;

public class PlaylistClient {
    private static final String TAG = "BrowsingClient";

    private final Subsonic subsonic;
    private final PlaylistService playlistService;

    // Chooses, per call, between the GET and the form POST of createPlaylist and updatePlaylist.
    private final WriteTransport writeTransport;

    public PlaylistClient(Subsonic subsonic) {
        this(subsonic, new WriteTransport());
    }

    /** For a test that fixes the transport instead of reading the active server's profile. */
    public PlaylistClient(Subsonic subsonic, WriteTransport writeTransport) {
        this.subsonic = subsonic;
        this.writeTransport = writeTransport;
        this.playlistService = new RetrofitClient(subsonic).getRetrofit().create(PlaylistService.class);
    }

    public Call<ApiResponse> getPlaylists() {
        Log.d(TAG, "getPlaylists()");
        return playlistService.getPlaylists(subsonic.getParams());
    }

    public Call<ApiResponse> getPlaylistsForSync() {
        Log.d(TAG, "getPlaylistsForSync()");
        return playlistService.getPlaylistsForSync(subsonic.getParams());
    }

    public Call<ApiResponse> getPlaylistsFresh() {
        return playlistService.getPlaylistsFresh(subsonic.getParams());
    }

    public Call<ApiResponse> getPlaylist(String id) {
        Log.d(TAG, "getPlaylist()");
        return playlistService.getPlaylist(subsonic.getParams(), id);
    }

    public Call<ApiResponse> getPlaylistForRefresh(String id) {
        return playlistService.getPlaylistForRefresh(subsonic.getParams(), id);
    }

    public Call<ApiResponse> getPlaylistFresh(String id) {
        return playlistService.getPlaylistFresh(subsonic.getParams(), id);
    }

    public Call<ApiResponse> createPlaylist(String playlistId, String name, ArrayList<String> songsId) {
        Log.d(TAG, "createPlaylist()");
        return writeTransport.choose(
                () -> playlistService.createPlaylistForm(subsonic.getParams(), playlistId, name, songsId),
                () -> playlistService.createPlaylist(subsonic.getParams(), playlistId, name, songsId));
    }

    public Call<ApiResponse> updatePlaylist(String playlistId, String name, Boolean isPublic, ArrayList<String> songIdToAdd, ArrayList<Integer> songIndexToRemove) {
        Log.d(TAG, "updatePlaylist()");
        return writeTransport.choose(
                () -> playlistService.updatePlaylistForm(subsonic.getParams(), playlistId, name, isPublic, songIdToAdd, songIndexToRemove),
                () -> playlistService.updatePlaylist(subsonic.getParams(), playlistId, name, isPublic, songIdToAdd, songIndexToRemove));
    }

    public Call<ApiResponse> deletePlaylist(String id) {
        Log.d(TAG, "deletePlaylist()");
        return playlistService.deletePlaylist(subsonic.getParams(), id);
    }
}
