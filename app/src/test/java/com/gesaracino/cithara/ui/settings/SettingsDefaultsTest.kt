package com.gesaracino.cithara.ui.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.sync.SharedPreferencesSyncSettings
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * F-006: AndroidX writes the `defaultValue` of global_preferences.xml the first time a Settings page
 * is inflated, so the value the app reads with nothing stored must be that same default. A key that
 * disagreed showed one look before Settings was opened and another after.
 *
 * Every key with a `defaultValue` needs a getter in [getters] or a reason in [excluded]; a new key
 * fails the test until it is added to one of them.
 */
@RunWith(AndroidJUnit4::class)
class SettingsDefaultsTest {
    private val prefs get() = App.getInstance().preferences

    @Before
    fun nothingStored() {
        prefs.edit().clear().commit()
    }

    /** What the app returns with nothing stored, as the text the XML default is compared with. */
    private val getters: Map<String, () -> Any?> = mapOf(
        "sync_starred_tracks_for_offline_use" to { Preferences.isStarredSyncEnabled() },
        "sync_starred_albums_for_offline_use" to { Preferences.isStarredAlbumsSyncEnabled() },
        "sync_starred_artists_for_offline_use" to { Preferences.isStarredArtistsSyncEnabled() },
        "library_background_refresh" to { SharedPreferencesSyncSettings(prefs).current().enabled },
        "library_background_refresh_unmetered_only" to { SharedPreferencesSyncSettings(prefs).current().unmeteredOnly },
        "download_wifi_only" to { Preferences.isDownloadWifiOnly() },
        "audio_transcode_download" to { Preferences.preferTranscodedDownload() },
        "audio_transcode_download_priority" to { Preferences.isServerPrioritizedInTranscodedDownload() },
        "audio_transcode_format_download" to { Preferences.getAudioTranscodeFormatTranscodedDownload() },
        "max_bitrate_download" to { Preferences.getBitrateTranscodedDownload() },
        "continuous_play" to { Preferences.isContinuousPlayEnabled() },
        // The getter returns the slider value minus one (the track that is playing).
        "number_tracks_keep_in_queue" to { Preferences.getNumberOfTracksKeepInQueue() + 1 },
        "fallback_to_random_tracks" to { Preferences.isFallbackToRandomTracksEnabled() },
        "custom_command_first_button" to { Preferences.getCustomCommandFirstButton() },
        "custom_command_second_button" to { Preferences.getCustomCommandSecondButton() },
        "min_star_rating" to { Preferences.getMinStarRatingAccepted() },
        "always_on_display" to { Preferences.isDisplayAlwaysOn() },
        "allow_playlist_duplicates" to { Preferences.allowPlaylistDuplicates() },
        "auto_download_lyrics" to { Preferences.isAutoDownloadLyricsEnabled() },
        "selected_equalizer" to { Preferences.getSelectedEqualizer() },
        "replay_gain_mode" to { Preferences.getReplayGainMode() },
        "replay_gain_prevent_clipping" to { Preferences.isReplayGainPreventClipping() },
        "loudness_preamp" to { Preferences.getLoudnessPreamp().toInt() },
        "audio_transcode_priority" to { Preferences.isServerPrioritized() },
        "audio_transcode_format_wifi" to { Preferences.getAudioTranscodeFormatWifi() },
        "max_bitrate_wifi" to { Preferences.getMaxBitrateWifi() },
        "audio_transcode_format_mobile" to { Preferences.getAudioTranscodeFormatMobile() },
        "max_bitrate_mobile" to { Preferences.getMaxBitrateMobile() },
        "wifi_only" to { Preferences.isWifiOnly() },
        "data_saving_mode" to { Preferences.isDataSavingMode() },
        "precache_tracks_count" to { Preferences.getPrecacheTracksCount() },
        "precache_wifi_only" to { Preferences.isPrecacheWifiOnly() },
        "song_preload_buffer" to { Preferences.getSongPreloadBuffer() },
        "streaming_cache_size" to { Preferences.getStreamingCacheSize() },
        "image_cache_size" to { Preferences.getImageCacheSize() },
        "image_size_list" to { Preferences.getListImageSize() },
        "image_size_page" to { Preferences.getPageImageSize() },
        "image_size_player" to { Preferences.getPlayerImageSize() },
        "network_ping_timeout_base" to { Preferences.getNetworkPingTimeout() },
        "tile_size" to { Preferences.getTileSize() },
        "rounded_corner" to { Preferences.isCornerRoundingEnabled() },
        "rounded_corner_size" to { Preferences.getRoundedCornerSize() },
        "audio_quality_per_item" to { Preferences.showAudioQuality() },
        "song_rating_per_item" to { Preferences.showItemStarRating() },
        "track_number_visible" to { Preferences.getTrackNumberVisible() },
        "album_year_visible" to { Preferences.getAlbumYearVisible() },
        "rating_per_item" to { Preferences.showItemRating() },
        "podcast_section_visibility" to { Preferences.isPodcastSectionVisible() },
        "radio_section_visibility" to { Preferences.isRadioSectionVisible() },
        "music_directory_section_visibility" to { Preferences.isMusicDirectorySectionVisible() },
        "album_detail" to { Preferences.showAlbumDetail() },
        // The switch off is the by-name order.
        "artist_sort_by_album_count" to { Preferences.getArtistSortOrder() == Constants.ARTIST_ORDER_BY_ALBUM_COUNT },
        "sort_search_chronologically" to { Preferences.isSearchSortingChronologicallyEnabled() },
        "home_sort_playlists" to { Preferences.getHomeSortPlaylists() },
        "androidauto_first_tab" to { Preferences.getAndroidAutoFirstTab() },
        "androidauto_second_tab" to { Preferences.getAndroidAutoSecondTab() },
        "androidauto_third_tab" to { Preferences.getAndroidAutoThirdTab() },
        "androidauto_fourth_tab" to { Preferences.getAndroidAutoFourthTab() },
        "androidauto_home_view" to { Preferences.isAndroidAutoHomeViewEnabled() },
        "androidauto_album_view" to { Preferences.isAndroidAutoAlbumViewEnabled() },
        "androidauto_playlist_view" to { Preferences.isAndroidAutoPlaylistViewEnabled() },
        "androidauto_radio_view" to { Preferences.isAndroidAutoRadioViewEnabled() },
        "androidauto_podcast_view" to { Preferences.isAndroidAutoPodcastViewEnabled() },
        "androidauto_shuffle_genre_songs" to { Preferences.isAndroidAutoShuffleGenreSongsEnabled() },
        "androidauto_shuffle_starred_tracks" to { Preferences.isAndroidAutoShuffleStarredTracksEnabled() },
        "androidauto_shuffle_playlists" to { Preferences.isAndroidAutoShufflePlaylistsEnabled() },
        "androidauto_shuffle_downloaded_tracks" to { Preferences.isAndroidAutoShuffleDownloadedTracksEnabled() },
        "androidauto_starred_for_made_for_you" to { Preferences.getAndroidAutoStarredForMadeForYou() },
        "upnp_enabled" to { Preferences.isUpnpEnabled() },
        "lan_remote_enabled" to { Preferences.isLanRemoteEnabled() },
        "scrobbling" to { Preferences.isScrobblingEnabled() },
        "share" to { Preferences.isSharingEnabled() },
        "queue_syncing" to { Preferences.isSyncronizationEnabled() },
        "server_log_enabled" to { Preferences.isServerLogEnabled() },
    )

    /** Keys with a default that no `Preferences` getter reads, each with the reason. */
    private val excluded: Map<String, String> = mapOf(
        "language" to "applied by the locale code in SettingsContainerFragment and the login screen, 'default' means the system language",
        "active_music_folder_id" to "the key is stored per server (active_music_folder_id_<serverId>); 'default' is the every-library sentinel",
    )

    @Test
    fun everyKeyWithADefaultHasAGetterOrAReason() {
        val missing = declaredDefaults().keys - getters.keys - excluded.keys

        assertTrue("add these keys to getters or excluded: $missing", missing.isEmpty())
    }

    @Test
    fun theTableHoldsNoKeyThatIsGone() {
        val stale = (getters.keys + excluded.keys) - declaredDefaults().keys

        assertTrue("these keys have no default in global_preferences.xml any more: $stale", stale.isEmpty())
    }

    @Test
    fun withNothingStoredTheAppReadsTheDefaultTheXmlDeclares() {
        val declared = declaredDefaults()
        val differing = getters.mapNotNull { (key, getter) ->
            val expected = declared.getValue(key)
            val actual = getter().toString()
            if (expected == actual) null else "$key: xml=$expected, code=$actual"
        }

        assertTrue("the code and the XML disagree on: $differing", differing.isEmpty())
    }

    @Test
    fun theCoverCornersAreRoundedByDefaultWithSizeSix() {
        assertEquals(true, Preferences.isCornerRoundingEnabled())
        assertEquals(6, Preferences.getRoundedCornerSize())
    }

    // ---- reading the XML

    private val res = File("src/main/res")

    private fun Element.attr(name: String): String? =
        (0 until attributes.length).map { attributes.item(it) }
            .firstOrNull { (it.localName ?: it.nodeName) == name }?.nodeValue

    /** The `defaultValue` of every preference that declares a key and a default in global_preferences.xml. */
    private fun declaredDefaults(): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(res, "xml/global_preferences.xml")).documentElement
        val nodes = root.getElementsByTagName("*")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.attr("key") != null && it.attr("defaultValue") != null }
            .associate { it.attr("key")!! to it.attr("defaultValue")!! }
    }
}
