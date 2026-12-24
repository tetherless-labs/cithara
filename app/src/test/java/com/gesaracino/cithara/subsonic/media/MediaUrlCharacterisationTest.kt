package com.gesaracino.cithara.subsonic.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.glide.CoverArtCacheKey
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.auth.PasswordEncoding
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.util.StreamingCacheKeyFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * TEST-011: characterisation of the media URLs Cithara builds today (stream, download, transcoded
 * download, cover art), mode by mode (`docs/api/evidence/cithara-media-delivery.md` section 3.2).
 * It pins what the code does, parameter order included, and judges nothing: ARCH-001 moves the
 * builders and MEDIA-001 changes some of these strings on purpose, and each expectation here is the
 * safety net for them. Stored download URLs are reused verbatim, so a changed order would orphan
 * them.
 *
 * The URLs are built through the real signed-in client ([SubsonicClientRule.signIn]), against a
 * fixed address, so the whole string is compared. The credential values are the only part masked:
 * their shape is checked first (`t` 32 hex digits, `s` and `p` not empty) and then each is replaced
 * by a placeholder, so no secret is ever compared or printed. The protocol version comes from the
 * client's own constant, never a literal.
 *
 * Every mode runs for token authentication (`s` and `t`) and for Legacy (`p`). The active network
 * is the connectivity shadow, with the one second transport memo of [MusicUtil] expired before each
 * read.
 *
 * MEDIA-001 changed three expectations, each marked "MEDIA-001 (changed)" where it stands: every
 * parameter is percent-encoded (an id with a space or a slash, a space in the user name written
 * `%20` instead of `+`) and `p` is `enc%3A` and hex pairs (a shape check instead of "not empty").
 *
 * Out of scope: internet radio (the station address is played as given), Cast (the item's existing
 * address) and the Android Auto and UPnP callers, which call these same builders.
 */
@RunWith(AndroidJUnit4::class)
class MediaUrlCharacterisationTest {

    @get:Rule
    val subsonic = SubsonicClientRule.forUrl(SERVER)

    private val version: String get() = App.getSubsonicClientInstance(false).apiVersion.versionString

    @Before
    fun startOnWifi() {
        // The transport memo is static and outlives a test, and the shadow clock starts every test
        // low: a memo left by an earlier test would look recent. Overwrite it, then let it expire.
        MusicUtil.primeActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
        useNetwork(NetworkCapabilities.TRANSPORT_WIFI)
    }

    @After
    fun leaveTheMemoOnWifi() {
        MusicUtil.primeActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    // --- Stream: the transcoding settings ---

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun freshInstallStreamsRawWithNoBitrateLimit() = inBothAuthModes { legacy ->
        assertUrl(legacy, stream(legacy, "&maxBitRate=0&format=raw&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun freshInstallOnMobileStreamsRawWithNoBitrateLimit() = inBothAuthModes { legacy ->
        useNetwork(NetworkCapabilities.TRANSPORT_CELLULAR)

        assertUrl(legacy, stream(legacy, "&maxBitRate=0&format=raw&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun rawFormatForcesTheBitrateToZeroWhateverTheBitrateSetting() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "raw")
        setString("max_bitrate_wifi", "192")

        assertUrl(legacy, stream(legacy, "&maxBitRate=0&format=raw&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aTranscodedFormatSendsItsBitrate() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")

        assertUrl(legacy, stream(legacy, "&maxBitRate=128&format=opus&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aTranscodedFormatWithTheOriginalBitrateSendsZero() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "mp3")
        setString("max_bitrate_wifi", "0")

        assertUrl(legacy, stream(legacy, "&maxBitRate=0&format=mp3&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun mobileUsesTheMobileSettings() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "flac")
        setString("max_bitrate_wifi", "320")
        setString("audio_transcode_format_mobile", "aac")
        setString("max_bitrate_mobile", "96")
        useNetwork(NetworkCapabilities.TRANSPORT_CELLULAR)

        assertUrl(legacy, stream(legacy, "&maxBitRate=96&format=aac&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aNetworkThatIsNeitherWifiNorMobileUsesTheWifiSettings() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "160")
        setString("audio_transcode_format_mobile", "mp3")
        setString("max_bitrate_mobile", "64")
        useNetwork(NetworkCapabilities.TRANSPORT_ETHERNET)

        assertUrl(legacy, stream(legacy, "&maxBitRate=160&format=opus&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun noNetworkStreamsRawWhateverTheSettings() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")
        setString("audio_transcode_format_mobile", "mp3")
        setString("max_bitrate_mobile", "64")
        useNetwork(null)

        assertUrl(legacy, stream(legacy, "&maxBitRate=0&format=raw&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun lettingTheServerDecideSendsNeitherBitrateNorFormat() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")
        setBoolean("audio_transcode_priority", true)

        assertUrl(legacy, stream(legacy, "&id=song-1"), MusicUtil.getStreamUri("song-1"))
    }

    // --- Stream: a queued item after a network change ---

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aQueuedItemAfterANetworkChangeGetsBitrateAndFormatAfterTheId() = inBothAuthModes { legacy ->
        val queued = MusicUtil.getStreamUri("song-1")
        setString("audio_transcode_format_mobile", "opus")
        setString("max_bitrate_mobile", "96")
        useNetwork(NetworkCapabilities.TRANSPORT_CELLULAR)

        assertUrl(legacy, stream(legacy, "&id=song-1&maxBitRate=96&format=opus"), MusicUtil.updateStreamUri(queued))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aQueuedTranscodedItemBackOnRawIsRewrittenAfterTheId() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "mp3")
        setString("max_bitrate_wifi", "192")
        val queued = MusicUtil.getStreamUri("song-1")
        setString("audio_transcode_format_wifi", "raw")

        assertUrl(legacy, stream(legacy, "&id=song-1&maxBitRate=0&format=raw"), MusicUtil.updateStreamUri(queued))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aQueuedItemRewrittenTwiceKeepsOneBitrateAndOneFormat() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")
        val once = MusicUtil.updateStreamUri(MusicUtil.getStreamUri("song-1"))

        assertUrl(legacy, stream(legacy, "&id=song-1&maxBitRate=128&format=opus"), MusicUtil.updateStreamUri(once))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aQueuedItemWhenTheServerDecidesLosesBitrateAndFormat() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")
        val queued = MusicUtil.getStreamUri("song-1")
        setBoolean("audio_transcode_priority", true)

        assertUrl(legacy, stream(legacy, "&id=song-1"), MusicUtil.updateStreamUri(queued))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aLocalFileItemIsNotRewritten() {
        val file = Uri.parse("file:///storage/emulated/0/Music/song-1.mp3")
        val content = Uri.parse("content://media/external/audio/media/1")

        assertSame(file, MusicUtil.updateStreamUri(file))
        assertSame(content, MusicUtil.updateStreamUri(content))
    }

    // --- Stream: seeking in a transcoded stream ---

    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-004")
    @Test
    fun aSeekInATranscodedStreamPutsTheOffsetBeforeTheId() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=128&format=opus&timeOffset=90&id=song-1"),
            MusicUtil.getStreamUri("song-1", 90)
        )
    }

    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-004")
    @Test
    fun aSeekToTheStartSendsNoOffset() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=128&format=opus&id=song-1"),
            MusicUtil.getStreamUri("song-1", 0)
        )
    }

    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-004")
    @Test
    fun aSeekWhenTheServerDecidesSendsTheOffsetAlone() = inBothAuthModes { legacy ->
        setBoolean("audio_transcode_priority", true)

        assertUrl(legacy, stream(legacy, "&timeOffset=45&id=song-1"), MusicUtil.getStreamUri("song-1", 45))
    }

    // --- Stream: podcast episode ---

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aPodcastEpisodeStreamsLikeASongWithItsStreamId() = inBothAuthModes { legacy ->
        // MappingUtil asks for the stream address by the episode's streamId, not its id.
        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=0&format=raw&id=stream-9"),
            MusicUtil.getStreamUri("stream-9")
        )

        setString("audio_transcode_format_wifi", "mp3")
        setString("max_bitrate_wifi", "64")

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=64&format=mp3&id=stream-9"),
            MusicUtil.getStreamUri("stream-9")
        )
    }

    // --- Download ---

    @SpecRequirement("SUB-MEDIA-002")
    @Test
    fun anOriginalDownloadUsesTheDownloadOperationWithNoTranscodingParameters() = inBothAuthModes { legacy ->
        assertUrl(legacy, operation("download", legacy, "&id=song-1"), MusicUtil.getDownloadUri("song-1", null))
    }

    @SpecRequirement("SUB-MEDIA-002")
    @Test
    fun aDownloadWithAnEmptyStoredAddressIsBuiltAsIfThereWasNoRow() = inBothAuthModes { legacy ->
        val row = Download("song-1", downloadUri = "")

        assertUrl(legacy, operation("download", legacy, "&id=song-1"), MusicUtil.getDownloadUri("song-1", row))
    }

    @SpecRequirement("SUB-MEDIA-002")
    @Test
    fun aStoredDownloadAddressIsReusedVerbatim() {
        // Not masked: the address is the stored text, and it holds no credential here.
        val stored = "https://stored.example.test/rest/download?u=stored&s=old&t=old&v=1.12.0&c=Old&id=song-1"
        val row = Download("song-1", downloadState = 1, downloadUri = stored)

        assertEquals(stored, MusicUtil.getDownloadUri("song-1", row).toString())
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aTranscodedDownloadWithDefaultsStreamsRaw() = inBothAuthModes { legacy ->
        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=0&format=raw&id=song-1"),
            MusicUtil.getTranscodedDownloadUri("song-1")
        )
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aTranscodedDownloadSendsItsOwnFormatAndBitrate() = inBothAuthModes { legacy ->
        setBoolean("audio_transcode_download", true)
        setString("audio_transcode_format_download", "opus")
        setString("max_bitrate_download", "96")
        // The streaming settings play no part in a download.
        setString("audio_transcode_format_wifi", "mp3")
        setString("max_bitrate_wifi", "320")

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=96&format=opus&id=song-1"),
            MusicUtil.getTranscodedDownloadUri("song-1")
        )
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aRawTranscodedDownloadForcesTheBitrateToZero() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_download", "raw")
        setString("max_bitrate_download", "320")

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=0&format=raw&id=song-1"),
            MusicUtil.getTranscodedDownloadUri("song-1")
        )
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aTranscodedDownloadWhenTheServerDecidesSendsNeitherBitrateNorFormat() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_download", "opus")
        setString("max_bitrate_download", "96")
        setBoolean("audio_transcode_download_priority", true)

        assertUrl(legacy, stream(legacy, "&id=song-1"), MusicUtil.getTranscodedDownloadUri("song-1"))
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aTranscodedDownloadIgnoresTheNetwork() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_download", "mp3")
        setString("max_bitrate_download", "128")
        useNetwork(null)

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=128&format=mp3&id=song-1"),
            MusicUtil.getTranscodedDownloadUri("song-1")
        )
    }

    // --- Cover art ---

    @SpecRequirement("SUB-MEDIA-003")
    @Test
    fun aCoverWithASizeSendsItBeforeTheId() = inBothAuthModes { legacy ->
        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&size=300&id=cover-1"),
            CustomGlideRequest.createUrl("cover-1", 300)
        )
    }

    @SpecRequirement("SUB-MEDIA-003")
    @Test
    fun aCoverWithoutASizeSendsNoSize() = inBothAuthModes { legacy ->
        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&id=cover-1"),
            CustomGlideRequest.createUrl("cover-1", -1)
        )
    }

    @SpecRequirement("SUB-MEDIA-003")
    @Test
    fun aCoverIgnoresTheTranscodingSettings() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")
        setBoolean("audio_transcode_priority", true)

        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&size=600&id=cover-1"),
            CustomGlideRequest.createUrl("cover-1", 600)
        )
    }

    // --- The server address ---

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun everyMediaUrlUsesTheServerAddress() = inBothAuthModes { legacy ->
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")
        setString("audio_transcode_format_download", "mp3")
        setString("max_bitrate_download", "64")

        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=128&format=opus&id=song-1", SERVER),
            MusicUtil.getStreamUri("song-1")
        )
        assertUrl(
            legacy,
            operation("download", legacy, "&id=song-1", SERVER),
            MusicUtil.getDownloadUri("song-1", null)
        )
        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=64&format=mp3&id=song-1", SERVER),
            MusicUtil.getTranscodedDownloadUri("song-1")
        )
        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&size=300&id=cover-1", SERVER),
            CustomGlideRequest.createUrl("cover-1", 300)
        )
    }

    // --- Encoding ---

    @SpecRequirement("SUB-AUTH-005", "SUB-MEDIA-001")
    @Test
    fun theUserNameIsPercentEncodedInEveryMediaUrl() = inBothAuthModes { legacy ->
        Preferences.setUser("a b&c")
        App.refreshSubsonicClient()

        // MEDIA-001 (changed): the space is `%20`; it was `+` when only `u` was form-encoded.
        val encoded = "a%20b%26c"
        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=0&format=raw&id=song-1", user = encoded),
            MusicUtil.getStreamUri("song-1")
        )
        assertUrl(
            legacy,
            operation("download", legacy, "&id=song-1", user = encoded),
            MusicUtil.getDownloadUri("song-1", null)
        )
        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&size=300&id=cover-1", user = encoded),
            CustomGlideRequest.createUrl("cover-1", 300)
        )
    }

    @SpecRequirement("SUB-AUTH-005", "SUB-MEDIA-001")
    @Test
    fun theIdIsPercentEncodedInEveryMediaUrl() = inBothAuthModes { legacy ->
        // MEDIA-001 (changed): the id was appended as given (`&id=a b/c`).
        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=0&format=raw&id=a%20b%2Fc"),
            MusicUtil.getStreamUri("a b/c")
        )
        assertUrl(legacy, operation("download", legacy, "&id=x%26y"), MusicUtil.getDownloadUri("x&y", null))
        assertUrl(
            legacy,
            stream(legacy, "&maxBitRate=0&format=raw&id=dc-1%3A2"),
            MusicUtil.getTranscodedDownloadUri("dc-1:2")
        )
        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&size=300&id=al-1_ab12"),
            CustomGlideRequest.createUrl("al-1_ab12", 300)
        )
        assertUrl(
            legacy,
            operation("getCoverArt", legacy, "&size=300&id=x%26y%20z"),
            CustomGlideRequest.createUrl("x&y z", 300)
        )
    }

    @SpecRequirement("SUB-AUTH-005", "SUB-MEDIA-001")
    @Test
    fun aPasswordAndIdsWithReservedCharactersSurviveAParseOfTheRealMediaUrls() {
        subsonic.signIn(lowSecurity = true)
        Preferences.setPassword(RESERVED_PASSWORD)
        App.refreshSubsonicClient()

        for (id in listOf("x&y", "a b", "dc-1:2", "al-1_ab12")) {
            val urls = mapOf(
                "stream" to MusicUtil.getStreamUri(id, 30).toString(),
                "download" to MusicUtil.getDownloadUri(id, null).toString(),
                "transcoded download" to MusicUtil.getTranscodedDownloadUri(id).toString(),
                "cover" to CustomGlideRequest.createUrl(id, 300),
            )
            for ((builder, text) in urls) {
                val uri = Uri.parse(text)
                assertEquals("$builder: the id changed", id, uri.getQueryParameter("id"))
                assertEquals(
                    "$builder: p is not the hex form of the password",
                    PasswordEncoding.hex(RESERVED_PASSWORD), uri.getQueryParameter("p")
                )
                assertEquals("$builder: p is not sent once", 1, uri.getQueryParameters("p").size)
                assertEquals("$builder: v is missing", version, uri.getQueryParameter("v"))
                assertEquals("$builder: c is missing", "Cithara", uri.getQueryParameter("c"))
                assertTrue("$builder: p is not escaped as enc%3A", uri.encodedQuery!!.contains("&p=enc%3A"))
            }
        }
    }

    @OptIn(UnstableApi::class)
    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun theStreamingCacheKeyStillReadsTheIdAndTheTranscodingBackFromAnEncodedUrl() = inBothAuthModes { legacy ->
        val server = Preferences.getServerId().orEmpty()
        setString("audio_transcode_format_wifi", "opus")
        setString("max_bitrate_wifi", "128")

        for (id in listOf("x&y", "a b", "dc-1:2", "al-1_ab12")) {
            val uri = MusicUtil.getStreamUri(id, 30)
            val key = StreamingCacheKeyFactory().buildCacheKey(DataSpec.Builder().setUri(uri).build())

            assertEquals(if (legacy) "Legacy mode" else "token mode", "$server|$id|128|opus|30", key)
        }
    }

    @SpecRequirement("SUB-MEDIA-003")
    @Test
    fun theCoverCacheKeyIsTheDecodedIdAndSizeWhateverItsCharacters() = inBothAuthModes { legacy ->
        val server = Preferences.getServerId().orEmpty()
        val base = App.getSubsonicClientInstance(false).url

        for (id in listOf("x&y", "a b", "dc-1:2", "al-1_ab12")) {
            val key = CoverArtCacheKey.coverArtCacheKey(CustomGlideRequest.createUrl(id, 300), server, base)

            assertEquals(if (legacy) "Legacy mode" else "token mode", "cover|$server|$id|300", key)
        }
    }

    @SpecRequirement("SUB-MEDIA-001")
    @Test
    fun aStoredDownloadAddressInTheOldUnencodedFormIsStillReusedVerbatim() {
        // MEDIA-001: a row written before the encoding change keeps its raw id and its `enc:`.
        // Test values only, not a credential.
        val stored = "https://stored.example.test/rest/download?u=stored+user&p=enc:6162&v=1.12.0&c=Old&id=a b/c"

        assertEquals(
            stored,
            MusicUtil.getDownloadUri("a b/c", Download("a b/c", downloadState = 1, downloadUri = stored)).toString()
        )
    }

    // --- Credentials ---

    @SpecRequirement("SUB-AUTH-005")
    @Test
    fun tokenModeSendsSaltAndTokenAndNoPasswordLegacyModeSendsOnlyThePassword() {
        val token = Uri.parse(signedIn(legacy = false) { MusicUtil.getStreamUri("song-1").toString() })
        assertEquals(listOf(true, true, false), listOf("s", "t", "p").map { token.getQueryParameter(it) != null })
        assertTrue("t is not 32 hex digits", HEX32.matches(token.getQueryParameter("t")!!))

        val legacy = Uri.parse(signedIn(legacy = true) { MusicUtil.getStreamUri("song-1").toString() })
        assertEquals(listOf(false, false, true), listOf("s", "t", "p").map { legacy.getQueryParameter(it) != null })
        assertTrue("p is empty", legacy.getQueryParameter("p")!!.isNotEmpty())
    }

    // --- Helpers ---

    /** Runs [block] once signed in with token authentication and once signed in with Legacy. */
    private fun inBothAuthModes(block: (legacy: Boolean) -> Unit) {
        for (legacy in listOf(false, true)) {
            resetAfterMode()
            subsonic.signIn(lowSecurity = legacy)
            block(legacy)
        }
    }

    private fun <T> signedIn(legacy: Boolean, block: () -> T): T {
        resetAfterMode()
        subsonic.signIn(lowSecurity = legacy)
        return block()
    }

    // The second pass of a test starts from the defaults, on Wi-Fi.
    private fun resetAfterMode() {
        preferences().edit().clear().commit()
        useNetwork(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun preferences() = App.getInstance().preferences

    private fun setString(key: String, value: String) {
        preferences().edit().putString(key, value).commit()
    }

    private fun setBoolean(key: String, value: Boolean) {
        preferences().edit().putBoolean(key, value).commit()
    }

    /**
     * Makes [transport] the active network (null: none) and lets the one second memo that
     * [MusicUtil.getActiveTransport] keeps expire, so the next URL reads it.
     */
    private fun useNetwork(transport: Int?) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = transport?.let {
            ShadowNetworkCapabilities.newInstance().also { caps ->
                shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(caps).addTransportType(it)
            }
        }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        // The memo is compared with the elapsed-realtime clock, which the shadow moves.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    }

    /** The expected `stream` URL up to the credentials and version, then [tail] (the rest, from `&`). */
    private fun stream(legacy: Boolean, tail: String, address: String = SERVER, user: String = USER) =
        operation("stream", legacy, tail, address, user)

    private fun operation(
        name: String,
        legacy: Boolean,
        tail: String,
        address: String = SERVER,
        user: String = USER,
    ): String {
        val auth = if (legacy) "&p=$PASSWORD_MASK" else "&s=$SALT_MASK&t=$TOKEN_MASK"
        return "$address/rest/$name?u=$user$auth&v=$version&c=Cithara$tail"
    }

    private fun assertUrl(legacy: Boolean, expected: String, actual: Uri) {
        // Only masked URLs reach the message: the credentials are replaced before the comparison.
        assertEquals(if (legacy) "Legacy mode" else "token mode", expected, mask(actual.toString()))
    }

    private fun assertUrl(legacy: Boolean, expected: String, actual: String) {
        assertEquals(if (legacy) "Legacy mode" else "token mode", expected, mask(actual))
    }

    /**
     * Checks the shape of `t`, `s`, `p` and `apiKey`, then replaces each value by a placeholder.
     * The failure messages name the parameter only.
     */
    private fun mask(url: String): String {
        val query = url.indexOf('?')
        if (query < 0) return url
        val masked = url.substring(query + 1).split('&').joinToString("&") { part ->
            val equals = part.indexOf('=')
            val key = if (equals < 0) part else part.substring(0, equals)
            val value = if (equals < 0) "" else part.substring(equals + 1)
            when (key) {
                "t" -> {
                    assertTrue("t is not 32 hex digits", HEX32.matches(value))
                    "t=$TOKEN_MASK"
                }
                "s" -> {
                    assertTrue("s is empty", value.isNotEmpty())
                    "s=$SALT_MASK"
                }
                "p" -> {
                    // MEDIA-001 (changed): the shape is `enc:` and hex pairs, the colon escaped.
                    assertTrue("p is not enc%3A and lower-case hex pairs", PASSWORD_SHAPE.matches(value))
                    "p=$PASSWORD_MASK"
                }
                "apiKey" -> {
                    assertTrue("apiKey is empty", value.isNotEmpty())
                    "apiKey=<apiKey>"
                }
                else -> part
            }
        }
        return url.substring(0, query + 1) + masked
    }

    private companion object {
        // Placeholders and fixed addresses: test values only (192.0.2.0/24 is reserved for examples).
        const val SERVER = "http://music.example.test:4533"
        const val USER = SubsonicClientRule.DEFAULT_USER
        const val TOKEN_MASK = "<token>"
        const val SALT_MASK = "<salt>"
        const val PASSWORD_MASK = "<password>"
        val HEX32 = Regex("[0-9a-f]{32}")
        val PASSWORD_SHAPE = Regex("enc%3A([0-9a-f]{2})+")

        // A test value: `&`, `#`, `+`, an escape lookalike, a space and a letter outside ASCII.
        const val RESERVED_PASSWORD = "a&b#c+d%41 è"
    }
}
