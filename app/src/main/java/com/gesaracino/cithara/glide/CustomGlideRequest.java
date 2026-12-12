package com.gesaracino.cithara.glide;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.bumptech.glide.load.resource.bitmap.RoundedCorners;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.signature.ObjectKey;
import com.gesaracino.cithara.App;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.subsonic.Subsonic;
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory;
import com.gesaracino.cithara.util.Preferences;
import com.google.android.material.elevation.SurfaceColors;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

public class CustomGlideRequest {
    private static final String TAG = "CustomGlideRequest";

    /**
     * The cover corner radius in pixels, read from the settings on every call so a change applies to the
     * next cover load without a restart. A 1 px radius when rounding is off is the square look.
     */
    public static int cornerRadius() {
        return Preferences.isCornerRoundingEnabled() ? Preferences.getRoundedCornerSize() : 1;
    }

    public static final DiskCacheStrategy DEFAULT_DISK_CACHE_STRATEGY = DiskCacheStrategy.ALL;

    public enum ResourceType {
        Unknown,
        Album,
        Artist,
        Folder,
        Directory,
        Playlist,
        Podcast,
        Radio,
        Song,
    }

    public static RequestOptions createRequestOptions(Context context, String item, ResourceType type) {
        return new RequestOptions()
                .placeholder(new ColorDrawable(SurfaceColors.SURFACE_5.getColor(context)))
                .fallback(getPlaceholder(context, type))
                .error(getPlaceholder(context, type))
                .diskCacheStrategy(DEFAULT_DISK_CACHE_STRATEGY)
                .signature(new ObjectKey(item != null ? item : 0))
                .transform(new CenterCrop(), new RoundedCorners(cornerRadius()));
    }

    @Nullable
    private static Drawable getPlaceholder(Context context, ResourceType type) {
        switch (type) {
            case Album:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_album);
            case Artist:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_artist);
            case Folder:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_folder);
            case Directory:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_directory);
            case Playlist:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_playlist);
            case Podcast:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_podcast);
            case Radio:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_radio);
            case Song:
                return AppCompatResources.getDrawable(context, R.drawable.ic_placeholder_song);
            default:
            case Unknown:
                return new ColorDrawable(SurfaceColors.SURFACE_5.getColor(context));
        }
    }

    public static String createUrl(String item, int size) {
        // The URL carries auth and the server address; the Glide disk-cache key for it is derived
        // from server id, cover art id and size instead (see CoverArtCacheKey, IPv6StringLoader).
        Subsonic client = App.getSubsonicClientInstance(false);

        return new MediaUrlFactory(client.getUrl(), client.getParams()).cover(item, size);
    }

    public static void loadAlbumArtBitmap(Context context,
                                          String coverId,
                                          int size,
                                          CustomTarget<Bitmap> target) {
        String url = createUrl(coverId, size);
        var builder = Glide.with(context)
                .asBitmap()
                .load(url)
                .apply(createRequestOptions(context, coverId, ResourceType.Album));
        if (Preferences.isDataSavingMode()) {
            builder = builder.onlyRetrieveFromCache(true);
        }
        builder.into(target);
    }

    /**
     * Keeps the player-size cover of {@code coverArtId} in Glide's disk cache without showing it, so
     * the player has it offline (SCR-18, RT-30). The key is the one the player loads with: the
     * source key {@code cover|serverId|id|size} of {@link IPv6StringLoader} (no key change) and the
     * signature {@code ObjectKey(coverArtId)}. Does nothing for no id, or while the data-saving
     * setting is on (the loads then only read the cache). Safe to call from any thread.
     */
    public static void prefetchPlayerCover(Context context, @Nullable String coverArtId) {
        if (coverArtId == null || coverArtId.isEmpty() || Preferences.isDataSavingMode()) return;

        Glide.with(context.getApplicationContext())
                .downloadOnly()
                .load(createUrl(coverArtId, Preferences.getPlayerImageSize()))
                .signature(new ObjectKey(coverArtId))
                .preload();
    }

    /**
     * What every load of a player-size cover asks of Glide: the cache key signature of the cover,
     * the shared disk cache strategy, and the cache only while the data-saving setting is on.
     */
    public static RequestBuilder<Drawable> playerOptions(RequestBuilder<Drawable> request, String coverArtId, boolean dataSaving) {
        RequestBuilder<Drawable> options = request
                .signature(new ObjectKey(coverArtId))
                .diskCacheStrategy(DEFAULT_DISK_CACHE_STRATEGY);
        if (dataSaving) {
            options = options.onlyRetrieveFromCache(true);
        }
        return options;
    }

    /**
     * The player's request for the cover of a song with its album's cover as the fallback: when the
     * song's own cover cannot be loaded (offline and never cached, or the server has none) the
     * album's is. Only the ids differ from the single cover request, the cache keys do not.
     * {@code fallbackCoverArtId} may be null or the same as the primary: then there is no fallback.
     */
    public static RequestBuilder<Drawable> withAlbumFallback(Context context, RequestBuilder<Drawable> primary,
                                                             @Nullable String fallbackCoverArtId, boolean dataSaving) {
        return withAlbumFallback(context, primary, null, fallbackCoverArtId, dataSaving);
    }

    /**
     * As the four-argument form, and when {@code primaryCoverArtId} is given each cover is first
     * tried at the other sizes that may be in the disk cache ({@link CoverFallback}, F-027), so a
     * change of the player cover size does not turn the covers of downloaded songs into
     * placeholders offline. The order is: the primary at the other sizes, then the album's cover at
     * the player size, then the album's at the other sizes.
     */
    public static RequestBuilder<Drawable> withAlbumFallback(Context context, RequestBuilder<Drawable> primary,
                                                             @Nullable String primaryCoverArtId,
                                                             @Nullable String fallbackCoverArtId, boolean dataSaving) {
        int size = Preferences.getPlayerImageSize();
        boolean otherSizes = primaryCoverArtId != null && !primaryCoverArtId.isEmpty();
        List<RequestBuilder<Drawable>> chain = new ArrayList<>();
        if (otherSizes) {
            addOtherSizes(context, chain, primaryCoverArtId, size);
        }
        if (fallbackCoverArtId != null && !fallbackCoverArtId.isEmpty()) {
            chain.add(playerOptions(Glide.with(context).load(createUrl(fallbackCoverArtId, size)),
                    fallbackCoverArtId, dataSaving));
            if (otherSizes) {
                addOtherSizes(context, chain, fallbackCoverArtId, size);
            }
        }
        return chainErrors(primary, chain);
    }

    /** Appends the cache-only requests of {@code coverArtId} at the sizes other than {@code size}. */
    private static void addOtherSizes(Context context, List<RequestBuilder<Drawable>> chain, String coverArtId, int size) {
        for (String url : CoverFallback.fallbackUrls(coverArtId, size)) {
            // Cache only, always: a fallback must never add network traffic.
            chain.add(playerOptions(Glide.with(context).load(url), coverArtId, true));
        }
    }

    /**
     * Makes {@code primary} fall through {@code fallbacks} in order: Glide runs an error request only
     * when the one before it failed, and one request has one error request, so they are nested.
     */
    private static RequestBuilder<Drawable> chainErrors(RequestBuilder<Drawable> primary, List<RequestBuilder<Drawable>> fallbacks) {
        RequestBuilder<Drawable> next = null;
        for (int i = fallbacks.size() - 1; i >= 0; i--) {
            RequestBuilder<Drawable> request = fallbacks.get(i);
            next = next == null ? request : request.error(next);
        }
        return next == null ? primary : primary.error(next);
    }

    public static class Builder {
        private final RequestManager requestManager;
        private String item;
        private String coverArtId;
        private int size;

        private Builder(Context context, String item, ResourceType type, IntSupplier size) {
            this.requestManager = Glide.with(context);

            // A null item makes no request: the fallback (the placeholder of the type) is shown.
            if (item != null) {
                this.coverArtId = item;
                this.size = size.getAsInt();
                this.item = createUrl(item, this.size);
            }

            requestManager.applyDefaultRequestOptions(createRequestOptions(context, item, type));
        }

        /** A thumbnail in a list: the size of the setting for lists. */
        public static Builder from(Context context, String item, ResourceType type) {
            return new Builder(context, item, type, Preferences::getListImageSize);
        }

        /** A large cover on an album, playlist or artist page: the size of the setting for pages. */
        public static Builder fromPage(Context context, String item, ResourceType type) {
            return new Builder(context, item, type, Preferences::getPageImageSize);
        }

        /** The artwork of what is playing, wherever the player shows it: the size of the setting for the player. */
        public static Builder fromPlayer(Context context, String item, ResourceType type) {
            return new Builder(context, item, type, Preferences::getPlayerImageSize);
        }

        public RequestBuilder<Drawable> build() {
            RequestBuilder<Drawable> builder = requestManager
                    .load(item)
                    .transition(DrawableTransitionOptions.withCrossFade());
            if (Preferences.isDataSavingMode()) {
                builder = builder.onlyRetrieveFromCache(true);
            }
            if (coverArtId == null) return builder;

            // F-027: when the request above cannot be served (offline, or cache only), the same cover
            // at another size may be in the disk cache from before a "Cover size" setting changed.
            // Each fallback is cache only, so it never adds network traffic, and takes the same
            // default options (signature, placeholders, transformations) from the manager.
            List<RequestBuilder<Drawable>> chain = new ArrayList<>();
            for (String url : CoverFallback.fallbackUrls(coverArtId, size)) {
                chain.add(requestManager.load(url)
                        .transition(DrawableTransitionOptions.withCrossFade())
                        .onlyRetrieveFromCache(true));
            }
            return chainErrors(builder, chain);
        }
    }
}
