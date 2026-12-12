package com.gesaracino.cithara.repository;

import androidx.annotation.Nullable;

import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;

import retrofit2.Response;

/**
 * Decides when an online artist call falls back to the library cache (D-5, read fallback only).
 * It holds the one rule shared by {@link ArtistRepository#getArtistAllSongs} and
 * {@link ArtistRepository#getRandomSong}, and touches no Android or Room API.
 */
final class ArtistCacheFallback {
    private static final int ARTIST_NOT_FOUND = 70;

    private ArtistCacheFallback() {
    }

    /**
     * True when the call produced no usable artist: a transport failure ({@code failure} is set),
     * a non-2xx response, an empty body, {@code status != ok}, or no artist payload.
     * A usable response is never replaced by cached data. Neither is Subsonic error 70 (artist not
     * found): the server answered that the artist no longer exists.
     */
    static boolean shouldFallBack(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        if (failure != null || response == null) return true;
        if (!response.isSuccessful() || response.body() == null) return true;
        SubsonicResponse subsonic = response.body().getSubsonicResponse();
        if (subsonic == null) return true;
        if (!ResponseStatus.OK.equals(subsonic.getStatus())) {
            // Error 70: the server says the artist is gone. Stale cache must not contradict it (D-10).
            return !isArtistNotFound(subsonic);
        }
        return subsonic.getArtist() == null;
    }

    private static boolean isArtistNotFound(SubsonicResponse subsonic) {
        return subsonic.getError() != null
                && subsonic.getError().getCode() != null
                && subsonic.getError().getCode() == ARTIST_NOT_FOUND;
    }
}
