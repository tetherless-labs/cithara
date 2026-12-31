package com.gesaracino.cithara.util

import android.content.SharedPreferences
import androidx.annotation.Keep
import android.util.Log
import androidx.core.content.edit
import androidx.media3.common.Player
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken


object Preferences {
    // Safe readers: a stored value that is malformed or of the wrong type (a bad backup, an older
    // version) gives the default instead of crashing the caller.
    private fun intFromString(key: String, default: Int): Int =
        runCatching { App.getInstance().preferences.getString(key, null) }.getOrNull()?.toIntOrNull() ?: default

    private fun longFromString(key: String, default: Long): Long =
        runCatching { App.getInstance().preferences.getString(key, null) }.getOrNull()?.toLongOrNull() ?: default

    private fun intOrDefault(key: String, default: Int): Int =
        try {
            App.getInstance().preferences.getInt(key, default)
        } catch (_: ClassCastException) {
            default
        }

    const val THEME = "theme"
    const val UPNP_ENABLED = "upnp_enabled"
    const val LAN_REMOTE_ENABLED = "lan_remote_enabled"
    const val SERVER_LOG_ENABLED = "server_log_enabled"
    const val DARK_THEME_BLACK = "dark_theme_black"
    const val COLOR_ACCENT = "color_accent"
    const val DYNAMIC_COLOR_ACCENT = "dynamic_color_accent"
    internal const val SERVER = "server"
    internal const val USER = "user"
    internal const val PASSWORD = "password"
    internal const val TOKEN = "token"
    private const val SALT = "salt"
    private const val LOW_SECURITY = "low_security"
    private const val CLIENT_CERT = "client_cert"
    private const val CUSTOM_HEADERS = "custom_headers"
    const val SERVER_ID = "server_id"
    private const val OPEN_SUBSONIC = "open_subsonic"
    private const val OPEN_SUBSONIC_EXTENSIONS = "open_subsonic_extensions"
    /**
     * Keys that belonged to the retired local-address feature (a second server address the app
     * probed and switched to). Nothing reads them any more; [removeRetiredAddressKeys] deletes them.
     */
    private val RETIRED_ADDRESS_KEYS = listOf("local_address", "in_use_server_address", "next_server_switch")
    private const val SESSION_UNVERIFIED = "session_unverified"
    private const val DOWNLOAD_RETRY_RUNS = "download_retry_runs:"
    private const val PLAYBACK_SPEED = "playback_speed"
    private const val PLAYBACK_SPEED_PITCH = "playback_speed_pitch"
    private const val PLAYBACK_SPEED_MANUAL_PITCH = "playback_speed_manual_pitch"
    private const val PLAYBACK_SPEED_MANUAL_PITCH_VALUE = "playback_speed_manual_pitch_value"
    private const val BITRATE_VISIBLE = "bitrate_visible"
    private const val TRACK_NUMBER_VISIBLE = "track_number_visible"
    private const val ALBUM_YEAR_VISIBLE = "album_year_visible"
    const val SKIP_SILENCE = "skip_silence"
    private const val SHUFFLE_MODE = "shuffle_mode"
    private const val REPEAT_MODE = "repeat_mode"
    private const val IMAGE_CACHE_SIZE = "image_cache_size"
    private const val STREAMING_CACHE_SIZE = "streaming_cache_size"
    private const val LANDSCAPE_ITEMS_PER_ROW = "landscape_items_per_row"
    private const val ENABLE_DRAWER_ON_PORTRAIT = "enable_drawer_on_portrait"
    private const val HIDE_BOTTOM_NAVBAR_ON_PORTRAIT = "hide_bottom_navbar_on_portrait"
    const val IMAGE_SIZE_LIST = "image_size_list"
    const val IMAGE_SIZE_PAGE = "image_size_page"
    const val IMAGE_SIZE_PLAYER = "image_size_player"

    /**
     * The single cover size setting that the three above replaced. It is no longer on the Settings
     * screen; [ImageSizeMigration] reads it once and removes it, and nothing else touches it.
     */
    const val LEGACY_IMAGE_SIZE = "image_size"
    private const val MAX_BITRATE_WIFI = "max_bitrate_wifi"
    private const val MAX_BITRATE_MOBILE = "max_bitrate_mobile"
    private const val AUDIO_TRANSCODE_FORMAT_WIFI = "audio_transcode_format_wifi"
    private const val AUDIO_TRANSCODE_FORMAT_MOBILE = "audio_transcode_format_mobile"
    private const val WIFI_ONLY = "wifi_only"
    private const val DOWNLOAD_WIFI_ONLY = "download_wifi_only"
    private const val DOWNLOAD_DATABASE_REPAIRED = "download_database_repaired_version"
    private const val DOWNLOAD_REPAIR_ATTEMPTS = "download_repair_attempts"
    private const val ALBUM_ARTIST_BACKFILLED = "album_artist_backfilled_version"
    private const val ALBUM_ARTIST_ATTEMPTS = "album_artist_backfill_attempts"
    private const val ALBUM_ARTIST_ATTEMPTS_VERSION = "album_artist_backfill_attempts_version"
    const val DATA_SAVING_MODE = "data_saving_mode"
    const val LIBRARY_BACKGROUND_REFRESH = "library_background_refresh"
    const val LIBRARY_BACKGROUND_REFRESH_UNMETERED_ONLY = "library_background_refresh_unmetered_only"

    /**
     * The schedule the background sync controller applied, `"<serverId>|<networkType>"`. Internal
     * state: it is deliberately not declared in `global_preferences.xml`, so backups do not export it.
     */
    const val LIBRARY_SYNC_APPLIED_SPEC = "library_sync_applied_spec"

    /**
     * Whether the notification permission was already requested for downloads. Internal state: it is
     * deliberately not declared in `global_preferences.xml`, so backups do not export it.
     */
    const val NOTIFICATION_PERMISSION_ASKED = "notification_permission_asked"

    /**
     * Time of the newest process exit already judged for the "Android stopped the music" notice.
     * Internal state: it is deliberately not declared in `global_preferences.xml`, so backups do not
     * export it.
     */
    const val BACKGROUND_STOP_CHECKED_AT = "background_stop_checked_at"

    /**
     * The keys (`serverId|operationId|revision`) of the app-wide messages already shown for a refused rating or a
     * queue conflict, newest last, as a JSON list the caller bounds. Internal state: it is deliberately not
     * declared in `global_preferences.xml`, so backups do not export it.
     */
    const val SHOWN_ATTENTION_KEYS = "shown_attention_keys"
    private const val SYNC_STARRED_ARTISTS_FOR_OFFLINE_USE = "sync_starred_artists_for_offline_use"
    private const val SYNC_STARRED_ALBUMS_FOR_OFFLINE_USE = "sync_starred_albums_for_offline_use"
    private const val SYNC_STARRED_TRACKS_FOR_OFFLINE_USE = "sync_starred_tracks_for_offline_use"
    private const val QUEUE_SYNCING = "queue_syncing"
    private const val ROUNDED_CORNER = "rounded_corner"
    private const val ROUNDED_CORNER_SIZE = "rounded_corner_size"
    private const val PODCAST_SECTION_VISIBILITY = "podcast_section_visibility"
    private const val RADIO_SECTION_VISIBILITY = "radio_section_visibility"
    private const val AUTO_DOWNLOAD_LYRICS = "auto_download_lyrics"
    private const val MUSIC_DIRECTORY_SECTION_VISIBILITY = "music_directory_section_visibility"
    private const val REPLAY_GAIN_MODE = "replay_gain_mode"
    private const val REPLAY_GAIN_PREVENT_CLIPPING = "replay_gain_prevent_clipping"
    private const val LOUDNESS_PREAMP = "loudness_preamp"
    private const val AUDIO_TRANSCODE_PRIORITY = "audio_transcode_priority"
    private const val STREAMING_CACHE_STORAGE = "streaming_cache_storage"
    private const val DOWNLOAD_STORAGE = "download_storage"
    private const val DOWNLOAD_DIRECTORY_URI = "download_directory_uri"
    private const val DEFAULT_DOWNLOAD_VIEW_TYPE = "default_download_view_type"
    private const val AUDIO_TRANSCODE_DOWNLOAD = "audio_transcode_download"
    private const val AUDIO_TRANSCODE_DOWNLOAD_PRIORITY = "audio_transcode_download_priority"
    private const val MAX_BITRATE_DOWNLOAD = "max_bitrate_download"
    private const val AUDIO_TRANSCODE_FORMAT_DOWNLOAD = "audio_transcode_format_download"
    private const val SHARE = "share"
    private const val SCROBBLING = "scrobbling"
    private const val SONG_PRELOAD_BUFFER = "song_preload_buffer"
    private const val PRECACHE_TRACKS_COUNT = "precache_tracks_count"
    private const val PRECACHE_WIFI_ONLY = "precache_wifi_only"
    private const val SKIP_MIN_STAR_RATING = "skip_min_star_rating"
    private const val MIN_STAR_RATING = "min_star_rating"
    private const val ALWAYS_ON_DISPLAY = "always_on_display"
    private const val AUDIO_QUALITY_PER_ITEM = "audio_quality_per_item"
    private const val HOME_SECTOR_LIST = "home_sector_list"
    private const val SONG_RATING_PER_ITEM = "song_rating_per_item"
    private const val RATING_PER_ITEM = "rating_per_item"
    private const val CONTINUOUS_PLAY = "continuous_play"
    private const val NUMBER_TRACKS_KEEP_IN_QUEUE = "number_tracks_keep_in_queue"
    private const val FALLBACK_TO_RANDOM_TRACKS = "fallback_to_random_tracks"
    private const val LAST_INSTANT_MIX = "last_instant_mix"
    private const val ALLOW_PLAYLIST_DUPLICATES = "allow_playlist_duplicates"
    private const val HOME_SORT_PLAYLISTS = "home_sort_playlists"
    private const val DEFAULT_HOME_SORT_PLAYLISTS_SORT_ORDER = Constants.PLAYLIST_ORDER_BY_NAME
    private const val SELECTED_EQUALIZER = "selected_equalizer"
    // Public because the settings backup carries them (they are not on the Settings screen's XML).
    const val EQUALIZER_ENABLED = "equalizer_enabled"
    const val EQUALIZER_BAND_LEVELS = "equalizer_band_levels"
    const val PARAMETRIC_EQ_PROFILE = "parametric_eq_profile"
    const val PARAMETRIC_EQ_NAME = "parametric_eq_name"
    private const val MINI_SHUFFLE_BUTTON_VISIBILITY = "mini_shuffle_button_visibility"
    private const val CUSTOM_COMMAND_FIRST_BUTTON = "custom_command_first_button"
    private const val CUSTOM_COMMAND_SECOND_BUTTON = "custom_command_second_button"
    private const val ALBUM_DETAIL = "album_detail"
    private const val ALBUM_SORT_ORDER = "album_sort_order"
    private const val DEFAULT_ALBUM_SORT_ORDER = Constants.ALBUM_ORDER_BY_NAME
    private const val ARTIST_SORT_BY_ALBUM_COUNT= "artist_sort_by_album_count"
    private const val SORT_SEARCH_CHRONOLOGICALLY= "sort_search_chronologically"
    private const val ARTIST_DISPLAY_BIOGRAPHY= "artist_display_biography"
    const val NETWORK_PING_TIMEOUT = "network_ping_timeout_base"
    const val PING_TIMEOUT_MIN_SECONDS = 1
    const val PING_TIMEOUT_MAX_SECONDS = 60
    private const val PING_TIMEOUT_DEFAULT_SECONDS = 2
    
    private const val TILE_SIZE = "tile_size"
    private const val AA_ALBUM_VIEW = "androidauto_album_view"
	private const val AA_HOME_VIEW = "androidauto_home_view"
    private const val AA_PLAYLIST_VIEW = "androidauto_playlist_view"
    private const val AA_PODCAST_VIEW = "androidauto_podcast_view"
    private const val AA_RADIO_VIEW = "androidauto_radio_view"
	private const val AA_FIRST_TAB = "androidauto_first_tab"
	private const val AA_SECOND_TAB = "androidauto_second_tab"
	private const val AA_THIRD_TAB = "androidauto_third_tab"
	private const val AA_FOURTH_TAB = "androidauto_fourth_tab"
    private const val AA_SHUFFLE_GENRE_SONGS = "androidauto_shuffle_genre_songs"
    private const val AA_STARRED_FOR_MADE_FOR_YOU ="androidauto_starred_for_made_for_you"
    private const val DARK_THEME_STYLE = "dark_theme_style"
    private const val AA_SHUFFLE_STARRED_TRACKS = "androidauto_shuffle_starred_tracks"
    private const val AA_SHUFFLE_PLAYLISTS = "androidauto_shuffle_playlists"
    private const val AA_SHUFFLE_DOWNLOADED_TRACKS = "androidauto_shuffle_downloaded_tracks"
    private const val ACTIVE_MUSIC_FOLDER_ID = "active_music_folder_id"

    const val MUSIC_FOLDER_ALL = "default"

    /*
     * Durable per-song resume points, kept outside the queue table because the queue is
     * rebuilt/emptied on every track switch (single-item timeline), which would otherwise wipe
     * saved positions. Each entry also carries enough metadata to render a "Continue listening"
     * overview without server lookups.
     */
    private const val RESUME_POINTS = "resume_points"
    private const val RESUME_SERVER_CHANGES = "resume_server_changes"
    private const val RESUME_IDENTITIES = "resume_library_identities"

    // Cap each server independently so a different server's writes cannot evict its points.
    private const val MAX_RESUME_POINTS = 200

    // Stored as Gson JSON: @Keep stops R8 from renaming the fields, so saved points keep reading
    // the same across releases.
    @Keep
    data class ResumePoint @JvmOverloads constructor(
        val id: String,
        val position: Long,
        val title: String?,
        val album: String?,
        val artist: String?,
        val albumId: String?,
        val coverArtId: String?,
        // Media type (podcast/audiobook/...) so a card-resumed item is re-queued with the
        // same resumability it had when the point was saved (see isResumable in MediaManager).
        val type: String?,
        val timestamp: Long,
        // Length of the item, for the progress bar of the Continue listening card; 0 when it is
        // not known (points saved before this field existed read as 0).
        val durationMs: Long = 0L,
        val serverId: String? = null,
        val pending: Boolean = false,
        val uploadToken: String? = null,
        val bookmarkId: String? = null,
        val libraryFingerprint: String? = null,
        val recoveredLegacyToken: Boolean = false,
    )

    /** Local writes have a unique token so an older upload cannot acknowledge a newer write. */
    @JvmStatic
    @Synchronized
    @JvmOverloads
    fun saveResumePoint(id: String, position: Long, title: String?, album: String?, artist: String?, albumId: String?, coverArtId: String?, type: String?, durationMs: Long, bookmarkId: String? = null): ResumePoint? {
        val server = ActiveServer.current() ?: return null
        return saveResumePointFor(server, id, position, title, album, artist, albumId, coverArtId, type, durationMs, bookmarkId)
    }

    /** Background-only: the caller holds the originating server's epoch fence. */
    @JvmStatic
    @Synchronized
    fun saveResumePointFor(server: String, id: String, position: Long, title: String?, album: String?, artist: String?, albumId: String?, coverArtId: String?, type: String?, durationMs: Long, bookmarkId: String?): ResumePoint? {
        if (id.isBlank() || position <= 0L || blockedResumeServers().contains(server)) return null
        val pts = getResumePoints(server)
        val remoteId = bookmarkId ?: id
        val same = { point: ResumePoint -> point.serverId == server && (point.id == id || (point.bookmarkId ?: point.id) == remoteId) }
        // An item can know less than the point it replaces (one given back by a Cast receiver): those details stay.
        val known = pts.values.firstOrNull(same)
        pts.entries.removeAll { same(it.value) }
        val point = ResumePoint(id, position, title ?: known?.title, album ?: known?.album, artist ?: known?.artist,
            albumId ?: known?.albumId, coverArtId ?: known?.coverArtId, type, System.currentTimeMillis(), durationMs, server, true, java.util.UUID.randomUUID().toString(), remoteId, resumeIdentities()[server])
        pts[key(server, id)] = point
        // No generation bump: a read in flight still merges, and the merge keeps pending points. Only
        // acknowledgements, completions and deletions make an older answer outdated.
        writeResumePoints(pts, synchronous = true)
        return point
    }

    @JvmStatic
    @Synchronized
    fun isPendingResumePoint(server: String, point: ResumePoint): Boolean {
        val current = getResumePoints(server)[key(server, point.id)]
        return current != null && current.pending && current.uploadToken != null && current.uploadToken == point.uploadToken
    }

    @JvmStatic
    @Synchronized
    fun acknowledgeResumePoint(server: String, point: ResumePoint) {
        val pts = getResumePoints(server)
        val key = key(server, point.id)
        val current = pts[key]
        if (current != null && current.pending && current.uploadToken == point.uploadToken && point.uploadToken != null) {
            pts[key] = current.copy(pending = false)
            bumpResumeGeneration(server)
            writeResumePoints(pts, synchronous = true)
        }
    }

    /** Bind legacy data before identity mutation, atomically closing the preference write gate. */
    @JvmStatic
    @Synchronized
    fun beginResumeServerChange(server: String, fingerprint: String) {
        val pts = getResumePoints(server)
        bindResumePointsInMemory(pts, server, fingerprint)
        val blocked = blockedResumeServers() + server
        persistResumeState(pts, blocked, resumeIdentities() + (server to ""))
    }

    /** Called under the server fence, including after recovering an interrupted mutation. */
    @JvmStatic
    @Synchronized
    fun recoverResumeServerChange(server: String, fingerprint: String): List<ResumePoint> {
        val pts = getResumePoints(server)
        bindResumePointsInMemory(pts, server, fingerprint)
        pts.entries.removeAll { (_, p) -> p.serverId == server && p.libraryFingerprint != fingerprint }
        persistResumeState(pts, blockedResumeServers() - server, resumeIdentities() + (server to fingerprint))
        return pts.values.filter { it.serverId == server && it.pending && it.libraryFingerprint == fingerprint }
    }

    /**
     * An edit that keeps the library (the scheme-only change or the redirect origin) changes the address the identity
     * marker is hashed from, but not the library: the saved resume positions of [server] (waiting or already saved) are
     * moved from [oldFingerprint] to [newFingerprint] and the identity marker follows, so the next save does not drop
     * them as another library's. Points of another identity (and a blocked change in progress) are left alone.
     */
    @JvmStatic
    @Synchronized
    fun keepResumePointsAcrossEdit(server: String, oldFingerprint: String, newFingerprint: String) {
        if (oldFingerprint == newFingerprint) return
        val marker = resumeIdentities()[server]
        if (marker != null && marker != oldFingerprint) return
        val pts = getResumePoints(server)
        bindResumePointsInMemory(pts, server, oldFingerprint)
        for ((key, point) in pts.toMap()) if (point.serverId == server && point.libraryFingerprint == oldFingerprint) {
            pts[key] = point.copy(libraryFingerprint = newFingerprint)
        }
        persistResumeState(pts, blockedResumeServers(), resumeIdentities() + (server to newFingerprint))
    }

    @JvmStatic
    @Synchronized
    fun finishResumeServerChange(server: String, fingerprint: String?) {
        if (fingerprint != null) {
            recoverResumeServerChange(server, fingerprint)
        } else {
            val pts = getResumePoints(server)
            pts.entries.removeAll { it.value.serverId == server }
            persistResumeState(pts, blockedResumeServers() - server, resumeIdentities() + (server to ""))
        }
    }

    private fun bindResumePointsInMemory(pts: MutableMap<String, ResumePoint>, server: String, fingerprint: String) {
        for ((key, point) in pts.toMap()) if (point.serverId == server) {
            pts[key] = point.copy(
                libraryFingerprint = point.libraryFingerprint ?: fingerprint,
                uploadToken = if (point.pending && point.uploadToken == null) java.util.UUID.randomUUID().toString() else point.uploadToken,
                recoveredLegacyToken = point.recoveredLegacyToken || (point.pending && point.uploadToken == null),
            )
        }
    }

    private fun blockedResumeServers(): Set<String> = try {
        val json = App.getInstance().preferences.getString(RESUME_SERVER_CHANGES, null)
        if (json == null) emptySet() else Gson().fromJson<Set<String>>(json, object : TypeToken<Set<String>>() {}.type) ?: emptySet()
    } catch (_: Exception) { emptySet() }

    private fun resumeIdentities(): Map<String, String> = try {
        val json = App.getInstance().preferences.getString(RESUME_IDENTITIES, null)
        if (json == null) emptyMap() else Gson().fromJson<Map<String, String>>(json, object : TypeToken<Map<String, String>>() {}.type) ?: emptyMap()
    } catch (_: Exception) { emptyMap() }

    private fun currentLibraryPoint(server: String, point: ResumePoint): Boolean {
        val marker = resumeIdentities()[server] ?: return true // Unmigrated legacy data.
        return marker.isNotEmpty() && point.libraryFingerprint == marker
    }

    private fun persistResumeState(pts: MutableMap<String, ResumePoint>, blocked: Set<String>, identities: Map<String, String>) {
        val capped = capByServer(pts)
        check(App.getInstance().preferences.edit().putString(RESUME_POINTS, Gson().toJson(capped))
            .putString(RESUME_SERVER_CHANGES, Gson().toJson(blocked))
            .putString(RESUME_IDENTITIES, Gson().toJson(identities)).commit())
    }

    private val resumeGenerations = mutableMapOf<String, Long>()
    private val resumeInvalidations = mutableMapOf<String, Long>()

    @JvmStatic
    @Synchronized
    fun serverResumeInvalidation(server: String): Long = resumeInvalidations[server] ?: 0L

    private fun invalidateQueuedResumeReads(server: String) {
        resumeInvalidations[server] = serverResumeInvalidation(server) + 1
    }

    /**
     * Makes every bookmark read that started before now outdated for [server] (its merge changes nothing), without touching
     * the saved points: the acknowledgement of a bookmark deletion calls it, so a read that raced the deletion and still
     * lists the bookmark cannot bring the finished item back once the deletion's row is gone.
     */
    @JvmStatic
    @Synchronized
    fun invalidateResumeReads(server: String) {
        invalidateQueuedResumeReads(server)
    }

    private fun bumpResumeGeneration(server: String) {
        resumeGenerations[server] = (resumeGenerations[server] ?: 0L) + 1
    }

    @JvmStatic
    @Synchronized
    fun serverResumeGeneration(server: String): Long = resumeGenerations[server] ?: 0L

    /** Discard a response whose request predates a detected server change. */
    @JvmStatic
    @Synchronized
    fun mergeServerResumePointsIfCurrent(server: String, generation: Long, points: Map<String, ResumePoint>, gone: Set<String>? = null): List<ResumePoint>? {
        if (serverResumeGeneration(server) != generation) return null
        return mergeServerResumePoints(server, points, gone)
    }

    @JvmStatic
    @Synchronized
    fun mergeServerResumePointsIfValid(server: String, generation: Long, invalidation: Long, points: Map<String, ResumePoint>, gone: Set<String>? = null): List<ResumePoint>? {
        if (serverResumeInvalidation(server) != invalidation) return null
        return mergeServerResumePointsIfCurrent(server, generation, points, gone)
    }

    /**
     * Merge a fresh authoritative answer and return the pending writes to retry once. A synced point that [points] does
     * not name is removed. For an answer that is not whole, [gone] names the only bookmark ids whose synced point may go.
     */
    @JvmStatic
    @Synchronized
    fun mergeServerResumePoints(server: String, points: Map<String, ResumePoint>, gone: Set<String>? = null): List<ResumePoint> {
        val pts = getResumePoints(server)
        pts.entries.removeAll { (_, p) -> p.serverId == server && !currentLibraryPoint(server, p) }
        pts.entries.removeAll { (_, p) ->
            val remoteId = p.bookmarkId ?: p.id
            p.serverId == server && !p.pending && remoteId !in points && (gone == null || remoteId in gone)
        }
        for ((id, incoming) in points) {
            val existing = pts.values.firstOrNull { it.serverId == server && (it.bookmarkId ?: it.id) == id }
            val k = key(server, existing?.id ?: id)
            if (existing == null || (!existing.pending && incoming.timestamp >= existing.timestamp)) {
                pts[k] = incoming.copy(id = existing?.id ?: id, serverId = server, pending = false, uploadToken = existing?.uploadToken, bookmarkId = id,
                    libraryFingerprint = resumeIdentities()[server])
            }
        }
        val pending = pts.values.filter { it.serverId == server && it.pending }
        bumpResumeGeneration(server)
        writeResumePoints(pts)
        return pending
    }

    /** Called when this server's library changes; unsent local work survives. */
    @JvmStatic
    @Synchronized
    fun clearServerSyncedResumePoints(server: String) {
        invalidateQueuedResumeReads(server)
        bumpResumeGeneration(server)
        val pts = getResumePoints(server)
        if (pts.entries.removeAll { it.value.serverId == server && !it.value.pending }) writeResumePoints(pts)
    }

    @JvmStatic
    @Synchronized
    fun getResumePoint(id: String): Long {
        val server = ActiveServer.current() ?: return 0L
        return getResumePoints(server)[key(server, id)]?.takeIf { currentLibraryPoint(server, it) }?.position ?: 0L
    }

    @JvmStatic
    @Synchronized
    fun clearResumePoint(id: String): Boolean {
        val server = ActiveServer.current() ?: return false
        return clearResumePointFor(server, id, null)
    }

    /** Snapshot the local revision that a completion is superseding. */
    @JvmStatic
    @Synchronized
    fun resumePointForBookmark(server: String, id: String, bookmarkId: String): ResumePoint? =
        getResumePoints(server).values.firstOrNull {
            it.serverId == server && (it.id == id || (it.bookmarkId ?: it.id) == bookmarkId)
        }

    /** Keep a later pending listening position; synchronously persist removal before remote deletion. */
    @JvmStatic
    @Synchronized
    fun clearCompletedResumePoint(server: String, id: String, bookmarkId: String, completedToken: String?): Boolean {
        val pts = getResumePoints(server)
        val newer = pts.values.any {
            it.serverId == server && (it.id == id || (it.bookmarkId ?: it.id) == bookmarkId) &&
                it.uploadToken != null && it.uploadToken != completedToken &&
                !(completedToken == null && it.recoveredLegacyToken)
        }
        if (newer) return false
        invalidateQueuedResumeReads(server)
        bumpResumeGeneration(server)
        val removed = pts.entries.removeAll { (_, p) ->
            p.serverId == server && (p.id == id || (p.bookmarkId ?: p.id) == bookmarkId)
        }
        if (removed) {
            val capped = pts.entries.groupBy { it.value.serverId }.values
                .flatMap { entries -> capResumePoints(entries.associate { it.key to it.value }.toMutableMap(), MAX_RESUME_POINTS).entries }
                .associate { it.key to it.value }
            check(App.getInstance().preferences.edit().putString(RESUME_POINTS, Gson().toJson(capped)).commit())
        }
        return true
    }

    /**
     * Invalidate reads even when the point is absent, and remove all known aliases. The removal is durable when this
     * returns: a finished item that has no bookmark (nothing on a server to bring it back) must not reappear in Continue
     * Listening after the process is killed before an asynchronous write reached the disk. Background threads only.
     */
    @JvmStatic
    @Synchronized
    fun clearResumePointFor(server: String, id: String, bookmarkId: String?): Boolean {
        val pts = getResumePoints(server)
        invalidateQueuedResumeReads(server)
        bumpResumeGeneration(server)
        val removed = pts.entries.removeAll { (_, p) ->
            p.serverId == server && (p.id == id || (bookmarkId != null && (p.bookmarkId ?: p.id) == bookmarkId))
        }
        if (removed) writeResumePoints(pts, synchronous = true)
        return removed
    }

    @JvmStatic
    @Synchronized
    fun getContinueListening(): List<ResumePoint> {
        val server = ActiveServer.current() ?: return emptyList()
        return getContinueListeningFor(server)
    }

    /** Read the captured server partition, even if the active account changes during a read. */
    @JvmStatic
    @Synchronized
    fun getContinueListeningFor(server: String): List<ResumePoint> =
        getResumePoints(server).values.filter { it.serverId == server && currentLibraryPoint(server, it) }.sortedByDescending { it.timestamp }

    @JvmStatic
    fun isResumeStatePreference(key: String?): Boolean =
        key == null || key == RESUME_POINTS || key == RESUME_IDENTITIES || key == RESUME_SERVER_CHANGES

    private fun key(server: String, id: String): String = Gson().toJson(listOf(server, id))

    /** Gson leaves missing fields null/false: explicitly assign legacy points on first read. */
    private fun getResumePoints(server: String): MutableMap<String, ResumePoint> {
        val raw = App.getInstance().preferences.getString(RESUME_POINTS, null)
        val parsed: Map<String, ResumePoint> = try {
            if (raw.isNullOrBlank()) emptyMap() else Gson().fromJson(raw, object : TypeToken<Map<String, ResumePoint>>() {}.type) ?: emptyMap()
        } catch (_: Exception) { emptyMap() }
        var migrated = false
        val result = mutableMapOf<String, ResumePoint>()
        for (point in parsed.values) {
            val owner = point.serverId ?: (ActiveServer.current() ?: server).also { migrated = true }
            result[key(owner, point.id)] = if (point.serverId == null) point.copy(serverId = owner) else point
        }
        if (migrated) writeResumePoints(result)
        return result
    }

    /** The cap is 200 points per server; writing one server never evicts another's points. */
    private fun capByServer(pts: MutableMap<String, ResumePoint>): Map<String, ResumePoint> =
        pts.entries.groupBy { it.value.serverId }.values
            .flatMap { entries -> capResumePoints(entries.associate { it.key to it.value }.toMutableMap(), MAX_RESUME_POINTS).entries }
            .associate { it.key to it.value }

    private fun writeResumePoints(pts: MutableMap<String, ResumePoint>, synchronous: Boolean = false) {
        val editor = App.getInstance().preferences.edit().putString(RESUME_POINTS, Gson().toJson(capByServer(pts)))
        if (synchronous) check(editor.commit()) else editor.apply()
    }

    /**
     * Forgets the stored sign-in in one write: a process that ends meanwhile leaves all of it or none of it, never a
     * password or a token without its user name and server address.
     */
    @JvmStatic
    @JvmOverloads
    fun clearSignIn(preferences: SharedPreferences = App.getInstance().preferences) {
        preferences.edit()
            .putBoolean(SESSION_UNVERIFIED, false)
            .putString(SERVER_ID, null)
            .putString(SERVER, null)
            .putString(USER, null)
            .putString(PASSWORD, null)
            .putString(TOKEN, null)
            .putString(SALT, null)
            .putBoolean(LOW_SECURITY, false)
            .putString(CLIENT_CERT, null)
            .putString(CUSTOM_HEADERS, null)
            .apply()
    }

	@JvmStatic
    fun getServer(): String? {
        return App.getInstance().preferences.getString(SERVER, null)
    }

    @JvmStatic
    fun setServer(server: String?) {
        App.getInstance().preferences.edit().putString(SERVER, server).apply()
    }

    /**
     * A folder id means nothing on a server that did not issue it, so each server keeps its own.
     *
     * [ACTIVE_MUSIC_FOLDER_ID] stays the ListPreference's key and holds only what that widget is
     * displaying. It is a separate store, and the two agree only because the settings screen
     * copies this value into the widget on every resume.
     */
    private fun activeMusicFolderKey(serverId: String): String = ACTIVE_MUSIC_FOLDER_ID + "_" + serverId

    /**
     * Null means every library, the default and the behaviour before this setting existed. The
     * ListPreference stores the sentinel "default" for it, same as the language preference.
     */
    @JvmStatic
    fun getActiveMusicFolderId(): String? {
        val serverId = getServerId() ?: return null
        return getActiveMusicFolderId(serverId)
    }

    /** The stored music folder of [serverId], null meaning every library. */
    @JvmStatic
    fun getActiveMusicFolderId(serverId: String): String? {
        val stored = App.getInstance().preferences
            .getString(activeMusicFolderKey(serverId), MUSIC_FOLDER_ALL)
        return if (stored == null || stored == MUSIC_FOLDER_ALL) null else stored
    }

    @JvmStatic
    fun setActiveMusicFolderId(musicFolderId: String?) {
        val serverId = getServerId() ?: return
        App.getInstance().preferences.edit()
            .putString(activeMusicFolderKey(serverId), musicFolderId ?: MUSIC_FOLDER_ALL).apply()
    }

    private fun activeMusicFolderNameKey(serverId: String): String = ACTIVE_MUSIC_FOLDER_ID + "_name_" + serverId

    /**
     * The name of the music folder the user chose on the active server, kept beside its id so the
     * setting can say a name while the folder list cannot load (offline). Null when none is kept
     * or the choice is every library. Per server, like the id.
     */
    @JvmStatic
    fun getActiveMusicFolderName(): String? {
        val serverId = getServerId() ?: return null
        return App.getInstance().preferences.getString(activeMusicFolderNameKey(serverId), null)
    }

    /** Keeps [name] as the name of the active server's chosen folder; null forgets it. */
    @JvmStatic
    fun setActiveMusicFolderName(name: String?) {
        val serverId = getServerId() ?: return
        val editor = App.getInstance().preferences.edit()
        if (name == null) editor.remove(activeMusicFolderNameKey(serverId))
        else editor.putString(activeMusicFolderNameKey(serverId), name)
        editor.apply()
    }

    @JvmStatic
    fun getNetworkPingTimeout(): Int {
        val timeoutString = App.getInstance().preferences.getString(NETWORK_PING_TIMEOUT, "2") ?: "2"
        // Clamped: a huge stored value once overflowed the probe timeout and crashed the start.
        return (timeoutString.toIntOrNull() ?: PING_TIMEOUT_DEFAULT_SECONDS)
            .coerceIn(PING_TIMEOUT_MIN_SECONDS, PING_TIMEOUT_MAX_SECONDS)
    }

    /** The seconds in [text] when it is a whole number the ping-timeout setting accepts (1..60), null otherwise. */
    @JvmStatic
    fun parsePingTimeout(text: String?): Int? =
        text?.toIntOrNull()?.takeIf { it in PING_TIMEOUT_MIN_SECONDS..PING_TIMEOUT_MAX_SECONDS }

    @JvmStatic
    fun setNetworkPingTimeout(pingTimeout: String?) {
        App.getInstance().preferences.edit().putString(NETWORK_PING_TIMEOUT, pingTimeout).apply()
    }

    

    @JvmStatic
    fun getUser(): String? {
        return App.getInstance().preferences.getString(USER, null)
    }

    @JvmStatic
    fun setUser(user: String?) {
        App.getInstance().preferences.edit().putString(USER, user).apply()
    }

    @JvmStatic
    fun getPassword(): String? {
        return App.getInstance().preferences.getString(PASSWORD, null)
    }

    @JvmStatic
    fun setPassword(password: String?) {
        App.getInstance().preferences.edit().putString(PASSWORD, password).apply()
    }

    @JvmStatic
    fun getToken(): String? {
        return App.getInstance().preferences.getString(TOKEN, null)
    }

    @JvmStatic
    fun setToken(token: String?) {
        App.getInstance().preferences.edit().putString(TOKEN, token).apply()
    }

    @JvmStatic
    fun getSalt(): String? {
        return App.getInstance().preferences.getString(SALT, null)
    }

    @JvmStatic
    fun setSalt(salt: String?) {
        App.getInstance().preferences.edit().putString(SALT, salt).apply()
    }

    @JvmStatic
    fun isLowScurity(): Boolean {
        return App.getInstance().preferences.getBoolean(LOW_SECURITY, false)
    }

    @JvmStatic
    fun setLowSecurity(isLowSecurity: Boolean) {
        App.getInstance().preferences.edit().putBoolean(LOW_SECURITY, isLowSecurity).apply()
    }

    @JvmStatic
    fun getClientCert(): String? {
        return App.getInstance().preferences.getString(CLIENT_CERT, null)
    }

    @JvmStatic
    fun setClientCert(clientCert: String?) {
        App.getInstance().preferences.edit().putString(CLIENT_CERT, clientCert).apply()
    }

    @JvmStatic
    fun getCustomHeaders(): String? {
        return App.getInstance().preferences.getString(CUSTOM_HEADERS, null)
    }

    @JvmStatic
    fun setCustomHeaders(customHeaders: String?) {
        App.getInstance().preferences.edit().putString(CUSTOM_HEADERS, customHeaders).apply()
    }

    @JvmStatic
    fun getServerId(): String? {
        return App.getInstance().preferences.getString(SERVER_ID, null)
    }

    @JvmStatic
    fun setServerId(serverId: String?) {
        App.getInstance().preferences.edit().putString(SERVER_ID, serverId).apply()
    }

    @JvmStatic
    fun isOpenSubsonic(): Boolean {
        return App.getInstance().preferences.getBoolean(OPEN_SUBSONIC, false)
    }

    @JvmStatic
    fun setOpenSubsonic(isOpenSubsonic: Boolean) {
        App.getInstance().preferences.edit().putBoolean(OPEN_SUBSONIC, isOpenSubsonic).apply()
    }

    @JvmStatic
    fun getOpenSubsonicExtensions(): String? {
        return App.getInstance().preferences.getString(OPEN_SUBSONIC_EXTENSIONS, null)
    }

    @JvmStatic
    fun setOpenSubsonicExtensions(extension: List<OpenSubsonicExtension>) {
        App.getInstance().preferences.edit().putString(OPEN_SUBSONIC_EXTENSIONS, Gson().toJson(extension)).apply()
    }

    @JvmStatic
    fun isAutoDownloadLyricsEnabled(): Boolean {
        val preferences = App.getInstance().preferences

        if (preferences.contains(AUTO_DOWNLOAD_LYRICS)) {
            return preferences.getBoolean(AUTO_DOWNLOAD_LYRICS, false)
        }

        return false
    }

    @JvmStatic
    fun setAutoDownloadLyricsEnabled(isEnabled: Boolean) {
        App.getInstance().preferences.edit()
            .putBoolean(AUTO_DOWNLOAD_LYRICS, isEnabled)
            .apply()
    }

    /**
     * One-time clean-up at start-up: removes the keys of the retired local-address feature, so a
     * user who was on the local address when the app updated continues on the primary address.
     * Writes only when one of them is present.
     */
    @JvmStatic
    fun removeRetiredAddressKeys(preferences: android.content.SharedPreferences) {
        val present = RETIRED_ADDRESS_KEYS.filter { preferences.contains(it) }
        if (present.isEmpty()) return
        val editor = preferences.edit()
        present.forEach { editor.remove(it) }
        editor.apply()
    }

    /**
     * True while the session was opened offline ("Open offline" on the server list) and no
     * authenticated answer has come yet. It is no Settings key: no backup holds it.
     */
    @JvmStatic
    fun isSessionUnverified(): Boolean {
        return App.getInstance().preferences.getBoolean(SESSION_UNVERIFIED, false)
    }

    @JvmStatic
    fun setSessionUnverified(unverified: Boolean) {
        App.getInstance().preferences.edit().putBoolean(SESSION_UNVERIFIED, unverified).apply()
    }

    /** An authenticated answer came: the credentials are accepted. Writes only when the flag was set. */
    @JvmStatic
    fun markSessionVerified() {
        if (isSessionUnverified()) setSessionUnverified(false)
    }

    /**
     * How many automatic retry runs of failed downloads the server has had since its last
     * successful download or the user's own "Retry failed downloads" (see [DownloadRetryWork]).
     * No Settings key: no backup holds it.
     */
    @JvmStatic
    fun downloadRetryRuns(serverId: String): Int {
        return App.getInstance().preferences.getInt(DOWNLOAD_RETRY_RUNS + serverId, 0)
    }

    @JvmStatic
    fun setDownloadRetryRuns(serverId: String, runs: Int) {
        val editor = App.getInstance().preferences.edit()
        if (runs <= 0) editor.remove(DOWNLOAD_RETRY_RUNS + serverId) else editor.putInt(DOWNLOAD_RETRY_RUNS + serverId, runs)
        editor.apply()
    }

    @JvmStatic
    fun getPlaybackSpeed(): Float {
        return App.getInstance().preferences.getFloat(PLAYBACK_SPEED, 1f)
    }

    @JvmStatic
    fun setPlaybackSpeed(playbackSpeed: Float) {
        App.getInstance().preferences.edit().putFloat(PLAYBACK_SPEED, playbackSpeed).apply()
    }

    @JvmStatic
    fun isPlaybackSpeedPitchEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(PLAYBACK_SPEED_PITCH, false)
    }

    @JvmStatic
    fun setPlaybackSpeedPitchEnabled(isEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(PLAYBACK_SPEED_PITCH, isEnabled).apply()
    }

    @JvmStatic
    fun isPlaybackSpeedManualPitchEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(PLAYBACK_SPEED_MANUAL_PITCH, false)
    }

    @JvmStatic
    fun setPlaybackSpeedManualPitchEnabled(isEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(PLAYBACK_SPEED_MANUAL_PITCH, isEnabled).apply()
    }

    @JvmStatic
    fun getPlaybackSpeedManualPitch(): Float {
        return App.getInstance().preferences.getFloat(PLAYBACK_SPEED_MANUAL_PITCH_VALUE, 1f)
    }

    @JvmStatic
    fun setPlaybackSpeedManualPitch(pitch: Float) {
        App.getInstance().preferences.edit().putFloat(PLAYBACK_SPEED_MANUAL_PITCH_VALUE, pitch).apply()
    }

    @JvmStatic
    fun getBitrateVisible(): Boolean {
        return App.getInstance().preferences.getBoolean(BITRATE_VISIBLE, true)
    }

    @JvmStatic
    fun setBitrateVisible(bitrateVisible: Boolean) {
        App.getInstance().preferences.edit().putBoolean(BITRATE_VISIBLE, bitrateVisible).apply()
    }

    @JvmStatic
    fun getTrackNumberVisible(): Boolean {
        return App.getInstance().preferences.getBoolean(TRACK_NUMBER_VISIBLE, false)
    }

    @JvmStatic
    fun setTrackNumberVisible(trackNumberVisible: Boolean) {
        App.getInstance().preferences.edit().putBoolean(TRACK_NUMBER_VISIBLE, trackNumberVisible).apply()
    }

    @JvmStatic
    fun getAlbumYearVisible(): Boolean {
        return App.getInstance().preferences.getBoolean(ALBUM_YEAR_VISIBLE, false)
    }

    fun setAlbumYearVisible(albumYearVisible: Boolean) {
        App.getInstance().preferences.edit().putBoolean(ALBUM_YEAR_VISIBLE, albumYearVisible).apply()
    }

    @JvmStatic
    fun isSkipSilenceMode(): Boolean {
        return App.getInstance().preferences.getBoolean(SKIP_SILENCE, false)
    }

    @JvmStatic
    fun setSkipSilenceMode(isSkipSilenceMode: Boolean) {
        App.getInstance().preferences.edit().putBoolean(SKIP_SILENCE, isSkipSilenceMode).apply()
    }

    @JvmStatic
    fun isShuffleModeEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SHUFFLE_MODE, false)
    }

    @JvmStatic
    fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(SHUFFLE_MODE, shuffleModeEnabled).apply()
    }

    @JvmStatic
    fun getRepeatMode(): Int {
        return App.getInstance().preferences.getInt(REPEAT_MODE, Player.REPEAT_MODE_OFF)
    }

    @JvmStatic
    fun setRepeatMode(repeatMode: Int) {
        App.getInstance().preferences.edit().putInt(REPEAT_MODE, repeatMode).apply()
    }

    @JvmStatic
    fun getImageCacheSize(): Int {
        return intFromString(IMAGE_CACHE_SIZE, 500)
    }

    @JvmStatic
    fun getLandscapeItemsPerRow(): Int {
        return intFromString(LANDSCAPE_ITEMS_PER_ROW, 4)
    }

    @JvmStatic
    fun getEnableDrawerOnPortrait(): Boolean {
        return App.getInstance().preferences.getBoolean(ENABLE_DRAWER_ON_PORTRAIT, false)
    }

    @JvmStatic
    fun getHideBottomNavbarOnPortrait(): Boolean {
        return App.getInstance().preferences.getBoolean(HIDE_BOTTOM_NAVBAR_ON_PORTRAIT, false)
    }

    /**
     * The cover sizes. Each is the default of its setting in `global_preferences.xml` (a test keeps
     * the two equal), so the app reads the same value before and after the Settings screen was
     * opened, which is when the screen writes the default of every setting it shows.
     */
    const val DEFAULT_LIST_IMAGE_SIZE = 300
    const val DEFAULT_PAGE_IMAGE_SIZE = 500
    const val DEFAULT_PLAYER_IMAGE_SIZE = 500

    /** The cover size of thumbnails in lists: the size the user chose, else [DEFAULT_LIST_IMAGE_SIZE]. */
    @JvmStatic
    fun getListImageSize(): Int = coverSize(IMAGE_SIZE_LIST, DEFAULT_LIST_IMAGE_SIZE)

    /** The cover size on album, playlist and artist pages: the size the user chose, else [DEFAULT_PAGE_IMAGE_SIZE]. */
    @JvmStatic
    fun getPageImageSize(): Int = coverSize(IMAGE_SIZE_PAGE, DEFAULT_PAGE_IMAGE_SIZE)

    /**
     * The cover size of the now-playing artwork, in the player and in the media session (the
     * notification, the lock screen, Android Auto, Cast): the size the user chose, else
     * [DEFAULT_PLAYER_IMAGE_SIZE].
     */
    @JvmStatic
    fun getPlayerImageSize(): Int = coverSize(IMAGE_SIZE_PLAYER, DEFAULT_PLAYER_IMAGE_SIZE)

    // "-1" is the original, no size. A stored value that is not a number counts as not chosen.
    private fun coverSize(key: String, defaultSize: Int): Int {
        val stored = runCatching { App.getInstance().preferences.getString(key, null) }.getOrNull()
        return stored?.toIntOrNull() ?: defaultSize
    }

    @JvmStatic
    fun getStreamingCacheSize(): Long {
        return longFromString(STREAMING_CACHE_SIZE, 256L)
    }

    @JvmStatic
    fun getMaxBitrateWifi(): String {
        return App.getInstance().preferences.getString(MAX_BITRATE_WIFI, "0")!!
    }

    @JvmStatic
    fun getMaxBitrateMobile(): String {
        return App.getInstance().preferences.getString(MAX_BITRATE_MOBILE, "0")!!
    }

    @JvmStatic
    fun getAudioTranscodeFormatWifi(): String {
        return App.getInstance().preferences.getString(AUDIO_TRANSCODE_FORMAT_WIFI, "raw")!!
    }

    @JvmStatic
    fun getAudioTranscodeFormatMobile(): String {
        return App.getInstance().preferences.getString(AUDIO_TRANSCODE_FORMAT_MOBILE, "raw")!!
    }

    @JvmStatic
    fun isWifiOnly(): Boolean {
        return App.getInstance().preferences.getBoolean(WIFI_ONLY, false)
    }

    @JvmStatic
    fun isDownloadWifiOnly(): Boolean {
        return App.getInstance().preferences.getBoolean(DOWNLOAD_WIFI_ONLY, false)
    }

    @JvmStatic
    fun setDownloadWifiOnly(enabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(DOWNLOAD_WIFI_ONLY, enabled).apply()
    }

    @JvmStatic
    fun getRepairedDownloadDatabaseVersion(): Int {
        return App.getInstance().preferences.getInt(DOWNLOAD_DATABASE_REPAIRED, 0)
    }

    @JvmStatic
    fun setDownloadDatabaseRepaired(version: Int) {
        App.getInstance().preferences.edit().putInt(DOWNLOAD_DATABASE_REPAIRED, version).apply()
    }

    @JvmStatic
    fun getDownloadRepairAttempts(): Int {
        return App.getInstance().preferences.getInt(DOWNLOAD_REPAIR_ATTEMPTS, 0)
    }

    @JvmStatic
    fun setDownloadRepairAttempts(attempts: Int) {
        App.getInstance().preferences.edit().putInt(DOWNLOAD_REPAIR_ATTEMPTS, attempts).apply()
    }

    @JvmStatic
    fun getBackfilledAlbumArtistVersion(): Int {
        return App.getInstance().preferences.getInt(ALBUM_ARTIST_BACKFILLED, 0)
    }

    @JvmStatic
    fun setAlbumArtistBackfilled(version: Int) {
        App.getInstance().preferences.edit { putInt(ALBUM_ARTIST_BACKFILLED, version) }
    }

    @JvmStatic
    fun getAlbumArtistAttempts(): Int {
        return App.getInstance().preferences.getInt(ALBUM_ARTIST_ATTEMPTS, 0)
    }

    @JvmStatic
    fun setAlbumArtistAttempts(attempts: Int) {
        App.getInstance().preferences.edit { putInt(ALBUM_ARTIST_ATTEMPTS, attempts) }
    }

    @JvmStatic
    fun getAlbumArtistAttemptsVersion(): Int {
        return App.getInstance().preferences.getInt(ALBUM_ARTIST_ATTEMPTS_VERSION, 0)
    }

    @JvmStatic
    fun setAlbumArtistAttemptsVersion(version: Int) {
        App.getInstance().preferences.edit { putInt(ALBUM_ARTIST_ATTEMPTS_VERSION, version) }
    }

    @JvmStatic
    fun isDataSavingMode(): Boolean {
        return App.getInstance().preferences.getBoolean(DATA_SAVING_MODE, false)
    }

    @JvmStatic
    fun getLibrarySyncAppliedSpec(): String? {
        return App.getInstance().preferences.getString(LIBRARY_SYNC_APPLIED_SPEC, null)
    }

    @JvmStatic
    fun setLibrarySyncAppliedSpec(spec: String) {
        App.getInstance().preferences.edit { putString(LIBRARY_SYNC_APPLIED_SPEC, spec) }
    }

    @JvmStatic
    fun clearLibrarySyncAppliedSpec() {
        App.getInstance().preferences.edit { remove(LIBRARY_SYNC_APPLIED_SPEC) }
    }

    @JvmStatic
    fun isNotificationPermissionAsked(): Boolean {
        return App.getInstance().preferences.getBoolean(NOTIFICATION_PERMISSION_ASKED, false)
    }

    @JvmStatic
    fun setNotificationPermissionAsked() {
        App.getInstance().preferences.edit { putBoolean(NOTIFICATION_PERMISSION_ASKED, true) }
    }

    /** The keys of the app-wide attention messages already shown, oldest first; empty when unreadable. */
    @JvmStatic
    fun getShownAttentionKeys(): List<String> {
        val json = App.getInstance().preferences.getString(SHOWN_ATTENTION_KEYS, null) ?: return emptyList()
        return try {
            Gson().fromJson<List<String>>(json, object : TypeToken<List<String>>() {}.type) ?: emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    @JvmStatic
    fun setShownAttentionKeys(keys: List<String>) {
        App.getInstance().preferences.edit { putString(SHOWN_ATTENTION_KEYS, Gson().toJson(keys)) }
    }

    @JvmStatic
    fun getBackgroundStopCheckedAt(): Long {
        return App.getInstance().preferences.getLong(BACKGROUND_STOP_CHECKED_AT, 0L)
    }

    @JvmStatic
    fun setBackgroundStopCheckedAt(timestamp: Long) {
        App.getInstance().preferences.edit { putLong(BACKGROUND_STOP_CHECKED_AT, timestamp) }
    }

    @JvmStatic
    fun setDataSavingMode(isDataSavingModeEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(DATA_SAVING_MODE, isDataSavingModeEnabled)
                .apply()
    }

    @JvmStatic
    fun isStarredArtistsSyncEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SYNC_STARRED_ARTISTS_FOR_OFFLINE_USE, false)
    }

    @JvmStatic
    fun setStarredArtistsSyncEnabled(isStarredSyncEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(
                SYNC_STARRED_ARTISTS_FOR_OFFLINE_USE, isStarredSyncEnabled
        ).apply()
    }

    @JvmStatic
    fun isStarredAlbumsSyncEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SYNC_STARRED_ALBUMS_FOR_OFFLINE_USE, false)
    }

    @JvmStatic
    fun setStarredAlbumsSyncEnabled(isStarredSyncEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(
                SYNC_STARRED_ALBUMS_FOR_OFFLINE_USE, isStarredSyncEnabled
        ).apply()
    }

    @JvmStatic
    fun isStarredSyncEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SYNC_STARRED_TRACKS_FOR_OFFLINE_USE, false)
    }

    @JvmStatic
    fun setStarredSyncEnabled(isStarredSyncEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(
                SYNC_STARRED_TRACKS_FOR_OFFLINE_USE, isStarredSyncEnabled
        ).apply()
    }

    @JvmStatic
    fun showShuffleInsteadOfHeart(): Boolean {
        return App.getInstance().preferences.getBoolean(MINI_SHUFFLE_BUTTON_VISIBILITY, false)
    }

    @JvmStatic
    fun setShuffleInsteadOfHeart(enabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(MINI_SHUFFLE_BUTTON_VISIBILITY, enabled).apply()
    }

    @JvmStatic
    fun getCustomCommandFirstButton(): String? {
        return App.getInstance().preferences.getString(CUSTOM_COMMAND_FIRST_BUTTON, "[heartID]")
    }

    @JvmStatic
    fun getCustomCommandSecondButton(): String? {
        return App.getInstance().preferences.getString(CUSTOM_COMMAND_SECOND_BUTTON, "[repeatID]")
    }

    @JvmStatic
    fun isSyncronizationEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(QUEUE_SYNCING, false)
    }

    @JvmStatic
    fun isCornerRoundingEnabled(): Boolean {
        // Same default as global_preferences.xml, so covers look the same before and after Settings is opened.
        return App.getInstance().preferences.getBoolean(ROUNDED_CORNER, true)
    }

    /** The corner radius in screen pixels, the unit Glide, the queue and the player all use. */
    @JvmStatic
    fun getRoundedCornerSize(): Int {
        return intFromString(ROUNDED_CORNER_SIZE, 6)
    }

    @JvmStatic
    fun isPodcastSectionVisible(): Boolean {
        return App.getInstance().preferences.getBoolean(PODCAST_SECTION_VISIBILITY, true)
    }

    @JvmStatic
    fun setPodcastSectionHidden() {
        App.getInstance().preferences.edit().putBoolean(PODCAST_SECTION_VISIBILITY, false).apply()
    }

    @JvmStatic
    fun isRadioSectionVisible(): Boolean {
        return App.getInstance().preferences.getBoolean(RADIO_SECTION_VISIBILITY, true)
    }

    @JvmStatic
    fun setRadioSectionHidden() {
        App.getInstance().preferences.edit().putBoolean(RADIO_SECTION_VISIBILITY, false).apply()
    }

    @JvmStatic
    fun isMusicDirectorySectionVisible(): Boolean {
        return App.getInstance().preferences.getBoolean(MUSIC_DIRECTORY_SECTION_VISIBILITY, true)
    }

    @JvmStatic
    fun getReplayGainMode(): String? {
        return App.getInstance().preferences.getString(REPLAY_GAIN_MODE, "disabled")
    }

    @JvmStatic
    fun isReplayGainPreventClipping(): Boolean {
        return App.getInstance().preferences.getBoolean(REPLAY_GAIN_PREVENT_CLIPPING, true)
    }

    @JvmStatic
    fun getLoudnessPreamp(): Float {
        return intOrDefault(LOUDNESS_PREAMP, 0).toFloat()
    }

    @JvmStatic
    fun setLoudnessPreamp(value: Float) {
        App.getInstance().preferences.edit().putInt(LOUDNESS_PREAMP, value.toInt()).apply()
    }

    @JvmStatic
    fun isServerPrioritized(): Boolean {
        return App.getInstance().preferences.getBoolean(AUDIO_TRANSCODE_PRIORITY, false)
    }

    @JvmStatic
    fun getStreamingCacheStoragePreference(): Int {
        return intFromString(STREAMING_CACHE_STORAGE, 0)
    }

    @JvmStatic
    fun setStreamingCacheStoragePreference(streamingCachePreference: Int) {
        return App.getInstance().preferences.edit().putString(
                STREAMING_CACHE_STORAGE,
                streamingCachePreference.toString()
        ).apply()
    }

    @JvmStatic
    fun getDownloadStoragePreference(): Int {
        return intFromString(DOWNLOAD_STORAGE, 0)
    }

    @JvmStatic
    fun setDownloadStoragePreference(storagePreference: Int) {
        return App.getInstance().preferences.edit().putString(
                DOWNLOAD_STORAGE,
                storagePreference.toString()
        ).apply()
    }

    @JvmStatic
    fun getDownloadDirectoryUri(): String? {
        return App.getInstance().preferences.getString(DOWNLOAD_DIRECTORY_URI, null)
    }

    @JvmStatic
    fun setDownloadDirectoryUri(uri: String?) {
        val current = App.getInstance().preferences.getString(DOWNLOAD_DIRECTORY_URI, null)
        if (current != uri) {
            ExternalDownloadMetadataStore.clear()
        }
        App.getInstance().preferences.edit().putString(DOWNLOAD_DIRECTORY_URI, uri).apply()
    }

    @JvmStatic
    fun getDefaultDownloadViewType(): String {
        return App.getInstance().preferences.getString(
                DEFAULT_DOWNLOAD_VIEW_TYPE,
                Constants.DOWNLOAD_TYPE_TRACK
        )!!
    }

    @JvmStatic
    fun setDefaultDownloadViewType(viewType: String) {
        return App.getInstance().preferences.edit().putString(
                DEFAULT_DOWNLOAD_VIEW_TYPE,
                viewType
        ).apply()
    }

    @JvmStatic
    fun preferTranscodedDownload(): Boolean {
        return App.getInstance().preferences.getBoolean(AUDIO_TRANSCODE_DOWNLOAD, false)
    }

    @JvmStatic
    fun isServerPrioritizedInTranscodedDownload(): Boolean {
        return App.getInstance().preferences.getBoolean(AUDIO_TRANSCODE_DOWNLOAD_PRIORITY, false)
    }

    @JvmStatic
    fun getBitrateTranscodedDownload(): String {
        return App.getInstance().preferences.getString(MAX_BITRATE_DOWNLOAD, "0")!!
    }

    @JvmStatic
    fun getAudioTranscodeFormatTranscodedDownload(): String {
        return App.getInstance().preferences.getString(AUDIO_TRANSCODE_FORMAT_DOWNLOAD, "raw")!!
    }

    @JvmStatic
    fun isSharingEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SHARE, false)
    }

    @JvmStatic
    fun isScrobblingEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SCROBBLING, true)
    }

    @JvmStatic
    fun getSongPreloadBuffer(): Int {
        return intFromString(SONG_PRELOAD_BUFFER, 60)
    }

    @JvmStatic
    fun getPrecacheTracksCount(): Int {
        return intFromString(PRECACHE_TRACKS_COUNT, 0)
    }

    @JvmStatic
    fun isPrecacheWifiOnly(): Boolean {
        return App.getInstance().preferences.getBoolean(PRECACHE_WIFI_ONLY, true)
    }

    @JvmStatic
    fun getMinStarRatingAccepted(): Int {
        return intOrDefault(MIN_STAR_RATING, 0)
    }

    @JvmStatic
    fun isDisplayAlwaysOn(): Boolean {
        return App.getInstance().preferences.getBoolean(ALWAYS_ON_DISPLAY, false)
    }

    @JvmStatic
    fun showAudioQuality(): Boolean {
        return App.getInstance().preferences.getBoolean(AUDIO_QUALITY_PER_ITEM, false)
    }

    @JvmStatic
    fun getHomeSectorList(): String? {
        return App.getInstance().preferences.getString(HOME_SECTOR_LIST, null)
    }

    @JvmStatic
    fun setHomeSectorList(extension: List<HomeSector>?) {
        App.getInstance().preferences.edit().putString(HOME_SECTOR_LIST, Gson().toJson(extension)).apply()
    }

    @JvmStatic
    fun showItemStarRating(): Boolean {
        return App.getInstance().preferences.getBoolean(SONG_RATING_PER_ITEM, false)
    }

    @JvmStatic
    fun showItemRating(): Boolean {
        return App.getInstance().preferences.getBoolean(RATING_PER_ITEM, false)
    }

    // Off until the user turns them on, so an update starts nothing on the local network by itself.
    @JvmStatic
    fun isUpnpEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(UPNP_ENABLED, false)
    }

    @JvmStatic
    fun isLanRemoteEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(LAN_REMOTE_ENABLED, false)
    }

    /** "Record server errors" in Settings › About; off unless the user turns it on. */
    @JvmStatic
    fun isServerLogEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SERVER_LOG_ENABLED, false)
    }

    @JvmStatic
    fun isContinuousPlayEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(CONTINUOUS_PLAY, true)
    }

    @JvmStatic
    fun getNumberOfTracksKeepInQueue(): Int {
        return intOrDefault(NUMBER_TRACKS_KEEP_IN_QUEUE, 30) - 1
    }

    @JvmStatic
    fun isFallbackToRandomTracksEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(FALLBACK_TO_RANDOM_TRACKS, false)
    }

    @JvmStatic
    fun setFallbackToRandomTracksEnabled(enabled: Boolean) {
        App.getInstance().preferences.edit()
            .putBoolean(FALLBACK_TO_RANDOM_TRACKS, enabled)
            .apply()
    }

    @JvmStatic
    fun setLastInstantMix() {
        App.getInstance().preferences.edit().putLong(LAST_INSTANT_MIX, System.currentTimeMillis()).apply()
    }

    @JvmStatic
    fun isInstantMixUsable(): Boolean {
        return App.getInstance().preferences.getLong(
                LAST_INSTANT_MIX, 0
        ) + 10000 < System.currentTimeMillis()
    }

    @JvmStatic
    fun allowPlaylistDuplicates(): Boolean {
        return App.getInstance().preferences.getBoolean(ALLOW_PLAYLIST_DUPLICATES, false)
    }

    @JvmStatic
    fun getHomeSortPlaylists(): String {
        return App.getInstance().preferences.getString(HOME_SORT_PLAYLISTS, DEFAULT_HOME_SORT_PLAYLISTS_SORT_ORDER)
            ?: DEFAULT_HOME_SORT_PLAYLISTS_SORT_ORDER
    }

    @JvmStatic
    fun setHomeSortPlaylists(sortOrder: String) {
        App.getInstance().preferences.edit().putString(HOME_SORT_PLAYLISTS, sortOrder).apply()
    }

    @JvmStatic
    fun setEqualizerEnabled(enabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(EQUALIZER_ENABLED, enabled).apply()
    }

    @JvmStatic
    fun isEqualizerEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(EQUALIZER_ENABLED, false)
    }

    @JvmStatic
    fun getSelectedEqualizer(): Int {
        return App.getInstance().preferences.getString(SELECTED_EQUALIZER, "0")?.toIntOrNull() ?: 0
    }

    @JvmStatic
    fun setSelectedEqualizer(selectedEqualizer: String) {
        App.getInstance().preferences.edit().putString(SELECTED_EQUALIZER, selectedEqualizer)
            .apply()
    }

    @JvmStatic
    fun getParametricEqProfile(): String? {
        return App.getInstance().preferences.getString(PARAMETRIC_EQ_PROFILE, null)
    }

    @JvmStatic
    fun getParametricEqName(): String? {
        return App.getInstance().preferences.getString(PARAMETRIC_EQ_NAME, null)
    }

    @JvmStatic
    fun setParametricEqProfile(profile: String, name: String) {
        App.getInstance().preferences.edit()
            .putString(PARAMETRIC_EQ_PROFILE, profile)
            .putString(PARAMETRIC_EQ_NAME, name)
            .apply()
    }

    @JvmStatic
    fun setEqualizerBandLevels(bandLevels: ShortArray) {
        val asString = bandLevels.joinToString(",")
        App.getInstance().preferences.edit().putString(EQUALIZER_BAND_LEVELS, asString).apply()
    }

    @JvmStatic
    fun getEqualizerBandLevels(bandCount: Short): ShortArray {
        val str = App.getInstance().preferences.getString(EQUALIZER_BAND_LEVELS, null)
        if (str.isNullOrBlank()) {
            return ShortArray(bandCount.toInt())
        }
        val parts = str.split(",")
        if (parts.size < bandCount) return ShortArray(bandCount.toInt())
        return ShortArray(bandCount.toInt()) { i -> parts[i].toShortOrNull() ?: 0 }
    }

    @JvmStatic
    fun showAlbumDetail(): Boolean {
        return App.getInstance().preferences.getBoolean(ALBUM_DETAIL, false)
    }
    
    @JvmStatic
    fun getAlbumSortOrder(): String {
        return App.getInstance().preferences.getString(ALBUM_SORT_ORDER, DEFAULT_ALBUM_SORT_ORDER) ?: DEFAULT_ALBUM_SORT_ORDER
    }

    @JvmStatic
    fun setAlbumSortOrder(sortOrder: String) {
        App.getInstance().preferences.edit().putString(ALBUM_SORT_ORDER, sortOrder).apply()
    }

    @JvmStatic
    fun getArtistSortOrder(): String {
        val sort_by_album_count = App.getInstance().preferences.getBoolean(ARTIST_SORT_BY_ALBUM_COUNT, false)
        Log.d("Preferences", "getSortOrder")
        if (sort_by_album_count)
            return Constants.ARTIST_ORDER_BY_ALBUM_COUNT
        else
            return Constants.ARTIST_ORDER_BY_NAME
    }

    @JvmStatic
    fun isSearchSortingChronologicallyEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(SORT_SEARCH_CHRONOLOGICALLY, false)
    }

    @JvmStatic
    fun getArtistDisplayBiography(): Boolean {
        return App.getInstance().preferences.getBoolean(ARTIST_DISPLAY_BIOGRAPHY, true)
    }

    @JvmStatic
    fun setArtistDisplayBiography(displayBiographyEnabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(ARTIST_DISPLAY_BIOGRAPHY, displayBiographyEnabled).apply()
    }

    @JvmStatic
    fun getTileSize(): Int {
        val parsed = App.getInstance().preferences.getString(TILE_SIZE, "2")?.toIntOrNull()
        return parsed?.takeIf { it in 2..6 } ?: 2
    }

    @JvmStatic
    fun isAndroidAutoAlbumViewEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_ALBUM_VIEW, true)
    }

    @JvmStatic
    fun isAndroidAutoHomeViewEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_HOME_VIEW, false)
    }

    @JvmStatic
    fun isAndroidAutoPlaylistViewEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_PLAYLIST_VIEW, false)
    }

    @JvmStatic
    fun isAndroidAutoPodcastViewEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_PODCAST_VIEW, false)
    }

    @JvmStatic
    fun isAndroidAutoRadioViewEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_RADIO_VIEW, false)
    }

    @JvmStatic
    fun getAndroidAutoFirstTab(): Int {
        return intFromString(AA_FIRST_TAB, 0)
    }

    @JvmStatic
    fun getAndroidAutoSecondTab(): Int {
        return intFromString(AA_SECOND_TAB, 1)
    }

    @JvmStatic
    fun getAndroidAutoThirdTab(): Int {
        return intFromString(AA_THIRD_TAB, 2)
    }
	
    @JvmStatic
    fun getAndroidAutoFourthTab(): Int {
        return intFromString(AA_FOURTH_TAB, 3)
    }

    @JvmStatic
    fun resetAndroidAutoFirstTab() {
        App.getInstance().preferences.edit().putString(AA_FIRST_TAB,"-1").apply()
    }

    @JvmStatic
    fun resetAndroidAutoSecondTab() {
        App.getInstance().preferences.edit().putString(AA_SECOND_TAB,"-1").apply()
    }

    @JvmStatic
    fun resetAndroidAutoThirdTab() {
        App.getInstance().preferences.edit().putString(AA_THIRD_TAB,"-1").apply()
    }

    @JvmStatic
    fun resetAndroidAutoFourthTab() {
        App.getInstance().preferences.edit().putString(AA_FOURTH_TAB,"-1").apply()
    }

    @JvmStatic
    fun isAndroidAutoShuffleGenreSongsEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_SHUFFLE_GENRE_SONGS, false)
    }

    @JvmStatic
    fun isAndroidAutoShuffleStarredTracksEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_SHUFFLE_STARRED_TRACKS, false)
    }

    @JvmStatic
    fun isAndroidAutoShufflePlaylistsEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_SHUFFLE_PLAYLISTS, false)
    }

    @JvmStatic
    fun isAndroidAutoShuffleDownloadedTracksEnabled(): Boolean {
        return App.getInstance().preferences.getBoolean(AA_SHUFFLE_DOWNLOADED_TRACKS, false)
    }

    @JvmStatic
    fun setAndroidAutoShuffleGenreSongsEnabled(enabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(AA_SHUFFLE_GENRE_SONGS, enabled).apply()
    }

    @JvmStatic
    fun getAndroidAutoStarredForMadeForYou(): Int {
        return intFromString(AA_STARRED_FOR_MADE_FOR_YOU, 0)
    }

    @JvmStatic
    fun getTheme(): String {
        return App.getInstance().preferences.getString(THEME, "default") ?: "default"
    }

    @JvmStatic
    fun setTheme(theme: String) {
        App.getInstance().preferences.edit().putString(THEME, theme).apply()
    }

    @JvmStatic
    fun isDynamicColorAccent(): Boolean {
        return App.getInstance().preferences.getBoolean(DYNAMIC_COLOR_ACCENT, true)
    }

    @JvmStatic
    fun setDynamicColorAccent(enabled: Boolean) {
        return App.getInstance().preferences.edit().putBoolean(DYNAMIC_COLOR_ACCENT, enabled).apply()
    }

    @JvmStatic
    fun isDarkThemeBlack(): Boolean {
        return App.getInstance().preferences.getBoolean(DARK_THEME_BLACK, false)
    }

    @JvmStatic
    fun setDarkThemeBlack(enabled: Boolean) {
        App.getInstance().preferences.edit().putBoolean(DARK_THEME_BLACK, enabled).apply()
    }

    @JvmStatic
    fun getColorAccent(): String {
        return App.getInstance().preferences.getString(COLOR_ACCENT, "DYNAMIC") ?: "DYNAMIC"
    }

    @JvmStatic
    fun setColorAccent(colorAccent: String) {
        App.getInstance().preferences.edit().putString(COLOR_ACCENT, colorAccent).apply()
    }
}

/**
 * Keep only the [max] most recently touched resume points, in place. Pure, so it is unit-tested
 * without SharedPreferences. Shared by every writer through [Preferences.writeResumePoints].
 */
internal fun capResumePoints(
    points: MutableMap<String, Preferences.ResumePoint>,
    max: Int
): MutableMap<String, Preferences.ResumePoint> {
    if (points.size <= max) return points
    val keep = points.entries.sortedByDescending { it.value.timestamp }.take(max)
    points.clear()
    for (entry in keep) points[entry.key] = entry.value
    return points
}
