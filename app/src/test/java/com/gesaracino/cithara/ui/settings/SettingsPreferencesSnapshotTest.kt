package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The Settings redesign moved every setting to a page of its own, and must not have changed one:
 * [OLD_ITEMS] is what global_preferences.xml declared before it (key, widget, default, entries,
 * range), and the new file has to declare the same, each on exactly one page.
 */
class SettingsPreferencesSnapshotTest {
    private class Item(
        val key: String,
        val tag: String,
        val defaultValue: String,
        val entryValues: String,
        val entries: String,
        val min: String,
        val max: String,
    )

    private class Declared(val element: Element, val page: String?)

    private val res = File("src/main/res")

    private fun parse(path: String): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(res, path)).documentElement

    private fun Element.attr(name: String): String =
        (0 until attributes.length).map { attributes.item(it) }
            .firstOrNull { (it.localName ?: it.nodeName) == name }?.nodeValue.orEmpty()

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    /** Every element with a key, with the page it is on (null for the main list). */
    private val declared: List<Declared> by lazy {
        val out = mutableListOf<Declared>()
        fun walk(node: Element, page: String?) {
            for (child in node.children()) {
                val key = child.attr("key")
                val childPage = if (key.startsWith("page_")) key else page
                if (key.isNotEmpty()) out += Declared(child, if (key.startsWith("page_")) null else page)
                walk(child, childPage)
            }
        }
        walk(parse("xml/global_preferences.xml"), null)
        out
    }

    private val byKey: Map<String, Declared> by lazy { declared.associateBy { it.element.attr("key") } }

    @Test
    fun noKeyIsDeclaredTwice() {
        val keys = declared.map { it.element.attr("key") }
        assertEquals(keys.toSet().size, keys.size)
    }

    @Test
    fun everyExistingSettingIsStillDeclaredAsBefore() {
        for (old in OLD_ITEMS) {
            val element = byKey[old.key]?.element ?: throw AssertionError("missing " + old.key)
            assertEquals(old.key, old.tag, element.tagName.substringAfterLast('.'))
            assertEquals(old.key, old.defaultValue, element.attr("defaultValue"))
            assertEquals(old.key, old.entryValues, element.attr("entryValues"))
            assertEquals(old.key, old.entries, element.attr("entries"))
            assertEquals(old.key, old.min, element.attr("min"))
            assertEquals(old.key, old.max, element.attr("max"))
        }
    }

    @Test
    fun theOnlyNewKeysArePagesAndTheCardsOfTheMainList() {
        val old = OLD_ITEMS.map { it.key }.toSet()
        val added = byKey.keys - old
        assertEquals(PAGES.keys + MAIN_LIST_ROWS + NEW_NON_SETTINGS + ABOUT_ROWS + SERVER_LOG, added)
    }

    @Test
    fun theBackgroundPlaybackRowStoresNothing() {
        val row = byKey.getValue("background_playback").element
        assertEquals("Preference", row.tagName)
        assertEquals("false", row.attr("persistent"))
        assertEquals("", row.attr("defaultValue"))
    }

    @Test
    fun theOnlyKeysGoneAreTheRowsTheNewScreenReplaces() {
        // "logout" is the sign out button now; the accordion sections are pages; the update check
        // is gone.
        assertTrue(REMOVED.none { it in byKey })
    }

    @Test
    fun everySettingIsOnExactlyOnePage() {
        val onPages = byKey.values.filter { it.page != null }.groupBy({ it.page!! }, { it.element.attr("key") })
        assertEquals(PAGES.keys, onPages.keys)
        for ((page, keys) in PAGES) assertEquals(page, keys, onPages.getValue(page))
        // Every old setting lives on a page; only the main list rows are outside them.
        val outside = byKey.values.filter { it.page == null }.map { it.element.attr("key") }.toSet()
        assertEquals(PAGES.keys + MAIN_LIST_ROWS, outside)
    }

    @Test
    fun theRowsOnTheMainListAreInOrder() {
        val root = parse("xml/global_preferences.xml")
        val top = root.children().map { it.attr("key").ifEmpty { "<group>" } }
        assertEquals(listOf("settings_search_bar", "settings_account_card", "<group>", "<group>", "<group>", "<group>", "<group>"), top)
        val pagesInOrder = root.children().filter { it.tagName == "PreferenceCategory" }
            .flatMap { it.children() }.map { it.attr("key") }
        assertEquals(PAGES.keys.toList(), pagesInOrder)
    }

    private companion object {
        // The last two are the app's own update check, which was removed for good.
        val REMOVED = setOf(
            "logout", "network_playback", "settings_androidauto_category_key",
            "settings_github_update_category_key", "github_update_check",
        )
        val MAIN_LIST_ROWS = setOf("settings_search_bar", "settings_account_card")

        // A deliberate addition after the redesign: a row of Settings > Playback that shows the
        // system's battery optimization state and opens the app's system page. It stores nothing
        // (persistent="false"), so it is not an old setting and not in the backup.
        val NEW_NON_SETTINGS = setOf("background_playback")

        // Public project information and Play-only billing status deliberately added to About.
        // These rows store no settings and are absent from backups.
        val ABOUT_ROWS = setOf(
            "about_license",
            "about_source_code",
            "about_privacy_policy",
            "about_upstream_tempus",
            "about_upstream_tempo",
            "play_purchase_section",
            "play_purchase_status",
            "play_purchase_action",
        )

        // A deliberate addition on Settings > About: the server log switch (off by default, left out
        // of backups), its section, and its Export and Clear rows, which store nothing.
        val SERVER_LOG = setOf("server_log_section", "server_log_enabled", "server_log_export", "server_log_clear")

        val PAGES: Map<String, List<String>> = linkedMapOf(
        "page_library" to listOf(
            "active_music_folder_id",
            "scan_library",
            "sync_starred_tracks_for_offline_use",
            "sync_starred_albums_for_offline_use",
            "sync_starred_artists_for_offline_use",
            "library_background_refresh",
            "library_background_refresh_unmetered_only"
        ),
        "page_downloads" to listOf(
            "download_wifi_only",
            "download_storage",
            "delete_download_storage",
            "audio_transcode_download",
            "audio_transcode_download_priority",
            "audio_transcode_format_download",
            "max_bitrate_download"
        ),
        "page_playback" to listOf(
            "continuous_play",
            "number_tracks_keep_in_queue",
            "fallback_to_random_tracks",
            "custom_command_first_button",
            "custom_command_second_button",
            // Added with the battery dialog's removal: not a setting, stores nothing.
            "background_playback",
            "min_star_rating",
            "always_on_display",
            "allow_playlist_duplicates",
            "auto_download_lyrics"
        ),
        "page_sound" to listOf(
            "selected_equalizer",
            "system_equalizer",
            "builtin_equalizer",
            "parametric_eq_import",
            "replay_gain_mode",
            "replay_gain_prevent_clipping",
            "loudness_preamp"
        ),
        "page_streaming" to listOf(
            "audio_transcode_priority",
            "audio_transcode_format_wifi",
            "max_bitrate_wifi",
            "audio_transcode_format_mobile",
            "max_bitrate_mobile",
            "wifi_only",
            "data_saving_mode",
            "precache_tracks_count",
            "precache_wifi_only",
            "song_preload_buffer",
            // Next to the size, on the page that has the cache sizes (STO-1).
            "streaming_cache_storage",
            "streaming_cache_size",
            "image_cache_size",
            "image_size_list",
            "image_size_page",
            "image_size_player",
            "network_ping_timeout_base"
        ),
        "page_appearance" to listOf(
            "language",
            "theme",
            "tile_size",
            "rounded_corner",
            "rounded_corner_size",
            "enable_drawer_on_portrait",
            "hide_bottom_navbar_on_portrait"
        ),
        "page_home_lists" to listOf(
            "audio_quality_per_item",
            "song_rating_per_item",
            "track_number_visible",
            "album_year_visible",
            "rating_per_item",
            "podcast_section_visibility",
            "radio_section_visibility",
            "music_directory_section_visibility",
            "album_detail",
            "artist_sort_by_album_count",
            "sort_search_chronologically",
            "home_sort_playlists"
        ),
        "page_android_auto" to listOf(
            "androidauto_first_tab",
            "androidauto_second_tab",
            "androidauto_third_tab",
            "androidauto_fourth_tab",
            "androidauto_home_view",
            "androidauto_album_view",
            "androidauto_playlist_view",
            "androidauto_radio_view",
            "androidauto_podcast_view",
            "androidauto_shuffle_genre_songs",
            "androidauto_shuffle_starred_tracks",
            "androidauto_shuffle_playlists",
            "androidauto_shuffle_downloaded_tracks",
            "androidauto_starred_for_made_for_you"
        ),
        "page_devices" to listOf(
            "upnp_enabled",
            "lan_remote_enabled",
            "lan_playback"
        ),
        "page_scrobbling" to listOf(
            "scrobbling",
            "share",
            "queue_syncing"
        ),
        "page_backup" to listOf(
            "backups"
        ),
        "page_about" to listOf(
            "version",
            "about_license",
            "about_source_code",
            "about_privacy_policy",
            "about_upstream_tempus",
            "about_upstream_tempo",
            "play_purchase_section",
            "play_purchase_status",
            "play_purchase_action",
            "server_log_section",
            "server_log_enabled",
            "server_log_export",
            "server_log_clear",
            "permissions"
        )
        )

        val OLD_ITEMS = listOf(
        Item("scan_library", "Preference", "", "", "", "", ""),
        Item("active_music_folder_id", "ListPreference", "default", "", "", "", ""),
        Item("network_ping_timeout_base", "EditTextPreference", "2", "", "", "", ""),
        Item("permissions", "Preference", "", "", "", "", ""),
        Item("backups", "Preference", "", "", "", "", ""),
        Item("language", "ListPreference", "default", "", "", "", ""),
        Item("theme", "Preference", "", "", "", "", ""),
        Item("always_on_display", "SwitchPreference", "false", "", "", "", ""),
        Item("tile_size", "ListPreference", "2", "@array/tile_size_divisor", "@array/tile_size_titles", "", ""),
        Item("enable_drawer_on_portrait", "SwitchPreference", "", "", "", "", ""),
        Item("hide_bottom_navbar_on_portrait", "SwitchPreference", "", "", "", "", ""),
        Item("rounded_corner", "SwitchPreference", "true", "", "", "", ""),
        Item("rounded_corner_size", "ListPreference", "6", "@array/rounded_corner_size_values", "@array/rounded_corner_size_titles", "", ""),
        Item("audio_quality_per_item", "SwitchPreference", "false", "", "", "", ""),
        Item("song_rating_per_item", "SwitchPreference", "false", "", "", "", ""),
        Item("track_number_visible", "SwitchPreference", "false", "", "", "", ""),
        Item("album_year_visible", "SwitchPreference", "false", "", "", "", ""),
        Item("rating_per_item", "SwitchPreference", "false", "", "", "", ""),
        Item("podcast_section_visibility", "SwitchPreference", "true", "", "", "", ""),
        Item("radio_section_visibility", "SwitchPreference", "true", "", "", "", ""),
        Item("auto_download_lyrics", "SwitchPreference", "false", "", "", "", ""),
        Item("music_directory_section_visibility", "SwitchPreference", "true", "", "", "", ""),
        Item("album_detail", "SwitchPreference", "false", "", "", "", ""),
        Item("artist_sort_by_album_count", "SwitchPreference", "false", "", "", "", ""),
        Item("sort_search_chronologically", "SwitchPreference", "false", "", "", "", ""),
        Item("selected_equalizer", "ListPreference", "0", "@array/selected_equalizer_values", "@array/selected_equalizer_entries", "", ""),
        Item("system_equalizer", "Preference", "", "", "", "", ""),
        Item("builtin_equalizer", "Preference", "", "", "", "", ""),
        Item("parametric_eq_import", "Preference", "", "", "", "", ""),
        Item("replay_gain_mode", "ListPreference", "disabled", "@array/replay_gain_values", "@array/replay_gain_titles", "", ""),
        Item("replay_gain_prevent_clipping", "SwitchPreference", "true", "", "", "", ""),
        Item("loudness_preamp", "SeekBarPreference", "0", "", "", "-15", "15"),
        Item("continuous_play", "SwitchPreference", "true", "", "", "", ""),
        Item("number_tracks_keep_in_queue", "SeekBarPreference", "30", "", "", "20", "100"),
        Item("fallback_to_random_tracks", "SwitchPreference", "false", "", "", "", ""),
        Item("custom_command_first_button", "ListPreference", "[heartID]", "@array/custom_commands_values", "@array/custom_commands_titles", "", ""),
        Item("custom_command_second_button", "ListPreference", "[repeatID]", "@array/custom_commands_values", "@array/custom_commands_titles", "", ""),
        Item("min_star_rating", "SeekBarPreference", "0", "", "", "0", "4"),
        Item("upnp_enabled", "SwitchPreference", "false", "", "", "", ""),
        Item("lan_remote_enabled", "SwitchPreference", "false", "", "", "", ""),
        Item("lan_playback", "Preference", "", "", "", "", ""),
        Item("allow_playlist_duplicates", "SwitchPreference", "false", "", "", "", ""),
        Item("home_sort_playlists", "ListPreference", "ORDER_BY_NAME", "@array/playlist_sort_option_values", "@array/playlist_sort_option_titles", "", ""),
        Item("streaming_cache_size", "ListPreference", "256", "@array/streaming_cache_size_values", "@array/streaming_cache_size_titles", "", ""),
        Item("image_cache_size", "ListPreference", "500", "@array/pref_cache_size_values", "@array/pref_cache_size_titles", "", ""),
        Item("image_size_list", "ListPreference", "300", "@array/pref_image_size_values", "@array/pref_image_size_titles", "", ""),
        Item("image_size_page", "ListPreference", "500", "@array/pref_image_size_values", "@array/pref_image_size_titles", "", ""),
        Item("image_size_player", "ListPreference", "500", "@array/pref_image_size_values", "@array/pref_image_size_titles", "", ""),
        Item("wifi_only", "SwitchPreference", "false", "", "", "", ""),
        Item("download_wifi_only", "SwitchPreference", "false", "", "", "", ""),
        Item("data_saving_mode", "SwitchPreference", "false", "", "", "", ""),
        Item("sync_starred_tracks_for_offline_use", "SwitchPreference", "false", "", "", "", ""),
        Item("sync_starred_albums_for_offline_use", "SwitchPreference", "false", "", "", "", ""),
        Item("sync_starred_artists_for_offline_use", "SwitchPreference", "false", "", "", "", ""),
        Item("song_preload_buffer", "ListPreference", "60", "@array/song_preload_buffer_values", "@array/song_preload_buffer_titles", "", ""),
        Item("precache_tracks_count", "ListPreference", "0", "@array/precache_tracks_values", "@array/precache_tracks_titles", "", ""),
        Item("precache_wifi_only", "SwitchPreference", "true", "", "", "", ""),
        Item("streaming_cache_storage", "Preference", "", "", "", "", ""),
        Item("download_storage", "Preference", "", "", "", "", ""),
        Item("delete_download_storage", "Preference", "", "", "", "", ""),
        Item("audio_transcode_priority", "SwitchPreference", "false", "", "", "", ""),
        Item("audio_transcode_format_wifi", "ListPreference", "raw", "@array/audio_transcode_format_wifi_list_values", "@array/audio_transcode_format_wifi_list_titles", "", ""),
        Item("max_bitrate_wifi", "ListPreference", "0", "@array/max_bitrate_wifi_list_values", "@array/max_bitrate_wifi_list_titles", "", ""),
        Item("audio_transcode_format_mobile", "ListPreference", "raw", "@array/audio_transcode_format_mobile_list_values", "@array/audio_transcode_format_mobile_list_titles", "", ""),
        Item("max_bitrate_mobile", "ListPreference", "0", "@array/max_bitrate_mobile_list_values", "@array/max_bitrate_mobile_list_titles", "", ""),
        Item("audio_transcode_download", "SwitchPreference", "false", "", "", "", ""),
        Item("audio_transcode_download_priority", "SwitchPreference", "false", "", "", "", ""),
        Item("audio_transcode_format_download", "ListPreference", "raw", "@array/audio_transcode_format_download_list_values", "@array/audio_transcode_format_download_list_titles", "", ""),
        Item("max_bitrate_download", "ListPreference", "0", "@array/max_bitrate_download_list_values", "@array/max_bitrate_download_list_titles", "", ""),
        Item("scrobbling", "SwitchPreference", "true", "", "", "", ""),
        Item("share", "SwitchPreference", "false", "", "", "", ""),
        Item("queue_syncing", "SwitchPreference", "false", "", "", "", ""),
        Item("library_background_refresh", "SwitchPreference", "true", "", "", "", ""),
        Item("library_background_refresh_unmetered_only", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_first_tab", "ListPreference", "0", "@array/aa_tab_values", "@array/aa_tab_titles", "", ""),
        Item("androidauto_second_tab", "ListPreference", "1", "@array/aa_tab_values", "@array/aa_tab_titles", "", ""),
        Item("androidauto_third_tab", "ListPreference", "2", "@array/aa_tab_values", "@array/aa_tab_titles", "", ""),
        Item("androidauto_fourth_tab", "ListPreference", "3", "@array/aa_tab_values", "@array/aa_tab_titles", "", ""),
        Item("androidauto_home_view", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_album_view", "SwitchPreference", "true", "", "", "", ""),
        Item("androidauto_playlist_view", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_radio_view", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_podcast_view", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_shuffle_genre_songs", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_shuffle_starred_tracks", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_shuffle_playlists", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_shuffle_downloaded_tracks", "SwitchPreference", "false", "", "", "", ""),
        Item("androidauto_starred_for_made_for_you", "ListPreference", "0", "@array/aa_starred_for_made_for_you_values", "@array/aa_starred_for_made_for_you_titles", "", ""),
        Item("version", "Preference", "", "", "", "", "")
        )
    }
}
