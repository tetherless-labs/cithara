package com.gesaracino.cithara.ui.settings

import android.content.Context
import androidx.fragment.app.FragmentActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.SettingsBackup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File

/**
 * Runs on the JVM with Robolectric: the Settings tree as the app inflates it. Each page has to
 * inflate on its own, hold the settings the code attaches behaviour to, and the backup has to see
 * the same settings as before the redesign.
 */
@RunWith(AndroidJUnit4::class)
class SettingsPagesTest {
    /** A page host: the same call SettingsContainerFragment makes, without the app around it. */
    class PageHost : PreferenceFragmentCompat() {
        var flavor: String = "full"

        override fun onCreatePreferences(savedInstanceState: android.os.Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.global_preferences, rootKey)
            SettingsFlavorRules.apply(preferenceScreen, flavor)
        }
    }

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun host(page: String?, flavor: String = "full"): PageHost {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val fragment = PageHost()
        fragment.flavor = flavor
        if (page != null) {
            fragment.arguments = android.os.Bundle().apply { putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, page) }
        }
        activity.supportFragmentManager.beginTransaction().add(fragment, null).commitNow()
        return fragment
    }

    private fun keysOf(group: PreferenceGroup): List<String> = buildList {
        for (i in 0 until group.preferenceCount) {
            val child = group.getPreference(i)
            child.key?.let { add(it) }
            if (child is PreferenceGroup) addAll(keysOf(child))
        }
    }

    private val pages = listOf(
        "page_library", "page_downloads", "page_playback", "page_sound", "page_streaming", "page_appearance",
        "page_home_lists", "page_android_auto", "page_devices", "page_scrobbling", "page_backup", "page_about",
    )

    @Test
    fun theMainListHasTheCardsAndEveryPageRow() {
        val root = host(null).preferenceScreen
        val keys = keysOf(root)
        for (key in listOf("settings_search_bar", "settings_account_card") + pages) {
            assertTrue(key, key in keys)
        }
        assertTrue(root.findPreference<Preference>("settings_search_bar") is SearchBarPreference)
        assertTrue(root.findPreference<Preference>("settings_account_card") is AccountCardPreference)
        // Signing out is the account card's button, not a row of its own.
        assertNull(root.findPreference<Preference>("settings_sign_out"))
    }

    @Test
    fun everyPageInflatesAndShowsOnlyItsOwnSettings() {
        for (page in pages) {
            val screen = host(page).preferenceScreen
            assertEquals(page, screen.key)
            assertNotNull(page, screen.title)
            val own = keysOf(screen)
            assertTrue(page, own.isNotEmpty())
            // A page does not contain the others, nor the cards of the main list.
            assertTrue(page, own.none { it.startsWith("page_") || it.startsWith("settings_account") })
        }
    }

    @Test
    fun everySettingTheContainerLooksUpIsOnExactlyOnePage() {
        val source = File("src/main/java/com/gesaracino/cithara/ui/fragment/SettingsContainerFragment.java").readText()
        val looked = Regex("""findPreference\("([a-z_]+)"\)""").findAll(source).map { it.groupValues[1] }.toSet()
        // Lookups that never matched a setting, before the redesign either: nothing was attached to them.
        val dead = setOf("app_equalizer", "replay_gain_preamp", "mini_shuffle_button_visibility")
        // The main list's own rows are wired by their keys on the main list, not on a page.
        val mainList = setOf("settings_search_bar", "settings_account_card")

        val onPages = pages.associateWith { keysOf(host(it).preferenceScreen).toSet() }
        for (key in looked - dead - mainList) {
            assertEquals(key, 1, onPages.values.count { key in it })
        }
        assertTrue(looked.containsAll(listOf("scan_library", "version", "permissions", "backups", "theme", "lan_playback")))
    }

    @Test
    fun theLanRemoteSwitchIsLookedUpThroughItsConstant() {
        // SettingsContainerFragment finds it by Preferences.LAN_REMOTE_ENABLED, which is its key.
        assertEquals("lan_remote_enabled", com.gesaracino.cithara.util.Preferences.LAN_REMOTE_ENABLED)
        assertTrue("lan_remote_enabled" in keysOf(host("page_devices").preferenceScreen))
    }

    @Test
    fun androidAutoIsGoneInTheLibreBuildOnly() {
        for ((flavor, expected) in listOf("full" to true, "play" to true, "libre" to false)) {
            val root = host(null, flavor).preferenceScreen
            assertEquals(flavor, expected, root.findPreference<Preference>("page_android_auto") != null)
            assertEquals(flavor, expected, "androidauto_first_tab" in keysOf(root))
        }
    }

    @Test
    fun noFlavorHasAnUpdateCheck() {
        for (flavor in listOf("full", "play", "libre")) {
            val root = host(null, flavor).preferenceScreen
            assertTrue(flavor, "github_update_check" !in keysOf(root))
            val about = host("page_about", flavor).preferenceScreen
            assertTrue(flavor, "github_update_check" !in keysOf(about))
            assertNull(flavor, about.findPreference<Preference>("settings_github_update_category_key"))
        }
    }

    @Test
    fun theAboutRowDoesNotMentionUpdates() {
        for (flavor in listOf("full", "play", "libre")) {
            val about = host(null, flavor).preferenceScreen.findPreference<Preference>("page_about")
            assertNotNull(flavor, about)
            assertEquals(flavor, "About", about!!.title.toString())
            assertEquals(flavor, "Version, license, source, privacy, credits", about.summary.toString())
            assertEquals(flavor, context.getString(R.string.settings_page_about_title), about.title.toString())
            assertEquals(flavor, context.getString(R.string.settings_page_about_summary), about.summary.toString())
        }
    }

    @Test
    fun theAboutPageHasPublicProjectLinksCreditsDiagnosticsAndPermissions() {
        val about = host("page_about").preferenceScreen
        val links = buildList {
            for (i in 0 until about.preferenceCount) {
                val category = about.getPreference(i) as PreferenceGroup
                for (j in 0 until category.preferenceCount) {
                    category.getPreference(j).intent?.data?.let { add(it.toString()) }
                }
            }
        }
        assertEquals(
            listOf(
                context.getString(R.string.settings_license_link),
                context.getString(R.string.settings_github_link),
                context.getString(R.string.settings_privacy_policy_link),
                context.getString(R.string.settings_upstream_tempus_link),
                context.getString(R.string.settings_upstream_tempo_link),
            ),
            links,
        )
        assertEquals(
            setOf(
                "version", "about_license", "about_source_code", "about_privacy_policy",
                "about_upstream_tempus", "about_upstream_tempo", "server_log_section",
                "server_log_enabled", "server_log_export", "server_log_clear", "permissions",
            ),
            keysOf(about).toSet(),
        )
    }

    @Test
    fun trialAndPurchaseAreVisibleOnlyInThePlayFlavor() {
        for ((flavor, visible) in listOf("full" to false, "libre" to false, "play" to true)) {
            val about = host("page_about", flavor).preferenceScreen
            assertEquals(flavor, visible, about.findPreference<Preference>("play_purchase_section") != null)
            assertEquals(flavor, visible, about.findPreference<Preference>("play_purchase_status") != null)
            assertEquals(flavor, visible, about.findPreference<Preference>("play_purchase_action") != null)
        }
    }

    @Test
    fun aPageThatIsGoneInAFlavorHasNoSettingsInTheSearch() {
        val index = SettingsSearchIndex(SettingsNode.from(host(null, "libre").preferenceScreen))
        assertTrue(index.entries.none { it.pageKey == "page_android_auto" })
        val github = SettingsSearchIndex(SettingsNode.from(host(null, "full").preferenceScreen))
        assertTrue(github.entries.any { it.pageKey == "page_android_auto" })
        assertTrue(github.entries.none { it.key == "github_update_check" })
    }

    @Test
    fun theSearchCoversEveryPage() {
        val index = SettingsSearchIndex(SettingsNode.from(host(null).preferenceScreen))
        assertEquals(pages.toSet(), index.entries.map { it.pageKey }.toSet())
        val wifi = index.search("wi-fi").first { it.key == "download_wifi_only" }
        assertEquals("Downloads & storage", wifi.pageTitle)
        assertEquals("Downloads & storage › Downloads", wifi.breadcrumb)
        // The plain-language titles are found under their new names.
        assertEquals("wifi_only", index.search("mobile data notice").single().key)
        // Title matches come first; the background refresh summary names the switch too.
        assertEquals("data_saving_mode", index.search("data saver").first().key)
        // Streaming and downloads each have a "Let the server decide" row (the download one has the same title since REM-022).
        assertEquals(
            setOf("audio_transcode_priority", "audio_transcode_download_priority"),
            index.search("let the server decide").map { it.key }.toSet(),
        )
    }

    @Test
    fun theStreamingCacheLocationIsOnTheCachePageRightBeforeTheSize() {
        val streaming = host("page_streaming").preferenceScreen
        val keys = keysOf(streaming)
        assertEquals(keys.indexOf("streaming_cache_storage") + 1, keys.indexOf("streaming_cache_size"))
        assertNull(host("page_downloads").preferenceScreen.findPreference<Preference>("streaming_cache_storage"))

        val index = SettingsSearchIndex(SettingsNode.from(host(null).preferenceScreen))
        val found = index.search("streaming cache storage").single { it.key == "streaming_cache_storage" }
        assertEquals("page_streaming", found.pageKey)
        assertEquals("Streaming & data", found.pageTitle)
        assertEquals("Cache", found.sectionTitle)
        assertEquals("Streaming & data › Cache", found.breadcrumb)
    }

    @Test
    fun theDownloadsPageHasNoStreamingCacheSectionAnyMore() {
        val downloads = host("page_downloads").preferenceScreen
        val titles = (0 until downloads.preferenceCount).map { downloads.getPreference(it).title?.toString() }
        assertTrue(titles.toString(), "Streaming cache" !in titles)
    }

    @Test
    fun theBackupSeesTheSameSettingsAsBeforeTheRedesign() {
        assertEquals(BACKUP_KEYS, SettingsBackup.keys(context).keys)
    }

    @Test
    fun theBackupStillReadsOldAndNewExports() {
        val keys = SettingsBackup.keys(context)
        val old = """{"format":"tempus-settings","version":1,"settings":{"wifi_only":true,"tile_size":"3"}}"""
        val new = """{"format":"cithara-settings","version":1,"settings":{"wifi_only":true,"tile_size":"3"}}"""
        assertEquals(mapOf("wifi_only" to true, "tile_size" to "3"), SettingsBackup.fromJson(old, keys))
        assertEquals(mapOf("wifi_only" to true, "tile_size" to "3"), SettingsBackup.fromJson(new, keys))
    }

    @Test
    fun anOldBackupWithTheRemovedUpdateCheckStillImports() {
        val keys = SettingsBackup.keys(context)
        assertNull(keys["github_update_check"])
        for (format in listOf("tempus-settings", "cithara-settings")) {
            val json = """{"format":"$format","version":1,"settings":{"github_update_check":false,"wifi_only":true,"tile_size":"3"}}"""
            // The removed key is ignored; the rest is read as before.
            assertEquals(mapOf("wifi_only" to true, "tile_size" to "3"), SettingsBackup.fromJson(json, keys))
        }
        val onlyOld = """{"format":"cithara-settings","version":1,"settings":{"github_update_check":true}}"""
        assertEquals(emptyMap<String, Any>(), SettingsBackup.fromJson(onlyOld, keys))
    }

    @Test
    fun theBackupDoesNotTreatPagesOrCardsAsSettings() {
        val keys = SettingsBackup.keys(context).keys
        assertTrue(keys.none { it.startsWith("page_") || it.startsWith("settings_") || it == "lan_playback" })
        assertNull(SettingsBackup.keys(context)["logout"])
    }

    private companion object {
        /** The keys SettingsBackup.keys returned before the redesign. */
        val BACKUP_KEYS = setOf(
        "album_detail",
        "album_year_visible",
        "allow_playlist_duplicates",
        "always_on_display",
        "androidauto_album_view",
        "androidauto_first_tab",
        "androidauto_fourth_tab",
        "androidauto_home_view",
        "androidauto_playlist_view",
        "androidauto_podcast_view",
        "androidauto_radio_view",
        "androidauto_second_tab",
        "androidauto_shuffle_downloaded_tracks",
        "androidauto_shuffle_genre_songs",
        "androidauto_shuffle_playlists",
        "androidauto_shuffle_starred_tracks",
        "androidauto_starred_for_made_for_you",
        "androidauto_third_tab",
        "artist_sort_by_album_count",
        "audio_quality_per_item",
        "audio_transcode_download",
        "audio_transcode_download_priority",
        "audio_transcode_format_download",
        "audio_transcode_format_mobile",
        "audio_transcode_format_wifi",
        "audio_transcode_priority",
        "auto_download_lyrics",
        "color_accent",
        "continuous_play",
        "custom_command_first_button",
        "custom_command_second_button",
        "dark_theme_black",
        "data_saving_mode",
        "download_wifi_only",
        "dynamic_color_accent",
        "enable_drawer_on_portrait",
        // The next four were added to the backup on purpose in REM-019 (the equalizer data travels with its choice).
        "equalizer_band_levels",
        "equalizer_enabled",
        "parametric_eq_name",
        "parametric_eq_profile",
        "fallback_to_random_tracks",
        "hide_bottom_navbar_on_portrait",
        "home_sort_playlists",
        "image_cache_size",
        // The single "image_size" became these three (UX-051).
        "image_size_list",
        "image_size_page",
        "image_size_player",
        "lan_remote_enabled",
        "language",
        "library_background_refresh",
        "library_background_refresh_unmetered_only",
        "loudness_preamp",
        "max_bitrate_download",
        "max_bitrate_mobile",
        "max_bitrate_wifi",
        "min_star_rating",
        "music_directory_section_visibility",
        "network_ping_timeout_base",
        "number_tracks_keep_in_queue",
        "podcast_section_visibility",
        "precache_tracks_count",
        "precache_wifi_only",
        "queue_syncing",
        "radio_section_visibility",
        "rating_per_item",
        "replay_gain_mode",
        "replay_gain_prevent_clipping",
        "rounded_corner",
        "rounded_corner_size",
        "scrobbling",
        "selected_equalizer",
        "share",
        "song_preload_buffer",
        "song_rating_per_item",
        "sort_search_chronologically",
        "streaming_cache_size",
        "sync_starred_albums_for_offline_use",
        "sync_starred_artists_for_offline_use",
        "sync_starred_tracks_for_offline_use",
        "theme",
        "tile_size",
        "track_number_visible",
        "upnp_enabled",
        "wifi_only"
        )
    }
}
