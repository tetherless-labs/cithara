package com.gesaracino.cithara.subsonic.utils;

import android.util.Log;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.core.network.Reachability;
import com.gesaracino.cithara.subsonic.SubsonicPreferences;
import com.gesaracino.cithara.subsonic.profile.ServerPolicies;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import okhttp3.Cache;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okio.BufferedSource;
import okio.GzipSource;
import okio.Okio;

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

    // Process-wide: the eviction runs for the first cache of the process only, and never again in
    // this process whatever happens below (a marker that cannot be written must not clear the cache
    // again). Guarded by the class monitor.
    private static boolean legacyEvictionDone;

    /**
     * Empties the API cache once after the update that took the credentials out of its keys (A20
     * point 5): the entries of the earlier version hold {@code t}, {@code s} or {@code p} in their
     * URL, on disk. {@code RetrofitClient} calls this with the cache of the process when it creates
     * it, before any client has it; a marker file records that it ran, so a restart does not empty
     * the cache again.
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
    // answer (no-cache or no-store: the "Fresh" reads). The pulls of screens built from these reads use the
    // Fresh reads, so they are sent whenever the device has a network. getArtistInfo, getArtistInfo2 and
    // getTopSongs are not in it: they have Room copies (library_artist_extras, the saved top songs), so
    // they go to the network and the saved copies cover them when the server is away.
    private static final Map<String, StoredList> STORED_READ_OPERATIONS = new HashMap<>();

    static {
        STORED_READ_OPERATIONS.put("getMusicFolders", new StoredList("musicFolders", null));
        STORED_READ_OPERATIONS.put("getIndexes", new StoredList("indexes", null));
        STORED_READ_OPERATIONS.put("getMusicDirectory", new StoredList("directory", null));
        STORED_READ_OPERATIONS.put("getShares", new StoredList("shares", "share"));
        STORED_READ_OPERATIONS.put("getPodcasts", new StoredList("podcasts", "channel"));
        STORED_READ_OPERATIONS.put("getNewestPodcasts", new StoredList("newestPodcasts", "episode"));
        STORED_READ_OPERATIONS.put("getSimilarSongs", new StoredList("similarSongs", null));
        STORED_READ_OPERATIONS.put("getSimilarSongs2", new StoredList("similarSongs2", null));
    }

    /** Where an answer holds its list: the container and, where the readers refuse it sent as null, the list in it. */
    private static final class StoredList {
        final String container;
        final String list;

        StoredList(String container, String list) {
            this.container = container;
            this.list = list;
        }
    }

    /**
     * A network interceptor: a refresh that fails does not replace the stored copy. It concerns only a GET of a
     * {@link #STORED_READ_OPERATIONS} read that asks for a fresh answer and lets it be kept ({@code no-cache} without
     * {@code no-store}). An answer without a usable list, a redirect included, is marked {@code no-store}, so the
     * cache does not keep it; its status, its other headers and its body reach the caller as they came, and a redirect
     * is followed as before. Every other request and answer passes untouched and is not read here. A plain read is not
     * concerned: its failed answer can still replace the copy.
     *
     * The operation and its parameters are read from the address the answer would be kept under ({@code
     * cacheUrlOverride}), which the request of a followed redirect keeps: a redirect to another page is judged as the
     * read it answers.
     */
    public static final Interceptor failedRefreshInterceptor = chain -> {
        Request request = chain.request();
        okhttp3.Response response = chain.proceed(request);
        if (!"GET".equals(request.method()) || !request.cacheControl().noCache() || request.cacheControl().noStore()) {
            return response;
        }
        HttpUrl keptUnder = request.cacheUrlOverride() != null ? request.cacheUrlOverride() : request.url();
        List<String> segments = keptUnder.pathSegments();
        StoredList stored = STORED_READ_OPERATIONS.get(operationOf(segments.get(segments.size() - 1)));
        if (stored == null || holdsList(response, keptUnder, stored)) {
            return response;
        }
        return response.newBuilder().header("Cache-Control", "no-store").build();
    };

    // Looks at a copy of the body (compressed, as it came off the network); the caller's body is not consumed.
    private static boolean holdsList(okhttp3.Response response, HttpUrl url, StoredList stored) {
        if (response.code() != 200) {
            return false;
        }
        try (BufferedSource body = response.peekBody(Long.MAX_VALUE).source();
             BufferedSource text = "gzip".equalsIgnoreCase(response.header("Content-Encoding"))
                     ? Okio.buffer(new GzipSource(body)) : body) {
            JsonObject envelope = JsonParser.parseString(text.readUtf8()).getAsJsonObject().getAsJsonObject("subsonic-response");
            JsonObject container = envelope.getAsJsonObject(stored.container);
            if (!ResponseStatus.OK.equals(envelope.get("status").getAsString()) || container == null) {
                return false;
            }
            if (isSentAsNull(container, stored.list)) {
                // A podcast list sent as null holds nothing; it is usable where the server that answered sends its
                // empty list so.
                return isPodcastList(stored) && ServerPolicies.INSTANCE.sendsEmptyPodcastListsAsNull(serverType(envelope));
            }
            // A podcast read with episodes is refused for a channel whose episode list is null.
            if ("true".equals(url.queryParameter("includeEpisodes")) && container.has(stored.list)) {
                for (JsonElement channel : container.getAsJsonArray(stored.list)) {
                    if (isSentAsNull(channel.getAsJsonObject(), "episode")) {
                        return false;
                    }
                }
            }
            return true;
        } catch (IOException | RuntimeException e) {
            // Cut off, not compressed as announced, not JSON or not of this shape: the caller fails on it itself.
            return false;
        }
    }

    private static boolean isPodcastList(StoredList stored) {
        return "channel".equals(stored.list) || "episode".equals(stored.list);
    }

    /** The {@code type} the server names itself with in an answer, or null. */
    private static String serverType(JsonObject envelope) {
        JsonElement type = envelope.get("type");
        return type != null && type.isJsonPrimitive() ? type.getAsString() : null;
    }

    private static boolean isSentAsNull(JsonObject object, String member) {
        JsonElement value = member == null ? null : object.get(member);
        return value != null && value.isJsonNull();
    }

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
        if (!STORED_READ_OPERATIONS.containsKey(operationOf(segments.get(segments.size() - 1)))) {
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
