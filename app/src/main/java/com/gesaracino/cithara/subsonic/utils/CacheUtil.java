package com.gesaracino.cithara.subsonic.utils;

import android.util.Log;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.core.network.Reachability;
import com.gesaracino.cithara.subsonic.SubsonicPreferences;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import okhttp3.Cache;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;

public class CacheUtil {
    private static final String TAG = "CacheUtil";

    private int maxAge; // 60 seconds
    private int maxStale; // 60 * 60 * 24 * 30 = 30 days (60 seconds * 60 minutes * 24 hours * 30 days)

    public CacheUtil(int maxAge, int maxStale) {
        this.maxAge = maxAge;
        this.maxStale = maxStale;
    }

    public Interceptor onlineInterceptor = chain -> {
        okhttp3.Response response = chain.proceed(chain.request());
        return response.newBuilder()
                .header("Cache-Control", "public, max-age=" + maxAge)
                .removeHeader("Pragma")
                .build();
    };

    public Interceptor offlineInterceptor = chain -> {
        Request request = chain.request();
        // A form POST (the long writes of WriteTransport) is never stored in or served from the cache,
        // so only-if-cached would answer a synthetic 504 and the write would never be sent: it goes
        // to the network, and fails there if the phone really is offline. Every other request is
        // handled as before, except no-store requests, which must reach the server.
        boolean connected = isConnected();
        if ((!connected || isStoredReadWhileServerIsAway(request)) && !"POST".equals(request.method()) && !request.cacheControl().noStore()) {
            request = request.newBuilder()
                    .header("Cache-Control", "public, only-if-cached, max-stale=" + maxStale)
                    .removeHeader("Pragma")
                    .build();
        }
        return chain.proceed(request);
    };

    // The credential parameters, which leave the cache key (A20).
    private static final String[] CREDENTIAL_PARAMETERS = {"t", "s", "p", "apiKey"};

    // The operations that keep the stored pair and the whole URL as their cache key: ping (the
    // sign-in check reads the pair back from the answered URL, and a wrong password must never be
    // answered from another credential's entry) and the media operations, whose URLs are also built
    // and stored elsewhere (downloads, covers, the streaming cache) with the stored pair. Only
    // stream and download of these are in a Retrofit interface today; the rest are the same rule
    // for an operation that is added later.
    private static final Set<String> UNTOUCHED_OPERATIONS = new HashSet<>(Arrays.asList(
            "ping", "stream", "download", "getCoverArt", "getAvatar", "hls", "hls.m3u8", "getCaptions"));

    /**
     * The application interceptor of A20 (AUTH-010), installed last, after {@link #offlineInterceptor}.
     * For a GET to an API operation it
     * <ul>
     *   <li>sets the cache key to the URL without {@code t}, {@code s}, {@code p} and {@code apiKey}
     *   ({@code cacheUrlOverride}: the request sent keeps its own URL), so the cached answers hold no
     *   credential and survive a new sign-in or a new pair;</li>
     *   <li>in token mode (the request has {@code t} and {@code s}) sends a new salt and its token on
     *   every call, as the specification asks, when {@code pairs} has one; otherwise the stored pair
     *   goes out as before.</li>
     * </ul>
     * Untouched: every other method (a form POST of WriteTransport carries its pair in the body and is
     * never cached) and {@link #UNTOUCHED_OPERATIONS}.
     *
     * @param pairs gives a new pair for a call, or null when this client has no password in memory.
     *              It belongs to the client the interceptor is installed in, so two clients never mix.
     */
    public static Interceptor apiCacheKeyInterceptor(Supplier<SubsonicPreferences.TokenPair> pairs) {
        return chain -> {
            Request request = chain.request();
            HttpUrl url = request.url();
            if (!"GET".equals(request.method()) || isUntouchedOperation(url)) {
                return chain.proceed(request);
            }

            HttpUrl.Builder key = url.newBuilder();
            for (String name : CREDENTIAL_PARAMETERS) {
                key.removeAllQueryParameters(name);
            }
            Request.Builder builder = request.newBuilder().cacheUrlOverride(key.build());

            if (url.queryParameter("t") != null && url.queryParameter("s") != null) {
                SubsonicPreferences.TokenPair pair = pairs.get();
                if (pair != null) {
                    builder.url(url.newBuilder()
                            .setQueryParameter("t", pair.getToken())
                            .setQueryParameter("s", pair.getSalt())
                            .build());
                }
            }
            return chain.proceed(builder.build());
        };
    }

    private static boolean isUntouchedOperation(HttpUrl url) {
        List<String> segments = url.pathSegments();
        return UNTOUCHED_OPERATIONS.contains(operationOf(segments.get(segments.size() - 1)));
    }

    // The empty marker of the one-time eviction, in the no-backup files directory: not a preference,
    // so not in a settings backup, and not restored to another phone.
    private static final String EVICTION_MARKER = "okhttp-api-cache-credential-free";

    // Process-wide: every Retrofit client opens its own Cache on the same directory, so the eviction
    // must run for the first one only, and never again in this process whatever happens below
    // (a marker that cannot be written must not clear the cache at every client). Guarded by the
    // class monitor.
    private static boolean legacyEvictionDone;

    /**
     * Empties the API cache once after the update that took the credentials out of its keys (A20
     * point 5): the entries of the earlier version hold {@code t}, {@code s} or {@code p} in their
     * URL, on disk. The first client built by the new version calls this with its own cache, before
     * it is used; a marker file records that it ran, so a restart does not empty the cache again.
     * Offline mode is cold once after the update and normal after that.
     *
     * Never {@code Cache.delete()}: the cache directory is the root of {@code cacheDir}, shared
     * with other caches; {@code evictAll()} removes the API cache's own entries only.
     */
    public static synchronized void evictCredentialedEntriesOnce(Cache cache) {
        if (legacyEvictionDone) {
            return;
        }
        legacyEvictionDone = true;

        File directory = App.getContext().getNoBackupFilesDir();
        if (directory == null) {
            return;
        }
        File marker = new File(directory, EVICTION_MARKER);
        if (marker.exists()) {
            return;
        }
        try {
            cache.evictAll();
            marker.createNewFile();
        } catch (IOException e) {
            // Not written to the marker: the next process tries again. No URL in the message.
            Log.w(TAG, "The one-time eviction of the API cache failed: " + e.getClass().getSimpleName());
        }
    }


    // Public so a caller can tell an unreachable server from a phone with no network at all. The
    // offline branch above answers a synthetic 504 in that case, which says nothing on its own.
    //
    // The device's usable network, as the connectivity snapshot says (a default network that declares
    // NET_CAPABILITY_INTERNET, whatever its transport: a VPN, a USB tether or a LAN-only Wi-Fi counts,
    // as it does for the offline state), read synchronously (NetworkGraph.connectivitySnapshot());
    // if even that cannot be read the device counts as offline.
    public static boolean isConnected() {
        try {
            return NetworkGraph.connectivitySnapshot() != null;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    // Operations that are read from the network only (saved nowhere else, or saved by a caller that
    // takes the answer as it comes): they may be answered from the HTTP cache while the app is offline
    // because the server is away, as they already are while the phone has no network (SCR-17). Pings
    // (probes), writes, media and cover art are never in it, nor is a request that asks for a fresh
    // answer (no-cache or no-store: the "Fresh" reads); the pulls of screens built from these reads ask the server first through ManualRefresh. getArtistInfo, getArtistInfo2 and
    // getTopSongs are not in it: they have Room copies (library_artist_extras, the saved top songs), so
    // they go to the network and the saved copies cover them when the server is away.
    private static final Set<String> STORED_READ_OPERATIONS = new HashSet<>(Arrays.asList(
            "getMusicFolders", "getIndexes", "getMusicDirectory", "getShares",
            "getPodcasts", "getNewestPodcasts", "getSimilarSongs", "getSimilarSongs2"));

    /**
     * True for a plain GET of a {@link #STORED_READ_OPERATIONS} operation while the active server is
     * marked unreachable (the caller has checked that the device is connected, so this is the
     * {@code OfflineMode.current()} case that is not "no network"). Such a read asks the cache first:
     * the answer is the same whether the phone is in airplane mode or only the server is away. It
     * never counts as the server answering ({@code networkResponse} is null, so the reachability
     * interceptor ignores it), so it cannot end offline mode. Reachability that is still UNKNOWN is no
     * evidence: the read goes to the network, which is how the app learns that the server is away.
     * Reachability is read, not {@code OfflineMode}, so that this request path never builds the offline
     * state (see {@code LibraryRuntime.startPlayFlushOnReconnect}).
     */
    private static boolean isStoredReadWhileServerIsAway(Request request) {
        if (!"GET".equals(request.method())) {
            return false;
        }
        if (request.cacheControl().noStore() || request.cacheControl().noCache()) {
            return false;
        }
        List<String> segments = request.url().pathSegments();
        if (!STORED_READ_OPERATIONS.contains(operationOf(segments.get(segments.size() - 1)))) {
            return false;
        }
        try {
            return NetworkGraph.getServerReachability().getState().getValue() == Reachability.UNREACHABLE;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static String operationOf(String lastSegment) {
        return lastSegment.endsWith(".view") ? lastSegment.substring(0, lastSegment.length() - ".view".length()) : lastSegment;
    }

}
