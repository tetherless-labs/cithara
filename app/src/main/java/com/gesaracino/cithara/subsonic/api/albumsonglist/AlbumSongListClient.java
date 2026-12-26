package com.gesaracino.cithara.subsonic.api.albumsonglist;

import android.util.Log;

import com.gesaracino.cithara.subsonic.RetrofitClient;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.util.Preferences;

import retrofit2.Call;

public class AlbumSongListClient {
    private static final String TAG = "BrowsingClient";

    private final Subsonic subsonic;
    private final AlbumSongListService albumSongListService;

    public AlbumSongListClient(Subsonic subsonic) {
        this.subsonic = subsonic;
        this.albumSongListService = new RetrofitClient(subsonic).getRetrofit().create(AlbumSongListService.class);
    }

    public Call<ApiResponse> getAlbumList(String type, int size, int offset) {
        Log.d(TAG, "getAlbumList()");
        return albumSongListService.getAlbumList(subsonic.getParams(), type, size, offset);
    }

    public Call<ApiResponse> getAlbumList2(String type, int size, int offset, Integer fromYear, Integer toYear) {
        return getAlbumList2(type, size, offset, fromYear, toYear, Preferences.getActiveMusicFolderId());
    }

    /**
     * Same as the overload above, with an explicit music folder instead of the active one in the
     * preferences. Used by library sync, which must not depend on the session state.
     */
    public Call<ApiResponse> getAlbumList2(String type, int size, int offset, Integer fromYear, Integer toYear, String musicFolderId) {
        Log.d(TAG, "getAlbumList2()");
        return albumSongListService.getAlbumList2(subsonic.getParams(), type, size, offset, fromYear, toYear, musicFolderId);
    }

    /** {@link #getAlbumList2} for a read that must come from the server (the cache keeps the answer). */
    public Call<ApiResponse> getAlbumList2ForSync(String type, int size, int offset, Integer fromYear, Integer toYear) {
        return getAlbumList2ForSync(type, size, offset, fromYear, toYear, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getAlbumList2ForSync(String type, int size, int offset, Integer fromYear, Integer toYear, String musicFolderId) {
        Log.d(TAG, "getAlbumList2ForSync()");
        return albumSongListService.getAlbumList2ForSync(subsonic.getParams(), type, size, offset, fromYear, toYear, musicFolderId);
    }

    public Call<ApiResponse> getRandomSongs(int size, Integer fromYear, Integer toYear) {
        Log.d(TAG, "getRandomSongs()");
        return albumSongListService.getRandomSongs(subsonic.getParams(), size, fromYear, toYear, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getRandomSongs(int size, Integer fromYear, Integer toYear, String genre) {
        Log.d(TAG, "getRandomSongs()");
        return albumSongListService.getRandomSongs(subsonic.getParams(), size, fromYear, toYear, genre, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getRandomSongsForRefresh(int size, Integer fromYear, Integer toYear) {
        Log.d(TAG, "getRandomSongsForRefresh()");
        return albumSongListService.getRandomSongsForRefresh(subsonic.getParams(), size, fromYear, toYear, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getRandomSongsForRefresh(int size, Integer fromYear, Integer toYear, String genre) {
        Log.d(TAG, "getRandomSongsForRefresh()");
        return albumSongListService.getRandomSongsForRefresh(subsonic.getParams(), size, fromYear, toYear, genre, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getSongsByGenreForRefresh(String genre, int count, int offset) {
        Log.d(TAG, "getSongsByGenreForRefresh()");
        return albumSongListService.getSongsByGenreForRefresh(subsonic.getParams(), genre, count, offset, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getSongsByGenre(String genre, int count, int offset) {
        Log.d(TAG, "getSongsByGenre()");
        return albumSongListService.getSongsByGenre(subsonic.getParams(), genre, count, offset, Preferences.getActiveMusicFolderId());
    }

    public Call<ApiResponse> getNowPlaying() {
        Log.d(TAG, "getNowPlaying()");
        return albumSongListService.getNowPlaying(subsonic.getParams());
    }

    public Call<ApiResponse> getStarred() {
        Log.d(TAG, "getStarred()");
        return albumSongListService.getStarred(subsonic.getParams());
    }

    public Call<ApiResponse> getStarred2() {
        Log.d(TAG, "getStarred2()");
        return albumSongListService.getStarred2(subsonic.getParams());
    }

    public Call<ApiResponse> getStarred2ForSync() {
        Log.d(TAG, "getStarred2ForSync()");
        return albumSongListService.getStarred2ForSync(subsonic.getParams());
    }
}
