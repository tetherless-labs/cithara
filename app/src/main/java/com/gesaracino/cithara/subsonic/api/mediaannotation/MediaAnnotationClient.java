package com.gesaracino.cithara.subsonic.api.mediaannotation;

import android.util.Log;

import androidx.annotation.Nullable;

import com.gesaracino.cithara.subsonic.RetrofitClient;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.base.ApiResponse;

import retrofit2.Call;

public class MediaAnnotationClient {
    private static final String TAG = "MediaAnnotationClient";

    private final Subsonic subsonic;
    private final MediaAnnotationService mediaAnnotationService;

    public MediaAnnotationClient(Subsonic subsonic) {
        this.subsonic = subsonic;
        this.mediaAnnotationService = new RetrofitClient(subsonic).getRetrofit().create(MediaAnnotationService.class);
    }

    public Call<ApiResponse> star(String id, String albumId, String artistId) {
        Log.d(TAG, "star()");
        return mediaAnnotationService.star(subsonic.getParams(), id, albumId, artistId);
    }

    public Call<ApiResponse> unstar(String id, String albumId, String artistId) {
        Log.d(TAG, "unstar()");
        return mediaAnnotationService.unstar(subsonic.getParams(), id, albumId, artistId);
    }

    public Call<ApiResponse> setRating(String id, int rating) {
        Log.d(TAG, "setRating()");
        return mediaAnnotationService.setRating(subsonic.getParams(), id, rating);
    }

    /** "Now playing" ({@code submission=false}) or a play at the moment of the call: no {@code time} is sent. */
    public Call<ApiResponse> scrobble(String id, boolean submission) {
        return scrobble(id, submission, null);
    }

    /**
     * A scrobble with the {@code time} the song was played at, in milliseconds since 1970 (SYNC-003).
     * {@code time} {@code null} leaves the parameter out. Only a play ({@code submission=true}) carries one.
     */
    public Call<ApiResponse> scrobble(String id, boolean submission, @Nullable Long time) {
        Log.d(TAG, "scrobble()");
        return mediaAnnotationService.scrobble(subsonic.getParams(), id, submission, time);
    }
}
