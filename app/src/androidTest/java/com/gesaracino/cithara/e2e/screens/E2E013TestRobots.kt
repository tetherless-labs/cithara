package com.gesaracino.cithara.e2e.screens

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ReplayGainInfo
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.ReplayGainBundleUtil
import com.gesaracino.cithara.util.StreamingCacheKeyFactory

/*
 * E2E-013: the helpers of the media delivery suite (transcoding, seeking, playback errors) that the shared
 * robots do not have. They live here, in a file of their own, so that the suite adds nothing to
 * `e2e/screens` and `e2e/support` (another end-to-end suite is written at the same time).
 *
 * - [StreamParameters]: what the item that plays asks the server for (format, bitrate, time offset);
 * - [Transport] and [activeTransport]: which of the two sets of settings (Wi-Fi or mobile) the device uses now;
 * - the settings keys of the area, and [writePreferences];
 * - the failure popup (the app's snackbar): [PlayerRobot.popupText], [PlayerRobot.waitForPopup], [PlayerRobot.isPopupShown], [PlayerRobot.tapPopupRetry];
 * - the streaming cache: [streamingCache], [cacheKeyOf], [cachedBytes], [isFullyCached];
 * - [startSongs], [clearQueue], [restartPlaybackService]: playback started without screens, and the service
 *   brought back to a clean start (the preload buffer is read when the player is created);
 * - [DeviceRoot] and [ServerBlocker]: the interruption of the network from inside the emulator.
 *
 * Nothing here puts an address, a user name, a secret or a token in a message: stream parameters keep the
 * names and values of the transcoding query only, and the credential parameters are reported as present
 * or absent, never with their value.
 */

// ---- What the item that plays asks for

/**
 * The transcoding part of a stream address, and which credentials it carries (never their values).
 * [format] and [maxBitRate] are null when the parameter is not there ("let the server decide").
 */
internal data class StreamParameters(
    val format: String?,
    val maxBitRate: String?,
    val timeOffset: String?,
    val hasToken: Boolean,
    val hasSalt: Boolean,
    val hasPlainPassword: Boolean,
) {
    /** True when the request names a format other than the original. */
    val transcoding: Boolean get() = format != null && format != "raw"

    fun describe(): String =
        "format=${format ?: "none"} maxBitRate=${maxBitRate ?: "none"} timeOffset=${timeOffset ?: "none"} " +
            "token=$hasToken salt=$hasSalt plainPassword=$hasPlainPassword"
}

/** The parameters of a stream address, or null for an address that is not a Subsonic stream (a local file). */
internal fun streamParametersOf(uri: Uri?): StreamParameters? {
    if (uri == null || (uri.scheme != "http" && uri.scheme != "https")) return null
    fun has(name: String) = !uri.getQueryParameter(name).isNullOrEmpty()
    return StreamParameters(
        format = uri.getQueryParameter("format"),
        maxBitRate = uri.getQueryParameter("maxBitRate"),
        timeOffset = uri.getQueryParameter("timeOffset"),
        hasToken = has("t"),
        hasSalt = has("s"),
        hasPlainPassword = has("p"),
    )
}

/**
 * What the app builds for the song [id] now, with the settings and the network of this moment: the
 * address `MusicUtil` gives to the player when it queues the song.
 */
internal fun streamParametersFor(id: String): StreamParameters = streamParametersOf(MusicUtil.getStreamUri(id))
    ?: throw AssertionError("the stream address of a song is not an http address")

/**
 * The address of the item that plays, as the controller has it, or null when the controller's copy of
 * the item has none. Never printed.
 */
internal fun PlaybackProbe.currentStreamUri(): Uri? {
    var result: Uri? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val item: MediaItem? = future.get().currentMediaItem
        result = item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri
    }
    return result
}

/** The custom cache key of the item that plays, told by its shape (never the key: it may be an address with the token), or "none"; "unknown" without a local configuration. */
internal fun PlaybackProbe.currentCustomCacheKeyShape(): String {
    var result = "unknown"
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val configuration = future.get().currentMediaItem?.localConfiguration
        result = if (configuration == null) "unknown" else configuration.customCacheKey?.let { shapeOfKey(it) } ?: "none"
    }
    return result
}

/** The replay gain the item that plays carries (what the server reported), or null when it carries none. */
internal fun PlaybackProbe.currentReplayGain(): ReplayGainInfo? {
    var result: ReplayGainInfo? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        result = ReplayGainBundleUtil.fromBundle(future.get().currentMediaItem?.mediaMetadata?.extras)
    }
    return result
}

// ---- The network in use

/** The kind of network the device is on, in the terms of the two sets of streaming settings. */
internal enum class Transport {
    /** Wi-Fi; also Ethernet, Bluetooth and tethering, which the app counts as Wi-Fi. */
    WIFI,

    /** A mobile network: the settings "mobile data" apply. */
    MOBILE,

    /** No active network: the app asks for the original. */
    NONE,
}

/** The transport the app's own rules ([MusicUtil.getActiveTransport]) see now. */
internal fun activeTransport(): Transport = when (MusicUtil.getActiveTransport()) {
    NetworkCapabilities.TRANSPORT_CELLULAR -> Transport.MOBILE
    -1 -> Transport.NONE
    else -> Transport.WIFI
}

/** True when Android counts the active network as metered (a mobile network does). */
internal fun isActiveNetworkMetered(): Boolean {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    return context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
}

// ---- Settings

/** The keys of the settings of area MEDIA (`global_preferences.xml`). */
internal object MediaSettings {
    const val FORMAT_WIFI = "audio_transcode_format_wifi"
    const val BITRATE_WIFI = "max_bitrate_wifi"
    const val FORMAT_MOBILE = "audio_transcode_format_mobile"
    const val BITRATE_MOBILE = "max_bitrate_mobile"
    const val SERVER_DECIDES = "audio_transcode_priority"
    const val CACHE_SIZE = "streaming_cache_size"
    const val PRECACHE_TRACKS = "precache_tracks_count"
    const val PRECACHE_WIFI_ONLY = "precache_wifi_only"
    const val PRELOAD_BUFFER = "song_preload_buffer"
    const val WIFI_ONLY = "wifi_only"
    const val REPLAY_GAIN_MODE = "replay_gain_mode"

    /** The key of the format setting of the network in use. */
    fun formatKey(transport: Transport) = if (transport == Transport.MOBILE) FORMAT_MOBILE else FORMAT_WIFI

    /** The key of the bitrate setting of the network in use. */
    fun bitrateKey(transport: Transport) = if (transport == Transport.MOBILE) BITRATE_MOBILE else BITRATE_WIFI
}

/** Writes string settings (the list settings keep their values as text) and boolean ones, in one commit. */
internal fun writePreferences(vararg values: Pair<String, Any>) {
    val editor = App.getInstance().preferences.edit()
    for ((key, value) in values) {
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is String -> editor.putString(key, value)
            else -> throw IllegalArgumentException("a setting of type ${value.javaClass.simpleName}")
        }
    }
    editor.commit()
}

// ---- The failure popup

/**
 * The text of the popup that tells a song did not play (the app's snackbar, `snackbar_text`), or null when no bar is on
 * screen. The bar lasts about 5 s (`ActionFeedback.UNDO_DURATION_MS`): wait for it from just before the moment the
 * failure is expected, never long after.
 */
internal fun PlayerRobot.popupText(): String? =
    runCatching { Ui.device.findObject(Ui.id("snackbar_text"))?.text }.getOrNull()

/** Waits for the failure popup and returns its text. */
internal fun PlayerRobot.waitForPopup(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): String {
    var text = ""
    Ui.until("the failure popup", timeoutMs) {
        text = popupText().orEmpty()
        text.isNotBlank()
    }
    return text
}

/** True when a popup bar is on screen. */
internal fun PlayerRobot.isPopupShown(): Boolean = popupText() != null

/** True when the popup's Retry button is on screen. */
internal fun PlayerRobot.isPopupRetryShown(): Boolean = Ui.isShown(Ui.id("snackbar_action"))

/** Taps Retry on the popup. */
internal fun PlayerRobot.tapPopupRetry(): PlayerRobot {
    Ui.tap("Retry on the popup", Ui.id("snackbar_action"))
    return this
}

// ---- The streaming cache

/** The player's streaming cache (the one the player reads through). */
internal fun streamingCache(): Cache =
    DownloadUtil.getStreamingCacheForPreload(InstrumentationRegistry.getInstrumentation().targetContext)

/** The key under which the player stores the song [id] for the transcoding [parameters] (server, id, bitrate, format, offset). */
internal fun cacheKeyOf(uri: Uri): String = StreamingCacheKeyFactory().buildCacheKey(DataSpec.Builder().setUri(uri).build())

/** How many bytes of the item with this key the cache holds from its start (contiguous). */
internal fun cachedBytes(key: String): Long {
    val cache = streamingCache()
    val length = androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(key))
    return cache.getCachedBytes(key, 0, if (length == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE / 2 else length)
}

/** True when the cache holds the whole item with this key (its length is known and every byte is there). */
internal fun isFullyCached(key: String): Boolean {
    val cache = streamingCache()
    val length = androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(key))
    return length != C.LENGTH_UNSET.toLong() && length > 0 && cache.isCached(key, 0, length)
}

/**
 * The shape of a cache key without its values: a key that is an address (it carries the account's token) is told as "an
 * address with these parameters", never shown; the key the app means to use (`server|id|bitrate|format|offset`) as its parts'
 * count and its bitrate and format.
 */
internal fun shapeOfKey(key: String): String {
    val uri = Uri.parse(key)
    if (uri.scheme == "http" || uri.scheme == "https") {
        return "an address with the parameters ${uri.queryParameterNames.sorted()}"
    }
    val parts = key.split('|')
    return if (parts.size == 5) "server|id|bitrate=${parts[2]}|format=${parts[3]}|offset=${parts[4]}" else "a key of ${parts.size} parts"
}

/** The id of the song a cache key is for, whatever the shape of the key (the app's `server|id|bitrate|format|offset`, or an address). */
private fun songIdOfKey(key: String): String? {
    val uri = Uri.parse(key)
    if (uri.scheme == "http" || uri.scheme == "https") return uri.getQueryParameter("id")
    val parts = key.split('|')
    return if (parts.size == 5) parts[1] else null
}

/** Every key of the streaming cache that is for the song [id]. */
internal fun keysOfSong(id: String): List<String> = streamingCache().keys.filter { songIdOfKey(it) == id }

/** The most bytes of the song [id] that any of its entries holds from the start (0 when it has none). */
internal fun songCachedBytes(id: String): Long = keysOfSong(id).maxOfOrNull { cachedBytes(it) } ?: 0L

/** True when some entry of the cache holds the whole song [id]. */
internal fun isSongFullyCached(id: String): Boolean = keysOfSong(id).any { isFullyCached(it) }

/** The state of the cache for one song, in numbers: for a failure message. */
internal fun describeSongInCache(id: String): String {
    val keys = keysOfSong(id)
    return "the cache holds ${streamingCache().keys.size} items; ${keys.size} are for this song (${keys.joinToString { shapeOfKey(it) + " " + cachedBytes(it) + " bytes" }})"
}

/** The state of the cache for one key, in numbers: for a failure message. */
internal fun describeCache(key: String): String {
    val cache = streamingCache()
    val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
    return "the cache holds ${cache.keys.size} items (${cache.keys.joinToString { shapeOfKey(it) }}); this one (${shapeOfKey(key)}): ${cachedBytes(key)} bytes of " +
        if (length == C.LENGTH_UNSET.toLong()) "an unknown length" else "$length"
}

/** Removes everything from the streaming cache. */
internal fun emptyStreamingCache() {
    val cache = streamingCache()
    for (key in cache.keys.toList()) cache.removeResource(key)
}

// ---- Playback without screens

/** Starts a queue of [songs] on the player through the app's own entry point (the main thread owns the controller). */
internal fun startSongs(probe: PlaybackProbe, songs: List<Child>, index: Int = 0) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        MediaManager.startQueue(probe.future, ArrayList(songs), index)
    }
}

/**
 * The queue item the app makes for [song], with the credential of its stream address replaced by one the server will
 * not accept (the token, or the plain password of Legacy sign-in). The account's settings are not touched, so the
 * app's other requests (covers, the server's profile, the queue's saving) go on with the right credentials and only the
 * stream is refused: a wrong password in the settings turns every cover request into a failed sign-in, and a server
 * locks the account after a few.
 */
internal fun itemWithRefusedCredentials(song: Child): MediaItem {
    val item = MappingUtil.mapMediaItem(song)
    val address = item.requestMetadata.mediaUri ?: throw AssertionError("the item has no stream address")
    val builder = address.buildUpon().clearQuery()
    var replaced = false
    for (name in address.queryParameterNames) {
        val value = address.getQueryParameter(name)
        if (name == "t" || name == "p") {
            builder.appendQueryParameter(name, if (name == "t") "0".repeat(32) else "not-the-password")
            replaced = true
        } else {
            builder.appendQueryParameter(name, value)
        }
    }
    check(replaced) { "the stream address carries neither a token nor a password" }
    val refused = builder.build()
    return item.buildUpon()
        .setUri(refused)
        .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(refused).build())
        .build()
}

/** Plays one queue item on the player, as a start of playback does (replaces the queue, prepares, plays). */
internal fun startItem(probe: PlaybackProbe, item: MediaItem) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val browser = probe.future.get()
        browser.setMediaItem(item)
        browser.prepare()
        browser.play()
    }
}

/** Moves the player to the item at [index] of its queue (a tap on a row of the queue does this). */
internal fun jumpToItem(probe: PlaybackProbe, index: Int) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync { probe.future.get().seekToDefaultPosition(index) }
}

/** Stops the player and empties its queue, and waits for it: the next queue starts from a player with no error. */
internal fun clearQueue(probe: PlaybackProbe) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val browser = probe.future.get()
        browser.stop()
        browser.clearMediaItems()
    }
    Ui.until("the queue to be empty", Ui.ACTION_TIMEOUT_MS) { probe.snapshot().itemCount == 0 }
}

/** True when the playback service of the app is running. */
@Suppress("DEPRECATION") // getRunningServices still lists the app's own services.
internal fun isPlaybackServiceRunning(): Boolean {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    return manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == MediaService::class.java.name }
}

/**
 * Stops the playback service and waits until it is gone, so that the next controller starts a new one
 * (the song preload buffer is read when the player is created). Close every controller and screen
 * of the app first. Returns false when the service did not stop in [timeoutMs].
 */
internal fun restartPlaybackService(timeoutMs: Long = 15_000): Boolean {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    context.stopService(Intent(context, MediaService::class.java))
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (isPlaybackServiceRunning()) {
        if (SystemClock.elapsedRealtime() > deadline) return false
        Thread.sleep(100)
    }
    return true
}

// ---- The network, from inside the emulator

/**
 * Runs a command as root on the emulator through `su` (an emulator image that allows it for the shell
 * user: the emulator images with Google APIs do). The instrumentation's shell is the `shell` user, which
 * cannot change the firewall by itself. Never used with anything that carries a secret.
 */
internal object DeviceRoot {
    /**
     * The standard output of `su 0 <command>`. The instrumentation's shell does not interpret the line (it
     * splits it at the spaces), so the command has no quotes, pipes or `$?`; its errors go to the standard
     * error, which is not read, so a caller decides by what the command lists, not by what it says.
     */
    fun run(command: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val descriptor: ParcelFileDescriptor = automation.executeShellCommand(rootShellLine("su 0 $command"))
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream -> stream.readBytes().toString(Charsets.UTF_8) }
    }

    /** True when the shell can run commands as root and the firewall tool is there (it lists the policy of the output chain). */
    fun canChangeTheFirewall(): Boolean = runCatching { run("iptables -S OUTPUT").contains("-P OUTPUT") }.getOrDefault(false)

    /**
     * True when the kernel has the `connbytes` match (a rule that acts on the bytes a connection has carried). The Android 7.0
     * emulator's kernel (3.18) has not: iptables answers "No chain/target/match by that name". Tried with a rule for an address
     * of the documentation range (TEST-NET-1) that no traffic uses, and taken out again.
     */
    fun canMatchConnectionBytes(): Boolean = runCatching {
        val rule = "OUTPUT -p tcp -d 192.0.2.1 --dport 9 -m connbytes --connbytes 1: --connbytes-dir reply --connbytes-mode bytes -j REJECT --reject-with tcp-reset"
        run("iptables -w -I $rule")
        val added = run("iptables -S OUTPUT").contains("192.0.2.1")
        var guard = 0
        while (run("iptables -S OUTPUT").contains("192.0.2.1") && guard++ < 5) run("iptables -w -D $rule")
        added
    }.getOrDefault(false)
}

/**
 * A firewall rule on the emulator that refuses the TCP connections to one server port with a reset,
 * which also ends a connection that is open. [block] puts the rule in, [unblock] takes it out, and does
 * nothing when it is not there: a test calls [unblock] in a `finally`, and again in its teardown.
 */
internal class ServerBlocker(private val host: String, private val port: Int) {
    private val rule = "OUTPUT -p tcp -d $host --dport $port -j REJECT --reject-with tcp-reset"

    /** Puts the rule in. Fails when the list of the chain does not show it afterwards. */
    fun block() {
        if (isBlocking()) return
        DeviceRoot.run("iptables -I $rule")
        check(isBlocking()) { "the firewall rule was not added" }
    }

    /** How long the server took to answer a connection again after the last [unblock], in ms (null: it did not, or no rule was in). */
    var recoveredAfterMs: Long? = null
        private set

    /**
     * Takes the rule out, as many times as it is in the chain, and waits (up to [waitMs]) until a connection to the server's
     * port is accepted again: the next test must not start while the server cannot be reached.
     */
    fun unblock(waitMs: Long = 60_000) {
        var removed = false
        repeat(MAX_RULES) {
            if (isBlocking()) {
                DeviceRoot.run("iptables -D $rule")
                removed = true
            }
        }
        if (!removed) return
        val begin = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - begin < waitMs) {
            if (accepts()) {
                recoveredAfterMs = SystemClock.elapsedRealtime() - begin
                return
            }
            Thread.sleep(250)
        }
    }

    private fun accepts(): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, port), 2_000) }
        true
    } catch (_: java.io.IOException) {
        false
    }

    /** True when the chain lists a rule that rejects the connections to the server's port. */
    fun isBlocking(): Boolean = DeviceRoot.run("iptables -S OUTPUT").lineSequence()
        .any { it.contains("--dport $port") && it.contains("REJECT") && it.contains(host) }

    private companion object {
        const val MAX_RULES = 5
    }
}
