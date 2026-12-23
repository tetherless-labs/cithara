package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.e2e.screens.AlbumMenuRobot
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.Airplane
import com.gesaracino.cithara.e2e.screens.ClipboardProbe
import com.gesaracino.cithara.e2e.screens.DownloadStore
import com.gesaracino.cithara.e2e.screens.DownloadsRobot
import com.gesaracino.cithara.e2e.screens.Feedback
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.HomeTab
import com.gesaracino.cithara.e2e.screens.HomeTabs
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.LyricsSheetRobot
import com.gesaracino.cithara.e2e.screens.PlayerChip
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.PlaylistRobot
import com.gesaracino.cithara.e2e.screens.PodcastChannelPageRobot
import com.gesaracino.cithara.e2e.screens.PodcastTabRobot
import com.gesaracino.cithara.e2e.screens.RadioEditorRobot
import com.gesaracino.cithara.e2e.screens.RadioTabRobot
import com.gesaracino.cithara.e2e.screens.RequestLog
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.ShareEntries
import com.gesaracino.cithara.e2e.screens.SharesRobot
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.support.E2eConfig
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSecrets
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.OpenFinding
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * E2E-016: lyrics, radio, podcasts and shares, driven through the real app on an emulator against one
 * of the five live test servers (the feature inventory's areas LYR, RAD, POD and SHR). One test per
 * feature that the inventory marks automatable (`TC-xxx-nn-E`); the test of FEAT-XXX-nn is named
 * after what it checks, and its KDoc names the feature.
 *
 * **Run it as the administrator and as an ordinary account** (`run-e2e.sh <server> <serial> --reuse --class
 * com.gesaracino.cithara.e2e.E2E016Test --role ADMIN`, and `--role USER`): radio writes and podcast management
 * need the administrator on Navidrome, Gonic and Ampache (LMS and Gonic likewise for podcasts). The run's
 * role reaches the device as the instrumentation argument `e2eRole` ([E2eConfig.role]) and the radio cases are
 * role-aware: where the role may write radio stations
 * (`ServerExpectation.mayWriteRadio`) the add, edit and delete cases verify the success scenario (the server
 * holds the change, the row is reconciled, no `radio-write` outbox row is left); where it may not, the add is
 * verified as a refusal ([aStationAddedByAnAccountWithoutRadioRightsIsRefused]) and the cases that need a station
 * put on the server by the case itself are `not applicable` (the fixture would only get error 50), never
 * `needs configuration`. The podcast cases are role-aware the same way (`ServerExpectation.mayWritePodcasts`, LMS and
 * Gonic: administrator only): the add case verifies the success scenario as the administrator and the refusal as an
 * ordinary account, and the cases that need a channel put on the server by the case itself are `not applicable` for a role
 * that may not.
 * Opt-in like every end-to-end class ([E2eRule]).
 *
 * **Shared servers.** Everything a case creates is named `e2e-e016-<random>` (stations, playlists,
 * share descriptions) or is a channel of the local feed with a `?run=e2e-e016-<random>` address, and
 * is deleted at the end, also on failure ([cleanups]); the state a case changes (settings, the
 * clipboard) is put back by [StateReset] and the provisioner. No case asserts on what another run can
 * change unless it created it.
 *
 * **Skips** carry a category and a reason through [E2eRule.skip]: `unsupported` (the server has no
 * handler for the operation), `capability not declared`, `needs configuration` (the aux services, a
 * podcast download that did not finish, Ampache refusing the local feed: FU-61) and `not applicable`.
 * Cases of open findings carry [OpenFinding] and run on the servers that the finding lists (none today: F-19 and F-24
 * are fixed by SYNC-002).
 *
 * **What the cases never print.** Addresses, share links, token URLs, user names and secrets: a
 * message names screens, ids of views and counts.
 */
@RunWith(AndroidJUnit4::class)
class E2E016Test {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null

    /** What the case made on the server, removed in reverse order when it ends. */
    private val cleanups = ArrayList<() -> Unit>()

    private val server: String get() = e2e.config.server.name

    @After
    fun tearDown() {
        // A link copied by the case leaves the system's "copied" overlay over the bottom bar's Home tab for some seconds.
        runCatching { ClipboardProbe.awaitOverlayGone() }
        runCatching { probe?.close() }
        runCatching { scenario?.close() }
        for (cleanup in cleanups.asReversed()) runCatching(cleanup)
        cleanups.clear()
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset(forgetServerProfile = true) }
            runCatching { provisioning.restore() }
        }
    }

    // ==== Lyrics (LYR-01, 02, 03, 05, 06) =====================================================================

    /**
     * FEAT-LYR-01 (TC-LYR-01-E): the lyrics panel of the playing song. A song with lyrics embedded in its tags
     * (every server reads them): play it, open the player's Lyrics chip, and the sheet names the song and shows the
     * lines of the server's lyrics. Embedded lyrics are plain: no line carries a tap target.
     */
    @Test
    fun lyricsPanelShowsTheLyricsOfThePlayingSong() {
        startApp()
        playLyricsSong(EMBEDDED_TITLE)
        val lyrics = openLyrics()
        assertEquals("the sheet names another song", EMBEDDED_TITLE, lyrics.songTitle())
        assertTrue("the panel shows no lyrics for a song with embedded lyrics", lyrics.awaitLyrics())
        lyrics.waitForLines(EMBEDDED)
        assertEquals("plain lyrics have no tap target", 0, lyrics.tappableLines())
        step("lyrics panel")
    }

    /** FEAT-LYR-01, the empty state (TC-LYR-01-E): a song without lyrics gets the "no lyrics" state, not an old text. */
    @Test
    fun lyricsPanelShowsTheEmptyStateForASongWithoutLyrics() {
        startApp()
        playLyricsSong(SILENT_TITLE)
        val lyrics = openLyrics()
        assertEquals("the sheet names another song", SILENT_TITLE, lyrics.songTitle())
        // The sheet starts on its empty state until the lyrics arrive, so "none" means none within a fair wait.
        assertFalse("the panel shows lyrics for a song that has none", lyrics.awaitLyrics(NO_LYRICS_WAIT_MS))
        assertTrue("the empty state is not shown", lyrics.isEmptyStateShown())
        step("no lyrics")
    }

    /**
     * FEAT-LYR-02 (TC-LYR-02-E): plain (unsynced) lyrics are readable text. The song whose lyrics are only in a `.txt`
     * file where the server reads those (Navidrome, Gonic, LMS); the embedded lyrics where it does not (Ampache,
     * Nextcloud Music read no `.txt`). Whichever it is, the lines come as the file words them, and none is a tap target.
     */
    @Test
    fun plainLyricsAreShownAsText() {
        startApp()
        val fromFile = readsTxt()
        playLyricsSong(if (fromFile) PLAIN_TITLE else EMBEDDED_TITLE)
        val lyrics = openLyrics()
        assertTrue("the panel shows no lyrics", lyrics.awaitLyrics())
        lyrics.waitForLines(if (fromFile) PLAIN else EMBEDDED)
        assertEquals("plain lyrics have no tap target", 0, lyrics.tappableLines())
        assertEquals("plain lyrics highlight no line", -1, lyrics.highlightedLine())
        step("plain lyrics (${if (fromFile) "txt file" else "embedded"})")
    }

    /**
     * FEAT-LYR-03 (TC-LYR-03-E): synced lyrics. The song with a `.lrc` file (25 s, lines at 0, 5.5, 11 and 16.5 s):
     * the highlighted line follows playback (it moves on from line 0 and never goes back), a tap on a line seeks to it
     * (the player's position jumps to that line's start), and the follow button flips the auto-scroll state. Ampache
     * reads no side-car file, so it has no synced lyrics here.
     */
    @Test
    fun syncedLyricsFollowPlaybackAndATapSeeks() {
        if (!readsLrc()) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} reads no .lrc side-car file: the dataset has no synced lyrics there")
        }
        startApp()
        playLyricsSong(TIMED_TITLE, keepPlaying = true)
        val playback = probe().also { it.connect() }
        playback.waitForPlaying()
        val lyrics = openLyrics()
        assertTrue("the panel shows no lyrics", lyrics.awaitLyrics())
        lyrics.waitForLines(TIMED)
        Ui.until("every line to be a tap target", Ui.ACTION_TIMEOUT_MS) { lyrics.tappableLines() == TIMED.size }
        assertEquals("every synced line is a tap target", TIMED.size, lyrics.tappableLines())

        // The highlight follows playback: it starts at a line, moves on as the position passes 5.5 s, never goes back.
        var last = -1
        Ui.until("the highlight to reach the second line", FOLLOW_TIMEOUT_MS) {
            val now = lyrics.highlightedLine()
            assertTrue("the highlight went back from line $last to $now", now >= last)
            if (now >= 0) last = now
            now >= 1
        }
        assertTrue("the highlight is on line $last at ${playback.snapshot().positionMs} ms", last in 1..TIMED.size - 1)

        // A tap on the third line seeks to it: the position jumps to 11 s and the highlight follows.
        lyrics.tapLine(2)
        val seeked = playback.waitFor("the position to reach the third line", SEEK_TIMEOUT_MS) { it.positionMs >= 11_000 }
        assertTrue("the position after the tap is ${seeked.positionMs} ms", seeked.positionMs >= 11_000)
        Ui.until("the highlight to be on the third line", SEEK_TIMEOUT_MS) { lyrics.highlightedLine() >= 2 }
        playback.assertNoError()

        // The follow button flips the auto-scroll state of the panel and back.
        val before = followState()
        lyrics.tapFollowButton()
        Ui.until("the follow state to flip", Ui.ACTION_TIMEOUT_MS) { followState() != before }
        lyrics.tapFollowButton()
        Ui.until("the follow state to flip back", Ui.ACTION_TIMEOUT_MS) { followState() == before }
        step("synced lyrics")
    }

    /**
     * FEAT-LYR-05 (TC-LYR-05-E): "Auto download lyrics" (Settings > Playback, off by default) stores the lyrics of every
     * played song in the lyrics cache. With the switch off a played song with lyrics stores nothing; with it on, the
     * next played song's lyrics are stored (a row of the app's own `lyrics_cache` table with the song's title).
     */
    @Test
    fun autoDownloadLyricsStoresThePlayedSongsLyrics() {
        startApp()
        assertFalse("auto download of lyrics is on by default", Preferences.isAutoDownloadLyricsEnabled())

        // Off: the lyrics are fetched and shown, and nothing is stored.
        playLyricsSong(EMBEDDED_TITLE)
        val lyrics = openLyrics()
        assertTrue("the panel shows no lyrics", lyrics.awaitLyrics())
        lyrics.waitForLines(EMBEDDED)
        assertEquals("lyrics were stored with the switch off", 0, storedLyricsTitles().size)
        lyrics.close()
        PlayerRobot().collapse()

        // On, from Settings > Playback.
        HomeTabs.goHome()
        val settings = SettingsRobot().open()
        settings.openPage(R.string.settings_page_playback_title)
        assertFalse("the switch is on before it was turned on", settings.isSwitchOn(R.string.settings_auto_download_lyrics))
        settings.toggleSwitch(R.string.settings_auto_download_lyrics)
        Ui.until("the switch to turn the setting on", Ui.ACTION_TIMEOUT_MS) { Preferences.isAutoDownloadLyricsEnabled() }
        leaveSettings(settings)

        // The next song's lyrics are stored (a song whose embedded lyrics every server reads).
        playLyricsSong(BOTH_TITLE)
        val second = openLyrics()
        assertTrue("the panel shows no lyrics", second.awaitLyrics())
        Ui.until("the lyrics of $BOTH_TITLE to be stored", STORE_TIMEOUT_MS) { BOTH_TITLE in storedLyricsTitles() }
        step("auto download lyrics")
    }

    /**
     * Leaves Settings from one of its pages: back to the main list, back out. [SettingsRobot.close] waits for the
     * list's search row, which is scrolled away when the page was reached by scrolling the list.
     */
    private fun leaveSettings(settings: SettingsRobot) {
        settings.back()
        Ui.until("the Settings main list", Ui.ACTION_TIMEOUT_MS) { settings.toolbarTitle() == Ui.string(R.string.menu_settings_button) }
        settings.back()
        Ui.awaitGone("Settings", Ui.id("settings_toolbar"))
    }

    /** Titles in the app's lyrics cache. */
    private fun storedLyricsTitles(): List<String> {
        val database = AppDatabase.getInstance().openHelper.readableDatabase
        return database.query("SELECT title FROM lyrics_cache").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0).orEmpty()) }
        }
    }

    // ==== Radio (RAD-01 to 05, 07, 08, 09) ====================================================================

    /**
     * FEAT-RAD-01 (TC-RAD-01-E): the Radio tab lists the server's stations with their stream address, and a pull to
     * refresh brings in a station added since. Two stations of the case's own are put on the server through the app's
     * client; the tab must show both. Needs an account that may write radio stations (ADMIN on Navidrome, Gonic and
     * Ampache): another role is `not applicable` before the fixture is tried.
     */
    @Test
    fun radioTabListsTheServersStations() {
        e2e.config.assumeOperationSupported("getInternetRadioStations")
        requireRadioFixtureRole()
        provisioning.signIn(e2e.config)
        val run = runId()
        val first = serverStation(run, "-a")
        launchApp()
        val tab = RadioTabRobot().open()
        tab.waitForStation(first)
        assertEquals("the stream address of the station", RADIO_STREAM, tab.subtitleOf(first))
        val second = serverStation(run, "-b")
        tab.refresh().waitForStation(second)
        assertTrue("the first station left the list", tab.isStationShown(first))
        step("radio list")
    }

    /**
     * FEAT-RAD-02 (TC-RAD-02-E): a tap on a station plays its stream. The stream is the local Icecast mount of the aux
     * services; the player shows the station's name, and the position advances (the probe of E2E-003). A server with no
     * radio (LMS), or an account that may not write radio stations on its server (a USER on Navidrome, Gonic or Ampache),
     * plays a phone-only station of the same stream: playback never asks the server. Runs under every role.
     */
    @Test
    fun aStationPlaysItsStream() {
        requireAux(RADIO_PORT, "/test.ogg")
        provisioning.signIn(e2e.config)
        val name = runId()
        val serverSide = e2e.config.server.supportsOperation("createInternetRadioStation") && mayWriteRadio
        if (serverSide) serverStation(name, "")
        launchApp()
        val tab = RadioTabRobot().open()
        if (!serverSide) localStation(tab, name)
        tab.tapStation(name)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(name).waitForPlaying()
        val playback = probe().also { it.connect() }
        playback.waitForPlaying()
        playback.assertAdvancing()
        assertTrue("the player does not show playing", player.isPlaying())
        step("radio plays (${if (serverSide) "server" else "phone-only"} station)")
    }

    /**
     * FEAT-RAD-03 (TC-RAD-03-E): "Add station": name, stream address and home page filled in the editor and saved; the
     * station is in the tab at once (a saved but unsent change, shown as pending), then the server holds it with the
     * address and the home page as typed (waited for, [SERVER_WRITE_MS]), and the app reconciles: the row shows no
     * pending status or card and the app's outbox holds no `radio-write` row. The success scenario: it runs when the run's
     * role may write radio stations on the server; otherwise it is `not applicable` and
     * [aStationAddedByAnAccountWithoutRadioRightsIsRefused] covers the role (`--role ADMIN` runs this one).
     */
    @Test
    fun aStationIsAddedFromTheEditor() {
        e2e.config.assumeOperationSupported("createInternetRadioStation")
        requireRadioWriter("the add of a station that the server accepts")
        provisioning.signIn(e2e.config)
        val name = runId()
        cleanups += { deleteStationsNamed(name) }
        launchApp()
        val tab = RadioTabRobot().open()
        val editor = tab.openAddDialog()
        editor.fill(name, RADIO_STREAM, RADIO_HOME)
        editor.save()
        editor.waitForClosed()
        tab.waitForStation(name)
        val station = awaitServerStation("the server to list the station that was added") { it.name == name }
        assertEquals("streamUrl", RADIO_STREAM, station.streamUrl)
        assertEquals("homePageUrl", RADIO_HOME, station.homePageUrl)
        awaitReconciled(tab, name)
        step("radio add")
    }

    /**
     * FEAT-RAD-03, no home page (TC-RAD-03-E, F-19): the home page is optional: the app sends none when the field is
     * empty, and where the server fails a station without one (Ampache, error 0) it sends a single space, which that
     * server stores as an empty home page (SYNC-002). Success scenario, like [aStationIsAddedFromTheEditor]: it runs on
     * every server that has the operation when the run's role may write radio stations (the server lists the station,
     * waited for; the row is reconciled; no outbox row is left), and is `not applicable` otherwise.
     */
    @Test
    fun aStationWithoutAHomePageIsAdded() {
        e2e.config.assumeOperationSupported("createInternetRadioStation")
        requireRadioWriter("the add of a station without a home page that the server accepts")
        addStationWithoutHomePage()
    }

    private fun addStationWithoutHomePage() {
        try {
            addStationWithoutHomePageCase()
        } catch (e: AssertionError) {
            reportE2e("e016", "$server no-home-page case failed: ${E2eSecrets.scrub(e.message.orEmpty()).take(200)}")
            throw e
        }
    }

    private fun addStationWithoutHomePageCase() {
        provisioning.signIn(e2e.config)
        val name = runId()
        cleanups += { deleteStationsNamed(name) }
        launchApp()
        val tab = RadioTabRobot().open()
        val editor = tab.openAddDialog()
        editor.fill(name, RADIO_STREAM, null)
        editor.save()
        editor.waitForClosed(SAVE_TIMEOUT_MS)
        tab.waitForStation(name)
        awaitServerStation("the server to list the station that was added") { it.name == name }
        awaitReconciled(tab, name)
    }

    /**
     * The permission scenario of FEAT-RAD-03 (TC-RAD-03-E): an account that may not write radio stations (a USER,
     * SPECIAL or LIMITED account on Navidrome, Gonic or Ampache, where the three writes are administrator-only: the
     * server answers error 50) adds a station from the editor. The tab shows it at once as saved on the device; the
     * server refuses, the outbox row ends `refused` and the row of the tab shows the not-allowed card ("Not allowed to
     * manage stations", the message for a change the server refused, with Discard and Keep on this device); a further delivery request, made the way the app makes it, sends nothing and leaves the
     * row `refused` with the same revision and attempts (no automatic retry); the server never lists the station; no
     * success message was shown; Discard removes the station from the tab and the row from the outbox.
     *
     * Runs when the server has `createInternetRadioStation` and the run's role may not write radio stations. `not
     * applicable` for a role that may (the add cases cover it; `--role ADMIN`), for a server where every account may
     * (Nextcloud Music keeps per-user stations) and, through the operation, `unsupported` for a server with no radio (LMS).
     */
    @Test
    fun aStationAddedByAnAccountWithoutRadioRightsIsRefused() {
        e2e.config.assumeOperationSupported("createInternetRadioStation")
        if (mayWriteRadio) {
            val everyone = e2e.config.server.radioWriters.containsAll(AccountRole.entries)
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                if (everyone) {
                    "${e2e.config.server.displayName} lets every account write its own radio stations: no role is refused; the add cases cover it"
                } else {
                    "role ${e2e.config.role} may write radio stations on ${e2e.config.server.displayName}: the add cases cover it, and this case needs an account that may not (run with --role USER)"
                },
            )
        }
        provisioning.signIn(e2e.config)
        val name = runId()
        // The server must refuse; a station that exists anyway (an account that may write after all) is taken off at the end.
        cleanups += { deleteStationsNamed(name) }
        launchApp()
        val tab = RadioTabRobot().open()
        val editor = tab.openAddDialog()
        editor.fill(name, RADIO_STREAM, RADIO_HOME)
        editor.save()
        editor.waitForClosed(SAVE_TIMEOUT_MS)
        tab.waitForStation(name)
        assertSuccessNotShown()

        // The delivery ends in a refusal: the card on the row and the outbox row `refused`.
        Ui.until("the not-allowed card on the station's row", SERVER_WRITE_MS) { tab.isNotAllowedCardShown(name) }
        val refused = radioOutboxRows().single()
        assertEquals("the state of the station's outbox row", OutboxProcessor.REFUSED, refused.state)
        assertEquals("the row's status", Ui.string(R.string.radio_pending_not_allowed), tab.pendingStatusOf(name))
        assertTrue("the card does not carry the message of a refusal after sending", tab.isNotAllowedAfterMessageShown(name))
        assertTrue("the card does not offer Discard", tab.isDiscardOffered(name))
        assertTrue("the card does not offer Keep on this device", tab.isKeepOffered(name))
        assertSuccessNotShown()
        assertTrue("the server lists a station that its account may not write", api.stations().none { it.name == name })

        // Another delivery, asked for as the app asks for it (LibraryGraph.requestOutboxWork: on a start, on an account's
        // sign-in, when offline mode ends): nothing is sent and the row stays as it was.
        val window = RequestLog.mark()
        LibraryGraph.requestOutboxWork()
        val changed = remainsFor(RETRY_WATCH_MS) {
            val row = radioOutboxRows().singleOrNull()
            row != null && row.state == refused.state && row.revision == refused.revision && row.attempts == refused.attempts
        }
        assertTrue("the refused row changed after another delivery request (state, revision or attempts)", changed)
        assertEquals("createInternetRadioStation requests after the refusal", 0, window.count("createInternetRadioStation"))
        assertTrue("the not-allowed card went", tab.isNotAllowedCardShown(name))
        assertTrue("the server lists the refused station", api.stations().none { it.name == name })
        assertSuccessNotShown()

        // Discard: the station leaves the tab and the outbox.
        tab.discardFromCard(name)
        tab.waitForStationGone(name)
        Ui.until("the outbox to hold no radio write after Discard", RECONCILE_MS) { radioOutboxRows().isEmpty() }
        assertTrue("the server lists the discarded station", api.stations().none { it.name == name })
        step("radio add refused")
    }

    /**
     * A new station that the server refused because the account may not write radio is kept on this device: the card's
     * "Keep on this device" removes the outbox row, adds one station of the device (same name, stream address and home
     * page; the row has the Local badge and no pending status), shows "Station kept on this device" and sends nothing
     * to the server (it lists no such station, and a further delivery request sends no create request). Same
     * preconditions as [aStationAddedByAnAccountWithoutRadioRightsIsRefused] (`--role USER`).
     */
    @Test
    fun aRefusedNewStationIsKeptOnThisDevice() {
        e2e.config.assumeOperationSupported("createInternetRadioStation")
        if (mayWriteRadio) {
            val everyone = e2e.config.server.radioWriters.containsAll(AccountRole.entries)
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                if (everyone) {
                    "${e2e.config.server.displayName} lets every account write its own radio stations: no role is refused; the add cases cover it"
                } else {
                    "role ${e2e.config.role} may write radio stations on ${e2e.config.server.displayName}: this case needs an account that may not (run with --role USER)"
                },
            )
        }
        provisioning.signIn(e2e.config)
        val name = runId()
        cleanups += { deleteStationsNamed(name) }
        cleanups += { deleteLocalStationsNamed(name) }
        launchApp()
        val tab = RadioTabRobot().open()
        val editor = tab.openAddDialog()
        editor.fill(name, RADIO_STREAM, RADIO_HOME)
        editor.save()
        editor.waitForClosed(SAVE_TIMEOUT_MS)
        tab.waitForStation(name)
        Ui.until("the not-allowed card on the station's row", SERVER_WRITE_MS) { tab.isNotAllowedCardShown(name) }
        assertEquals("the state of the station's outbox row", OutboxProcessor.REFUSED, radioOutboxRows().single().state)
        assertTrue("the card does not offer Keep on this device", tab.isKeepOffered(name))

        val window = RequestLog.mark()
        tab.keepOnDeviceFromCard(name)
        assertTrue("the app did not confirm that the station was kept on the device", Feedback.isShown(R.string.radio_kept_on_device, Ui.ACTION_TIMEOUT_MS))
        Ui.until("the station's row to be a station of the device without a pending status or card", RECONCILE_MS) {
            tab.hasLocalBadge(name) && !tab.isPending(name) && !tab.isNotAllowedCardShown(name)
        }
        Ui.until("the outbox to hold no radio write after Keep", RECONCILE_MS) { radioOutboxRows().isEmpty() }
        val local = localStationsNamed(name)
        assertEquals("the stations of the device with this name", 1, local.size)
        assertEquals("the kept station's stream", RADIO_STREAM, local.single().streamUrl)
        assertTrue("the server lists the station that was kept on the device", api.stations().none { it.name == name })

        // A further delivery sends nothing: the change is gone.
        LibraryGraph.requestOutboxWork()
        Ui.device.waitForIdle(2_000)
        assertTrue("the outbox held a radio write again after another delivery request", remainsFor(RETRY_WATCH_MS) { radioOutboxRows().isEmpty() })
        assertEquals("createInternetRadioStation requests after Keep", 0, window.count("createInternetRadioStation"))
        assertTrue("the server lists the station that was kept on the device", api.stations().none { it.name == name })

        // The station of the device is taken off by the case's cleanup (the database), as the server fixtures are.
        step("radio add refused, kept on the device")
    }

    private fun localStationsNamed(name: String) =
        AppDatabase.getInstance().internetRadioStationDao().getLocal().filter { it.name == name }

    private fun deleteLocalStationsNamed(name: String) {
        val dao = AppDatabase.getInstance().internetRadioStationDao()
        for (station in dao.getLocal().filter { it.name == name }) dao.deleteById(station.id)
    }

    /** No message of the editor said that the station was added or updated: with the durable outbox the editor only says that it is saved on the device. */
    private fun assertSuccessNotShown() {
        assertFalse("the app said the station was added", Feedback.isShown(R.string.radio_editor_dialog_added, Ui.GLANCE_TIMEOUT_MS))
        assertFalse("the app said the station was updated", Feedback.isShown(R.string.radio_editor_dialog_updated, Ui.GLANCE_TIMEOUT_MS))
    }

    /**
     * FEAT-RAD-04 (TC-RAD-04-E): long-press a station: the editor opens with its fields; a new name saved changes the
     * station in the tab at once (pending) and then on the server (same id; waited for, [SERVER_WRITE_MS]), the home page
     * is kept, and the app reconciles: the row shows no pending status or card and the outbox holds no `radio-write`
     * row. Needs an account that may write radio stations (the case puts its station on the server first): another role
     * is `not applicable`.
     */
    @Test
    fun aStationIsEditedFromTheList() {
        e2e.config.assumeOperationSupported("updateInternetRadioStation")
        requireRadioFixtureRole()
        provisioning.signIn(e2e.config)
        val name = runId()
        serverStation(name, "")
        val before = api.stations().first { it.name == name }
        launchApp()
        val tab = RadioTabRobot().open()
        tab.waitForStation(name).longPressStation(name)
        val editor = RadioEditorRobot().waitForShown()
        assertTrue("the editor of a station has no Delete button", editor.hasDelete())
        assertEquals("the editor's name", name, editor.name())
        assertEquals("the editor's stream", RADIO_STREAM, editor.stream())
        val renamed = "$name-b"
        editor.setName(renamed)
        editor.save()
        editor.waitForClosed(SAVE_TIMEOUT_MS)
        tab.waitForStation(renamed)
        tab.waitForStationGone(name)
        val after = awaitServerStation("the server to hold the new name") { it.id == before.id && it.name == renamed }
        assertEquals("the server kept the home page", RADIO_HOME, after.homePageUrl)
        awaitReconciled(tab, renamed)
        step("radio edit")
    }

    /**
     * FEAT-RAD-05 (TC-RAD-05-E): the editor's Delete removes the station from the server and from the tab, and the app's
     * outbox holds no `radio-write` row afterwards. A second station of the case keeps the list from being empty (the
     * last station of a server is F-24's case, below). Needs an account that may write radio stations (the case puts
     * its stations on the server first): another role is `not applicable`.
     */
    @Test
    fun aStationIsDeletedFromTheEditor() {
        e2e.config.assumeOperationSupported("deleteInternetRadioStation")
        requireRadioFixtureRole()
        provisioning.signIn(e2e.config)
        val run = runId()
        val doomed = serverStation(run, "-delete")
        val kept = serverStation(run, "-keep")
        launchApp()
        val tab = RadioTabRobot().open()
        tab.waitForStation(doomed).waitForStation(kept)
        tab.longPressStation(doomed)
        RadioEditorRobot().waitForShown().delete()
        Ui.until("the server to drop the station", Ui.ACTION_TIMEOUT_MS) { api.stations().none { it.name == doomed } }
        Ui.until("the outbox to hold no radio write", RECONCILE_MS) { radioOutboxRows().isEmpty() }
        // The tab re-reads the list 1 s after the dialog closes; a server that applies the delete a moment later (Ampache)
        // is read too early and the tab keeps the station until the next refresh (inventory, FEAT-RAD-05). Whether the
        // tab dropped it by itself is measured; what is asserted is that a pull to refresh drops it.
        val atOnce = runCatching { tab.waitForStationGone(doomed, GONE_TIMEOUT_MS) }.isSuccess
        reportE2e("e016", "$server radio tab dropped the deleted station by itself: $atOnce")
        if (!atOnce) {
            tab.refresh()
            tab.waitForStationGone(doomed)
        }
        tab.waitForStation(kept)
        step("radio delete")
    }

    /**
     * FEAT-RAD-05, the last station (TC-RAD-05-E, F-24): when the server has no other station, deleting the last one
     * must empty the tab. Runs on every server that has the operation (F-24 is fixed by SYNC-002: an ok answer without a
     * list is the server's empty list, which empties its cached stations; Navidrome, Gonic and Ampache send that answer);
     * the case needs a server with no station of another run. Needs an account that may write radio stations (the case
     * puts its station on the server first): another role is `not applicable`. The outbox holds no `radio-write` row
     * once the server has dropped the station.
     *
     * Not run here: "two servers' stations are not mixed after switching server". This class signs in to one server
     * ([Provisioner]); a second server is the same live server through its proxy port, which lists the same stations, so a
     * mix could not be told from the real list. The cache keys are covered by `RadioServerCacheTest` (unit).
     */
    @Test
    fun deletingTheLastStationEmptiesTheTab() {
        e2e.config.assumeOperationSupported("deleteInternetRadioStation")
        requireRadioFixtureRole()
        deleteTheLastStation()
    }

    private fun deleteTheLastStation() {
        try {
            deleteTheLastStationCase()
        } catch (e: AssertionError) {
            // A failure of an open-finding case is swallowed by the rule: say here why it failed (a message names no value).
            reportE2e("e016", "$server last-station case failed: ${E2eSecrets.scrub(e.message.orEmpty()).take(200)}")
            throw e
        }
    }

    private fun deleteTheLastStationCase() {
        provisioning.signIn(e2e.config)
        val others = api.stations()
        if (others.isNotEmpty()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${e2e.config.server.displayName} has ${others.size} radio station(s) of another run: the case needs a server with none")
        }
        val name = runId()
        serverStation(name, "")
        launchApp()
        val tab = RadioTabRobot().open()
        tab.waitForStation(name)
        tab.longPressStation(name)
        RadioEditorRobot().waitForShown().delete()
        // The server holds none now; the tab must not show the station any more.
        Ui.until("the server to hold no station", Ui.ACTION_TIMEOUT_MS) { api.stations().none { it.name == name } }
        Ui.until("the outbox to hold no radio write", RECONCILE_MS) { radioOutboxRows().isEmpty() }
        // The shape of the answer (never its content): no node, a node without a list, or an empty list.
        val wire = api.call(api.client.internetRadioClient.getInternetRadioStations())
        val node = wire.body?.internetRadioStations
        val listed = node?.internetRadioStations
        reportE2e(
            "e016",
            "$server getInternetRadioStations after the last delete: HTTP ${wire.http}, status ${wire.body?.status}, " +
                (if (node == null) "no internetRadioStations node" else if (listed == null) "a node without a list" else "a list of ${listed.size}"),
        )
        // A server that applies the delete a moment after the tab's own re-read (see aStationIsDeletedFromTheEditor) gets
        // one pull to refresh; a station that stays after that is the app showing a station the server no longer lists.
        // The servers F-24 lists get no such help: the finding is the tab keeping the station by itself.
        var gone = runCatching { tab.waitForStationGone(name, GONE_TIMEOUT_MS) }.isSuccess
        if (!gone && !affectedBy("F-24")) {
            tab.refresh()
            gone = runCatching { tab.waitForStationGone(name, GONE_TIMEOUT_MS) }.isSuccess
        }
        if (!gone) {
            reportE2e("e016", "$server radio tab after deleting the last station: never gone")
            Ui.fail("the deleted station never left the radio tab")
        }
        // Every call of the repository starts on an empty list and, when the server answers ok without a list (F-24), posts
        // the cache a moment later: an empty instant is not an absence. The absence must hold for a while, and again on a
        // tab that is opened afresh.
        if (stationReturns(tab, name, STABLE_WATCH_MS)) {
            reportE2e("e016", "$server radio tab after deleting the last station: gone, then back")
            Ui.fail("the deleted station came back from the cache")
        }
        BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
        HomeTabs.goHome()
        val reopened = RadioTabRobot().open()
        if (stationReturns(reopened, name, STABLE_WATCH_MS)) {
            reportE2e("e016", "$server radio tab after deleting the last station: gone, then back (after the tab was opened again)")
            Ui.fail("the deleted station came back from the cache")
        }
        reportE2e("e016", "$server radio tab after deleting the last station: gone at once and stayed gone")
    }

    /** True when the station is on the Radio tab at any moment of the next [watchMs]. */
    private fun stationReturns(tab: RadioTabRobot, name: String, watchMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + watchMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (tab.isStationShown(name)) return true
            Thread.sleep(250)
        }
        return tab.isStationShown(name)
    }

    /**
     * FEAT-RAD-07 (TC-RAD-07-E): "Search directory" in the editor asks radio-browser.info, the results fill the fields
     * of the station. The directory is outside the test environment: when it gives no result in 30 s (no network, a
     * mirror down) the case is skipped as `needs configuration`. Nothing is saved.
     */
    @Test
    fun theDirectorySearchFillsTheEditor() {
        provisioning.signIn(e2e.config)
        launchApp()
        val tab = RadioTabRobot().open()
        val editor = tab.openAddDialog()
        val search = editor.openDirectorySearch().search(DIRECTORY_QUERY)
        val results = try {
            search.awaitResults()
        } catch (e: AssertionError) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "radio-browser.info gave no answer in 30 s (the directory is not part of the test environment)")
        }
        if (results == 0) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "radio-browser.info found no station for the search (the directory is not part of the test environment)")
        }
        search.pickFirstResult()
        Ui.until("the editor to be filled from the result", Ui.ACTION_TIMEOUT_MS) { editor.name().isNotBlank() && editor.stream().isNotBlank() }
        editor.cancel()
        step("radio directory ($results results)")
    }

    /**
     * FEAT-RAD-08 (TC-RAD-08-E): a station's row has its cover view, a cover when the server supplies one and the
     * placeholder when it does not. The row renders either way and the tab stays up; what the server sends is
     * measured (`coverArt` sent or not). Needs an account that may write radio stations (the case puts its station on the
     * server first): another role is `not applicable`.
     */
    @Test
    fun aStationsRowShowsItsCoverOrThePlaceholder() {
        e2e.config.assumeOperationSupported("getInternetRadioStations")
        requireRadioFixtureRole()
        provisioning.signIn(e2e.config)
        val name = runId()
        serverStation(name, "")
        val sent = !api.stations().first { it.name == name }.coverArt.isNullOrBlank()
        launchApp()
        val tab = RadioTabRobot().open().waitForStation(name)
        assertTrue("the station's row has no cover view", tab.showsCover(name))
        reportE2e("e016", "$server radio cover: coverArt ${if (sent) "sent" else "not sent"} by the server")
        step("radio cover")
    }

    /**
     * FEAT-RAD-09 (TC-RAD-09-E): the live "now playing" text from the stream. Not automatable on the test stream: the
     * aux source drops every tag (`-map_metadata -1` in `icecast-source.sh`) and Icecast 2.5.0 answers the app's
     * fallback HEAD request with 405, so no title ever reaches the app. A stream with ICY or Vorbis titles is needed.
     */
    @Test
    fun theNowPlayingTextComesFromTheStream() {
        E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the aux radio stream carries no title or artist tag (icecast-source.sh maps no metadata) and Icecast answers the HEAD fallback with 405: a stream with ICY or Vorbis titles is needed")
    }

    /**
     * EXT-003 for radio (TC-RAD-01-E): a server whose radio list answers with an error (LMS: error 0 "Not implemented")
     * is asked again on every visit of Home's Radio tab: nothing negative is remembered for radio. Every visit sends the
     * list request (counted in the app's own request lines; a first visit may send two, because the screen starts two
     * loads), the tab still shows the stations saved on the device with the calm notice ("not available right now"), never
     * "Couldn't update" (AC-029.3), and the server profile holds no `unsupportedOperations` entry and no
     * `supportedOperations` entry for `getInternetRadioStations`.
     */
    @Test
    fun aServerWithoutTheRadioListIsAskedOnEveryVisitAndNothingIsRemembered() {
        if (e2e.config.server.supportsOperation("getInternetRadioStations")) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} has radio: the list is asked every time")
        }
        provisioning.signIn(e2e.config)
        val name = runId()
        cleanups += { deleteLocalStationsNamed(name) }
        launchApp()
        val tab = RadioTabRobot().open()
        localStation(tab, name)
        var previous = 0
        repeat(OPENS) { visit ->
            // Every visit starts away from Home: the Radio tab is still open after adding the station, and reopening a tab
            // that is already in front loads nothing, so visit 1 would send no request.
            BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
            val window = RequestLog.mark()
            HomeTabs.goHome()
            tab.open()
            tab.waitForStation(name)
            Ui.until("the calm notice over the saved stations", Ui.SCREEN_TIMEOUT_MS) { tab.isCalmNoticeShown() }
            assertFalse("the tab says Couldn't update on visit ${visit + 1}", tab.isUpdateFailedShown())
            val asked = settledCount(window, "getInternetRadioStations")
            assertTrue("getInternetRadioStations was not asked on visit ${visit + 1}", asked >= 1)
            assertTrue("getInternetRadioStations was asked $asked times on visit ${visit + 1}", asked <= 2)
            if (asked == 2) reportE2e("e016", "$server getInternetRadioStations: visit ${visit + 1} sent two requests")
            previous += asked
        }
        assertTrue("getInternetRadioStations was asked $previous times over $OPENS visits", previous >= OPENS)
        val profile = com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get(provisioning.server!!.serverId)
        assertFalse("the profile remembers getInternetRadioStations as unsupported", profile.unsupportedOperations.containsKey("getInternetRadioStations"))
        assertFalse("the profile remembers getInternetRadioStations as supported", profile.supportedOperations.containsKey("getInternetRadioStations"))
        step("radio asked on every visit")
    }

    /** The requests of [operation] in the window once the app has gone quiet (the answers of the first visit are in). */
    private fun settledCount(window: RequestLog.Window, operation: String): Int {
        Ui.device.waitForIdle(2_000)
        Thread.sleep(1_000)
        return window.count(operation)
    }

    /**
     * EXT-003 and EXT-004: the first visit asks the server (once; a server that answers slowly can get a second request
     * out before the first answer is recorded, because the screen starts two loads at once, which is measured and
     * allowed up to two), and no later visit asks again.
     */
    private fun assertNoRepeat(operation: String, first: Int, total: Int, visits: String) {
        assertTrue("$operation was not asked on the first visit", first >= 1)
        assertTrue("$operation was asked $first times on the first visit", first <= 2)
        if (first == 2) reportE2e("e016", "$server $operation: the first visit sent two requests before the answer was recorded")
        assertEquals("$operation requests after the first visit, over $visits", first, total)
    }

    /**
     * Drops what the app learnt about the server's missing operations, so the case sees the first request. The server
     * profile itself is kept: a record is only honoured under the server version the profile holds, and a profile
     * wiped here would get its version after the first answer and void the record (the case would then see two requests).
     */
    private fun forgetUnsupported(vararg operations: String) {
        learnServerVersion()
        val capabilities = com.gesaracino.cithara.subsonic.profile.Capabilities()
        for (operation in operations) capabilities.forget(operation)
    }

    /**
     * Starts the app once and waits (up to 20 s) until the server profile holds the server's version, then closes it.
     * The profile of a signed-in server gets its version from the first start; a "not supported" record learnt before
     * that is dropped at the next start (it is only valid under the version it was learnt under). A server that does
     * not report a version keeps none, and the wait ends.
     */
    private fun learnServerVersion() {
        val id = provisioning.server!!.serverId
        launchApp()
        val store = com.gesaracino.cithara.subsonic.profile.ServerProfileStore()
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline && runCatching { store.get(id).serverVersion }.getOrNull() == null) Thread.sleep(500)
        scenario?.close()
        scenario = null
    }

    // ---- radio roles, waits and the outbox

    private val mayWriteRadio: Boolean get() = e2e.config.server.mayWriteRadio(e2e.config.role)

    private val mayWritePodcasts: Boolean get() = e2e.config.server.mayWritePodcasts(e2e.config.role)

    /**
     * Skips the calling case as `not applicable` when the run's role may not write radio stations on this server: the case
     * is a success scenario of a radio write. The permission scenario is [aStationAddedByAnAccountWithoutRadioRightsIsRefused].
     */
    private fun requireRadioWriter(what: String) {
        if (!mayWriteRadio) {
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                "role ${e2e.config.role} may not write radio stations on ${e2e.config.server.displayName}: $what is a success scenario " +
                    "(aStationAddedByAnAccountWithoutRadioRightsIsRefused covers this role; run with --role ADMIN for this case)",
            )
        }
    }

    /**
     * Skips the calling case as `not applicable`, before any fixture is tried, when it needs a station that the case puts on the
     * server and the run's role may not write radio stations there. A server without the radio operations is not skipped here
     * (the case's own `assumeOperationSupported` says `unsupported`); a real setup problem still ends as `needs configuration`
     * in the fixture ([ServerApi.requireOk]).
     */
    private fun requireRadioFixtureRole() {
        if (e2e.config.server.supportsOperation("createInternetRadioStation") && !mayWriteRadio) {
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                "role ${e2e.config.role} may not write radio stations on ${e2e.config.server.displayName}: the case puts a station on the server first, " +
                    "which only an account that may write can do (run with --role ADMIN)",
            )
        }
    }

    /** Waits (bounded by [SERVER_WRITE_MS]) until the server lists a station for which [match] holds, and returns it. */
    private fun awaitServerStation(what: String, match: (InternetRadioStation) -> Boolean): InternetRadioStation {
        var found: InternetRadioStation? = null
        Ui.until(what, SERVER_WRITE_MS) {
            found = api.stations().firstOrNull(match)
            found != null
        }
        return found!!
    }

    /**
     * The app has reconciled a radio write: the row of the tab shows the server's station (no pending status, no refused or
     * conflict card) and the outbox holds no `radio-write` row. Both waits are bounded by [RECONCILE_MS].
     */
    private fun awaitReconciled(tab: RadioTabRobot, name: String) {
        Ui.until("the station's row to show no pending status or card", RECONCILE_MS) {
            !tab.isPending(name) && !tab.isRefusedCardShown(name) && !tab.isConflictCardShown(name)
        }
        Ui.until("the outbox to hold no radio write", RECONCILE_MS) { radioOutboxRows().isEmpty() }
    }

    /** The app's `radio-write` outbox rows of the active server, read off the main thread (the test thread). */
    private fun radioOutboxRows(): List<OutboxEntry> {
        val serverId = ActiveServer.current() ?: throw AssertionError("no server is active in the app")
        return AppDatabase.getInstance().outboxDao().forKindSync(serverId, RadioOutbox.KIND)
    }

    /**
     * Observes for [windowMs] that [holds] stays true: false when it was false at some moment of the window. A bounded
     * observation of something that must not happen, not a synchronization.
     */
    private fun remainsFor(windowMs: Long, holds: () -> Boolean): Boolean {
        val broke = Ui.device.wait(
            object : Condition<UiDevice, Boolean?> {
                override fun apply(device: UiDevice): Boolean? = runCatching(holds).getOrDefault(false).takeIf { !it }?.let { true }
            },
            windowMs,
        )
        return broke != true
    }

    // ---- radio fixtures

    /** Adds a station to the server through the app's client; it is deleted when the case ends. Returns its name. */
    private fun serverStation(run: String, suffix: String): String {
        val name = run + suffix
        cleanups += { deleteStationsNamed(run) }
        api.requireOk(api.create(api.client.internetRadioClient.createInternetRadioStation(RADIO_STREAM, name, RADIO_HOME)), "the radio fixture")
        return name
    }

    private fun deleteStationsNamed(prefix: String) {
        for (station in api.stations().filter { it.name.orEmpty().startsWith(prefix) }) {
            api.call(api.client.internetRadioClient.deleteInternetRadioStation(station.id!!))
        }
    }

    /** Adds a phone-only station through the editor's "Local" source (for a server that has no radio). */
    private fun localStation(tab: RadioTabRobot, name: String) {
        val editor = tab.openAddDialog()
        Ui.tap("the Local source", Ui.id("radio_source_local"))
        editor.fill(name, RADIO_STREAM, null)
        editor.save()
        editor.waitForClosed(SAVE_TIMEOUT_MS)
        tab.waitForStation(name)
    }

    /** Skips the case (needs configuration) when the aux service on [port] does not answer from the device. */
    private fun requireAux(port: Int, path: String) {
        try {
            val connection = java.net.URL("http://${E2E_HOST}:$port$path").openConnection() as java.net.HttpURLConnection
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.requestMethod = "GET"
            val code = connection.responseCode
            connection.disconnect()
            if (code !in 200..399) throw java.io.IOException("HTTP $code")
        } catch (e: java.io.IOException) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the aux service on port $port does not answer from the emulator: tools/api-compat/up.sh aux")
        }
    }

    /**
     * Servers the findings list as affected. F-19 (Ampache fails a station without a home page) and F-24 (a server's empty
     * list left its deleted station in the tab) are fixed by SYNC-002, so no server is listed: their cases run everywhere
     * they apply, and a failure is a regression.
     */
    private fun affectedBy(finding: String): Boolean = server in when (finding) {
        "F-19" -> emptySet<String>()
        "F-24" -> emptySet<String>()
        else -> emptySet<String>()
    }

    // ==== Podcasts (POD-01 to 09, LYR-06) =====================================================================

    /**
     * FEAT-POD-01 (TC-POD-01-E): Home's Podcast tab lists the server's channels. A channel of the local feed is added
     * through the app's client and the tab shows it. Ampache cannot take the local feed (FU-61), so there the case
     * only checks that the tab reaches its list or its empty state.
     */
    @Test
    fun podcastTabListsTheChannels() {
        e2e.config.assumeOperationSupported("getPodcasts")
        if (server == "ampache") {
            provisioning.signIn(e2e.config)
            launchApp()
            val tab = PodcastTabRobot().open()
            Ui.device.waitForIdle(2_000)
            // With no channel on the server Ampache answers an empty `podcasts` node without a `channel` list, which the
            // repository hands on as null: the tab then shows neither a list nor "No podcasts yet" (the same cause as
            // F-24, in the podcast tab; no finding of its own yet). Measured, not asserted: the tab is up and its
            // Add channel button is there.
            val state = when {
                tab.isEmptyShown() -> "the empty state"
                tab.channelRows(FEED_TITLE).isNotEmpty() -> "channels"
                else -> "nothing"
            }
            reportE2e("e016", "$server podcast tab with no usable feed shows: $state")
            step("podcast tab (no feed possible)")
            return
        }
        val channel = podcastChannel()
        launchApp()
        val tab = PodcastTabRobot().open()
        tab.waitForChannel(FEED_TITLE)
        assertTrue("the tab shows no channel of the feed", tab.channelRows(FEED_TITLE).isNotEmpty())
        assertNotNull(channel.id)
        step("podcast tab")
    }

    /**
     * FEAT-POD-02 (TC-POD-02-E): the newest episodes: the tab lists the downloaded ("completed") episodes, newest
     * first. The first episode of the case's channel is completed (the server downloads it, or is asked to) and the tab
     * shows it.
     */
    @Test
    fun podcastTabListsTheNewestEpisodes() {
        e2e.config.assumeOperationSupported("getNewestPodcasts")
        val channel = podcastChannel()
        awaitCompleted(channel, FEED_EPISODES[0])
        launchApp()
        val tab = PodcastTabRobot().open()
        tab.waitForNewestEpisode(FEED_EPISODES[0])
        step("podcast newest")
    }

    /** FEAT-POD-03 (TC-POD-03-E): "See all" opens the channel catalogue, which lists the channel. */
    @Test
    fun seeAllListsEveryChannel() {
        val channel = podcastChannel()
        launchApp()
        val catalogue = PodcastTabRobot().open().waitForChannel(FEED_TITLE).openCatalogue()
        catalogue.waitForChannel(FEED_TITLE)
        assertNotNull(channel.id)
        step("podcast catalogue")
    }

    /**
     * FEAT-POD-04 (TC-POD-04-E): a channel's page lists its episodes with the filter: it starts on "Downloaded" (only
     * completed episodes) and "All" shows every episode of the feed; going back to "Downloaded" hides the others.
     */
    @Test
    fun aChannelPageListsItsEpisodesWithTheFilter() {
        val channel = podcastChannel()
        launchApp()
        val tab = PodcastTabRobot().open()
        val page = openChannelPage(tab, channel) { true }
        // What the page lists on "Downloaded" is read off the page (another channel of the same feed may be the one that
        // opened); when the case's channel is alone with its title it must also be what the server says is completed.
        Ui.device.waitForIdle(3_000)
        val downloaded = FEED_EPISODES.filter { page.isEpisodeShown(it) }
        if (soleChannel(channel)) {
            val completed = api.episodes(channel.id!!).filter { it.status == "completed" }.mapNotNull { it.title }.filter { it in FEED_EPISODES }
            assertEquals("the episodes of the Downloaded filter", completed.toSet(), downloaded.toSet())
        }
        page.chooseFilter(all = true)
        for (title in FEED_EPISODES) page.waitForEpisode(title)
        page.chooseFilter(all = false)
        for (title in FEED_EPISODES.filter { it !in downloaded }) {
            Ui.until("\"$title\" to leave the Downloaded filter", Ui.ACTION_TIMEOUT_MS) { !page.isEpisodeShown(title) }
        }
        for (title in downloaded) page.waitForEpisode(title)
        step("podcast channel page (${downloaded.size} downloaded)")
    }

    /**
     * FEAT-POD-05 (TC-POD-05-E): "Add channel": the feed address typed in the dialog and saved; the server fetches the
     * feed and lists the channel, and the tab shows it after a refresh. The feed carries a `?run=` query of its own so
     * the channel can be told from others of the same feed. Ampache cannot take the local feed (FU-61).
     *
     * Role-aware ([mayWritePodcasts]): where the run's role may not manage podcasts (a USER on LMS and Gonic, where the
     * writes are administrator-only: error 50) the case verifies the refusal instead, and the success scenario is the
     * `--role ADMIN` run: the app shows the change at once as saved, the server refuses, the outbox row ends `refused`
     * after exactly one request (never sent again), the person is told the change was not saved, and the server and the
     * tab never list the channel. An authentication failure is another case (the row would end `auth`, with another message).
     */
    @Test
    fun aChannelIsAddedFromTheFeedAddress() {
        requireChannelCreation()
        provisioning.signIn(e2e.config)
        val feed = "$FEED_URL?run=${runId()}"
        val before = api.channels().mapNotNull { it.id }.toSet()
        cleanups += { deleteChannelsOf(feed, before) }
        launchApp()
        val tab = PodcastTabRobot().open()
        val dialog = tab.openAddDialog()
        val window = RequestLog.mark()
        dialog.fill(feed)
        dialog.save()
        dialog.waitForClosed()
        if (!mayWritePodcasts) {
            assertChannelAddRefused(tab, before, window)
            return
        }
        val added = pollFor("the server to list the new channel", CHANNEL_TIMEOUT_S) { findChannel(feed, before) }
        assertNotNull("the server lists no channel for the feed", added.id)
        refreshUntil("the tab to list the channel", { tab.refresh() }) { tab.channelRows(FEED_TITLE).isNotEmpty() }
        step("podcast add")
    }

    /**
     * FEAT-POD-06 (TC-POD-06-E): long-press a channel, Delete: the server drops the channel and the tab no longer lists
     * it after a refresh (the app does not refresh by itself after the delete). The sheet cannot tell channels of the same
     * feed apart, so the case needs the server to hold no other channel with the feed's title.
     */
    @Test
    fun aChannelIsDeletedFromItsSheet() {
        e2e.config.assumeOperationSupported("deletePodcastChannel")
        val channel = podcastChannel()
        requireSoleChannel(channel)
        launchApp()
        val tab = PodcastTabRobot().open().waitForChannel(FEED_TITLE)
        tab.longPressChannel(FEED_TITLE).delete()
        Ui.until("the server to drop the channel", Ui.SCREEN_TIMEOUT_MS) { api.channels().none { it.id == channel.id } }
        refreshUntil("the tab to stop listing the channel", { tab.refresh() }) { tab.channelRows(FEED_TITLE).isEmpty() }
        step("podcast delete channel")
    }

    /**
     * FEAT-POD-07 (TC-POD-07-E): an episode's sheet, Delete: the server no longer serves the episode as completed.
     * Nextcloud Music has no `deletePodcastEpisode`. Needs the channel of the case to be alone with its title.
     */
    @Test
    fun anEpisodeIsDeletedFromItsSheet() {
        e2e.config.assumeOperationSupported("deletePodcastEpisode")
        val channel = podcastChannel()
        requireSoleChannel(channel)
        awaitCompleted(channel, FEED_EPISODES[0])
        launchApp()
        val page = PodcastTabRobot().open().openChannel(FEED_TITLE)
        page.waitForEpisode(FEED_EPISODES[0])
        page.longPressEpisode(FEED_EPISODES[0]).delete()
        val gone = pollFor("the episode to stop being completed", EPISODE_TIMEOUT_S) {
            api.episodes(channel.id!!).firstOrNull { it.title == FEED_EPISODES[0] }?.status != "completed"
        }
        assertTrue(gone)
        step("podcast delete episode")
    }

    /**
     * FEAT-POD-08 (TC-POD-08-E): on the "All" filter an episode that is not downloaded offers the request button;
     * a tap shows the message that the request was sent, and the server then completes the episode. Skipped when every
     * episode is already completed, and on Nextcloud Music (no `downloadPodcastEpisode`).
     */
    @Test
    fun anEpisodeDownloadIsRequestedFromItsRow() {
        e2e.config.assumeOperationSupported("downloadPodcastEpisode")
        val channel = podcastChannel()
        val open = api.episodes(channel.id!!).filter { it.status != "completed" && it.title in FEED_EPISODES }
        if (open.isEmpty() && soleChannel(channel)) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} had already downloaded every episode of the feed: no episode offers the request button")
        }
        launchApp()
        var title: String? = null
        val page = openChannelPage(PodcastTabRobot().open(), channel) { candidate ->
            candidate.chooseFilter(all = true)
            Ui.device.waitForIdle(2_000)
            title = FEED_EPISODES.firstOrNull { candidate.isEpisodeShown(it) && candidate.hasDownloadRequest(it) }
            title != null
        }
        val window = RequestLog.mark()
        // A list that loads again goes back to the Downloaded filter: choose All again whenever the episode went.
        var message = false
        for (attempt in 1..4) {
            try {
                if (!page.isEpisodeShown(title!!)) page.chooseFilter(all = true)
                page.requestDownload(title!!)
            } catch (e: AssertionError) {
                Ui.device.waitForIdle(1_000)
                continue
            }
            // A tap on a list that is being replaced is lost: look for the message, and tap again if neither it nor a request came.
            message = Feedback.isShown(R.string.podcast_episode_download_request_snackbar, SNACKBAR_WAIT_MS)
            if (message || window.count("downloadPodcastEpisode") > 0) break
        }
        if (!message && window.count("downloadPodcastEpisode") == 0 && runCatching { page.hasDownloadRequest(title!!) }.getOrNull() != true) {
            // The server fetched the episode by itself while the case was looking (it downloads new channels in the
            // background): the row lost its request button before the tap, so there is nothing to request.
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} downloaded the episode by itself before the request could be made: the row no longer offers the request button")
        }
        assertTrue(
            "the message that the request was sent did not show (requests sent: ${window.count("downloadPodcastEpisode")}, " +
                "episode on screen: ${page.isEpisodeShown(title!!)}, its request button: ${runCatching { page.hasDownloadRequest(title!!) }.getOrNull()})",
            message,
        )
        Ui.device.waitForIdle(2_000)
        assertEquals("downloadPodcastEpisode requests", 1, window.count("downloadPodcastEpisode"))
        if (soleChannel(channel)) {
            val done = pollFor("the server to complete the episode", EPISODE_TIMEOUT_S) {
                api.episodes(channel.id!!).firstOrNull { it.title == title }?.status == "completed"
            }
            assertTrue(done)
        }
        step("podcast download request")
    }

    /**
     * FEAT-POD-09 (TC-POD-09-E): a tap on a completed episode plays it: the mini player shows its title, the position
     * advances (the probe), and a seek lands. Nextcloud Music's episode stream is a redirect to the feed's own file.
     */
    @Test
    fun aCompletedEpisodePlays() {
        val channel = podcastChannel()
        awaitCompleted(channel, FEED_EPISODES[0])
        requireEpisodeStreamReachable(api.episodes(channel.id!!).first { it.title == FEED_EPISODES[0] })
        launchApp()
        val page = openChannelPage(PodcastTabRobot().open(), channel) { it.waitForEpisodeShown(FEED_EPISODES[0]) }
        page.tapEpisode(FEED_EPISODES[0])
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(FEED_EPISODES[0]).waitForPlaying()
        val playback = probe().also { it.connect() }
        playback.waitForPlaying()
        playback.assertAdvancing()
        playback.seek(60_000)
        assertTrue("the player does not show playing", player.isPlaying())
        step("podcast plays")
    }

    /**
     * FEAT-POD (download for offline, TC-POD-09-E): an episode downloaded to the phone plays with no network. The case
     * downloads the first completed episode from its menu (waits for the `download` row and Media3's bytes), turns airplane
     * mode on (an emulator only: [Airplane.requireEmulator]) and waits until the app is offline, then plays the episode from
     * the channel page (served from the HTTP cache): the mini player shows its title and the position advances. When the
     * server completed a second episode, its row is dimmed as "Not available offline" with Play disabled. Then the Downloads
     * tab, grouped by album, lists the episode under the channel's title and a tap plays it again. The network is put back
     * in [tearDown] (through [cleanups]), also when the case fails, and the phone download is removed there too.
     *
     * Covers the app's own storage only: the download folder (SAF) cannot be chosen by automation.
     */
    @Test
    fun aDownloadedEpisodePlaysOffline() {
        if (!e2e.config.server.downloadsPodcastEpisodeFiles) {
            E2eRule.skip(
                E2eSkipCategory.UNSUPPORTED,
                "${e2e.config.server.displayName} does not serve a podcast episode through download (error 10, HTTP 400): the file cannot be saved on the phone; the episode plays by stream",
            )
        }
        val channel = podcastChannel()
        awaitCompleted(channel, FEED_EPISODES[0])
        val episode = api.episodes(channel.id!!).first { it.title == FEED_EPISODES[0] }
        requireEpisodeStreamReachable(episode)
        val streamId = episode.streamId ?: episode.id!!
        Airplane.requireEmulator()
        // Put back last-in-first-out: the network first (the removal needs none, but a failed case must not leave airplane mode on).
        cleanups += {
            val child = com.gesaracino.cithara.util.MappingUtil.episodeToChild(episode)
            if (child != null) {
                com.gesaracino.cithara.util.DownloadUtil.removeDownloads(
                    InstrumentationRegistry.getInstrumentation().targetContext, listOf(child),
                )
            }
        }
        cleanups += {
            if (Airplane.isOn()) Airplane.disable()
            Airplane.awaitValidated(Airplane.NETWORK_BACK_MS)
        }
        launchApp()
        var page = openChannelPage(PodcastTabRobot().open(), channel) { it.waitForEpisodeShown(FEED_EPISODES[0]) }
        page.openMenu(FEED_EPISODES[0]).download()
        DownloadStore.awaitComplete(listOf(streamId), timeoutMs = EPISODE_DOWNLOAD_MS, what = "the episode")
        assertEquals("the episode's row is not complete", 1, DownloadStore.row(streamId)?.downloadState)

        // A second completed episode, when the server has one: it is not on the phone.
        val second = try {
            pollFor("a second episode to be completed", SECOND_EPISODE_S) {
                api.episodes(channel.id!!).firstOrNull { it.title == FEED_EPISODES[1] }?.status == "completed"
            }
            true
        } catch (e: AssertionError) {
            false
        }
        // The channel page must list both before the network goes (it is served from the HTTP cache offline).
        Ui.device.waitForIdle(1_000)

        Airplane.enable()
        Ui.until("the device to lose its network", Ui.SCREEN_TIMEOUT_MS) { Airplane.isDisconnected() }
        Ui.until("the app to go offline", Ui.SCREEN_TIMEOUT_MS) { NetworkGraph.offlineMode.current() }

        // Open the page again: offline it comes from the cache.
        page.back()
        page = openChannelPage(PodcastTabRobot().open(), channel) { it.waitForEpisodeShown(FEED_EPISODES[0]) }
        page.waitForEpisode(FEED_EPISODES[0])
        Ui.until("the downloaded episode to stay playable", Ui.SCREEN_TIMEOUT_MS) { page.isPlayEnabled(FEED_EPISODES[0]) }
        assertFalse("the downloaded episode is dimmed offline", page.isUnavailableOffline(FEED_EPISODES[0]))
        page.tapEpisode(FEED_EPISODES[0])
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(FEED_EPISODES[0]).waitForPlaying()
        val playback = probe().also { it.connect() }
        playback.waitForPlaying()
        playback.assertAdvancing()
        assertTrue("the player does not show playing offline", player.isPlaying())

        if (second && page.waitForEpisodeShown(FEED_EPISODES[1])) {
            Ui.until("the episode that is not on the phone to be dimmed", Ui.SCREEN_TIMEOUT_MS) { page.isUnavailableOffline(FEED_EPISODES[1]) }
            assertFalse("the Play button of an episode that is not on the phone is enabled offline", page.isPlayEnabled(FEED_EPISODES[1]))
        }

        // Stop playback, then play it again from the Downloads tab, grouped by album (an episode is grouped under its channel).
        player.pause().waitForPaused()
        val downloads = DownloadsRobot().open()
        Ui.tap("the group-by button", Ui.id("downloaded_group_by_image_view"))
        Ui.tap("Group by album", By.text(Ui.string(R.string.menu_group_by_album)).pkg(Ui.packageName))
        Ui.until("the channel as a group of the Downloads tab", Ui.SCREEN_TIMEOUT_MS) { channel.title in downloads.visibleTitles() }
        downloads.openGroup(channel.title!!)
        downloads.playItem(FEED_EPISODES[0])
        PlayerRobot().waitForMiniPlayer().waitForTitle(FEED_EPISODES[0]).waitForPlaying()
        playback.waitForPlaying()
        playback.assertAdvancing()
        step("downloaded episode plays offline")
    }

    /**
     * FEAT-LYR-06 (TC-LYR-06-E): while an episode plays, the lyrics sheet shows the episode's description (no lyrics are
     * asked for a podcast). The first words of the description the server sent must be in the sheet.
     */
    @Test
    fun theLyricsSheetShowsTheEpisodeDescription() {
        val channel = podcastChannel()
        awaitCompleted(channel, FEED_EPISODES[0])
        val description = api.episodes(channel.id!!).first { it.title == FEED_EPISODES[0] }.description.orEmpty().trim()
        if (description.isBlank()) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} sends no description for the episode")
        }
        // The sheet needs the episode to be the current item; it plays only where the stream is reachable, which this
        // case does not need: the description comes with the item.
        launchApp()
        openChannelPage(PodcastTabRobot().open(), channel) { it.waitForEpisodeShown(FEED_EPISODES[0]) }.tapEpisode(FEED_EPISODES[0])
        PlayerRobot().waitForMiniPlayer().waitForTitle(FEED_EPISODES[0])
        val lyrics = openLyrics()
        assertTrue("the sheet shows nothing for the episode", lyrics.awaitLyrics())
        val words = description.split(Regex("\\s+")).take(4).joinToString(" ")
        Ui.until("the description in the sheet", Ui.ACTION_TIMEOUT_MS) { lyrics.lines().joinToString(" ").contains(words) }
        assertFalse("the panel offers saving lyrics for an episode", Ui.isShown(Ui.id("download_lyrics_button")))
        step("episode description")
    }

    /**
     * EXT-003 for podcasts (TC-POD-01-E): Navidrome answers HTTP 501 to every podcast request. The app asks `getPodcasts`
     * and `getNewestPodcasts` once, however often Home's Podcast tab opens, also after the app starts again. Counted
     * in the app's own request lines.
     */
    @Test
    fun aServerWithoutPodcastsIsAskedOnce() {
        if (e2e.config.server.supportsOperation("getPodcasts")) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} has podcasts: the list is asked every time")
        }
        provisioning.signIn(e2e.config)
        forgetUnsupported("getPodcasts", "getNewestPodcasts")
        val window = RequestLog.mark()
        launchApp()
        var first = 0
        var firstNewest = 0
        repeat(OPENS) { visit ->
            HomeTabs.goHome()
            PodcastTabRobot().open()
            Ui.device.waitForIdle(1_000)
            BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
            if (visit == 0) {
                first = settledCount(window, "getPodcasts")
                firstNewest = window.count("getNewestPodcasts")
            }
        }
        scenario!!.close()
        launchApp()
        PodcastTabRobot().open()
        Ui.device.waitForIdle(1_000)
        assertNoRepeat("getPodcasts", first, window.count("getPodcasts"), "${OPENS + 1} visits and a restart")
        assertNoRepeat("getNewestPodcasts", firstNewest, window.count("getNewestPodcasts"), "${OPENS + 1} visits and a restart")
        step("podcast asked once")
    }

    // ---- podcast fixtures

    private fun podcastOutboxRows(): List<OutboxEntry> {
        val serverId = ActiveServer.current() ?: throw AssertionError("no server is active in the app")
        return AppDatabase.getInstance().outboxDao().forKindSync(serverId, PodcastOutbox.KIND)
    }

    /**
     * The refusal scenario of [aChannelIsAddedFromTheFeedAddress]: the add was saved in the dialog by an account that the
     * server does not let manage podcasts. The window opened before the save counts the requests.
     */
    private fun assertChannelAddRefused(tab: PodcastTabRobot, before: Set<String>, window: RequestLog.Window) {
        // Told to the person: the server refused the change (a local save failure would say "Couldn't save podcast change").
        Feedback.awaitShown(R.string.session_error_server_refused, SERVER_WRITE_MS)
        // A refusal (the server's answer, error 50), not a failure to sign in ("auth") nor a delivery still to come.
        Ui.until("the outbox row of the channel to end refused", SERVER_WRITE_MS) {
            podcastOutboxRows().any { it.state == OutboxProcessor.REFUSED }
        }
        val refused = podcastOutboxRows().single { it.state == OutboxProcessor.REFUSED }
        assertEquals("createPodcastChannel requests", 1, window.count("createPodcastChannel"))
        // A server may list a channel under another address than the feed's (LMS): the channels are told apart by id.
        assertTrue("the server lists a channel that its account may not add", api.channels().all { it.id in before })
        // Another channel of the same title may be there already: the tab lists exactly the server's, none for the refused add.
        val titled = api.channels().count { it.title == FEED_TITLE }
        assertEquals("channels titled $FEED_TITLE on the tab (the server lists $titled)", titled, tab.channelRows(FEED_TITLE).size)

        // Another delivery, asked for as the app asks for it: nothing is sent and the row stays as it was.
        LibraryGraph.requestOutboxWork()
        val unchanged = remainsFor(RETRY_WATCH_MS) {
            val row = podcastOutboxRows().singleOrNull { it.operationId == refused.operationId }
            row != null && row.state == refused.state && row.revision == refused.revision && row.attempts == refused.attempts
        }
        assertTrue("the refused row changed after another delivery request (state, revision or attempts)", unchanged)
        assertEquals("createPodcastChannel requests after the refusal", 1, window.count("createPodcastChannel"))
        assertTrue("the server lists the refused channel", api.channels().all { it.id in before })
        step("podcast add refused")
    }

    /** Skips the case when a channel of the local feed cannot be added on this server, and says why. */
    private fun requireChannelCreation() {
        e2e.config.assumeOperationSupported("getPodcasts")
        e2e.config.assumeOperationSupported("createPodcastChannel")
        if (server == "ampache") {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "Ampache 8.4.0 refuses podcast feeds on private addresses (FU-61): the local feed cannot be added, a public feed would be needed")
        }
        requireAux(FEED_PORT, "/feed.xml")
    }

    /**
     * Skips the calling case as `not applicable` when the run's role may not manage podcasts on this server: the case needs a
     * channel that the case itself puts on the server (the fixture would only get error 50), and the refusal is
     * [aChannelIsAddedFromTheFeedAddress]'s. The success scenarios are the `--role ADMIN` run.
     */
    private fun requirePodcastWriter() {
        if (!mayWritePodcasts) {
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                "role ${e2e.config.role} may not manage podcasts on ${e2e.config.server.displayName}: the case needs a channel put on the server by the case itself (run with --role ADMIN); the refusal is covered by aChannelIsAddedFromTheFeedAddress",
            )
        }
    }

    /**
     * Provisions the account and adds a channel of the local feed through the app's client (with a `?run=` query of its
     * own), waits for the server to list it with the feed's three episodes, and deletes it when the case ends.
     */
    private fun podcastChannel(): PodcastChannel {
        requireChannelCreation()
        requirePodcastWriter()
        provisioning.signIn(e2e.config)
        val feed = "$FEED_URL?run=${runId()}"
        val before = api.channels().mapNotNull { it.id }.toSet()
        cleanups += { deleteChannelsOf(feed, before) }
        api.requireOk(api.call(api.client.podcastClient.createPodcastChannel(feed)), "the podcast fixture")
        val channel = pollFor("the server to list the channel", CHANNEL_TIMEOUT_S) { findChannel(feed, before) }
        pollFor("the three episodes of the feed", EPISODE_TIMEOUT_S) { api.episodes(channel.id!!).size >= FEED_EPISODES.size }
        return channel
    }

    /** The ids of the channels this case found as its own: the ones it deletes (a server may list a channel under another address than the feed's: LMS). */
    private val createdChannels = LinkedHashSet<String>()

    private fun findChannel(feed: String, before: Set<String>): PodcastChannel? {
        val now = api.channels()
        val found = now.firstOrNull { it.url == feed } ?: now.filter { it.id !in before && it.title == FEED_TITLE }.singleOrNull()
        found?.id?.let { createdChannels += it }
        return found
    }

    private fun deleteChannelsOf(feed: String, @Suppress("UNUSED_PARAMETER") before: Set<String>) {
        for (channel in api.channels().filter { it.url == feed || it.id in createdChannels }) {
            api.call(api.client.podcastClient.deletePodcastChannel(channel.id!!))
        }
        val left = api.channels().count { it.title == FEED_TITLE }
        reportE2e("e016", "$server podcast channels with the feed's title after the clean-up: $left")
    }

    /**
     * Makes the episode "completed" on the server: the server downloads by itself (LMS, Nextcloud Music lists every
     * episode as completed) or is asked to (Gonic). Skips the case (needs configuration) when it does not finish.
     */
    private fun awaitCompleted(channel: PodcastChannel, title: String) {
        fun status() = api.episodes(channel.id!!).firstOrNull { it.title == title }
        if (status()?.status != "completed" && e2e.config.server.supportsOperation("downloadPodcastEpisode")) {
            api.call(api.client.podcastClient.downloadPodcastEpisode(status()!!.id!!))
        }
        val seen = LinkedHashSet<String?>()
        try {
            pollFor("the episode to be completed", EPISODE_TIMEOUT_S) {
                seen += status()?.status
                status()?.status == "completed"
            }
        } catch (e: AssertionError) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${e2e.config.server.displayName} did not complete the download of an episode of the local feed in $EPISODE_TIMEOUT_S s (statuses seen: $seen)")
        }
    }

    /**
     * Skips the case (needs configuration) when the episode's stream is a redirect to an address the emulator cannot
     * resolve. Nextcloud Music answers `stream` of an episode with a redirect to the feed's own enclosure address, which
     * for the aux feed is `http://feed/...`, a name that exists only inside the Docker network (aux/README.md): the
     * player cannot follow it from the emulator. The address is never printed.
     */
    private fun requireEpisodeStreamReachable(episode: PodcastEpisode) {
        val url = com.gesaracino.cithara.subsonic.media.MediaUrlFactory(api.client.url, api.client.params)
            .stream(episode.streamId ?: episode.id!!, 0, null)
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        val (code, location) = try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.responseCode to connection.getHeaderField("Location")
        } finally {
            connection.disconnect()
        }
        if (code in 300..399 && !location.isNullOrBlank()) {
            val host = runCatching { java.net.URI(location).host }.getOrNull()
            val resolvable = host != null && runCatching { java.net.InetAddress.getByName(host) }.isSuccess
            if (!resolvable) {
                E2eRule.skip(
                    E2eSkipCategory.NEEDS_CONFIGURATION,
                    "${e2e.config.server.displayName} redirects the episode stream (HTTP $code) to the feed's own address, a host name that exists only inside the Docker network: the emulator cannot follow it (aux feed enclosures are http://feed/...)",
                )
            }
        }
    }

    /** True when no other channel of the server has the feed's title: then the tab's only row is the case's own. */
    private fun soleChannel(channel: PodcastChannel): Boolean =
        api.channels().none { it.title == channel.title && it.id != channel.id }

    /**
     * Opens a channel of the feed from the tab and returns its page. When the case's channel is alone with its title that
     * is its row. When other channels of the same feed are listed (another run's, left over) rows cannot be told apart,
     * so the rows are tried in turn until [accept] likes the page (for example: it lists the completed episode the case
     * needs); the page of a channel of the same feed serves the cases that only read or play.
     */
    private fun openChannelPage(tab: PodcastTabRobot, channel: PodcastChannel, accept: (PodcastChannelPageRobot) -> Boolean): PodcastChannelPageRobot {
        tab.waitForChannel(FEED_TITLE)
        val rows = if (soleChannel(channel)) 1 else tab.channelRows(FEED_TITLE).size
        for (index in 0 until rows) {
            val page = tab.openChannel(FEED_TITLE, index)
            if (accept(page)) return page
            page.back()
            tab.waitForChannel(FEED_TITLE)
        }
        throw AssertionError("none of the $rows channel page(s) of the feed suits the case")
    }

    /** Skips the case when another channel with the feed's title is on the server: a row of the tab cannot be told from it. */
    private fun requireSoleChannel(channel: PodcastChannel) {
        val others = api.channels().count { it.title == channel.title && it.id != channel.id }
        if (others > 0) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${e2e.config.server.displayName} holds $others other channel(s) with the same title (another run's): the tab cannot tell them apart, and the case deletes")
        }
    }

    /** Pulls to refresh, then looks, again and again, until [condition] holds or the channel timeout passes. */
    private fun refreshUntil(what: String, refresh: () -> Unit, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + CHANNEL_TIMEOUT_S * 1000
        while (true) {
            refresh()
            if (runCatching(condition).getOrDefault(false)) return
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("timed out after $CHANNEL_TIMEOUT_S s waiting for $what")
            Thread.sleep(2_000)
        }
    }

    /** Polls the server every half second until [condition] gives a value; fails with [what] after [seconds]. */
    private fun <T : Any> pollFor(what: String, seconds: Long, condition: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + seconds * 1000
        while (true) {
            val value = condition()
            if (value != null && value != false) return value
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("timed out after $seconds s waiting for $what")
            Thread.sleep(500)
        }
    }

    // ==== Shares (SHR-01 to 08) ===============================================================================

    /**
     * FEAT-SHR-01 (TC-SHR-01-E): "Enable music sharing" (Settings > Scrobbling & sharing, off by default) gates every
     * share entry: with it off the song menu has no Share row; turning it on from Settings puts the row there. Needs no
     * server feature, so it runs on every server.
     */
    @Test
    fun theSharingSwitchGatesTheShareEntries() {
        startApp()
        assertFalse("sharing is on by default", Preferences.isSharingEnabled())
        HomeTabs.goHome()
        openLyricsAlbum()
        val off = ShareEntries.openSongMenu(SILENT_TITLE)
        assertFalse("the song menu offers Share with sharing off", off.hasShare())
        off.close()
        Ui.back()
        HomeTabs.goHome()

        val settings = SettingsRobot().open()
        settings.openPage(R.string.settings_page_scrobbling_title)
        assertFalse("the switch is on before it was turned on", settings.isSwitchOn(R.string.settings_share_title))
        settings.toggleSwitch(R.string.settings_share_title)
        Ui.until("the switch to turn sharing on", Ui.ACTION_TIMEOUT_MS) { Preferences.isSharingEnabled() }
        leaveSettings(settings)

        openLyricsAlbum()
        val on = ShareEntries.openSongMenu(SILENT_TITLE)
        assertTrue("the song menu offers no Share with sharing on", on.hasShare())
        on.close()
        step("sharing switch")
    }

    /**
     * FEAT-SHR-02 (TC-SHR-02-E): song menu, Share: the server creates the share (described by the song's title) and the
     * app puts its link on the clipboard; the link is the one the server lists.
     */
    @Test
    fun aSongIsSharedFromItsMenu() {
        e2e.config.assumeOperationSupported("createShare")
        shareFromMenu(SILENT_TITLE) {
            ShareEntries.openSongMenu(SILENT_TITLE).share()
        }
    }

    /** FEAT-SHR-03 (TC-SHR-03-E): the album page's menu, Share: the link of an album's share on the clipboard. */
    @Test
    fun anAlbumIsSharedFromItsMenu() {
        e2e.config.assumeOperationSupported("createShare")
        shareFromMenu(LYRICS_ALBUM) {
            ShareEntries.openAlbumMenu().share()
        }
    }

    /**
     * FEAT-SHR-04 (TC-SHR-04-E): a playlist's menu, Rename, the share icon of the dialog: the link of a playlist's share
     * on the clipboard. The playlist is the case's own.
     */
    @Test
    fun aPlaylistIsSharedFromItsDialog() {
        e2e.config.assumeOperationSupported("createShare")
        provisioning.signIn(e2e.config)
        val name = runId()
        val playlistId = api.requireValue(api.createPlaylist(name), "the playlist fixture")
        cleanups += { api.call(api.client.playlistClient.deletePlaylist(playlistId)) }
        val before = api.shares().mapNotNull { it.id }.toSet()
        cleanups += { deleteSharesNotIn(before) }
        enableSharing()
        launchApp()
        HomeTabs.goHome()
        val playlists = LibraryRobot().open().openPlaylistCatalogue().waitForLoaded()
        playlists.openPlaylist(name)
        val details = ShareEntries.openPlaylistDetails()
        assertTrue("the playlist dialog has no share icon", details.hasShare())
        ClipboardProbe.plant(SENTINEL)
        details.share()
        checkSharedLink(name, before)
        details.cancel()
        step("share playlist")
    }

    /**
     * FEAT-SHR-05 (TC-SHR-05-E): Home's Shared section lists the account's shares with their expiry text, and a tap on a
     * card opens its link in the browser. A share of the case's own is made through the app's client; the card is found
     * by its description; the browser launch is intercepted (the emulator may have no browser) and must be for the
     * share's own address.
     */
    @Test
    fun theSharedSectionListsASharesAndOpensItsLink() {
        e2e.config.assumeOperationSupported("getShares")
        provisioning.signIn(e2e.config)
        val share = shareFixture()
        enableSharing()
        launchApp()
        waitForShareOnHome(share.description!!)
        val shares = SharesRobot().waitForShare(share.description!!)
        Ui.until("the card to show its expiry text", Ui.ACTION_TIMEOUT_MS) { shares.subtitleOf(share.description!!).isNotBlank() }
        val monitor = linkMonitor(share.url!!)
        try {
            shares.tapShare(share.description!!)
            Ui.until("the app to open the share's link", Ui.ACTION_TIMEOUT_MS) { monitor.hits > 0 }
        } finally {
            InstrumentationRegistry.getInstrumentation().removeMonitor(monitor)
        }
        step("shared section")
    }

    /**
     * FEAT-SHR-06 (TC-SHR-06-E): a share card's sheet, Update share: a new description and an expiry date picked in the
     * date picker are saved; the server lists both and the card shows the new description.
     */
    @Test
    fun aSharesDescriptionAndExpiryAreUpdated() {
        e2e.config.assumeOperationSupported("updateShare")
        provisioning.signIn(e2e.config)
        val share = shareFixture()
        enableSharing()
        launchApp()
        waitForShareOnHome(share.description!!)
        val shares = SharesRobot()
        val update = shares.openSheet(share.description!!).update()
        val renamed = "${share.description}-b"
        update.setDescription(renamed).pickLaterDate().save()
        update.waitForClosed()
        val listed = pollFor("the server to list the new description", Ui.ACTION_TIMEOUT_MS / 1000) {
            api.shares().firstOrNull { it.id == share.id }?.takeIf { it.description == renamed }
        }
        assertNotNull("the server lists no expiry after the update", listed.expires)
        // The app re-reads the list at once after the update, before the server has applied it (inventory, FEAT-SHR-06):
        // whether the card already shows the new description is measured; what is asserted is that Home shows it once it
        // is built again.
        val updatedAtOnce = Ui.appears(Ui.id("share_title_text_view", renamed), Ui.GLANCE_TIMEOUT_MS)
        reportE2e("e016", "$server share card showed the update at once: $updatedAtOnce")
        var failure: AssertionError? = null
        var found = false
        for (attempt in 1..3) {
            BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
            HomeTabs.goHome()
            waitForHome()
            try {
                shares.waitForShare(renamed)
                found = true
                break
            } catch (e: AssertionError) {
                failure = e
            }
        }
        if (!found) throw failure!!
        Ui.until("the card to show its expiry text after the update", Ui.ACTION_TIMEOUT_MS) { shares.subtitleOf(renamed).isNotBlank() }
        step("share update")
    }

    /** FEAT-SHR-07 (TC-SHR-07-E): a share card's sheet, Delete share: the server drops it and the card leaves the section. */
    @Test
    fun aShareIsDeletedFromItsSheet() {
        e2e.config.assumeOperationSupported("deleteShare")
        provisioning.signIn(e2e.config)
        val share = shareFixture()
        enableSharing()
        launchApp()
        waitForShareOnHome(share.description!!)
        val shares = SharesRobot()
        shares.openSheet(share.description!!).delete()
        pollFor("the server to drop the share", Ui.ACTION_TIMEOUT_MS / 1000) { api.shares().none { it.id == share.id } }
        // The app re-reads the list at once after the delete, before the server has dropped the share (inventory,
        // FEAT-SHR-07): whether the card is already gone is measured; what is asserted is that Home no longer lists it
        // once it is built again.
        val leftAtOnce = !Ui.appears(Ui.id("share_title_text_view", share.description!!), Ui.GLANCE_TIMEOUT_MS)
        reportE2e("e016", "$server share card left the section at once: $leftAtOnce")
        BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
        HomeTabs.goHome()
        waitForHome()
        Ui.until("the section to stop listing the share", Ui.ACTION_TIMEOUT_MS) { !shares.isShareShown(share.description!!) }
        step("share delete")
    }

    /** FEAT-SHR-08 (TC-SHR-08-E): a share card's sheet, Copy link: the share's own link on the clipboard, no request. */
    @Test
    fun aShareLinkIsCopiedFromItsSheet() {
        e2e.config.assumeOperationSupported("getShares")
        provisioning.signIn(e2e.config)
        val share = shareFixture()
        enableSharing()
        launchApp()
        waitForShareOnHome(share.description!!)
        val shares = SharesRobot()
        val sheet = shares.openSheet(share.description!!)
        ClipboardProbe.plant(SENTINEL)
        sheet.copyLink()
        val copied = ClipboardProbe.awaitChangeFrom(SENTINEL)
        assertEquals("the copied link is not the share's", share.url, copied)
        step("share copy link")
    }

    /**
     * EXT-004 for shares (TC-SHR-02-E): Gonic, LMS and Nextcloud Music have no sharing. With sharing on, the app asks
     * `getShares` once over several visits of Home and, on Share, `createShare` once and says that sharing is not
     * supported. Counted in the app's own request lines.
     */
    @Test
    fun aServerWithoutSharesIsAskedOnce() {
        if (e2e.config.server.supportsOperation("createShare")) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${e2e.config.server.displayName} has shares: they are asked every time")
        }
        provisioning.signIn(e2e.config)
        forgetUnsupported("getShares", "createShare")
        enableSharing()
        val window = RequestLog.mark()
        launchApp()
        var first = 0
        repeat(OPENS) { visit ->
            HomeTabs.goHome()
            Ui.device.waitForIdle(1_000)
            BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
            if (visit == 0) first = settledCount(window, "getShares")
        }
        assertNoRepeat("getShares", first, window.count("getShares"), "$OPENS visits of Home")
        openLyricsAlbum()
        ClipboardProbe.plant(SENTINEL)
        ShareEntries.openSongMenu(SILENT_TITLE).share()
        Feedback.awaitShown(R.string.share_unsupported_error)
        assertEquals("the clipboard changed", SENTINEL, ClipboardProbe.text())
        assertEquals("createShare requests", 1, window.count("createShare"))
        step("shares asked once")
    }

    // ---- share fixtures

    private fun enableSharing() {
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
    }

    /** Waits for Home's Music tab (the Shared section is on it). */
    private fun waitForHome() {
        HomeRobot().waitForLoaded()
    }

    /**
     * Waits for Home to show the card of the share described by [description]; builds Home again (Library tab and back)
     * up to twice when the Shared section did not come up, as a user would pull the page again.
     */
    private fun waitForShareOnHome(description: String) {
        var failure: AssertionError? = null
        for (attempt in 1..3) {
            if (attempt > 1) {
                BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
                HomeTabs.goHome()
            }
            waitForHome()
            try {
                SharesRobot().waitForShare(description)
                return
            } catch (e: AssertionError) {
                failure = e
            }
        }
        throw failure!!
    }

    /** A share of the case's own on the server (a song, described by a name of the case), deleted when the case ends. */
    private fun shareFixture(): Share {
        val before = api.shares().mapNotNull { it.id }.toSet()
        cleanups += { deleteSharesNotIn(before) }
        val description = runId()
        return api.createShare(api.firstSongId(), description)
    }

    private fun deleteSharesNotIn(before: Set<String>) {
        for (share in api.shares().filter { it.id !in before }) api.call(api.client.sharingClient.deleteShare(share.id!!))
    }

    /**
     * Runs [action] on a song or album page (opens the lyrics dataset's album first) with sharing on and the clipboard
     * planted; then checks the clipboard holds the link of the new share whose description is [description].
     */
    private fun shareFromMenu(description: String, action: () -> Unit) {
        provisioning.signIn(e2e.config)
        val before = api.shares().mapNotNull { it.id }.toSet()
        cleanups += { deleteSharesNotIn(before) }
        enableSharing()
        launchApp()
        HomeTabs.goHome()
        openLyricsAlbum()
        ClipboardProbe.plant(SENTINEL)
        action()
        checkSharedLink(description, before)
    }

    /** The clipboard changed to the link of the one new share described by [description]. */
    private fun checkSharedLink(description: String, before: Set<String>) {
        if (Feedback.isShown(R.string.share_unsupported_error, Ui.GLANCE_TIMEOUT_MS)) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${e2e.config.server.displayName} refused createShare: sharing is switched off on this install")
        }
        val copied = ClipboardProbe.awaitChangeFrom(SENTINEL)
        val created = pollFor("the server to list the new share", Ui.ACTION_TIMEOUT_MS / 1000) {
            api.shares().firstOrNull { it.id !in before && it.description == description }
        }
        assertEquals("the clipboard holds another link than the share's", created.url, copied)
        step("shared $description")
    }

    /** An intent monitor that blocks and counts ACTION_VIEW launches for [url]'s own address. */
    private fun linkMonitor(url: String): android.app.Instrumentation.ActivityMonitor {
        val uri = android.net.Uri.parse(url)
        val filter = android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply {
            addCategory(android.content.Intent.CATEGORY_DEFAULT)
            addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            addDataScheme(uri.scheme ?: "http")
            addDataAuthority(uri.host ?: E2E_HOST, if (uri.port > 0) uri.port.toString() else null)
            uri.path?.takeIf { it.isNotEmpty() && it != "/" }?.let { addDataPath(it, android.os.PatternMatcher.PATTERN_LITERAL) }
        }
        return InstrumentationRegistry.getInstrumentation().addMonitor(filter, android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, null), true)
    }

    // ==== helpers: the app ====================================================================================

    private fun probe(): PlaybackProbe =
        PlaybackProbe(InstrumentationRegistry.getInstrumentation()).also { probe = it }

    /** Provisions the server, starts the app and waits for the main screen. */
    private fun startApp() {
        provisioning.signIn(e2e.config)
        launchApp()
    }

    /** Starts the app (already signed in) and waits for the main screen. */
    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
    }

    /** The server side of the case: the app's own client, signed in as the run's account. Valid after the provisioning. */
    private val api = ServerApi()

    /** A name no other run uses: `e2e-e016-<random>`. */
    private fun runId(): String = "$RUN_PREFIX${UUID.randomUUID().toString().replace("-", "").take(10)}"

    /** From Home to the album of the lyrics dataset and plays the track with this title; waits until it plays. */
    private fun playLyricsSong(title: String, keepPlaying: Boolean = false) {
        HomeTabs.goHome()
        openLyricsAlbum().playTrack(title)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(title)
        // After an earlier song of the same album ran to its end, a tap on a track of the queue leaves the player on that
        // track, paused: play it, as a user does.
        if (!runCatching { player.waitForPlaying(PLAY_GRACE_MS) }.isSuccess) player.resume()
        // The lyrics come with the song becoming current; a case that only reads them pauses, so that a short track does
        // not end (and the queue move on to the next song) while the case is still looking.
        if (!keepPlaying) player.pause()
    }

    /**
     * Opens the album of the lyrics dataset through the album catalogue (the Library tab's own cards come in random
     * order and move while the tab loads, so a tap on one can land on another album); tries again from the tab
     * when another page opened.
     */
    private fun openLyricsAlbum(): AlbumRobot {
        var failure: AssertionError? = null
        repeat(3) {
            try {
                // The Library tab keeps its own back stack: an earlier visit may have left it on a page.
                BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.LIBRARY)
                // The tab came back on the album's page (an earlier visit): use it.
                if (Ui.appears(Ui.id("album_page_play_button"), Ui.GLANCE_TIMEOUT_MS) &&
                    Ui.isShown(Ui.id("album_name_label", LYRICS_ALBUM))
                ) {
                    return AlbumRobot().waitForLoaded(LYRICS_ALBUM)
                }
                repeat(4) {
                    if (!Ui.appears(Ui.id("library_linear_layout_container"), Ui.GLANCE_TIMEOUT_MS)) Ui.back()
                }
                LibraryRobot().open().openAlbumCatalogue()
                val card = Ui.id("album_name_label", LYRICS_ALBUM)
                Ui.scrollTo("the album in the catalogue", Ui.id("album_catalogue_recycler_view"), card)
                // A card low on the screen is under the mini player or the bottom bar once something plays: bring it up.
                repeat(4) {
                    val bounds = Ui.device.findObject(card)?.visibleBounds ?: return@repeat
                    if (bounds.centerY() > Ui.device.displayHeight * 0.6) {
                        val x = Ui.device.displayWidth / 2
                        Ui.device.swipe(x, (Ui.device.displayHeight * 0.65).toInt(), x, (Ui.device.displayHeight * 0.3).toInt(), 30)
                        Ui.device.waitForIdle(500)
                    }
                }
                Ui.tap("the album", card)
                return AlbumRobot().waitForLoaded(LYRICS_ALBUM)
            } catch (e: AssertionError) {
                failure = e
                Ui.back()
                HomeTabs.goHome()
            }
        }
        val onScreen = Ui.textsOf(androidx.test.uiautomator.By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+")))
        throw AssertionError("${failure!!.message}; on screen: ${Ui.safe(onScreen.take(10).joinToString(" | "))}")
    }

    /** Expands the player, taps its Lyrics chip and waits for the sheet. */
    private fun openLyrics(): LyricsSheetRobot {
        PlayerRobot().expand().tapChip(PlayerChip.LYRICS)
        return LyricsSheetRobot(scenario!!).waitForShown()
    }

    /** The follow (auto-scroll) state of the lyrics panel: the shared view model of the activity. */
    private fun followState(): Boolean {
        var state = false
        scenario!!.onActivity { activity ->
            state = ViewModelProvider(activity)[PlayerBottomSheetViewModel::class.java].syncLyricsState
        }
        return state
    }

    private fun readsLrc(): Boolean = server != "ampache"

    private fun readsTxt(): Boolean = server != "ampache" && server != "nextcloud"

    private fun step(name: String) = reportE2e("e016", "$server step $name ok (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        const val LYRICS_ALBUM = "Words Without Music"
        const val EMBEDDED_TITLE = "Embedded Verse"
        const val TIMED_TITLE = "Timed Chorus"
        const val PLAIN_TITLE = "Plain Page"
        const val SILENT_TITLE = "Silent Page"
        const val BOTH_TITLE = "Both Ways"

        val EMBEDDED = listOf("The kettle sings to an empty room", "Nobody asked it to", "Steam writes a name on the window", "And the window forgets it too")
        val TIMED = listOf("Count the lamps along the quay", "One for each year we waited", "The water keeps the time for us", "Even when we leave it unmeasured")
        val PLAIN = listOf("A page with no tune", "Read it slowly", "Nobody is counting the beats")

        const val RUN_PREFIX = "e2e-e016-"

        /** The aux services as the emulator reaches them (tools/api-compat/aux/README.md). */
        const val E2E_HOST = "10.0.2.2"
        const val FEED_PORT = 4631
        const val RADIO_PORT = 4632
        const val RADIO_STREAM = "http://10.0.2.2:4632/test.ogg"
        const val RADIO_HOME = "http://10.0.2.2:4632/"

        /** The podcast feed as the servers reach it, inside the Docker network. */
        const val FEED_URL = "http://feed/feed.xml"
        const val FEED_TITLE = "Harbour Lane Tales"
        const val EPISODE_DOWNLOAD_MS = 90_000L
        val FEED_EPISODES = listOf("The Lamplighter's Map", "A Bell for the Baker", "Seven Gulls and a Ledger")

        const val DIRECTORY_QUERY = "jazz"
        const val OPENS = 5
        const val SENTINEL = "e2e-e016-sentinel"
        const val CHANNEL_TIMEOUT_S = 60L
        const val EPISODE_TIMEOUT_S = 90L
        const val SECOND_EPISODE_S = 15L
        const val SAVE_TIMEOUT_MS = 15_000L
        const val GONE_TIMEOUT_MS = 12_000L

        /** How long the server may take to hold a radio write that the app delivers from its outbox (read, write, read again). */
        const val SERVER_WRITE_MS = 45_000L

        /** How long the app may take, after the server holds the write, to show the server's station and empty its outbox. */
        const val RECONCILE_MS = 30_000L

        /** How long a refused row is watched after another delivery request: it must not be sent again. */
        const val RETRY_WATCH_MS = 10_000L
        const val STABLE_WATCH_MS = 5_000L

        const val PLAY_GRACE_MS = 8_000L
        const val NO_LYRICS_WAIT_MS = 6_000L
        const val SNACKBAR_WAIT_MS = 6_000L
        const val FOLLOW_TIMEOUT_MS = 20_000L
        const val SEEK_TIMEOUT_MS = 10_000L
        const val STORE_TIMEOUT_MS = 15_000L
    }
}

/**
 * The server side of a case: the app's own client (signed in as the run's account by the [Provisioner]), used for what
 * a case puts on the server and reads back, and for its clean-up. Nothing here prints an address or a message of the
 * server: failures name the operation's purpose, the HTTP status and the Subsonic error code.
 */
private class ServerApi {
    val client get() = App.getSubsonicClientInstance(false)

    class Answer(val http: Int, val body: SubsonicResponse?) {
        val ok: Boolean get() = http in 200..299 && body?.status == ResponseStatus.OK
        val errorCode: Int? get() = body?.error?.code
        fun shape(): String = "HTTP $http, status ${body?.status}, error code $errorCode"
    }

    fun call(call: Call<ApiResponse>): Answer {
        val response = call.execute()
        return Answer(response.code(), response.body()?.subsonicResponse)
    }

    fun create(call: Call<ApiResponse>): Answer = call(call)

    /** Fails with the shape of the answer, or skips when the account lacks the right (error 50, HTTP 401 or 403): run as the administrator. */
    fun requireOk(answer: Answer, what: String): Answer {
        if (answer.ok) return answer
        if (answer.errorCode == 50 || answer.http == 401 || answer.http == 403) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "$what needs the administrator account: run with --role ADMIN (${answer.shape()})")
        }
        throw AssertionError("$what failed: ${answer.shape()}")
    }

    fun <T : Any> requireValue(value: T?, what: String): T = value ?: throw AssertionError("$what gave nothing")

    private fun read(call: Call<ApiResponse>, what: String): SubsonicResponse {
        val answer = call(call)
        if (!answer.ok) throw AssertionError("$what failed: ${answer.shape()}")
        return answer.body!!
    }

    fun stations(): List<InternetRadioStation> =
        read(client.internetRadioClient.getInternetRadioStations(), "the station list").internetRadioStations?.internetRadioStations.orEmpty()

    fun channels(): List<PodcastChannel> =
        read(client.podcastClient.getPodcasts(false, null), "the channel list").podcasts?.channels.orEmpty()

    fun episodes(channelId: String): List<PodcastEpisode> {
        val page = read(client.podcastClient.getPodcasts(true, channelId), "the channel's episodes").podcasts?.channels.orEmpty()
        return (page.firstOrNull { it.id == channelId } ?: page.firstOrNull())?.episodes.orEmpty()
    }

    fun shares(): List<Share> = read(client.sharingClient.getShares(), "the share list").shares?.shares.orEmpty()

    /** The id of a song of the library (the first of the first album). */
    fun firstSongId(): String {
        val albumId = read(client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, 0, null, null), "the album list")
            .albumList2?.albums?.firstOrNull()?.id ?: throw AssertionError("the server has no album")
        return read(client.browsingClient.getAlbum(albumId), "the first album").album?.songs?.firstOrNull()?.id
            ?: throw AssertionError("the first album has no track")
    }

    /** Creates a share of [itemId] with [description]; returns it as the server lists it. */
    fun createShare(itemId: String, description: String): Share {
        val answer = requireOk(call(client.sharingClient.createShare(itemId, description, null)), "the share fixture")
        return answer.body?.shares?.shares?.firstOrNull { it.description == description }
            ?: shares().firstOrNull { it.description == description }
            ?: throw AssertionError("the server lists no share after createShare")
    }

    /** Creates a playlist of one song named [name]; returns its id. */
    fun createPlaylist(name: String): String? {
        val answer = requireOk(call(client.playlistClient.createPlaylist(null, name, arrayListOf(firstSongId()))), "the playlist fixture")
        return answer.body?.playlist?.id
    }
}
