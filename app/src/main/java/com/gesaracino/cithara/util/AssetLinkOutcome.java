package com.gesaracino.cithara.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.AssetLookup;
import com.gesaracino.cithara.subsonic.models.AlbumID3;

/**
 * The decisions the asset link navigator takes, apart from the Android and network code so they
 * can be tested on the JVM: what an outcome of the lookup says to the user, whether a late answer
 * may still navigate, and whether a linked song is the one playing.
 */
public final class AssetLinkOutcome {
    private AssetLinkOutcome() {
    }

    /** True when the item was found and the link goes on to open it. */
    public static boolean navigates(@NonNull AssetLookup.Status status) {
        return status == AssetLookup.Status.FOUND;
    }

    /**
     * The text for an outcome that does not navigate: "This album is no longer on the server" when
     * the server says it is gone, "Couldn't open the link. Check your connection." when it could not
     * be checked. 0 when the item was found (nothing to say) or the type has no lookup.
     */
    @StringRes
    public static int message(@Nullable String type, @NonNull AssetLookup.Status status) {
        switch (status) {
            case NOT_FOUND:
                if (AssetLinkUtil.TYPE_SONG.equals(type)) return R.string.asset_link_error_song;
                if (AssetLinkUtil.TYPE_ALBUM.equals(type)) return R.string.asset_link_error_album;
                if (AssetLinkUtil.TYPE_ARTIST.equals(type)) return R.string.asset_link_error_artist;
                if (AssetLinkUtil.TYPE_PLAYLIST.equals(type)) return R.string.asset_link_error_playlist;
                return 0;
            case UNREACHABLE:
                return R.string.asset_link_error_unreachable;
            default:
                return 0;
        }
    }

    /**
     * The text for a link to an artist that did not open its page, where the screen has its own
     * text for "could not open it" ({@code unreachable}: the song or album menu, the album page):
     * "This artist is no longer on the server" when the server says it is gone, {@code unreachable}
     * otherwise. By then the saved artist and the known name have been tried, so the second case is
     * only "no way to open the page at all".
     */
    @StringRes
    public static int artistFailureMessage(@NonNull AssetLookup.Status status, @StringRes int unreachable) {
        return status == AssetLookup.Status.NOT_FOUND ? message(AssetLinkUtil.TYPE_ARTIST, status) : unreachable;
    }

    /**
     * The album a "Go to album" opens. The album page shows its own state (saved, loading, offline),
     * so it needs only the id: the album the lookup found, or, when the server could not be asked
     * and none is saved, one made of {@code id} and {@code name}. Null when the server says the
     * album is gone, or when there is no id to open.
     */
    @Nullable
    public static AlbumID3 albumToOpen(@NonNull AssetLookup<AlbumID3> lookup, @Nullable String id, @Nullable String name) {
        if (lookup.status == AssetLookup.Status.FOUND) return lookup.value;
        if (lookup.status == AssetLookup.Status.UNREACHABLE && id != null && !id.isEmpty()) {
            AlbumID3 album = new AlbumID3();
            album.setId(id);
            album.setName(name);
            return album;
        }
        return null;
    }

    /**
     * Whether an answer may still act. It may not when another link was opened since this one was
     * asked (the newer one wins), or when the user has gone to another screen while it was in
     * flight. {@code destinationAtRequest} is 0 when the screen was not a settled one (the app was
     * still starting), in which case only the link order counts.
     */
    public static boolean shouldDeliver(int requestGeneration, int currentGeneration,
                                        int destinationAtRequest, int destinationNow) {
        if (requestGeneration != currentGeneration) return false;
        return destinationAtRequest == 0 || destinationAtRequest == destinationNow;
    }

    /** True when {@code linkedSongId} is the id of the media item that is playing now. */
    public static boolean isCurrentSong(@Nullable String linkedSongId, @Nullable String currentMediaId) {
        return linkedSongId != null && !linkedSongId.isEmpty() && linkedSongId.equals(currentMediaId);
    }
}
