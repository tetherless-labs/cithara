package com.gesaracino.cithara.glide;

import androidx.annotation.Nullable;

import java.util.List;

import okhttp3.HttpUrl;

/**
 * Disk-cache key for Subsonic cover art, based on what identifies the image bytes
 * (server + cover art id + requested size) instead of the full request URL.
 *
 * The full URL is a bad key: it carries the auth parameters (salt/token change on every
 * login) and whichever of the two server addresses (local vs public) is in use, so covers
 * seen online miss the cache offline after a re-login or an address switch. Navidrome serves
 * cover art as immutable per id and size, so the shorter key cannot show outdated artwork.
 * Mirrors {@link com.gesaracino.cithara.util.StreamingCacheKeyFactory}.
 */
public final class CoverArtCacheKey {
    private static final String PREFIX = "cover|";
    private static final String ORIGINAL_SIZE = "orig";

    private CoverArtCacheKey() {
    }

    /**
     * @param url            the full request URL, as built by {@link CustomGlideRequest#createUrl}
     * @param serverId       the id of the current server, empty or null when there is no session
     * @param currentBaseUrl the current client's base URL (ends with "/rest/"); a URL that does
     *                       not start with it is not one of ours (e.g. a radio station cover
     *                       pointing at another server) and must keep its URL-based key
     * @return {@code cover|serverId|id|size}, or null when the URL-based key must be used
     */
    @Nullable
    public static String coverArtCacheKey(@Nullable String url, @Nullable String serverId, @Nullable String currentBaseUrl) {
        if (url == null || serverId == null || serverId.isEmpty()
                || currentBaseUrl == null || currentBaseUrl.isEmpty()
                || !url.startsWith(currentBaseUrl)) {
            return null;
        }

        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) return null;

        List<String> segments = parsed.pathSegments();
        int count = segments.size();
        if (count < 2 || !"getCoverArt".equals(segments.get(count - 1)) || !"rest".equals(segments.get(count - 2))) {
            return null;
        }

        String id = parsed.queryParameter("id");
        if (id == null || id.isEmpty()) return null;

        String size = parsed.queryParameter("size");
        if (size == null || size.isEmpty()) size = ORIGINAL_SIZE;

        return PREFIX + serverId + "|" + id + "|" + size;
    }
}
