package com.gesaracino.cithara.util

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.media.TranscodeFormats
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * MEDIA-006 (F-12, SUB-MEDIA-001): `MusicUtil` asks the active server for the stored format only when that server
 * produces it, and for the original file (`raw`, no limit) when it does not. It reads the stored choice and the stored
 * profile of the active server, so it works offline; the stored value is never rewritten.
 *
 * The URLs are built through the real signed-in client. The active server's profile is the one `ServerProfileStore`
 * holds for the id the rule signs in with. FU-19: `ActiveServer` stays bound to the first Robolectric test's
 * preferences, so this test points it at the preferences of its own application for its duration (see [bindActiveServer]).
 */
@RunWith(AndroidJUnit4::class)
class MusicUtilTranscodeFormatTest {

    @get:Rule
    val subsonic = SubsonicClientRule.forUrl(SERVER)

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences: SharedPreferences get() = App.getInstance().preferences

    private var boundObserver: Any? = null
    private var originalPreferences: SharedPreferences? = null

    @Before
    fun setUp() {
        subsonic.signIn()
        // The shared store of TranscodeFormats is bound to the preferences of the first application that used it.
        TranscodeFormats.resetSharedStoreForTests()
        bindActiveServer()
        MusicUtil.primeActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
        useNetwork(NetworkCapabilities.TRANSPORT_WIFI)
    }

    @After
    fun tearDown() {
        // Back to the preferences ActiveServer was bound to, and to Wi-Fi in the transport memo.
        observerPrefsField()?.let { field -> boundObserver?.let { field.set(it, originalPreferences) } }
        MusicUtil.primeActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
        TranscodeFormats.resetSharedStoreForTests()
    }

    // ---- the shared store follows the preferences

    @Test
    fun theActiveServerHelpersFollowAProfileChangeAndAServerSwitch() {
        val first = Preferences.getServerId().orEmpty()
        store("audio_transcode_format_wifi", "aac")

        // Used once, so the shared store exists; a later change of the stored profile is still seen.
        activeServerIs("navidrome")
        assertEquals("aac", TranscodeFormats.effectiveForActiveServer("aac"))
        assertEquals(listOf("raw", "opus", "aac", "mp3"), TranscodeFormats.offeredForActiveServer().toList())
        activeServerIs("lms")
        assertEquals("raw", TranscodeFormats.effectiveForActiveServer("aac"))
        assertEquals(listOf("raw", "opus", "mp3"), TranscodeFormats.offeredForActiveServer().toList())
        assertEquals("raw", MusicUtil.getStreamUri("song-1").getQueryParameter("format"))
        activeServerIs(null)
        assertEquals("aac", TranscodeFormats.effectiveForActiveServer("aac"))
        assertEquals(TranscodeFormats.ALL, TranscodeFormats.offeredForActiveServer().toList())

        // Another server becomes the active one: its profile decides, the first one's no longer does.
        ServerProfileStore().put("other-server", ServerProfile(type = "ampache", refreshedAt = 1L))
        ServerProfileStore().put(first, ServerProfile(type = "navidrome", refreshedAt = 1L))
        assertEquals("aac", TranscodeFormats.effectiveForActiveServer("aac"))
        preferences.edit().putString("server_id", "other-server").commit()
        assertEquals("other-server", com.gesaracino.cithara.library.server.ActiveServer.current())
        assertEquals("raw", TranscodeFormats.effectiveForActiveServer("aac"))
        assertEquals(listOf("raw", "mp3"), TranscodeFormats.offeredForActiveServer().toList())
        preferences.edit().putString("server_id", first).commit()
        assertEquals("aac", TranscodeFormats.effectiveForActiveServer("aac"))
        // No active server: every format, as with an unknown one.
        preferences.edit().remove("server_id").commit()
        assertEquals(TranscodeFormats.ALL, TranscodeFormats.offeredForActiveServer().toList())
    }

    // ---- the stream: Wi-Fi and mobile data

    @Test
    fun aFormatTheServerCannotProduceStreamsTheOriginalFile() {
        activeServerIs("lms")
        store("audio_transcode_format_wifi", "flac")
        store("max_bitrate_wifi", "128")

        val uri = MusicUtil.getStreamUri("song-1")

        assertEquals("raw", uri.getQueryParameter("format"))
        assertEquals("a raw stream has no limit", "0", uri.getQueryParameter("maxBitRate"))
        assertEquals("raw", MusicUtil.getTranscodingFormatPreference())
        assertEquals("0", MusicUtil.getBitratePreference())
        assertEquals("the stored choice is not rewritten", "flac", preferences.getString("audio_transcode_format_wifi", null))
        assertEquals("the stored limit is not rewritten", "128", preferences.getString("max_bitrate_wifi", null))
    }

    @Test
    fun aFormatTheServerProducesIsStreamedAsStoredWithItsLimit() {
        activeServerIs("lms")
        store("audio_transcode_format_wifi", "opus")
        store("max_bitrate_wifi", "128")

        val uri = MusicUtil.getStreamUri("song-1")

        assertEquals("opus", uri.getQueryParameter("format"))
        assertEquals("128", uri.getQueryParameter("maxBitRate"))
        assertEquals("opus", MusicUtil.getTranscodingFormatPreference())
        assertEquals("128", MusicUtil.getBitratePreference())
    }

    @Test
    fun eachServerTypeAsksForTheFormatsItProducesAndForTheOriginalOtherwise() {
        val produced = mapOf(
            "navidrome" to setOf("mp3", "opus", "aac"),
            "gonic" to setOf("mp3", "opus"),
            "lms" to setOf("mp3", "opus"),
            "ampache" to setOf("mp3"),
            "nextcloud music" to setOf("mp3", "opus", "aac"),
        )
        for ((type, formats) in produced) {
            activeServerIs(type)
            for (stored in listOf("raw", "opus", "aac", "mp3", "flac")) {
                store("audio_transcode_format_wifi", stored)
                store("max_bitrate_wifi", "192")
                val wanted = if (stored == "raw" || stored in formats) stored else "raw"

                val uri = MusicUtil.getStreamUri("song-1")

                assertEquals("'$stored' stored on $type", wanted, uri.getQueryParameter("format"))
                assertEquals("limit for '$stored' on $type", if (wanted == "raw") "0" else "192", uri.getQueryParameter("maxBitRate"))
            }
        }
    }

    @Test
    fun theMobileFormatFollowsTheSameRule() {
        activeServerIs("gonic")
        useNetwork(NetworkCapabilities.TRANSPORT_CELLULAR)
        MusicUtil.primeActiveTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        store("audio_transcode_format_mobile", "aac")
        store("max_bitrate_mobile", "96")
        // Wi-Fi's choice is another one and must not leak into the mobile answer.
        store("audio_transcode_format_wifi", "mp3")

        val unsupported = MusicUtil.getStreamUri("song-1")
        assertEquals("raw", unsupported.getQueryParameter("format"))
        assertEquals("0", unsupported.getQueryParameter("maxBitRate"))

        store("audio_transcode_format_mobile", "opus")
        val supported = MusicUtil.getStreamUri("song-1")
        assertEquals("opus", supported.getQueryParameter("format"))
        assertEquals("96", supported.getQueryParameter("maxBitRate"))
    }

    @Test
    fun anUnknownServerGetsEveryStoredFormatAsToday() {
        // No profile stored: no rule is active.
        for (stored in listOf("raw", "opus", "aac", "mp3", "flac")) {
            store("audio_transcode_format_wifi", stored)
            store("max_bitrate_wifi", "128")

            assertEquals("'$stored' with no profile", stored, MusicUtil.getStreamUri("song-1").getQueryParameter("format"))
        }
        // A profile with no type, and a type the registry does not know.
        for (type in listOf(null, "", "airsonic-advanced")) {
            activeServerIs(type)
            store("audio_transcode_format_wifi", "flac")
            assertEquals("flac on type '$type'", "flac", MusicUtil.getStreamUri("song-1").getQueryParameter("format"))
        }
    }

    @Test
    fun withNoNetworkTheOriginalFileIsAskedWhateverTheStoredFormat() {
        activeServerIs("navidrome")
        store("audio_transcode_format_wifi", "aac")
        store("max_bitrate_wifi", "128")
        useNetwork(null)

        val uri = MusicUtil.getStreamUri("song-1")

        assertEquals("raw", uri.getQueryParameter("format"))
        assertEquals("0", uri.getQueryParameter("maxBitRate"))
    }

    @Test
    fun theStoredProfileIsReadSoNothingNeedsTheNetwork() {
        // The type is read from the profile stored on the device: with no network the answer is the same as with one.
        activeServerIs("lms")
        store("audio_transcode_format_wifi", "aac")
        store("max_bitrate_wifi", "128")
        assertEquals("raw", MusicUtil.getStreamUri("song-1").getQueryParameter("format"))
        useNetwork(NetworkCapabilities.TRANSPORT_WIFI)
        assertEquals("raw", MusicUtil.getStreamUri("song-1").getQueryParameter("format"))
    }

    @Test
    fun letTheServerDecideStillSendsNoFormatAtAll() {
        activeServerIs("lms")
        store("audio_transcode_priority", true)
        store("audio_transcode_format_wifi", "flac")

        val uri = MusicUtil.getStreamUri("song-1")

        assertNull(uri.getQueryParameter("format"))
        assertNull(uri.getQueryParameter("maxBitRate"))
    }

    @Test
    fun anAddressTheAppAlreadyHoldsIsRewrittenWithTheEffectiveFormat() {
        activeServerIs("lms")
        store("audio_transcode_format_wifi", "aac")
        store("max_bitrate_wifi", "128")
        val held = Uri.parse("$SERVER/rest/stream?u=alice&v=1.16.1&c=Cithara&maxBitRate=64&format=opus&id=song-1")

        val updated = MusicUtil.updateStreamUri(held)

        assertEquals("raw", updated.getQueryParameter("format"))
        assertEquals("0", updated.getQueryParameter("maxBitRate"))
    }

    // ---- the downloads

    @Test
    fun aDownloadFormatTheServerCannotProduceIsTheOriginalFile() {
        activeServerIs("nextcloud music")
        store("audio_transcode_download", true)
        store("audio_transcode_format_download", "flac")
        store("max_bitrate_download", "192")

        assertEquals("raw", MusicUtil.getTranscodingFormatPreferenceForDownload())
        assertEquals("0", MusicUtil.getBitratePreferenceForDownload())
        val uri = MusicUtil.getTranscodedDownloadUri("song-1")
        assertEquals("raw", uri.getQueryParameter("format"))
        assertEquals("0", uri.getQueryParameter("maxBitRate"))
        assertEquals("the stored choice is not rewritten", "flac", preferences.getString("audio_transcode_format_download", null))

        // The row of a file that was not transcoded keeps the source's metadata.
        val row = Download("song-1").apply { suffix = "flac"; bitrate = 900 }
        MusicUtil.applyTranscodedDownloadMetadata(row)
        assertEquals("flac", row.suffix)
        assertEquals(900, row.bitrate)
    }

    @Test
    fun aDownloadFormatTheServerProducesIsDownloadedAndDescribedAsStored() {
        activeServerIs("nextcloud music")
        store("audio_transcode_download", true)
        store("audio_transcode_format_download", "opus")
        store("max_bitrate_download", "192")

        assertEquals("opus", MusicUtil.getTranscodingFormatPreferenceForDownload())
        assertEquals("192", MusicUtil.getBitratePreferenceForDownload())
        val uri = MusicUtil.getTranscodedDownloadUri("song-1")
        assertEquals("opus", uri.getQueryParameter("format"))
        assertEquals("192", uri.getQueryParameter("maxBitRate"))

        val row = Download("song-1").apply { suffix = "flac"; bitrate = 900 }
        MusicUtil.applyTranscodedDownloadMetadata(row)
        assertEquals("opus", row.suffix)
        assertEquals(192, row.bitrate)
    }

    @Test
    fun anUnknownServerDownloadsAsStored() {
        store("audio_transcode_download", true)
        store("audio_transcode_format_download", "flac")
        store("max_bitrate_download", "0")

        assertEquals("flac", MusicUtil.getTranscodingFormatPreferenceForDownload())
        assertEquals("flac", MusicUtil.getTranscodedDownloadUri("song-1").getQueryParameter("format"))
    }

    // ---- helpers

    private fun activeServerIs(type: String?) {
        val serverId = Preferences.getServerId().orEmpty()
        ServerProfileStore().put(serverId, ServerProfile(type = type, refreshedAt = 1L))
    }

    private fun store(key: String, value: String) {
        preferences.edit().putString(key, value).commit()
    }

    private fun store(key: String, value: Boolean) {
        preferences.edit().putBoolean(key, value).commit()
    }

    private fun useNetwork(transport: Int?) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = transport?.let {
            ShadowNetworkCapabilities.newInstance().also { caps ->
                shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(caps).addTransportType(it)
            }
        }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    }

    /** The private preferences field of the observer `ActiveServer` reads the active server id from. */
    private fun observerPrefsField() =
        boundObserver?.javaClass?.getDeclaredField("prefs")?.apply { isAccessible = true }

    /**
     * Points `ActiveServer.current()` at the preferences of this test's application (FU-19: it stays bound to those of
     * the first test that used it, so it would read an id another test wrote).
     */
    private fun bindActiveServer() {
        ActiveServer.current() // creates the observer
        val delegate = ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }.get(null)
        boundObserver = (delegate as Lazy<*>).value
        val field = observerPrefsField()!!
        originalPreferences = field.get(boundObserver) as SharedPreferences
        field.set(boundObserver, PreferenceManager.getDefaultSharedPreferences(App.getContext()))
        assertEquals(
            "Harness check: the active server is the one the rule signed in",
            Preferences.getServerId(),
            ActiveServer.current(),
        )
    }

    private companion object {
        const val SERVER = "http://music.example.test:4533"
    }
}
