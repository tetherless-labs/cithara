package com.gesaracino.cithara.repository;

import androidx.annotation.Nullable;

import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;

import retrofit2.Response;

/**
 * Decides when an online playlist call falls back to the locally cached songs. It holds the one
 * rule of {@link PlaylistRepository#getPlaylistSongs}, and touches no Android or Room API.
 */
final class PlaylistCacheFallback {
    private static final int PLAYLIST_NOT_FOUND = 70;

    private PlaylistCacheFallback() {
    }

    /**
     * True when the call produced no usable playlist and the server did not say the playlist is
     * gone: a transport failure ({@code failure} is set), no response, a non-2xx response (also the
     * synthetic 504 of an unsatisfiable cache-only request), an empty body, no Subsonic envelope, or
     * a Subsonic error other than 70.
     *
     * <p>A usable response is never replaced by cached data. Neither is Subsonic error 70 (not
     * found): the server answered that the playlist no longer exists, so the caller removes its
     * local rows instead of showing them.
     */
    static boolean shouldFallBack(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        if (failure != null || response == null) return true;
        if (!response.isSuccessful() || response.body() == null) return true;
        SubsonicResponse subsonic = response.body().getSubsonicResponse();
        if (subsonic == null) return true;
        if (subsonic.getPlaylist() != null) return false;
        return !isPlaylistNotFound(subsonic);
    }

    private static boolean isPlaylistNotFound(SubsonicResponse subsonic) {
        return subsonic.getError() != null
                && subsonic.getError().getCode() != null
                && subsonic.getError().getCode() == PLAYLIST_NOT_FOUND;
    }
}
