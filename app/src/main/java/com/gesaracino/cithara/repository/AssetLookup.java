package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;

import java.util.function.Function;

import retrofit2.Response;

/**
 * The definite answer to "is this album, artist, playlist or song still on the server?" that an
 * asset link needs: {@link Status#FOUND} with the item, {@link Status#NOT_FOUND} when the server
 * answered that it is gone, or {@link Status#UNREACHABLE} when the answer could not be had
 * (offline, timeout, HTTP error, another Subsonic error).
 *
 * The plain {@code getAlbum/getArtist/getSong/getPlaylist} LiveData of the repositories keep
 * their own behaviour (several screens depend on it): they stay silent on a failure, so a link
 * could never tell "gone" from "offline". The {@code lookup*} methods that return this type are
 * for the asset link navigator only. Pure JVM: no Android API.
 */
public final class AssetLookup<T> {
    /** Subsonic error 70: the requested data was not found. */
    static final int NOT_FOUND_CODE = 70;

    public enum Status {FOUND, NOT_FOUND, UNREACHABLE}

    @NonNull
    public final Status status;
    @Nullable
    public final T value;

    private AssetLookup(@NonNull Status status, @Nullable T value) {
        this.status = status;
        this.value = value;
    }

    public static <T> AssetLookup<T> found(@NonNull T value) {
        return new AssetLookup<>(Status.FOUND, value);
    }

    public static <T> AssetLookup<T> notFound() {
        return new AssetLookup<>(Status.NOT_FOUND, null);
    }

    public static <T> AssetLookup<T> unreachable() {
        return new AssetLookup<>(Status.UNREACHABLE, null);
    }

    /**
     * Maps one Subsonic answer to an outcome. A payload wins over the rest. Without one, error 70
     * and an "ok" answer that carries nothing both mean the server says the item is gone; every
     * other failure (transport, HTTP error, empty body, other Subsonic error) is "could not check".
     *
     * @param extract returns the item from the response, or null when it holds none.
     */
    @NonNull
    public static <T> AssetLookup<T> classify(@Nullable Response<ApiResponse> response,
                                              @Nullable Throwable failure,
                                              @NonNull Function<SubsonicResponse, T> extract) {
        if (failure != null || response == null || !response.isSuccessful() || response.body() == null) {
            return unreachable();
        }
        SubsonicResponse subsonic = response.body().getSubsonicResponse();
        T item = extract.apply(subsonic);
        if (item != null) return found(item);
        if (isNotFoundError(subsonic)) return notFound();
        if (ResponseStatus.OK.equals(subsonic.getStatus())) return notFound();
        return unreachable();
    }

    /**
     * The album of an answer, or null when it holds no songs. Navidrome answers "ok" with a song
     * count but no songs for an album whose files are gone, and the album page would show an empty,
     * unplayable list for it, so for a link such an album counts as gone.
     */
    @Nullable
    public static AlbumWithSongsID3 albumWithSongs(@NonNull SubsonicResponse subsonic) {
        AlbumWithSongsID3 album = subsonic.getAlbum();
        if (album == null || album.getSongs() == null || album.getSongs().isEmpty()) return null;
        return album;
    }

    private static boolean isNotFoundError(@NonNull SubsonicResponse subsonic) {
        return subsonic.getError() != null
                && subsonic.getError().getCode() != null
                && subsonic.getError().getCode() == NOT_FOUND_CODE;
    }
}
