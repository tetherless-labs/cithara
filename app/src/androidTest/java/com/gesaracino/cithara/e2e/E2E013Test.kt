package com.gesaracino.cithara.e2e

import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.DeviceRoot
import com.gesaracino.cithara.e2e.screens.E2E014Airplane
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.MediaSettings
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.ServerBlocker
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.Transport
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.activeTransport
import com.gesaracino.cithara.e2e.screens.chooseOption
import com.gesaracino.cithara.e2e.screens.clearQueue
import com.gesaracino.cithara.e2e.screens.currentReplayGain
import com.gesaracino.cithara.e2e.screens.currentStreamUri
import com.gesaracino.cithara.e2e.screens.describeSongInCache
import com.gesaracino.cithara.e2e.screens.emptyStreamingCache
import com.gesaracino.cithara.e2e.screens.formatChipText
import com.gesaracino.cithara.e2e.screens.isActiveNetworkMetered
import com.gesaracino.cithara.e2e.screens.isPopupRetryShown
import com.gesaracino.cithara.e2e.screens.isPopupShown
import com.gesaracino.cithara.e2e.screens.isPlaybackServiceRunning
import com.gesaracino.cithara.e2e.screens.itemWithRefusedCredentials
import com.gesaracino.cithara.e2e.screens.startItem
import com.gesaracino.cithara.e2e.screens.isSongFullyCached
import com.gesaracino.cithara.e2e.screens.keysOfSong
import com.gesaracino.cithara.e2e.screens.jumpToItem
import com.gesaracino.cithara.e2e.screens.restartPlaybackService
import com.gesaracino.cithara.e2e.screens.seekToFraction
import com.gesaracino.cithara.e2e.screens.shapeOfKey
import com.gesaracino.cithara.e2e.screens.songCachedBytes
import com.gesaracino.cithara.e2e.screens.startSongs
import com.gesaracino.cithara.e2e.screens.streamParametersFor
import com.gesaracino.cithara.e2e.screens.streamingCache
import com.gesaracino.cithara.e2e.screens.streamParametersOf
import com.gesaracino.cithara.e2e.screens.tapPopupRetry
import com.gesaracino.cithara.e2e.screens.waitForPopup
import com.gesaracino.cithara.e2e.screens.writePreferences
import com.gesaracino.cithara.e2e.support.E2eLedger
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.PlayerFailure
import com.gesaracino.cithara.e2e.support.PlayerSnapshot
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.servers.TokenSignIn
import com.gesaracino.cithara.subsonic.media.TranscodeFormats
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

/**
 * E2E-013: the end-to-end suite for area MEDIA (media delivery) of the feature inventory. The real app,
 * driven through UI Automator on the emulator, against the live test server of the run, with real playback
 * through Media3 checked by the [PlaybackProbe]: what is requested (format, bitrate, offset, credentials),
 * what the player decodes, whether it keeps playing, seeks and recovers, and what the user is told when it
 * cannot.
 *
 * | Test | Feature |
 * |---|---|
 * | [playsTheOriginalFileByDefault] | FEAT-MEDIA-01 |
 * | [transcodesOnWifiWithTheFormatAndBitrateChosen], [deliversEveryFormatTheAppOffersAsAsked] | FEAT-MEDIA-02 |
 * | [transcodesOnMobileDataWithTheFormatAndBitrateChosen] | FEAT-MEDIA-03 |
 * | [letsTheServerDecideTheDelivery] | FEAT-MEDIA-04 |
 * | [seeksInADirectStream], [seeksInATranscodedStream], [startsATranscodeAtASavedPosition] | FEAT-MEDIA-01, -06, -15 (seeking in a direct and in a transcoded stream; MEDIA-007) |
 * | [keepsPlayedSongsInTheStreamingCache] | FEAT-MEDIA-07 |
 * | [readsAheadAsFarAsThePreloadBufferSays] | FEAT-MEDIA-09 |
 * | [precachesTheNextSongsOfTheQueue] | FEAT-MEDIA-10 |
 * | [usesTheReplayGainTheServerReports] | FEAT-MEDIA-12 |
 * | [warnsOnMobileDataWhenWifiOnlyIsOnAndBlocksNothing] | FEAT-MEDIA-14 |
 * | [reconnectsAStreamAfterAShortInterruption], [offersRetryAfterALongerInterruption] | FEAT-MEDIA-15 (retry after an interruption) |
 * | [playsEveryContainerThePlayerCanDemux], [showsFormatNotSupportedForTheWmaFile] | FEAT-MEDIA-16 |
 * | [carriesTheCredentialsInTheMediaAddress] | FEAT-MEDIA-17 |
 * | [tellsThatASongIsNotOnTheServer], [tellsThatTheServerRefusedTheStream] | the failure popup (MEDIA-003): unknown id, refused stream |
 *
 * Not automated here: FEAT-MEDIA-05 (a Wi-Fi to mobile switch with songs queued: needs the radio to change,
 * the manual sheet TC-MEDIA-05-M), -08 (no server call, a unit test), -11 and -13 (loudness is heard, the
 * manual sheets).
 *
 * **The network of the emulator.** Android picks the settings of the network in use: Wi-Fi (also Ethernet)
 * or mobile data. The API 37 emulator image is on a mobile network, an older one on Wi-Fi. The tests of
 * the transcoding settings run for the network the device is on ([activeTransport]) and say in the ledger
 * (`not applicable`) that the other set cannot be exercised on this device; a decoy value in the other
 * set proves the right one is used. FEAT-MEDIA-14 (the Wi-Fi only warning) is the other way round: it
 * needs a device that is not on Wi-Fi.
 *
 * **What each server delivers** (measured here and by `INTEG023Suite`, not guessed): Navidrome transcodes
 * to every format the app offers, Gonic to mp3 and opus only, LMS to mp3 and opus (and refuses `flac`
 * with a bitrate limit), the shared Ampache and Nextcloud Music have no transcoder (the original file is
 * delivered whatever is asked; Nextcloud answers `flac` with a bitrate limit with an error document, which
 * the media guard refuses). F-12 was that the app offered the same formats everywhere; since MEDIA-006 the
 * lists offer, per server, only what it produces (`TranscodeFormats`), and a stored choice the server cannot
 * produce plays the original file. [deliversEveryFormatTheAppOffersAsAsked] checks the offer on the Streaming
 * page and that each offered format arrives as that format; on the stock Ampache and Nextcloud Music (no
 * transcoder) it is skipped as needs configuration when only the original file arrived.
 *
 * **Network interruptions** use a firewall rule on the emulator ([ServerBlocker]) put in through `su`; a
 * device that does not allow it skips the case (`needs configuration`). Every case removes its rule in a
 * `finally` and again in [tearDown].
 *
 * **State.** Every test provisions the account of the run (no sign-in screen), and [tearDown] puts the app
 * back (screens closed, playback stopped, the firewall rule taken out, the credentials the test changed put
 * back, state reset, sign-in removed). The tests create nothing on the server and change no state there.
 * `e2e-e013-<random>` names the one thing a test invents, a song id that does not exist.
 *
 * Nothing here prints an address, a user name, a secret or a media item: the probe's and the robots'
 * messages carry names and numbers only; stream parameters are reported by name and presence, never value
 * of a credential.
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh`.
 */
@RunWith(AndroidJUnit4::class)
class E2E013Test {
    @get:Rule
    val e2e = E2eRule()

    @get:Rule
    val testName = TestName()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext get() = instrumentation.targetContext
    private val config get() = e2e.config
    private val server get() = config.server.name

    private val tag = "e2e-e013-" + UUID.randomUUID().toString().take(6)
    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()

    @After
    fun tearDown() {
        // The order matters: the screens first (nothing then reads what is taken away), playback, what the
        // test changed (the firewall, the credentials), the state of the app, the sign-in.
        runCatching { scenario?.close() }
        scenario = null
        runCatching { probe?.close() }
        probe = null
        val failures = ArrayList<String>()
        for ((what, undo) in cleanups.asReversed()) {
            try {
                undo()
            } catch (e: Throwable) {
                failures += "$what (${e.javaClass.simpleName})"
            }
        }
        cleanups.clear()
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
        check(failures.isEmpty()) { "the test could not put back: ${failures.joinToString()}" }
    }

    // ---- FEAT-MEDIA-01

    @Test
    fun playsTheOriginalFileByDefault() {
        startSignedIn()
        // The defaults of a fresh install: direct play, no limit, the server does not decide.
        assertEquals("raw", Preferences.getAudioTranscodeFormatWifi())
        assertEquals("raw", Preferences.getAudioTranscodeFormatMobile())
        assertEquals("0", Preferences.getMaxBitrateWifi())
        assertEquals("0", Preferences.getMaxBitrateMobile())
        assertFalse("the server decides by default", Preferences.isServerPrioritized())

        val player = playAlbum(ALBUM_HARBOUR, track = TRACK_FLAC)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        val song = songNamed(TRACK_FLAC)
        val parameters = streamParametersFor(song.id)
        assertEquals("the request does not ask for the original", "raw", parameters.format)
        assertEquals("the request has a bitrate limit", "0", parameters.maxBitRate)
        assertNull("the request carries a time offset", parameters.timeOffset)
        probe.currentStreamUri()?.let { assertEquals("the item that plays is another request", parameters.format, streamParametersOf(it)?.format) }

        // The original container reached the decoder, and the screen says so: FLAC, no "(Transcoding)".
        val decoded = labelOf(probe.awaitAudioFormat().sampleMimeType)
        assertEquals("the delivered file is not the FLAC original", "flac", decoded)
        player.expand()
        Ui.until("the format chip to name the original format") { player.formatChipText().startsWith("FLAC") }
        assertFalse("the chip says the stream is transcoded: ${player.formatChipText()}", player.formatChipText().contains(Ui.string(R.string.player_transcoding), ignoreCase = true))
        step("original FLAC played, chip \"${player.formatChipText()}\"")
        player.collapse()

        // The other originals of the dataset: an M4A (AAC) and an MP3, played as they are.
        for ((title, label) in listOf(TRACK_M4A to "aac", TRACK_MP3 to "mp3")) {
            val delivery = deliver(songNamed(title), "raw", "0")
            assertEquals("$title was delivered as another format", label, delivery.label)
        }
    }

    // ---- FEAT-MEDIA-02, FEAT-MEDIA-03

    @Test
    fun transcodesOnWifiWithTheFormatAndBitrateChosen() {
        if (activeTransport() != Transport.WIFI) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the device is on a mobile network: the Wi-Fi settings apply on Wi-Fi only; the mobile ones are tested instead")
        }
        transcodesWithTheSettingsOfTheNetworkInUse(Transport.WIFI)
    }

    @Test
    fun transcodesOnMobileDataWithTheFormatAndBitrateChosen() {
        if (activeTransport() != Transport.MOBILE) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the device is on Wi-Fi: the mobile data settings apply on a mobile network only; the Wi-Fi ones are tested instead")
        }
        transcodesWithTheSettingsOfTheNetworkInUse(Transport.MOBILE)
    }

    /**
     * Choose a format and a bitrate for the network in use in Settings, play, and see the server's answer: the request carries
     * them (and not the other network's decoy), the decoded format is what the server delivers, and the format chip says
     * "(Transcoding)" when the delivered format is not the file's own.
     */
    private fun transcodesWithTheSettingsOfTheNetworkInUse(transport: Transport) {
        startSignedIn()
        val (formatRow, bitrateRow) = if (transport == Transport.MOBILE) {
            R.string.settings_audio_transcode_format_mobile to R.string.settings_max_bitrate_mobile
        } else {
            R.string.settings_audio_transcode_format_wifi to R.string.settings_max_bitrate_wifi
        }
        val (otherFormatKey, otherBitrateKey) = if (transport == Transport.MOBILE) {
            MediaSettings.FORMAT_WIFI to MediaSettings.BITRATE_WIFI
        } else {
            MediaSettings.FORMAT_MOBILE to MediaSettings.BITRATE_MOBILE
        }
        // The format chosen: Opus where the server produces it, else MP3 (MEDIA-006: the list offers what the server produces).
        val chosen = aTranscodeFormatTheServerProduces()
        // A decoy in the other network's settings: if the app used them, the delivered format would be this one.
        val decoy = if (chosen == "opus") "mp3" else "opus"
        writePreferences(otherFormatKey to decoy, otherBitrateKey to "32")

        // The settings screen: the chosen format at 64 kbps for this network.
        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        settings.chooseOption(formatRow, optionTitle(formatArrayFor(transport), chosen))
        settings.chooseOption(bitrateRow, optionTitle(bitrateArrayFor(transport), "64"))
        assertEquals("the format setting", chosen, formatSettingOf(transport))
        assertEquals("the bitrate setting", "64", bitrateSettingOf(transport))
        settings.close()

        val player = playAlbum(ALBUM_HARBOUR, track = TRACK_FLAC)
        val probe = connectProbe()
        val song = songNamed(TRACK_FLAC)
        val parameters = streamParametersFor(song.id)
        assertEquals("the request does not ask for the format chosen", chosen, parameters.format)
        assertEquals("the request does not carry the bitrate chosen", "64", parameters.maxBitRate)

        val accepted = acceptedDeliveriesForAFlac(chosen, "64")
        probe.waitForPlaying()
        probe.assertAdvancing()
        val decoded = labelOf(probe.awaitAudioFormat().sampleMimeType)
        assertTrue("the server delivered $decoded, not one of $accepted (the format its transcoder makes)", decoded in accepted)
        player.expand()
        // The chip says "FLAC" for the original and "opus (Transcoding)" for a conversion (a sentence keeps its case).
        Ui.until("the format chip to name the delivered format") { player.formatChipText().startsWith(decoded, ignoreCase = true) }
        val transcoded = player.formatChipText().contains(Ui.string(R.string.player_transcoding), ignoreCase = true)
        assertEquals("the chip says ${player.formatChipText()} for a $decoded stream of a FLAC file", decoded != "flac", transcoded)
        if (decoded != chosen) recordNeedsTranscoder("asked $chosen at 64 kbps of ${config.server.displayName}, delivered $decoded")
        step("chosen in Settings: $chosen 64 -> $decoded, chip \"${player.formatChipText()}\", mobile=${transport == Transport.MOBILE}")
        player.collapse()

        // The same for the other offered formats and bitrates, set by preference this time.
        measureAndCheckTheOfferedFormats(transport)
    }

    /**
     * For each format this server is offered (MEDIA-006: the original and what it produces) with the original bitrate and
     * with 64 kbps, play a FLAC and check what the server delivers against what this server is known to do. A transcode that
     * did not happen on a server with no transcoder in this install (the stock Ampache and Nextcloud Music) is recorded in the
     * ledger as needs configuration; a request the server refuses is a controlled error, not a crash. Then a format the
     * server does not produce, left stored (as after a change of server): the original file is asked for and plays.
     */
    private fun measureAndCheckTheOfferedFormats(transport: Transport) {
        val song = songNamed(TRACK_FLAC)
        val offered = offeredFormats()
        val notHonoured = ArrayList<String>()
        val mismatches = ArrayList<String>()
        for ((format, bitrate) in OFFERED_COMBINATIONS.filter { it.first in offered }) {
            val delivery = deliver(song, format, bitrate, transport)
            val delivered = delivery.label ?: REFUSED
            val asked = if (format == "raw") "flac" else format
            val accepted = acceptedDeliveriesForAFlac(format, bitrate)
            if (delivered !in accepted) mismatches += "$format/$bitrate: delivered $delivered, this server was measured to deliver one of $accepted"
            if (format == "raw") {
                // The original file asked for and not delivered: a server with a transcoder that does not pass `raw` on (Ampache), not a missing transcoder.
                if (delivered != asked) recordFinding("F-12", "raw (Direct play) of ${config.server.displayName} arrived as $delivered, not as the original file")
            } else if (delivered != asked) {
                notHonoured += "$format/$bitrate -> $delivered"
            }
            step("matrix $format/$bitrate -> $delivered${delivery.failure?.let { " (${it.reason})" }.orEmpty()}")
            if (delivery.label == null) {
                assertTrue("a refused stream did not give a reason: ${delivery.failure?.describe()}", delivery.failure != null)
                assertFalse("a refused stream was reported as a format problem", delivery.failure!!.reason == PlaybackFailureReason.UNSUPPORTED_FORMAT)
            }
        }
        if (notHonoured.isNotEmpty()) recordNeedsTranscoder("the app offered formats that ${config.server.displayName} does not deliver as asked: ${notHonoured.joinToString()}")
        assertTrue("what the server delivers is not what it was measured to deliver: $mismatches", mismatches.isEmpty())

        // A stored format the server does not produce (the list no longer offers it, the setting is not rewritten): the
        // request asks for the original file and what the server answers to `raw` plays (the FLAC; an MP3 on Ampache with a
        // transcoder, which does not pass `raw` on: F-12).
        val rawAccepted = acceptedDeliveriesForAFlac("raw", "0")
        for (stored in TranscodeFormats.ALL.filter { it !in offered }) {
            val delivery = deliver(song, stored, "64", transport)
            val parameters = streamParametersFor(song.id)
            assertEquals("a stored $stored, which this server does not produce, was asked of it", "raw", parameters.format)
            assertEquals("the original file has no limit", "0", parameters.maxBitRate)
            assertTrue("the original file did not play for a stored $stored: ${delivery.label} is not one of $rawAccepted (${delivery.failure?.describe()})", delivery.label in rawAccepted)
            if (delivery.label != "flac") recordFinding("F-12", "raw (Direct play) of ${config.server.displayName} arrived as ${delivery.label}, not as the original file")
            assertEquals("the stored choice was rewritten", stored, formatSettingOf(transport))
            step("stored $stored not produced here -> asked raw, delivered ${delivery.label}")
        }
    }

    /**
     * F-12, MEDIA-006: the format lists offer what the server produces, and each offered format arrives as that format.
     * (1) The Streaming page's lists (Wi-Fi and mobile data: the dialog's entries are read) hold exactly the formats of this
     * server, in the order of the list: Navidrome and Nextcloud Music the original, Opus, AAC and MP3; Gonic and LMS the
     * original, Opus and MP3; Ampache the original and MP3. (2) Each offered format other than the original (that one is
     * [playsTheOriginalFileByDefault]'s), asked of the MP3 and of the FLAC track with no bitrate limit, plays as that format:
     * the decoded format is the format asked for, and the chip of the player names it, with "(Transcoding)" when it is not
     * the file's own.
     *
     * The stock Ampache (no transcoder) and Nextcloud Music (no ffmpeg) answer the original file: the case is skipped as
     * needs configuration, but only when every answer that is not the format asked for is the original file of the track;
     * any other answer fails the case. With a transcoder every format must arrive as asked.
     */
    @Test
    fun deliversEveryFormatTheAppOffersAsAsked() {
        startSignedIn()
        val offered = offeredFormats()
        assertEquals("the offer of ${config.server.displayName}", expectedOffer(), offered)

        // (1) What the Streaming page shows: the lists of Wi-Fi and of mobile data.
        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        for ((row, arrays) in listOf(
            R.string.settings_audio_transcode_format_wifi to formatArrayFor(Transport.WIFI),
            R.string.settings_audio_transcode_format_mobile to formatArrayFor(Transport.MOBILE),
        )) {
            val wanted = offered.map { optionTitle(arrays, it) }
            assertEquals("the entries of \"${Ui.string(row)}\" on ${config.server.displayName}", wanted, settings.optionsOf(row))
        }
        settings.close()
        step("Streaming page lists: $offered")

        // (2) Each offered transcode, from the MP3 and from the FLAC track, with no limit.
        val transport = activeTransport()
        val originals = ArrayList<String>()
        val problems = ArrayList<String>()
        for ((track, own) in listOf(TRACK_MP3 to "mp3", TRACK_FLAC to "flac")) {
            val song = songNamed(track)
            for (format in offered.filter { it != "raw" }) {
                val delivery = deliver(song, format, "0", transport)
                val delivered = delivery.label ?: REFUSED
                step("$track asked as $format -> $delivered${delivery.failure?.let { " (${it.reason})" }.orEmpty()}")
                if (delivered != format) {
                    // The original file where a transcode was asked: no transcoder in this install, on the two servers that need one.
                    if (delivered == own && (server == "ampache" || server == "nextcloud")) originals += "$track $format" else problems += "$track $format -> $delivered"
                    continue
                }
                val player = showMiniPlayer()
                player.expand()
                Ui.until("the format chip to name the delivered format") { player.formatChipText().startsWith(delivered, ignoreCase = true) }
                val transcoded = player.formatChipText().contains(Ui.string(R.string.player_transcoding), ignoreCase = true)
                assertEquals("the chip says ${player.formatChipText()} for $delivered from a $own file", delivered != own, transcoded)
                player.collapse()
            }
        }
        assertTrue("formats not delivered as asked: $problems", problems.isEmpty())
        if (originals.isNotEmpty()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "no transcoder on the test server: the original file arrived for ${originals.size} of the offered formats ($originals)")
        }
    }

    // ---- FEAT-MEDIA-04

    @Test
    fun letsTheServerDecideTheDelivery() {
        startSignedIn()
        val transport = activeTransport()
        // A format and a bitrate are set, and "let the server decide" turns them off: the request carries neither.
        val chosen = aTranscodeFormatTheServerProduces()
        writePreferences(MediaSettings.formatKey(transport) to chosen, MediaSettings.bitrateKey(transport) to "64")
        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        assertFalse("the setting is on at the start", settings.isSwitchOn(R.string.settings_audio_transcode_priority_title))
        settings.toggleSwitch(R.string.settings_audio_transcode_priority_title)
        Ui.until("the switch to turn on") { Preferences.isServerPrioritized() }
        settings.close()

        val player = playAlbum(ALBUM_HARBOUR, track = TRACK_FLAC)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        val parameters = streamParametersFor(songNamed(TRACK_FLAC).id)
        assertNull("the request names a format although the server decides", parameters.format)
        assertNull("the request names a bitrate although the server decides", parameters.maxBitRate)
        // What comes back is the server's choice: with no rule of its own, the file as it is.
        val decoded = labelOf(probe.awaitAudioFormat().sampleMimeType)
        assertEquals("the server delivered a transcode nobody asked for", "flac", decoded)
        player.expand()
        Ui.until("the format chip to name the delivered format") { player.formatChipText().startsWith(decoded, ignoreCase = true) }
        step("server decides: delivered $decoded, chip \"${player.formatChipText()}\"")
        player.collapse()

        // Off again: the settings are used again (Settings is opened from the Home tab, the album page has no such action).
        HomeRobot().open()
        val again = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        again.toggleSwitch(R.string.settings_audio_transcode_priority_title)
        Ui.until("the switch to turn off") { !Preferences.isServerPrioritized() }
        again.close()
        assertEquals(chosen, streamParametersFor(songNamed(TRACK_FLAC).id).format)
    }

    // ---- Seeking in a direct and in a transcoded stream

    @Test
    fun seeksInADirectStream() {
        startSignedIn()
        val player = playAlbum(ALBUM_LONG, track = TRACK_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        val parameters = streamParametersFor(songNamed(TRACK_LONG).id)
        assertEquals("the stream is not direct", "raw", parameters.format)
        assertNull("a direct stream is sought with a time offset", parameters.timeOffset)

        // Far past what is buffered: a new request from that byte (a Range request), never a read from the start.
        val far = probe.seek(300_000)
        assertTrue("the seek to 300 s landed at ${far.positionAfterMs} ms", far.positionAfterMs in 298_000..312_000)
        step("direct seek 300 s landed at ${far.positionAfterMs} ms in ${far.resumedAfterMs} ms")
        // With the time bar of the player, and back before the start of the buffer.
        player.expand()
        player.seekToFraction(0.75f)
        probe.waitFor("the player to play from three quarters", 25_000) { it.state == Player.STATE_READY && it.isPlaying && it.positionMs in 520_000..565_000 }
        probe.assertAdvancing()
        player.seekToFraction(0.1f)
        probe.waitFor("the player to play from a tenth", 25_000) { it.state == Player.STATE_READY && it.isPlaying && it.positionMs in 60_000..100_000 }
        probe.assertAdvancing()
        probe.assertNoError()
        step("direct seeks with the time bar")
    }

    @Test
    fun seeksInATranscodedStream() {
        startSignedIn()
        // MP3 at a low bitrate: what every server that transcodes sends. The stock Ampache and Nextcloud Music send the
        // original instead (a direct stream, sought by bytes); the transcoders (Ampache's, Nextcloud's ffmpeg) are the
        // orchestrator's own runs.
        val short = songNamed(TRACK_FLAC)
        val transcoded = deliver(short, "mp3", "64").label == "mp3" // the song is a FLAC: an MP3 is a transcode
        val probe = connectProbe()
        assertEquals("the stream is not the transcode asked for", "mp3", streamParametersFor(short.id).format)
        val seekable = !transcoded || serverDeclaresTheOffset()
        step("transcoded seek: transcoded=$transcoded, the song should be ${if (seekable) "seekable" else "not seekable"}")
        if (!seekable) {
            // A transcode on a server that declares no transcodeOffset and refuses ranges (Nextcloud Music with ffmpeg) cannot be
            // sought while it comes in: the time bar is disabled and no seek happens, instead of a restart that shows the wrong
            // position. The 12-minute song never comes in whole (the player reads a minute ahead), so it stays that way.
            val long = songNamed(TRACK_LONG)
            clearQueue(probe)
            startSongs(probe, listOf(long))
            probe.waitForPlaying(long.id)
            waitUntil("the player to say the song cannot be sought", 15_000, { "has ${canSeek(probe)}" }) { !canSeek(probe) }
            val player = showMiniPlayer()
            player.expand()
            assertFalse("the time bar of a song that cannot be sought is enabled", Ui.await("the time bar", Ui.id("exo_progress")).isEnabled)
            probe.seekTo(300_000)
            player.seekToFraction(0.8f)
            android.os.SystemClock.sleep(3_000)
            val held = probe.snapshot()
            assertTrue("a seek happened in a song that cannot be sought: ${held.describe()}", held.positionMs < 30_000)
            probe.assertNoError()
            player.collapse()
            assertFalse("the 12-minute song is whole in the cache", isSongFullyCached(long.id))
            step("transcode that cannot be sought: the time bar is disabled while it comes in")

            // The 30-second song comes in whole and the cache then holds it: opened again from there it has a length, and is
            // sought by bytes (also with no network: seeksATranscodeTheCacheHoldsWholeWithNoNetwork).
            clearQueue(probe)
            startSongs(probe, listOf(short))
            probe.waitForPlaying(short.id)
            waitUntil("the song to be whole in the cache and sought-able", 40_000, { "cached ${isSongFullyCached(short.id)}, can seek ${canSeek(probe)}" }) { isSongFullyCached(short.id) && canSeek(probe) }
            clearQueue(probe)
            startSongs(probe, listOf(short))
            probe.waitForPlaying(short.id)
        } else {
            waitUntil("the player to say whether it can seek", 15_000, { "wanted $seekable, has ${canSeek(probe)}" }) { canSeek(probe) == seekable }
        }

        // The seek puts the stream where it says: a 30-second FLAC sought to 18 s lands there and ends about 12 s later, not 30 s.
        val seekStartedAt = android.os.SystemClock.elapsedRealtime()
        val first = probe.seek(18_000, verifyMs = 0)
        assertTrue("the seek to 18 s landed at ${first.positionAfterMs} ms", first.positionAfterMs in 16_000..20_000)
        val seekedAt = android.os.SystemClock.elapsedRealtime()
        val ended = probe.waitFor("the song to end after the seek to 18 s", 45_000) { it.state == Player.STATE_ENDED }
        val tookMs = android.os.SystemClock.elapsedRealtime() - seekedAt
        step("transcoded stream sought to 18 s of 30 s landed at ${first.positionAfterMs} ms (resumed after ${first.resumedAfterMs} ms), ended after $tookMs ms at ${ended.positionMs} ms (${seekedAt - seekStartedAt} ms from the seek)")
        assertTrue("after a seek to 18 s of a 30 s ${if (transcoded) "transcode" else "stream"} the song ended after $tookMs ms: the stream did not start at the seek position", tookMs <= END_LATE_MS)
        assertTrue("the song ended at ${ended.positionMs} ms", ended.positionMs >= 25_000)

        // The 12-minute song of a server that cannot seek a transcode while it comes in stays as it was checked above.
        if (!seekable) return

        // Seeking far in the 12-minute song, by the call and with the time bar: within 2 s of the target.
        val long = songNamed(TRACK_LONG)
        clearQueue(probe)
        startSongs(probe, listOf(long))
        probe.waitForPlaying(long.id)
        probe.assertAdvancing()
        val far = probe.seek(300_000, timeoutMs = 25_000)
        assertTrue("the seek to 300 s landed at ${far.positionAfterMs} ms", far.positionAfterMs in 298_000..302_500)
        step("transcoded seek 300 s landed at ${far.positionAfterMs} ms in ${far.resumedAfterMs} ms")
        val player = showMiniPlayer()
        player.expand()
        player.seekToFraction(0.5f)
        probe.waitFor("the player to play from the middle", 30_000) { it.state == Player.STATE_READY && it.isPlaying && it.positionMs in 340_000..390_000 }
        probe.assertAdvancing()
        probe.assertNoError()
        player.collapse()
    }

    /**
     * MEDIA-007: a transcode started at a saved position (a resume point, a restored queue) starts there. Where the stream
     * cannot be sought (Nextcloud Music with ffmpeg) it starts at the beginning and the position shown is that one.
     */
    @Test
    fun startsATranscodeAtASavedPosition() {
        startSignedIn()
        val short = songNamed(TRACK_FLAC)
        val transcoded = deliver(short, "mp3", "64").label == "mp3"
        val probe = connectProbe()
        val seekable = !transcoded || serverDeclaresTheOffset()
        val long = songNamed(TRACK_LONG)
        clearQueue(probe)
        startSongsAt(probe, listOf(long), positionMs = 300_000)
        if (seekable) {
            // The stream asked for starts at 300 s (timeOffset on a transcode, a range on a file).
            val seen = probe.waitFor("the song to play from the saved position", 45_000) { it.mediaId == long.id && it.state == Player.STATE_READY && it.isPlaying }
            assertTrue("the song started at ${seen.positionMs} ms, not at its saved position", seen.positionMs in 298_000..305_000)
            probe.assertAdvancing()
            val after = probe.snapshot().positionMs
            assertTrue("the position after a few seconds is $after ms", after in 300_000..312_000)
            step("transcode started at the saved 300 s, at ${seen.positionMs} ms, transcoded=$transcoded")
        } else {
            val seen = probe.waitFor("the song to play", 45_000) { it.mediaId == long.id && it.state == Player.STATE_READY && it.isPlaying }
            probe.assertAdvancing()
            val after = probe.snapshot().positionMs
            assertTrue("a stream that cannot start at the saved position shows the position it plays: $after ms (first ${seen.positionMs} ms)", after < 30_000)
            step("transcode that cannot be sought started from the beginning, shown at $after ms")
        }
        probe.assertNoError()
    }

    /**
     * MEDIA-007, offline-first: a transcode the streaming cache holds whole is sought in the cached bytes with no network. The
     * item was made online (its address asks for the transcode), the network goes away while it plays, and a seek outside what the
     * player has buffered (back to 3 s, then on to 20 s) is a read of the cache: never a `timeOffset` request, which would
     * miss the cache and fail. ADTS AAC (Navidrome) is a container with no table of contents, the one that used to need the
     * server; MP3 is used elsewhere (the stock Ampache and Nextcloud Music send the original).
     */
    @Test
    @OfflineSuite
    fun seeksATranscodeTheCacheHoldsWholeWithNoNetwork() {
        startSignedIn()
        val song = songNamed(TRACK_FLAC)
        emptyStreamingCache()
        val delivery = deliver(song, if (server == "navidrome") "aac" else "mp3", "64")
        assertNull("the song did not play: ${delivery.failure?.let { "failed" }}", delivery.failure)
        val probe = connectProbe()
        waitUntil("the whole song to be in the streaming cache", 30_000, { describeSongInCache(song.id) }) { isSongFullyCached(song.id) }
        // Past 3 s, so that the start is no longer in the player's buffer (it keeps no back buffer).
        probe.waitForPosition(12_000, timeoutMs = 30_000)
        step("the song is whole in the cache: ${songCachedBytes(song.id)} bytes")

        cleanups += "the network" to {
            E2E014Airplane.restore()
            E2E014Airplane.awaitAppOffline(false, 90_000)
        }
        E2E014Airplane.enable()
        E2E014Airplane.awaitAppOffline(true)
        val back = probe.seek(3_000, timeoutMs = 20_000)
        assertTrue("the seek to 3 s with no network landed at ${back.positionAfterMs} ms", back.positionAfterMs in 1_000..5_000)
        val on = probe.seek(20_000, timeoutMs = 20_000)
        assertTrue("the seek to 20 s with no network landed at ${on.positionAfterMs} ms", on.positionAfterMs in 18_000..22_000)
        probe.assertNoError()
        step("seeks of a cached transcode with no network: 3 s landed at ${back.positionAfterMs} ms, 20 s at ${on.positionAfterMs} ms")

        // A start at a saved position, with no network, is in the cached bytes too (the address now asks for the original).
        clearQueue(probe)
        startSongsAt(probe, listOf(song), positionMs = 15_000)
        val started = probe.waitFor("the cached song to play from its saved position with no network", 30_000) { it.mediaId == song.id && it.state == Player.STATE_READY && it.isPlaying }
        assertTrue("the song started at ${started.positionMs} ms, not at its saved position", started.positionMs in 13_000..19_000)
        probe.assertAdvancing()
        probe.assertNoError()
    }

    /** The server declares `transcodeOffset` (OpenSubsonic): every one of the five does but Nextcloud Music (3.3.1). */
    private fun serverDeclaresTheOffset(): Boolean = server != "nextcloud"

    /** The controller's own view of whether the item can be sought (the time bar, Android Auto and the notification read the same). */
    private fun canSeek(probe: PlaybackProbe): Boolean {
        var can = false
        instrumentation.runOnMainSync { can = probe.future.get().isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) }
        return can
    }

    /** Starts a queue of [songs] with the first one at [positionMs], as a resume does. */
    private fun startSongsAt(probe: PlaybackProbe, songs: List<Child>, positionMs: Long) {
        instrumentation.runOnMainSync { MediaManager.startQueue(probe.future, ArrayList(songs), 0, positionMs) }
    }

    // ---- FEAT-MEDIA-07

    @Test
    fun keepsPlayedSongsInTheStreamingCache() {
        startSignedIn()
        val song = songNamed(TRACK_MP3)
        emptyStreamingCache()
        val probe = connectProbe()
        assertEquals("the cache holds something before the first play", 0L, songCachedBytes(song.id))
        startSongs(probe, listOf(song))
        probe.waitForPlaying(song.id)
        // The player reads the song through the cache: every byte of the 10-second file is stored.
        waitUntil("the whole song to be in the streaming cache", 30_000, { describeSongInCache(song.id) }) { isSongFullyCached(song.id) }
        val stored = songCachedBytes(song.id)
        assertTrue("the cache holds $stored bytes of a ${song.size} byte file", song.size == null || stored == song.size)
        // Keyed by song (server, id, bitrate, format, offset) so that a new token does not make a miss and no credential is
        // written to the cache's index (FU-38: the player's entry used to be keyed by the whole address, token and salt included,
        // because the outer cache of the data source chain puts its key on the request).
        val keys = keysOfSong(song.id)
        val shapes = keys.map { shapeOfKey(it) }
        step("cached $stored bytes of the song, keys: $shapes")
        assertEquals("the played song has one entry in the streaming cache, keyed server|id|bitrate|format|offset: $shapes", 1, keys.size)
        val parts = keys.single().split('|')
        assertEquals("the key of a played song is not server|id|bitrate|format|offset: $shapes", 5, parts.size)
        assertEquals("the key of a played song does not start with the server's id", Preferences.getServerId().orEmpty(), parts[0])
        assertEquals("the key of a played song does not name the song", song.id, parts[1])
        assertTrue("a key of the streaming cache is an address or holds a credential: ${streamingCache().keys.map { shapeOfKey(it) }}",
            streamingCache().keys.none { it.contains("://") || it.contains('=') || it.contains("enc:") })

        // The second play does not ask the server: with the server out of reach it still plays.
        clearQueue(probe)
        val blocker = blockerOrNull()
        var replayedWithoutServer = false
        try {
            blocker?.block()
            startSongs(probe, listOf(song))
            probe.waitFor("the cached song to play with the server out of reach", 20_000, failOnError = true) { it.state == Player.STATE_READY && it.isPlaying }
            probe.assertAdvancing()
            replayedWithoutServer = blocker != null
        } finally {
            blocker?.unblock()
        }
        assertEquals("a replay changed what the cache holds", stored, songCachedBytes(song.id))
        step("replayed from the cache, server out of reach: $replayedWithoutServer")

        // A cache of size 0 is off: another song is played and nothing is stored.
        clearQueue(probe)
        val other = songNamed(TRACK_FLAC_SAMPLE)
        writePreferences(MediaSettings.CACHE_SIZE to "0")
        startSongs(probe, listOf(other))
        probe.waitForPlaying(other.id)
        probe.assertAdvancing()
        assertEquals("a song was stored although the cache size is 0: ${describeSongInCache(other.id)}", 0, keysOfSong(other.id).size)
    }

    // ---- FEAT-MEDIA-09

    @Test
    fun readsAheadAsFarAsThePreloadBufferSays() {
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val aheadBySetting = LinkedHashMap<String, Long>()
        for (seconds in listOf("5", "60", "300")) {
            // The buffer is read when the player is created: stop the service so that the next controller makes a new one.
            runCatching { scenario?.close() }
            scenario = null
            runCatching { probe?.close() }
            probe = null
            // The setting first: a service that comes back by itself reads it too.
            writePreferences(MediaSettings.PRELOAD_BUFFER to seconds, MediaSettings.CACHE_SIZE to "0")
            val wasRunning = isPlaybackServiceRunning()
            if (!restartPlaybackService()) E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the playback service did not stop, so the preload buffer cannot be read again by a new player")
            step("preload buffer $seconds s: service was running $wasRunning, stopped, setting read as ${Preferences.getSongPreloadBuffer()}")
            val probe = connectProbe()
            startSongs(probe, listOf(song))
            probe.waitForPlaying(song.id)
            // After ten seconds of playing, a local server has filled whatever the buffer allows.
            val ahead = probe.settledBufferAheadMs(playedMs = 10_000)
            aheadBySetting[seconds] = ahead
            step("preload buffer $seconds s: reads $ahead ms ahead")
        }
        val small = aheadBySetting.getValue("5")
        val large = aheadBySetting.getValue("300")
        // A progressive stream is read in blocks of about a megabyte (two minutes of this MP3): 5 and 60 seconds both read about two
        // minutes ahead, 300 seconds reads at least five minutes ahead (a 5 second buffer is capped at 200 s above, so 240 s still
        // proves the larger setting took effect, with margin below the 300 s it asks for). Only a difference that large is a property of the setting.
        assertTrue("a 5 second buffer read $small ms ahead", small <= 200_000)
        assertTrue("a 300 second buffer read only $large ms ahead", large >= 240_000)
    }

    // ---- FEAT-MEDIA-10

    @Test
    fun precachesTheNextSongsOfTheQueue() {
        signIn()
        val songs = songsOf(ALBUM_DUO)
        assertTrue("the album has ${songs.size} songs", songs.size >= 4)
        // The player reads ahead by itself while its buffer is not full (60 s by default, which holds two or three of these
        // songs): a 5 second buffer, read when the player is made, leaves the reading ahead of the next songs to the setting.
        stopPlaybackForANewPlayer()
        writePreferences(MediaSettings.PRELOAD_BUFFER to "5", MediaSettings.PRECACHE_TRACKS to "2")
        launchApp()
        val probe = connectProbe()
        emptyStreamingCache()

        // Two songs ahead, but "only on Wi-Fi" is on (its default): on a metered network nothing is read ahead.
        startSongs(probe, songs)
        probe.waitForPlaying(songs[0].id)
        if (isActiveNetworkMetered()) {
            Thread.sleep(NOTHING_HAPPENS_MS * 2)
            // (The player itself reads the next song of its queue; the setting is about the ones after it.)
            assertEquals("a song was read ahead on a metered network with Only on Wi-Fi on: ${describeSongInCache(songs[2].id)}", 0L, songCachedBytes(songs[2].id))
            step("not read ahead on a metered network")
        }

        // Without that limit the next two are read in full while the first plays, and not the third.
        clearQueue(probe)
        emptyStreamingCache()
        writePreferences(MediaSettings.PRECACHE_WIFI_ONLY to false)
        startSongs(probe, songs)
        probe.waitForPlaying(songs[0].id)
        waitUntil("the next two songs to be in the streaming cache", 40_000, { "${describeSongInCache(songs[1].id)}; ${describeSongInCache(songs[2].id)}" }) {
            isSongFullyCached(songs[1].id) && isSongFullyCached(songs[2].id)
        }
        assertEquals("the third song ahead was read although two are asked for: ${describeSongInCache(songs[3].id)}", 0, keysOfSong(songs[3].id).size)
        probe.assertAdvancing()
        step("read ahead: songs 2 and 3 cached, song 4 not")

        // The point of reading ahead: the next song starts from what was stored, with no request. With the server out of reach
        // it plays all the same; where the firewall cannot be changed, the entries of the song are counted instead (a second
        // entry is the player reading the song again under another key).
        val blocker = blockerOrNull()
        // The third song of the queue: the player reads the next one by itself, only the pre-cache read this one.
        val next = songs[2]
        var playedFromTheCache = true
        try {
            blocker?.block()
            jumpToItem(probe, 2)
            val seen = probe.waitFor("the pre-cached song to play", 20_000, failOnError = false) {
                (it.mediaId == next.id && it.state == Player.STATE_READY && it.isPlaying) || it.error != null
            }
            playedFromTheCache = seen.error == null
        } finally {
            blocker?.unblock()
        }
        if (blocker == null && playedFromTheCache) playedFromTheCache = keysOfSong(next.id).size == 1
        step("the pre-cached song played from the cache: $playedFromTheCache (server out of reach: ${blocker != null})")
        // FU-38: the pre-cache writes under server|id|..., and the player reads under the same key, so it needs no request.
        assertTrue("the song pre-cached in full was not played from the cache (server out of reach: ${blocker != null}): ${describeSongInCache(next.id)}", playedFromTheCache)
        assertEquals("the player made an entry of its own for the pre-cached song: ${describeSongInCache(next.id)}", 1, keysOfSong(next.id).size)
    }

    // ---- FEAT-MEDIA-12

    @Test
    fun usesTheReplayGainTheServerReports() {
        startSignedIn()
        val song = songNamed(TRACK_FLAC)
        val reported = api().browsingClient.getSong(song.id).execute().body()?.subsonicResponse?.song?.replayGain
        if (reported == null || reported.trackGain == null) {
            E2eRule.skip(E2eSkipCategory.UNSUPPORTED, "${config.server.displayName} sends no replayGain with the song, so the app has nothing to use without reading the file's tags")
        }
        writePreferences(MediaSettings.REPLAY_GAIN_MODE to "track")
        val probe = connectProbe()
        startSongs(probe, listOf(api().browsingClient.getSong(song.id).execute().body()!!.subsonicResponse.song!!))
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()
        val carried = probe.currentReplayGain()
        assertNotNull("the item that plays carries no replay gain although the server reported it", carried)
        // spec.yaml, t-harbour-1-01: track gain -7.4 dB, album gain -8.1 dB.
        assertEquals("the track gain", -7.4f, carried!!.trackGain ?: Float.NaN, 0.05f)
        assertEquals("the album gain", -8.1f, carried.albumGain ?: Float.NaN, 0.05f)
        assertEquals("the app carries another track gain than the server's", reported.trackGain!!, carried.trackGain!!, 0.001f)
        step("replay gain carried: track ${carried.trackGain} dB album ${carried.albumGain} dB, peaks sent ${carried.trackPeak != null}")
    }

    // ---- FEAT-MEDIA-14

    @Test
    fun warnsOnMobileDataWhenWifiOnlyIsOnAndBlocksNothing() {
        if (activeTransport() != Transport.MOBILE) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the device is not on a mobile network: the warning shows when the network in use is not Wi-Fi")
        }
        signIn()
        // Off by default, so a start shows nothing.
        assertFalse("Wi-Fi only is on at the start", Preferences.isWifiOnly())
        launchApp()
        assertFalse("the warning showed with Wi-Fi only off", Ui.appears(By.text(Ui.string(R.string.connection_alert_dialog_message)), Ui.GLANCE_TIMEOUT_MS))

        // Turn it on in Settings, and start the app again.
        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        settings.toggleSwitch(R.string.settings_wifi_only_title)
        Ui.until("the switch to turn on") { Preferences.isWifiOnly() }
        settings.close()
        scenario!!.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // The dialog is over the main screen: it is the first thing to wait for.
        Ui.await("the warning about the network", By.text(Ui.string(R.string.connection_alert_dialog_message)))
        step("warning shown")

        // It blocks nothing: close it and the song plays, from the mobile network.
        Ui.tap("OK", By.res("android:id/button1").text(Ui.string(R.string.connection_alert_dialog_positive_button)))
        Ui.awaitGone("the warning", By.text(Ui.string(R.string.connection_alert_dialog_message)))
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
        playAlbum(ALBUM_HARBOUR, track = TRACK_FLAC)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        step("played on a mobile network with Wi-Fi only on")
    }

    // ---- FEAT-MEDIA-15: retry after an interruption

    @Test
    @OfflineSuite
    fun reconnectsAStreamAfterAShortInterruption() {
        val blocker = blockerOrSkip()
        startSignedIn()
        // (A stream that is being read is not cut by a firewall rule alone: its data is already in the socket's buffer. The
        // network is needed when the player asks for something new, so the interruption comes with a seek past the buffer.)
        val song = songNamed(TRACK_LONG)
        val probe = connectProbe()
        startSongs(probe, listOf(song))
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()
        try {
            blocker.block()
            probe.seekTo(FAR_MS)
            Thread.sleep(INTERRUPTION_MS)
        } finally {
            blocker.unblock()
        }
        assertFalse("the firewall rule is still in", blocker.isBlocking())
        step("server accepted connections ${blocker.recoveredAfterMs} ms after the rule was taken out")
        // No tap: the player mends the stream by itself, at the place that was asked for.
        val back = probe.waitFor("the player to play again by itself after the interruption", 60_000, failOnError = false) {
            it.state == Player.STATE_READY && it.isPlaying && it.error == null && it.positionMs >= FAR_MS
        }
        probe.assertAdvancing()
        probe.assertNoError()
        step("recovered after a ${INTERRUPTION_MS} ms interruption at ${back.positionMs} ms; events: ${probe.events()}")
        assertFalse("a failure popup came up although the player recovered by itself", PlayerRobot().isPopupShown())
    }

    @Test
    @OfflineSuite
    fun offersRetryAfterALongerInterruption() {
        val blocker = blockerOrSkip()
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val probe = connectProbe()
        startSongs(probe, listOf(song))
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(song.title!!).waitForPlaying()
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()
        try {
            blocker.block()
            probe.seekTo(FAR_MS)
            // The player gives up when the reconnect budget is spent (12 s after the seek, plus the margin of the clocks): the
            // error, and the popup, in the words of an unreachable server, with Retry. The bar lasts 5 s: it is waited for from
            // the moment of the error and the rule is taken out at once, so Retry finds the server back.
            val failure = probe.waitForError(timeoutMs = GIVE_UP_LIMIT_MS)
            step("interrupted: ${failure.describe()}")
            assertEquals("the reason of the popup is not the unreachable server", PlaybackFailureReason.SERVER_STOPPED, failure.reason)
            val text = player.waitForPopup(GIVE_UP_LIMIT_MS)
            assertEquals("the popup says another thing", PlaybackFailureText.text(targetContext, failure.reason, failure.subsonicCode), text)
            assertTrue("the popup has no Retry", player.isPopupRetryShown())
        } finally {
            blocker.unblock()
        }
        assertFalse("the firewall rule is still in", blocker.isBlocking())
        step("server accepted connections ${blocker.recoveredAfterMs} ms after the rule was taken out")

        // The server is back: Retry plays again, at the place that was asked for. (Within the 5 s of the bar.)
        player.tapPopupRetry()
        probe.waitFor("the player to play after Retry", 45_000, failOnError = false) { it.state == Player.STATE_READY && it.isPlaying && it.error == null }
        probe.assertAdvancing()
        Ui.until("the popup to go", Ui.ACTION_TIMEOUT_MS) { !player.isPopupShown() }
        step("Retry played again at ${probe.snapshot().positionMs} ms")
    }

    // ---- FEAT-MEDIA-16

    @Test
    fun playsEveryContainerThePlayerCanDemux() {
        startSignedIn()
        val expected = linkedMapOf(
            "Sine in FLAC" to "flac",
            "Sine in MP3" to "mp3",
            "Sine in Ogg Vorbis" to "vorbis",
            "Sine in Opus" to "opus",
            "Sine in AAC" to "aac",
            "Sine in WAV" to "wav",
        )
        for ((title, label) in expected) {
            val song = songOrNull(title) ?: E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "\"$title\" is not on ${config.server.displayName}")
            val delivery = deliver(song, "raw", "0")
            assertEquals("$title was not played as the container it is", label, delivery.label)
        }
        step("every container played")
    }

    @Test
    fun showsFormatNotSupportedForTheWmaFile() {
        startSignedIn()
        val wma = songOrNull("Sine in WMA")
            ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} does not index the WMA file of the dataset (expected.yaml, nc-formats)")
        val probe = connectProbe()

        // Direct play: the container is not one the player reads. A controlled card, not a crash.
        val direct = deliver(wma, "raw", "0")
        assertNull("the WMA file was played: ${direct.label}", direct.label)
        assertEquals("the reason is not the format", PlaybackFailureReason.UNSUPPORTED_FORMAT, direct.failure!!.reason)
        val player = showMiniPlayer()
        assertEquals(
            "the popup does not say the format is not supported",
            PlaybackFailureText.text(targetContext, PlaybackFailureReason.UNSUPPORTED_FORMAT, null),
            player.waitForPopup(),
        )
        assertFalse("the player is still set to play after the failure", probe.snapshot().playWhenReady)
        step("raw WMA: ${direct.failure.describe()}")

        // A transcode (the server converts it) or the server's own choice makes it playable where the server has a transcoder.
        val transcoded = deliver(wma, "opus", "64")
        val converted = transcoded.label != null
        step("WMA asked as opus: ${transcoded.label ?: "refused " + transcoded.failure?.reason}")
        assertEquals("what the server does with a WMA file that a transcode is asked for", expectsAWmaTranscode(), converted)
        if (converted) {
            assertEquals("opus", transcoded.label)
            probe.assertNoError()
        } else {
            // No transcoder (or none that reads WMA): the WMA file itself came back, and the same controlled failure shows.
            assertEquals("the reason is not the format", PlaybackFailureReason.UNSUPPORTED_FORMAT, transcoded.failure!!.reason)
            recordFinding("F-12", "the app asked ${config.server.displayName} for opus at 64 kbps and the server sent the WMA file itself")
        }
    }

    // ---- FEAT-MEDIA-17

    @Test
    fun carriesTheCredentialsInTheMediaAddress() {
        startSignedIn()
        val song = songNamed(TRACK_FLAC_SAMPLE)
        val legacy = config.lowSecurity
        // The sign-in method of the run: token and salt (never the password), or the plain password (never the token).
        val first = streamParametersFor(song.id)
        assertEquals("a token is carried: $legacy", !legacy, first.hasToken)
        assertEquals("a salt is carried: $legacy", !legacy, first.hasSalt)
        assertEquals("the plain password is carried: $legacy", legacy, first.hasPlainPassword)
        val delivery = deliver(song, "raw", "0")
        assertEquals("the server did not accept the credentials of the media address", "flac", delivery.label)
        step("credentials carried: ${if (legacy) "plain password" else "token and salt"}; accepted")

        // The other method, where the server takes it.
        if (!legacy && config.server.tokenSignIn == TokenSignIn.REFUSED) return
        if (legacy && config.server.tokenSignIn == TokenSignIn.REFUSED) {
            E2eRule.skip(E2eSkipCategory.UNSUPPORTED, "${config.server.displayName} refuses token sign-in (error 41): its media addresses can only carry the plain password")
        }
        val sentSecret = Preferences.getPassword()
        val sentLowSecurity = Preferences.isLowScurity()
        cleanups += "the sign-in method" to {
            Preferences.setLowSecurity(sentLowSecurity)
            Preferences.setPassword(sentSecret)
            Preferences.setToken(null)
            Preferences.setSalt(null)
            App.getSubsonicClientInstance(true)
        }
        Preferences.setLowSecurity(!legacy)
        Preferences.setToken(null)
        Preferences.setSalt(null)
        App.getSubsonicClientInstance(true)
        val other = streamParametersFor(song.id)
        assertEquals("the other method carries a token: ${!legacy}", legacy, other.hasToken)
        assertEquals("the other method carries the plain password", !legacy, other.hasPlainPassword)
        val again = deliver(song, "raw", "0")
        assertEquals("the server did not accept the other method on a media address", "flac", again.label)
        step("the other method (${if (legacy) "token and salt" else "plain password"}) accepted")
    }

    // ---- The error card: an unknown song, a refused stream

    @Test
    fun tellsThatASongIsNotOnTheServer() {
        startSignedIn()
        val real = songNamed(TRACK_FLAC)
        // The id of a song that does not exist, of the shape of the server's ids (tr-12 becomes tr-99999999).
        val ghost = Child(id = unknownLike(real.id), title = "$tag ghost", album = real.album, artist = real.artist, suffix = "flac", duration = 30)
        val probe = connectProbe()
        startSongs(probe, listOf(ghost))
        val failure = probe.waitForError()
        step("unknown song: ${failure.describe()}")
        val expected = expectedForAnUnknownSong()
        assertEquals("the reason of the failure", expected.reason, failure.reason)
        val player = showMiniPlayer()
        assertEquals("the popup tells another thing", expected.text, player.waitForPopup())
        // It is not a crash: the player is paused, the popup offers Retry, and the app is still in front.
        assertTrue("the popup has no Retry", player.isPopupRetryShown())
        assertFalse("the player is still set to play after the failure", probe.snapshot().playWhenReady)
        assertEquals(Ui.packageName, Ui.device.currentPackageName)
    }

    @Test
    fun tellsThatTheServerRefusedTheStream() {
        startSignedIn()
        val song = songNamed(TRACK_FLAC)
        val probe = connectProbe()
        // Only the credential of the stream address is wrong, so the one wrong request of the run is the stream's (a server counts
        // them: Navidrome locks the account after five in 20 s, LMS throttles it, and the account is used by other suites too).
        startItem(probe, itemWithRefusedCredentials(song))
        val failure = probe.waitForError()
        step("a stream the server refuses: ${failure.describe()}")
        val expected = expectedForARefusedStream()
        assertEquals("the reason of the failure", expected.reason, failure.reason)
        val player = showMiniPlayer()
        assertEquals("the popup tells another thing", expected.text, player.waitForPopup())
        assertFalse("the player is still set to play after the failure", probe.snapshot().playWhenReady)
    }

    // ---- helpers: what each server is known to do (measured by this suite and INTEG023Suite)

    /**
     * What the server may deliver when one of the formats it is offered ([expectedOffer]) is asked of a FLAC file (the test
     * FLAC is about 99 kbps, so Gonic transcodes at 64 kbps): the decoded formats that count as right. The formats the
     * server does not produce are not asked of it any more (MEDIA-006): the app asks for the original file instead.
     * - Navidrome, Gonic, LMS: exactly one format, strict (`raw` is the FLAC itself, any other format as asked).
     * - Nextcloud Music: `raw` is the FLAC; any other format is the FLAC (stock install, no ffmpeg) or exactly the format
     *   asked (with ffmpeg), nothing else.
     * - Ampache: the FLAC (stock install, no transcoder) or exactly the format asked (with a transcoder). With a transcoder
     *   `raw` is not passed on (F-12) and arrives as MP3, so `raw` may be the FLAC or an MP3.
     */
    private fun acceptedDeliveriesForAFlac(format: String, bitrate: String): Set<String> = when (server) {
        "navidrome", "gonic", "lms" -> setOf(if (format == "raw") "flac" else format)
        "nextcloud" -> if (format == "raw") setOf("flac") else setOf("flac", format)
        "ampache" -> if (format == "raw") setOf("flac", "mp3") else setOf("flac", format)
        else -> throw AssertionError("no delivery is known for the server $server")
    }

    /** The formats the settings offer on this server: the decision of MEDIA-006 from MEDIA-005's measurements, in the order of the list. */
    private fun expectedOffer(): List<String> = when (server) {
        "navidrome", "nextcloud" -> listOf("raw", "opus", "aac", "mp3")
        "gonic", "lms" -> listOf("raw", "opus", "mp3")
        "ampache" -> listOf("raw", "mp3")
        else -> throw AssertionError("no offer is known for the server $server")
    }

    /**
     * The formats the app offers for the signed-in server, from its stored profile (the production path): waits until the app
     * has learnt the server's type, which the first start does with a `ping`.
     */
    private fun offeredFormats(): List<String> {
        val id = Preferences.getServerId().orEmpty()
        val store = ServerProfileStore()
        val end = android.os.SystemClock.elapsedRealtime() + 30_000
        while (store.get(id).type.isNullOrBlank()) {
            if (android.os.SystemClock.elapsedRealtime() > end) throw AssertionError("the app did not learn the type of ${config.server.displayName} in 30 s: its offer of formats is not known")
            Thread.sleep(500)
        }
        return TranscodeFormats.offeredForActiveServer().toList()
    }

    /** Opus where this server produces it (the list offers it), else MP3: a transcode format of the server's own. */
    private fun aTranscodeFormatTheServerProduces(): String = if ("opus" in offeredFormats()) "opus" else "mp3"

    /**
     * Records in the ledger that a transcode did not happen because the server has no transcoder in this install (the shared
     * Ampache and Nextcloud Music: the original file plays), as needs configuration; the case goes on.
     */
    private fun recordNeedsTranscoder(reason: String) {
        E2eLedger.shared.record("E2E013Test.${testName.methodName}", server, E2eSkipCategory.NEEDS_CONFIGURATION, "no transcoder on the test server: $reason")
    }

    /** The entries of the dialog of the list setting [title] of the open Settings page, top to bottom; the dialog is closed again. */
    private fun SettingsRobot.optionsOf(@androidx.annotation.StringRes title: Int): List<String> {
        tapRow(title)
        val entry = By.res("android:id/text1")
        Ui.await("the options of \"${Ui.string(title)}\"", entry)
        val options = Ui.device.findObjects(entry).sortedBy { it.visibleBounds.top }.map { it.text.orEmpty() }
        Ui.back()
        Ui.awaitGone("the options of \"${Ui.string(title)}\"", entry)
        return options
    }

    /** True when the server converts a WMA file to the format asked (it has a transcoder that reads WMA). */
    private fun expectsAWmaTranscode(): Boolean = server == "navidrome" || server == "lms"

    /** What the player says about a failure: the reason it classes it under and the text of the popup built from it. */
    private inner class Reason(val reason: PlaybackFailureReason, subsonicCode: Int? = null) {
        val text: String = PlaybackFailureText.text(targetContext, reason, subsonicCode)
    }

    private fun expectedForAnUnknownSong(): Reason = when (server) {
        // Gonic answers a song it does not have with the generic Subsonic error 0 (HTTP 200): the app has no sentence for it, only the number.
        "gonic" -> Reason(PlaybackFailureReason.SERVER_ERROR, 0)
        // Ampache answers it with something that is neither audio nor a Subsonic error (no code): "Something went wrong."
        "ampache" -> Reason(PlaybackFailureReason.OTHER)
        else -> Reason(PlaybackFailureReason.NOT_ON_SERVER)
    }

    private fun expectedForARefusedStream(): Reason = when (server) {
        // LMS answers a media request with a wrong credential with a bare HTTP 400, no Subsonic error: the app has no sentence for it.
        "lms" -> Reason(PlaybackFailureReason.OTHER)
        else -> Reason(PlaybackFailureReason.SIGNIN_PROBLEM)
    }

    // ---- helpers: the app

    private fun startSignedIn() {
        signIn()
        launchApp()
    }

    /**
     * Provisions the account of the run. The account is shared with the other suites, and a server that has seen a few wrong
     * passwords (Navidrome: five in 20 s, LMS: five) refuses the valid ones for a while: the sign-in ping is then tried again
     * every half minute, for a few minutes, before the case fails. The refused attempts leave nothing behind.
     */
    private fun signIn() {
        var attempt = 0
        while (true) {
            try {
                provisioning.signIn(config)
                return
            } catch (e: IllegalStateException) {
                val refused = e.message.orEmpty().contains("refused the sign-in ping")
                runCatching { provisioning.restore() }
                if (!refused || ++attempt >= SIGN_IN_ATTEMPTS) throw e
                step("the sign-in ping was refused (attempt $attempt of $SIGN_IN_ATTEMPTS): the account may be locked after the wrong passwords of another suite; waiting ${SIGN_IN_PAUSE_MS / 1000} s")
                Thread.sleep(SIGN_IN_PAUSE_MS)
            }
        }
    }

    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
    }

    /** Opens the page of an album through Search, which asks the server (the Library tab shows random albums). */
    private fun openAlbumFromSearch(title: String): AlbumRobot = SearchRobot().open().search(title).openAlbum(title)

    /** Plays [album] from its page ("Play", or the tapped [track]) and waits until the mini player shows the track playing. */
    private fun playAlbum(album: String, track: String? = null): PlayerRobot {
        val page = openAlbumFromSearch(album)
        val first = track ?: page.visibleTrackTitles().first()
        if (track == null) page.play() else page.playTrack(track)
        return PlayerRobot().waitForMiniPlayer().waitForTitle(first).waitForPlaying()
    }

    private fun connectProbe(): PlaybackProbe {
        probe?.let { return it }
        return PlaybackProbe(instrumentation).also {
            probe = it
            it.connect()
        }
    }

    /** Closes the screens and the controller and stops the service, so that the next player reads the settings again. */
    private fun stopPlaybackForANewPlayer() {
        runCatching { scenario?.close() }
        scenario = null
        runCatching { probe?.close() }
        probe = null
        if (isPlaybackServiceRunning() && !restartPlaybackService()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the playback service did not stop, so a new player cannot read the preload buffer setting")
        }
    }

    /** What a play of [song] with [format] and [bitrate] came to: the decoded format label, or the failure. */
    private class Delivery(val label: String?, val failure: PlayerFailure?)

    /**
     * Sets [format] and [bitrate] for the network in use, plays [song] through the app's own entry point and waits for it to
     * play (the decoded format is read) or to fail. The queue is cleared first, so an old error is not mistaken for the new
     * one.
     */
    private fun deliver(song: Child, format: String, bitrate: String, transport: Transport = activeTransport()): Delivery {
        val probe = connectProbe()
        clearQueue(probe)
        writePreferences(MediaSettings.formatKey(transport) to format, MediaSettings.bitrateKey(transport) to bitrate)
        startSongs(probe, listOf(song))
        val seen = probe.waitFor("${song.title} to play or fail", 45_000, failOnError = false) {
            it.mediaId == song.id && ((it.state == Player.STATE_READY && it.isPlaying) || it.error != null)
        }
        if (seen.error != null) return Delivery(null, seen.error)
        val label = labelOf(probe.awaitAudioFormat().sampleMimeType)
        probe.assertAdvancing(windowMs = 5_000, minAdvanceFraction = 0.65)
        return Delivery(label, null)
    }

    private fun labelOf(sampleMimeType: String?): String = MusicUtil.audioFormatLabel(sampleMimeType) ?: "unknown"

    /** Polls [condition] until it holds; fails with [what] and [details] (numbers only) after [timeoutMs]. */
    private fun waitUntil(what: String, timeoutMs: Long, details: () -> String = { "" }, condition: () -> Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (android.os.SystemClock.elapsedRealtime() > end) throw AssertionError("timed out after $timeoutMs ms waiting for $what; ${details()}")
            Thread.sleep(200)
        }
    }

    /**
     * Shows the mini player. A song that fails never plays, and the sheet of the player is raised when playback starts or when a
     * list starts it (the tap of a row does this); a song started without a list has to ask for it, as the row would.
     */
    private fun showMiniPlayer(): PlayerRobot {
        scenario!!.onActivity { it.setBottomSheetInPeek(true) }
        return PlayerRobot().waitForMiniPlayer()
    }

    /**
     * How far the player has read ahead of its position once it has played [playedMs]: the median of the samples of [takeMs]
     * (a controller shows the buffer and the position from two reports, so a single sample can be off by seconds).
     */
    private fun PlaybackProbe.settledBufferAheadMs(playedMs: Long, takeMs: Long = 4_000): Long {
        waitForPosition(playedMs)
        val ahead = ArrayList<Long>()
        val end = android.os.SystemClock.elapsedRealtime() + takeMs
        while (android.os.SystemClock.elapsedRealtime() < end) {
            val now = snapshot()
            ahead += now.bufferedAheadMs
            Thread.sleep(200)
        }
        val sorted = ahead.sorted()
        step("buffer samples after ${playedMs} ms: lowest ${sorted.first()} ms, median ${sorted[sorted.size / 2]} ms, highest ${sorted.last()} ms ahead")
        return sorted[sorted.size / 2]
    }

    // ---- helpers: the firewall

    /** The firewall rule for the server of the run, or null when the emulator does not let the shell change the firewall. */
    private fun blockerOrNull(): ServerBlocker? {
        if (!DeviceRoot.canChangeTheFirewall()) return null
        val url = config.serverUrl.toHttpUrl()
        return ServerBlocker(url.host, url.port).also { blocker ->
            cleanups += "the firewall rule" to { blocker.unblock() }
        }
    }

    private fun blockerOrSkip(): ServerBlocker =
        blockerOrNull() ?: E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the emulator does not let the shell change its firewall (su and iptables): the connection to the server cannot be cut")

    // ---- helpers: the server, through the app's own client

    private fun api() = App.getSubsonicClientInstance(false)

    private fun albumNamed(name: String): AlbumID3 {
        val found = api().searchingClient.search3(name, 0, 0, 20, 0, 0, 0).execute().body()?.subsonicResponse?.searchResult3?.albums
        return found?.firstOrNull { it.name == name } ?: throw AssertionError("the dataset album is not on the server")
    }

    private fun songsOf(album: String): List<Child> {
        val id = albumNamed(album).id ?: throw AssertionError("the album has no id")
        val songs = api().browsingClient.getAlbum(id).execute().body()?.subsonicResponse?.album?.songs
        return songs?.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 })) ?: throw AssertionError("the album has no songs")
    }

    private fun songOfAlbum(album: String, title: String): Child {
        val songs = songsOf(album)
        return songs.firstOrNull { it.title == title }
            ?: throw AssertionError("the dataset song \"$title\" is not in the album \"$album\" of the server (its songs: ${songs.map { it.title }})")
    }

    private fun songOrNull(title: String): Child? {
        val found = api().searchingClient.search3(title, 20, 0, 0, 0, 0, 0).execute().body()?.subsonicResponse?.searchResult3?.songs
        return found?.firstOrNull { it.title == title }
    }

    private fun songNamed(title: String): Child = songOrNull(title) ?: throw AssertionError("the dataset song \"$title\" is not found on the server")

    /** An id that has the shape of [real] and is not on the server (the kind prefix is kept: `tr-`, `song-`). */
    private fun unknownLike(real: String): String {
        val cut = real.lastIndexOf('-')
        val head = if (cut >= 0) real.substring(0, cut + 1) else ""
        val tail = real.substring(cut + 1)
        val changed = tail.map { if (it.isDigit()) '9' else if (it.isLetter()) 'z' else it }.joinToString("")
        return head + (if (tail.all { it.isDigit() }) changed + "999999" else changed)
    }

    // ---- helpers: the screens and the ledger

    private fun formatArrayFor(transport: Transport): Pair<Int, Int> = if (transport == Transport.MOBILE) {
        R.array.audio_transcode_format_mobile_list_titles to R.array.audio_transcode_format_mobile_list_values
    } else {
        R.array.audio_transcode_format_wifi_list_titles to R.array.audio_transcode_format_wifi_list_values
    }

    private fun bitrateArrayFor(transport: Transport): Pair<Int, Int> = if (transport == Transport.MOBILE) {
        R.array.max_bitrate_mobile_list_titles to R.array.max_bitrate_mobile_list_values
    } else {
        R.array.max_bitrate_wifi_list_titles to R.array.max_bitrate_wifi_list_values
    }

    /** The text of the option of a list setting with the value [value] (the lists are `titles` and `values` arrays). */
    private fun optionTitle(arrays: Pair<Int, Int>, value: String): String {
        val resources = instrumentation.targetContext.resources
        val titles = resources.getStringArray(arrays.first)
        val values = resources.getStringArray(arrays.second)
        return titles[values.indexOf(value).also { check(it >= 0) { "no option with the value $value" } }]
    }

    private fun formatSettingOf(transport: Transport): String =
        if (transport == Transport.MOBILE) Preferences.getAudioTranscodeFormatMobile() else Preferences.getAudioTranscodeFormatWifi()

    private fun bitrateSettingOf(transport: Transport): String =
        if (transport == Transport.MOBILE) Preferences.getMaxBitrateMobile() else Preferences.getMaxBitrateWifi()

    /**
     * Records an open finding in the ledger for this server, as `@OpenFinding` does for a whole case, when the finding shows
     * on some servers only and the case goes on (what the server delivers is asserted per server).
     */
    private fun recordFinding(finding: String, reason: String) {
        E2eLedger.shared.record("E2E013Test.${testName.methodName}", server, E2eSkipCategory.OPEN_FINDING, "expected failure ($finding): $reason")
    }

    private fun step(text: String) = reportE2e("e013", "$server $text (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        const val REFUSED = "refused"

        const val NOTHING_HAPPENS_MS = 4_000L
        const val INTERRUPTION_MS = 5_000L

        /** The player gives up this long after the seek at the latest: its reconnect budget plus the margin of the clocks. */
        val GIVE_UP_LIMIT_MS = PlaybackRecoveryPolicy.RECONNECT_BUDGET_MS + 15_000L
        const val SIGN_IN_ATTEMPTS = 10
        const val SIGN_IN_PAUSE_MS = 30_000L

        /** A place in the 12-minute song that is far beyond what the player has buffered. */
        const val FAR_MS = 480_000L

        /** A 30 s song sought to 18 s ends 12 s later when the stream starts there; the margin is the time the seek, the buffering and the check take. */
        const val END_LATE_MS = 22_000L

        /** `al-harbour`: FLAC. */
        const val ALBUM_HARBOUR = "Harbour Lights"

        /** `t-harbour-1-01`: a FLAC of 30 s with replay gain. */
        const val TRACK_FLAC = "Foghorn Overture"

        /** `al-duo`: four M4A tracks of 25 to 30 s. */
        const val ALBUM_DUO = "Two Windows"
        const val TRACK_M4A = "Open Shutters"

        /** `al-formats`: one 10 s track per format. */
        const val ALBUM_FORMATS = "Format Sampler"
        const val TRACK_MP3 = "Sine in MP3"
        const val TRACK_FLAC_SAMPLE = "Sine in FLAC"

        /** `al-long`: holds the 12-minute MP3. */
        const val ALBUM_LONG = "Long Road Home"
        const val TRACK_LONG = "Long Road Home"

        /** The formats and bitrates the app offers (the original, Opus, AAC, MP3, FLAC; the original bitrate and 64 kbps). */
        val OFFERED_COMBINATIONS = listOf(
            "raw" to "0",
            "opus" to "0", "opus" to "64",
            "aac" to "0", "aac" to "64",
            "mp3" to "0", "mp3" to "64",
            "flac" to "0", "flac" to "64",
        )
    }
}
