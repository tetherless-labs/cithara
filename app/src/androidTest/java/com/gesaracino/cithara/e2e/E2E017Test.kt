package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.CataloguePage
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.LibraryNav
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.PlaylistChooserRobot
import com.gesaracino.cithara.e2e.screens.RequestLog
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.ServerFacts
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.SettingsSearchRobot
import com.gesaracino.cithara.e2e.screens.Tab
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.accountServerLine
import com.gesaracino.cithara.e2e.screens.currentTranscoding
import com.gesaracino.cithara.e2e.screens.flip
import com.gesaracino.cithara.e2e.screens.isOn
import com.gesaracino.cithara.e2e.screens.leave
import com.gesaracino.cithara.e2e.screens.musicLibraryOptions
import com.gesaracino.cithara.e2e.screens.musicLibrarySummary
import com.gesaracino.cithara.e2e.screens.openSongMenu
import com.gesaracino.cithara.e2e.screens.optionsOf
import com.gesaracino.cithara.e2e.screens.ownSummaryOf
import com.gesaracino.cithara.e2e.screens.pickMusicLibrary
import com.gesaracino.cithara.e2e.screens.pick
import com.gesaracino.cithara.e2e.screens.queueOf
import com.gesaracino.cithara.e2e.screens.seekBarValue
import com.gesaracino.cithara.e2e.screens.setSeekBar
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.screens.tapMenuEntry
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.LibrarySyncRunner
import com.gesaracino.cithara.library.sync.WorkManagerSyncScheduler
import com.gesaracino.cithara.subsonic.media.TranscodeFormats
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.settings.AccountFormat
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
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

/**
 * E2E-017: the settings that reach the server, driven through the real app on an emulator against one of the five live
 * test servers (the feature inventory's area SET). One test per feature that the inventory marks automatable
 * (`TC-SET-nn-E`), and the checks the task adds (the cover size settings of UX-051, the transcoding lists). The test of a
 * feature is named after what it checks, and its KDoc names the feature.
 *
 * | Test | Feature |
 * |---|---|
 * | [musicLibraryPickerListsTheServersFoldersAndFiltersTheLibrary] | FEAT-SET-01 |
 * | [scanLibraryStartsAScanAndShowsItsStatus] | FEAT-SET-02 |
 * | [backgroundRefreshSwitchSchedulesAndCancelsThePeriodicJob] | FEAT-SET-03 (and the enabled state of FEAT-SET-04) |
 * | [allowPlaylistDuplicatesDecidesWhetherASongInThePlaylistIsAddedAgain] | FEAT-SET-05 |
 * | [coverSizeSettingsShowTheirDefaultsAndKeepTheChoice] | FEAT-SET-06 (UX-051) |
 * | [minimumStarRatingSetInSettingsLeavesLowRatedSongsOutOfAnArtistShuffle] | FEAT-SET-07 |
 * | [sectionsShownSwitchesRemoveTheHomeTabsAndTheirRequests] | FEAT-SET-08 |
 * | [settingsMainListShowsTheAccountAndFindsASettingBySearch] | FEAT-SET-12 |
 * | [transcodingListsOfferTheFormatsAndBitratesAndTheStreamFollowsThem] | FEAT-MEDIA-02/03 as Settings lists |
 * | [serverLogExportHoldsNoCredential] | FEAT-SRV-17/18 (diagnostics) |
 *
 * **Roles.** Run it as the user (the runner's default) and once more as the administrator
 * (`run-e2e.sh <server> <serial> --reuse --class com.gesaracino.cithara.e2e.E2E017Test --role ADMIN`; on Nextcloud Music
 * the administrator has no music library: use the user). Only [scanLibraryStartsAScanAndShowsItsStatus] depends on the
 * role: a server that refuses `startScan` to an account that is not an administrator (LMS: error 50) answers the user
 * with a message and no scan; the administrator starts one. The case accepts both outcomes and says which it saw, and it
 * runs **one** scan per server and run.
 *
 * **Shared servers.** What a case creates is named `e2e-e017-<random>` (a playlist) and is deleted in [tearDown], also on
 * failure; what it changes (a rating, the library choice, the app's settings) is put back there too, before the app's
 * state is reset. No case asserts on what another run can change unless it created it.
 *
 * **Skips** carry a category and a reason through [E2eRule.skip]. Opt-in like every end-to-end class ([E2eRule]).
 *
 * **What the cases never print.** Addresses, user names, secrets, token addresses: a message names screens, ids of views
 * and numbers.
 */
@RunWith(AndroidJUnit4::class)
class E2E017Test {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config get() = e2e.config
    private val server: String get() = config.server.name

    private val tag = "e2e-e017-" + UUID.randomUUID().toString().replace("-", "").take(8)
    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()
    private val facts = ServerFacts()

    @After
    fun tearDown() {
        // The screens first (nothing then reads what is taken away), playback, what the case changed on the server
        // and in the app, the state of the app, the sign-in.
        runCatching { probe?.close() }
        probe = null
        runCatching { scenario?.close() }
        scenario = null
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
            runCatching { StateReset(provisioning).reset(forgetServerProfile = true) }
            runCatching { provisioning.restore() }
        }
        check(failures.isEmpty()) { "the case could not put back: ${failures.joinToString()}" }
    }

    // ==== FEAT-SET-01 =========================================================================================

    /**
     * FEAT-SET-01 (TC-SET-01-E): the music library picker of Settings > Library and offline is built from the server's
     * `getMusicFolders`. A server with several libraries (Nextcloud Music has "Artists" and "Folders") shows the row; its
     * list is "All libraries" and one entry per library; the choice is kept (the row's summary, the toolbar line of Home),
     * narrows the album catalogue to the library's albums, and "All libraries" brings the whole catalogue back. A server
     * with one library has nothing to choose between: the row goes away once the server has answered.
     */
    @Test
    fun musicLibraryPickerListsTheServersFoldersAndFiltersTheLibrary() {
        startSignedIn()
        val folders = facts.musicFolders().filter { !it.id.isNullOrBlank() }
        assertTrue("the server lists no music folder", folders.isNotEmpty())
        val all = Ui.string(R.string.settings_music_library_all)

        val settings = SettingsRobot().open().openPage(R.string.settings_page_library_title)
        if (folders.size < 2) {
            // Below two libraries the setting is noise: it shows until the server has answered, then it goes.
            Ui.until("the Music library row to go (the server has ${folders.size} library)", Ui.SCREEN_TIMEOUT_MS) { settings.musicLibrarySummary() == null }
            assertTrue("a library is chosen without a choice", Preferences.getActiveMusicFolderId().let { it == null || it == Preferences.MUSIC_FOLDER_ALL })
            step("one library: no picker")
            return
        }

        Ui.until("the Music library row to show", Ui.SCREEN_TIMEOUT_MS) { settings.musicLibrarySummary() != null }
        assertEquals("the library chosen at the start", all, settings.musicLibrarySummary()?.text)
        val names = folders.map { it.name ?: it.id!! }
        assertEquals("the options of the picker", listOf(all) + names, settings.musicLibraryOptions())

        val chosen = folders.first()
        val chosenName = chosen.name ?: chosen.id!!
        val inFolder = facts.albums(chosen.id).size
        val inAll = facts.albums().size
        measure("albums: all libraries $inAll, the first library $inFolder")
        cleanups += "the library choice" to { Preferences.setActiveMusicFolderId(Preferences.MUSIC_FOLDER_ALL) }

        settings.pickMusicLibrary(chosenName)
        Ui.until("the row to name the chosen library") { settings.musicLibrarySummary()?.text == chosenName }
        assertEquals("the stored library", chosen.id, Preferences.getActiveMusicFolderId())
        settings.leave()

        // Home's toolbar names the library, and the album catalogue holds that library's albums.
        HomeRobot().waitForLoaded()
        Ui.until("the toolbar line to name the library") { Ui.textOf("the library line", Ui.id("toolbar_music_library_text_view")) == chosenName }
        val catalogue = CataloguePage("album_catalogue_count_text_view", "album_list_sort_image_view", "album_catalogue_recycler_view")
        LibraryRobot().open()
        LibraryNav.openAlbumCatalogue()
        Ui.until("the catalogue to count the albums of the library", Ui.SCREEN_TIMEOUT_MS) { catalogue.count() == inFolder }
        Ui.back()
        step("library chosen in Settings: $inFolder albums")

        // Back to every library, from Settings again.
        val again = SettingsRobot().open().openPage(R.string.settings_page_library_title)
        Ui.until("the Music library row to show", Ui.SCREEN_TIMEOUT_MS) { again.musicLibrarySummary() != null }
        again.pickMusicLibrary(all)
        Ui.until("the row to say all libraries") { again.musicLibrarySummary()?.text == all }
        assertTrue("a library is still chosen", Preferences.getActiveMusicFolderId().let { it == null || it == Preferences.MUSIC_FOLDER_ALL })
        again.leave()
        LibraryRobot().open()
        LibraryNav.openAlbumCatalogue()
        Ui.until("the catalogue to count every album again", Ui.SCREEN_TIMEOUT_MS) { catalogue.count() == inAll }
        step("all libraries again: $inAll albums")
    }

    // ==== FEAT-SET-02 =========================================================================================

    /**
     * FEAT-SET-02 (TC-SET-02-E): "Scan library" sends `startScan` once, then asks `getScanStatus` every 2 s while the
     * answer says it is scanning, and stops when it is not. The summary shows the server's count, or "Scanning...", or why
     * the scan did not start: LMS answers error 50 to an account that is not an administrator, Nextcloud Music has no
     * handler (error 0, "not supported": a failed scan, never remembered), Ampache's is a stub that answers `ok` and does
     * nothing. A status without a `count` (LMS) must not stop the app (LIB-001).
     *
     * One scan per server and run: the library of the shared server is read by other runs. The row is shown to every user
     * (no administrator check in the app), so the user's run asks too: where the server refuses, the refusal is the result.
     */
    @Test
    fun scanLibraryStartsAScanAndShowsItsStatus() {
        startSignedIn()
        val scan = R.string.settings_scan_title
        val settings = SettingsRobot().open().openPage(R.string.settings_page_library_title)
        assertEquals("the scan row starts with what a scan does", Ui.string(R.string.settings_scan_summary), settings.ownSummaryOf(scan))

        val window = RequestLog.mark()
        settings.tapRow(scan)
        Ui.until("startScan to be sent", Ui.SCREEN_TIMEOUT_MS) { window.count("startScan") >= 1 }

        // The polling ends when no getScanStatus has been sent for three intervals (6 s), at most 3 minutes.
        val deadline = SystemClock.elapsedRealtime() + SCAN_LIMIT_MS
        var polls = window.count("getScanStatus")
        var lastChange = SystemClock.elapsedRealtime()
        while (true) {
            Thread.sleep(POLL_MS)
            val now = window.count("getScanStatus")
            val at = SystemClock.elapsedRealtime()
            if (now != polls) {
                polls = now
                lastChange = at
            }
            if (at - lastChange >= SCAN_QUIET_MS) break
            assertTrue("the scan status is still polled after ${SCAN_LIMIT_MS / 1000} s", at < deadline)
        }
        val sent = window.count("startScan")
        val summary = settings.ownSummaryOf(scan)
        val status = facts.any(App.getSubsonicClientInstance(false).mediaLibraryScanningClient.getScanStatus())?.scanStatus
        val outcome = when {
            polls > 0 -> "scanned and polled"
            summary == Ui.string(R.string.scan_requested) -> "answered ok, scan requested"
            isScanCountSummary(summary) -> "answered ok with a count, no scan running"
            summary == Ui.string(R.string.scan_failed) -> "answered with a failure"
            else -> "refused with a specific message"
        }
        measure("scan: startScan sent $sent, getScanStatus sent $polls, outcome \"$outcome\", summary \"${Ui.safe(summary).take(80)}\", count ${status?.count ?: "not sent"}")

        assertEquals("startScan sent", 1, sent)
        if (status != null) assertFalse("the server still scans after the polling stopped", status.isScanning)
        // The summary is never the row's own description once the row was tapped: a scan that ran says "Scan finished"
        // (with a count when the server sent one), a request with no status says "Scan requested", a refused sign-in
        // right says who may scan, and a server without the operation answers with a failure like any other.
        assertNotEquals("the row still shows its description after a scan was started", Ui.string(R.string.settings_scan_summary), summary)
        if (server == "nextcloud") {
            assertEquals("Nextcloud Music has no scan: the scan fails", Ui.string(R.string.scan_failed), summary)
            assertEquals("Nextcloud Music has no scan: nothing is polled", 0, polls)
        } else if (polls > 0) {
            // A scan ran: it ended on "Scan finished", with or without a count (a status with no count, LIB-001).
            val finished = Ui.string(R.string.scan_finished)
            val scanning = Ui.string(R.string.scan_running_no_count)
            assertTrue(
                "the summary of a scan is neither finished, scanning nor a count",
                summary == finished || summary == scanning || isScanCountSummary(summary),
            )
        } else {
            // Not polled: requested, or refused with the administrator message or the unsupported one; nothing is polled.
            assertNotEquals("the generic failure is not an answer for a refused scan", Ui.string(R.string.scan_failed), summary)
            val specific = listOf(R.string.scan_requested, R.string.scan_not_administrator, R.string.scan_unsupported)
                .map { Ui.string(it) }
            assertTrue("the summary of a scan that did not run is \"${Ui.safe(summary)}\"", summary in specific || isScanCountSummary(summary))
        }
        step("scan outcome \"$outcome\"")
    }

    // ==== FEAT-SET-03 =========================================================================================

    /**
     * FEAT-SET-03 (TC-SET-03-E): "Refresh library in the background" (on by default). On, the app holds a periodic job of
     * the system (WorkManager, every 24 h, over any network); the pass it runs reads the server (the starred items, the album
     * pages, the artists). Off, the job is cancelled; on again, it is back. The switch under it, "Only on Wi-Fi" (FEAT-SET-04),
     * changes the network the job needs and is disabled while the first switch is off.
     */
    @Test
    fun backgroundRefreshSwitchSchedulesAndCancelsThePeriodicJob() {
        startSignedIn()
        val work = WorkManager.getInstance(instrumentation.targetContext)
        fun states(): List<WorkInfo.State> =
            work.getWorkInfosForUniqueWork(WorkManagerSyncScheduler.PERIODIC).get().map { it.state }
        fun scheduled() = states().any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.RUNNING || it == WorkInfo.State.BLOCKED }
        // Whatever the case does, the switch ends where it was.
        cleanups += "the background refresh switch" to {
            App.getInstance().preferences.edit().putBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH, true).commit()
        }

        Ui.until("the periodic refresh to be scheduled at the start", Ui.SCREEN_TIMEOUT_MS) { scheduled() }
        val switchTitle = R.string.settings_library_background_refresh_title
        val wifiTitle = R.string.settings_library_background_refresh_unmetered_only_title
        val settings = SettingsRobot().open().openPage(R.string.settings_page_library_title)
        assertTrue("the background refresh is not on by default", settings.isSwitchOn(switchTitle))
        assertTrue("Only on Wi-Fi is disabled while the refresh is on", settings.isRowEnabled(wifiTitle))
        assertFalse("Only on Wi-Fi is on by default", settings.isSwitchOn(wifiTitle))

        // The job is the periodic refresh of the active server, over any network, every 24 hours.
        val periodic = work.getWorkInfosForUniqueWork(WorkManagerSyncScheduler.PERIODIC).get().first { it.state == WorkInfo.State.ENQUEUED }
        assertEquals("the network the refresh needs", NetworkType.CONNECTED, periodic.constraints.requiredNetworkType)
        val repeat = periodic.periodicityInfo ?: throw AssertionError("the refresh job is not a repeating one")
        assertEquals("the period of the refresh in hours", 24L, java.util.concurrent.TimeUnit.MILLISECONDS.toHours(repeat.repeatIntervalMillis))

        // What the job runs. WorkManager holds a periodic job back until its time window, so the pass is run the way the worker
        // runs it. The data the app loaded at its start is fresh (a time to live) and a fresh step asks nothing: the sync state is
        // forgotten first, as it is a day after the last run. The pass reads the starred items, the album pages and the artists.
        AppDatabase.getInstance().openHelper.writableDatabase.execSQL("DELETE FROM library_sync_state")
        val window = RequestLog.mark()
        val result = kotlinx.coroutines.runBlocking { LibraryGraph.syncRunner.run(provisioning.server!!.serverId) }
        val counts = window.counts()
        measure("one refresh pass: $result; requests ${listOf("getStarred2", "getScanStatus", "getAlbumList2", "getArtists").joinToString { "$it ${counts[it] ?: 0}" }}")
        assertEquals("the refresh pass", LibrarySyncRunner.RunResult.SUCCESS, result)
        assertTrue("the refresh asked for no album page", (counts["getAlbumList2"] ?: 0) >= 1)
        assertTrue("the refresh asked for no artist index", (counts["getArtists"] ?: 0) >= 1)
        assertTrue("the refresh asked for no starred items", (counts["getStarred2"] ?: 0) >= 1)
        step("refresh pass")

        // "Only on Wi-Fi" changes the network the job needs, and back.
        settings.toggleSwitch(wifiTitle)
        Ui.until("the job to need an unmetered network", Ui.SCREEN_TIMEOUT_MS) {
            work.getWorkInfosForUniqueWork(WorkManagerSyncScheduler.PERIODIC).get().any { it.state == WorkInfo.State.ENQUEUED && it.constraints.requiredNetworkType == NetworkType.UNMETERED }
        }
        settings.toggleSwitch(wifiTitle)
        Ui.until("the job to need any network again", Ui.SCREEN_TIMEOUT_MS) {
            work.getWorkInfosForUniqueWork(WorkManagerSyncScheduler.PERIODIC).get().any { it.state == WorkInfo.State.ENQUEUED && it.constraints.requiredNetworkType == NetworkType.CONNECTED }
        }
        step("wifi only")

        // Off: the job is cancelled and the Wi-Fi switch can no longer be set.
        settings.toggleSwitch(switchTitle)
        Ui.until("the setting to turn the refresh off", Ui.ACTION_TIMEOUT_MS) { !App.getInstance().preferences.getBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH, true) }
        Ui.until("the periodic refresh to be cancelled", Ui.SCREEN_TIMEOUT_MS) { !scheduled() }
        Ui.until("Only on Wi-Fi to be disabled", Ui.ACTION_TIMEOUT_MS) { !settings.isRowEnabled(wifiTitle) }
        step("off")

        // On again: the job is back.
        settings.toggleSwitch(switchTitle)
        Ui.until("the setting to turn the refresh on", Ui.ACTION_TIMEOUT_MS) { App.getInstance().preferences.getBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH, true) }
        Ui.until("the periodic refresh to be scheduled again", Ui.SCREEN_TIMEOUT_MS) { scheduled() }
        Ui.until("Only on Wi-Fi to be enabled", Ui.ACTION_TIMEOUT_MS) { settings.isRowEnabled(wifiTitle) }
        step("on again")
    }

    // ==== FEAT-SET-05 =========================================================================================

    /**
     * FEAT-SET-05 (TC-SET-05-E): "Allow adding duplicates to playlist" (off by default). Off, a song already in the playlist
     * is not added again: the app reads the playlist (`getPlaylist`), drops the song, says "All songs were skipped as
     * duplicates" and sends no `updatePlaylist`. On, the same add sends `updatePlaylist` and the server's playlist holds the
     * song twice (a server that keeps no duplicates ends the case as skipped, after the first half was checked).
     * The playlist is the case's own (`e2e-e017-<random>`), deleted at the end.
     */
    @Test
    fun allowPlaylistDuplicatesDecidesWhetherASongInThePlaylistIsAddedAgain() {
        provisioning.signIn(config)
        val song = songsOf(ALBUM_DUO).first()
        val playlistId = createPlaylist(tag, listOf(song))
        assertEquals("the playlist holds the song once", 1, playlistEntries(playlistId).size)
        launchApp()
        assertFalse("duplicates are allowed by default", Preferences.allowPlaylistDuplicates())

        // Off: the song is known to the playlist, so nothing is sent to change it.
        val page = SearchRobot().open().submit(ALBUM_DUO).openAlbum(ALBUM_DUO)
        page.waitForTrack(song.title!!)
        val first = RequestLog.mark()
        addToPlaylist(song.title!!, tag)
        Ui.await("the message that the song was skipped", By.text(Ui.string(R.string.playlist_chooser_dialog_toast_all_skipped)), Ui.SCREEN_TIMEOUT_MS)
        assertEquals("the playlist after the skipped add", 1, playlistEntries(playlistId).size)
        assertTrue("the app did not read the playlist to find duplicates", first.count("getPlaylist") >= 1)
        assertEquals("updatePlaylist sent for a duplicate", 0, first.count("updatePlaylist"))
        step("duplicate skipped")

        // On, from Settings > Playback (the gear is on the tabs' app bar: back to Home first).
        HomeRobot().open()
        val settings = SettingsRobot().open().openPage(R.string.settings_page_playback_title)
        assertFalse("the switch is on before it was turned on", settings.isSwitchOn(R.string.settings_allow_playlist_duplicates))
        settings.toggleSwitch(R.string.settings_allow_playlist_duplicates)
        Ui.until("the setting to turn on", Ui.ACTION_TIMEOUT_MS) { Preferences.allowPlaylistDuplicates() }
        settings.leave()

        val second = RequestLog.mark()
        SearchRobot().open().submit(ALBUM_DUO).openAlbum(ALBUM_DUO).waitForTrack(song.title!!)
        addToPlaylist(song.title!!, tag)
        Ui.await("the message that the song was added", By.text(Ui.string(R.string.action_feedback_added_to_playlist, tag)), Ui.SCREEN_TIMEOUT_MS)
        Ui.until("updatePlaylist to be sent", Ui.ACTION_TIMEOUT_MS) { second.count("updatePlaylist") >= 1 }
        var entries = 0
        Ui.until("the server to hold the song twice", Ui.SCREEN_TIMEOUT_MS) { playlistEntries(playlistId).size.also { entries = it } >= 2 }
        assertEquals("the playlist after the allowed add", 2, entries)
        step("duplicate added")
    }

    // ==== FEAT-SET-06 =========================================================================================

    /**
     * FEAT-SET-06 (TC-SET-06-E, UX-051): Settings > Streaming and data > Cache has three cover size settings, "Cover size in
     * lists", "Cover size on pages" and "Cover size in the player", each with High, Medium and Low, and on a fresh install
     * Low, Medium and Medium are chosen (the sizes 300, 500 and 500). A choice is kept: the page shows it again after it was
     * left and opened again, and the stored value is the one of the option. The sizes on the wire are E2E-012's
     * (`appliesTheImageSizeSettings`).
     */
    @Test
    fun coverSizeSettingsShowTheirDefaultsAndKeepTheChoice() {
        startSignedIn()
        val (high, medium, low) = instrumentation.targetContext.resources.getStringArray(R.array.pref_image_size_titles).toList()
        val list = R.string.settings_image_size_list
        val page = R.string.settings_image_size_page
        val player = R.string.settings_image_size_player

        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        for (row in listOf(list, page, player)) assertTrue("the row ${Ui.string(row)} is not on the page", runCatching { settings.scrollToRow(row) }.isSuccess)
        assertEquals("the default of the list size", low, settings.summaryOf(list))
        assertEquals("the default of the page size", medium, settings.summaryOf(page))
        assertEquals("the default of the player size", medium, settings.summaryOf(player))
        assertEquals(listOf(300, 500, 500), listOf(Preferences.getListImageSize(), Preferences.getPageImageSize(), Preferences.getPlayerImageSize()))
        for (row in listOf(list, page, player)) {
            assertEquals("the options of ${Ui.string(row)}", listOf(high, medium, low), settings.optionsOf(row))
        }
        step("defaults and options")

        // Another choice for each, kept after Settings was left and opened again.
        settings.pick(list, high)
        settings.pick(page, low)
        settings.pick(player, high)
        assertEquals(listOf(-1, 300, -1), listOf(Preferences.getListImageSize(), Preferences.getPageImageSize(), Preferences.getPlayerImageSize()))
        settings.leave()
        HomeRobot().waitForLoaded()
        val again = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        assertEquals("the list size after reopening", high, again.summaryOf(list))
        assertEquals("the page size after reopening", low, again.summaryOf(page))
        assertEquals("the player size after reopening", high, again.summaryOf(player))
        step("choice kept")

        // Back to the defaults through the page.
        again.pick(list, low)
        again.pick(page, medium)
        again.pick(player, medium)
        assertEquals(listOf(300, 500, 500), listOf(Preferences.getListImageSize(), Preferences.getPageImageSize(), Preferences.getPlayerImageSize()))
        again.leave()
    }

    // ==== FEAT-SET-07 =========================================================================================

    /**
     * FEAT-SET-07 (TC-SET-07-E): "Ignore tracks based on rating" (a seek bar, 0 to 4). Two songs of an artist are rated one
     * star on the server; with the minimum raised to three in Settings, the artist's Shuffle queues every song of the artist
     * except those two (songs with no rating are kept). The rating of the songs is put back at the end. Ampache cannot remove
     * a rating (F-11), so the case does not rate there.
     */
    @Test
    fun minimumStarRatingSetInSettingsLeavesLowRatedSongsOutOfAnArtistShuffle() {
        config.assumeOperationSupported("setRating")
        if (server == "ampache") {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "Ampache cannot remove a rating (F-11): the case rates songs of the shared dataset and could not put the rating back")
        }
        provisioning.signIn(config)
        val songs = songsOfArtist(ARTIST_QUARTZ)
        assertTrue("the artist has too few songs", songs.size >= 4)
        val low = songs.take(2)
        for (song in low) {
            val original = song.userRating ?: 0
            cleanups += "the rating of a song" to { api().mediaAnnotationClient.setRating(song.id, original).execute() }
            assertTrue("setRating failed", api().mediaAnnotationClient.setRating(song.id, 1).execute().isSuccessful)
        }
        val stored = api().browsingClient.getSong(low[0].id).execute().body()?.subsonicResponse?.song
        if (stored?.userRating != 1) {
            E2eRule.skip(E2eSkipCategory.UNSUPPORTED, "${config.server.displayName} did not keep the rating of the song (rating ${stored?.userRating})")
        }
        launchApp()

        // The default is "no minimum"; raise it to three with the seek bar.
        val minimum = R.string.settings_title_skip_min_star_rating
        val settings = SettingsRobot().open().openPage(R.string.settings_page_playback_title)
        assertEquals("the minimum rating at the start", 0, settings.seekBarValue(minimum))
        settings.setSeekBar(minimum, 3, 4)
        Ui.until("the setting to hold three", Ui.ACTION_TIMEOUT_MS) { Preferences.getMinStarRatingAccepted() == 3 }
        settings.leave()
        step("minimum 3")

        // The artist's Shuffle (a second shuffle after the first is not driven: FU-64).
        SearchRobot().open().submit(ARTIST_QUARTZ).waitForArtist(ARTIST_QUARTZ)
        longPressArtist(ARTIST_QUARTZ)
        tapMenuEntry("play_random_text_view")
        // The queue is what is checked, not the sound: the songs of this artist are short.
        PlayerRobot().waitForMiniPlayer()
        val playback = connectProbe()
        playback.waitFor("the artist's songs to be queued", QUEUE_TIMEOUT_MS) { it.itemCount >= songs.size - low.size }
        val queued = playback.queueOf().map { it.mediaId }
        assertTrue("a song rated one star is in the shuffle", low.none { it.id in queued })
        assertEquals("the shuffle is not the artist's songs above the minimum", songs.drop(low.size).map { it.id }.toSet(), queued.toSet())
        step("minimum 3: ${queued.size} of ${songs.size} songs queued")
    }

    // ==== FEAT-SET-08 =========================================================================================

    /**
     * FEAT-SET-08 (TC-SET-08-E): Settings > Home and lists > Sections shown has three switches, "Show podcast", "Show radio"
     * and "Show music directories", all on. On, Home has its Podcast and Radio tabs and asks for what they show
     * (`getPodcasts` or `getNewestPodcasts`, `getInternetRadioStations`: a server without the operation is asked again at each visit, and
     * says so); Library has its Music folders section. Off, Home is built without the tabs and sends none of those
     * requests, and Library has no Music folders section. A tab comes back with its switch.
     */
    @Test
    fun sectionsShownSwitchesRemoveTheHomeTabsAndTheirRequests() {
        val first = RequestLog.mark()
        startSignedIn()
        val podcastTab = By.pkg(Ui.packageName).text(Ui.string(R.string.home_section_podcast))
        val radioTab = By.pkg(Ui.packageName).text(Ui.string(R.string.home_section_radio))
        val folderSector = Ui.id("library_music_folder_sector")
        val libraryPage = Ui.id("fragment_library_nested_scroll_view")

        // On: both tabs, and the requests they make at the first visit; the Music folders section on Library.
        Ui.await("the Podcast tab of Home", podcastTab)
        Ui.await("the Radio tab of Home", radioTab)
        Ui.until("the Podcast tab's request to be sent", Ui.SCREEN_TIMEOUT_MS) { first.count("getPodcasts") + first.count("getNewestPodcasts") >= 1 }
        Ui.until("the Radio tab's request to be sent", Ui.SCREEN_TIMEOUT_MS) { first.count("getInternetRadioStations") >= 1 }
        LibraryRobot().open()
        Ui.scrollTo("the Music folders section", libraryPage, folderSector)
        step("all sections shown")

        // Off, one by one from Settings > Home and lists.
        val switches = listOf(R.string.settings_podcast, R.string.settings_radio, R.string.settings_music_directory)
        val settings = SettingsRobot().open().openPage(R.string.settings_page_home_lists_title)
        val visible = listOf(Preferences::isPodcastSectionVisible, Preferences::isRadioSectionVisible, Preferences::isMusicDirectorySectionVisible)
        for ((index, title) in switches.withIndex()) {
            assertTrue("the switch ${Ui.string(title)} is not on by default (stored: ${visible.map { it() }})", settings.isOn(title) && visible[index]())
            settings.flip(title)
            Ui.until("the switch ${Ui.string(title)} to turn off (stored: ${visible.map { it() }})", Ui.ACTION_TIMEOUT_MS) { !visible[index]() }
        }
        settings.leave()

        // Library has no Music folders section now.
        Ui.until("Library to show again", Ui.SCREEN_TIMEOUT_MS) { LibraryRobot().isShown() }
        assertTrue("the Music folders section is still on Library", runCatching { Ui.scrollTo("the Music folders section", libraryPage, folderSector, GONE_SCROLL_MS) }.isFailure)
        step("music folders hidden")

        // Home is built without the tabs and sends none of their requests.
        val second = RequestLog.mark()
        BottomBar.select(Tab.HOME)
        HomeRobot().waitForLoaded()
        Thread.sleep(QUIET_MS)
        assertFalse("the Podcast tab is shown with its section off", Ui.isShown(podcastTab))
        assertFalse("the Radio tab is shown with its section off", Ui.isShown(radioTab))
        val counts = second.counts()
        for (operation in listOf("getPodcasts", "getNewestPodcasts", "getInternetRadioStations")) {
            assertEquals("$operation sent with the tab off", 0, counts[operation] ?: 0)
        }
        step("tabs hidden: no podcast or radio request")

        // A tab comes back with its switch.
        val again = SettingsRobot().open().openPage(R.string.settings_page_home_lists_title)
        again.flip(R.string.settings_radio)
        Ui.until("the Radio switch to turn on", Ui.ACTION_TIMEOUT_MS) { Preferences.isRadioSectionVisible() }
        again.leave()
        HomeRobot().waitForLoaded()
        Ui.await("the Radio tab to come back", radioTab)
        assertFalse("the Podcast tab came back with the Radio switch", Ui.isShown(podcastTab))
        step("radio tab back")
    }

    // ==== FEAT-SET-12 =========================================================================================

    /**
     * FEAT-SET-12 (TC-SET-12-E): the account card at the top of Settings names the signed-in user, the server (the name and
     * the host and port) and that the app is online; the search bar finds a setting by its title and opens the page that
     * holds it, with the page and the section shown under each result; a search with no match says so. The three cover size
     * settings of UX-051 are found by "cover size", under Streaming and data.
     */
    @Test
    fun settingsMainListShowsTheAccountAndFindsASettingBySearch() {
        startSignedIn()
        val settings = SettingsRobot().open()

        // The account card.
        assertTrue("the account card names another user", config.user == settings.accountUser())
        assertEquals("the account status", Ui.string(R.string.settings_account_online), settings.accountStatus())
        val line = AccountFormat.serverLine(provisioning.options.serverName, config.serverUrl) { name, host -> Ui.string(R.string.settings_account_server_line, name, host) }
        assertTrue("the account card's server line is not the server's name and address", line == settings.accountServerLine())
        step("account card")

        // A search by title: "Scan library" is on Library and offline, in the Music library section.
        val scan = Ui.string(R.string.settings_scan_title)
        val search = SettingsSearchRobot().open().type(scan).waitForResult(scan)
        val breadcrumb = Ui.string(R.string.settings_page_library_title) + " › " + Ui.string(R.string.settings_section_music_library)
        assertEquals("where the result says the setting lives", breadcrumb, search.breadcrumbOf(scan))
        search.openResult(scan)
        Ui.until("the Library and offline page to open", Ui.ACTION_TIMEOUT_MS) { settings.toolbarTitle() == Ui.string(R.string.settings_page_library_title) }
        assertTrue("the page does not show the setting found", settings.isRowShown(R.string.settings_scan_title))
        step("search by title")
        settings.backToMainList()

        // The cover size settings of UX-051: three results, on Streaming and data.
        val sizes = SettingsSearchRobot().open().type("cover size")
        val titles = listOf(R.string.settings_image_size_list, R.string.settings_image_size_page, R.string.settings_image_size_player).map { Ui.string(it) }
        for (title in titles) sizes.waitForResult(title)
        for (title in titles) {
            assertTrue("the result $title is not under Streaming and data", sizes.breadcrumbOf(title).startsWith(Ui.string(R.string.settings_page_streaming_title)))
        }
        step("search finds the cover sizes")

        // No match.
        val nothing = "zzqx-${tag.takeLast(4)}"
        sizes.type(nothing)
        sizes.waitForStatus(Ui.string(R.string.settings_search_no_match, nothing))
        assertTrue("a result is shown for a query that matches nothing", sizes.resultTitles().isEmpty())
        step("search with no match")
        Ui.back()
        settings.leave()
    }

    // ==== Transcoding lists ====================================================================================

    /**
     * The transcoding lists of Settings > Streaming and data > Quality (the settings of FEAT-MEDIA-02 and 03): the format
     * and the maximum bitrate for Wi-Fi and for mobile data. Each list offers the formats of the app's arrays that the active
     * server produces (MEDIA-006), "Original" is chosen at the start (the bitrate rows are then disabled and say "Not used with Original"), "Server default" is the bitrate once a format is chosen, and a choice is kept. The stream address of a song played now carries the chosen
     * `format` and `maxBitRate` of the network the emulator is on (Wi-Fi opus 64, mobile mp3 128 here), as the app's own
     * transport check reads them. Whether the server then transcodes is not asked (the media suite checks playback).
     */
    @Test
    fun transcodingListsOfferTheFormatsAndBitratesAndTheStreamFollowsThem() {
        startSignedIn()
        val resources = instrumentation.targetContext.resources
        val wifiFormat = R.string.settings_audio_transcode_format_wifi
        val wifiRate = R.string.settings_max_bitrate_wifi
        val mobileFormat = R.string.settings_audio_transcode_format_mobile
        val mobileRate = R.string.settings_max_bitrate_mobile
        // Since MEDIA-006 the lists offer only the formats the active server produces (TranscodeFormats), in the order of the
        // arrays: the expected titles are those of the offered values, so a server with no Flac does not offer it.
        val offered = offeredFormats()
        val allFormatValues = resources.getStringArray(R.array.audio_transcode_format_wifi_list_values).toList()
        val allFormatTitles = resources.getStringArray(R.array.audio_transcode_format_wifi_list_titles).toList()
        val formatTitles = allFormatValues.indices.filter { allFormatValues[it] in offered }.map { allFormatTitles[it] }
        val rateTitles = resources.getStringArray(R.array.max_bitrate_wifi_list_titles).toList()
        assertEquals("the mobile formats are the Wi-Fi formats", allFormatTitles, resources.getStringArray(R.array.audio_transcode_format_mobile_list_titles).toList())
        assertEquals("the first format is the original file", "raw", allFormatValues.first())
        assertEquals("the original file is always offered, first", allFormatTitles.first(), formatTitles.first())

        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        assertEquals("the Wi-Fi format at the start", formatTitles.first(), settings.summaryOf(wifiFormat))
        assertEquals("the mobile format at the start", formatTitles.first(), settings.summaryOf(mobileFormat))
        // While a format is Original its bitrate does nothing, so the row is disabled and says so.
        val notUsed = resources.getString(R.string.settings_bitrate_not_used_with_original)
        assertEquals("the Wi-Fi bitrate at the start", notUsed, settings.summaryOf(wifiRate))
        assertEquals("the mobile bitrate at the start", notUsed, settings.summaryOf(mobileRate))
        assertFalse("the Wi-Fi bitrate row is enabled with Original", settings.isRowEnabled(wifiRate))
        assertFalse("the mobile bitrate row is enabled with Original", settings.isRowEnabled(mobileRate))
        assertEquals("the Wi-Fi formats", formatTitles, settings.optionsOf(wifiFormat))
        assertEquals("the mobile formats", formatTitles, settings.optionsOf(mobileFormat))
        step("defaults and format options")

        // Opus where the server produces it, else MP3 (stock Ampache offers MP3 only); MP3 for mobile data everywhere.
        val wifiChoice = if ("opus" in offered) "opus" else "mp3"
        val opus = allFormatTitles[allFormatValues.indexOf(wifiChoice)]
        val mp3 = allFormatTitles[allFormatValues.indexOf("mp3")]
        val sixtyFour = rateTitles[resources.getStringArray(R.array.max_bitrate_wifi_list_values).indexOf("64")]
        val mobileRates = resources.getStringArray(R.array.max_bitrate_mobile_list_titles).toList()
        val oneTwentyEight = mobileRates[resources.getStringArray(R.array.max_bitrate_mobile_list_values).indexOf("128")]
        settings.pick(wifiFormat, opus)
        settings.pick(mobileFormat, mp3)
        // With a format chosen each bitrate row comes back, at "Server default", and offers its list.
        assertTrue("the Wi-Fi bitrate row is disabled with $opus", settings.isRowEnabled(wifiRate))
        assertTrue("the mobile bitrate row is disabled with $mp3", settings.isRowEnabled(mobileRate))
        assertEquals("the Wi-Fi bitrate once a format is chosen", rateTitles.first(), settings.summaryOf(wifiRate))
        assertEquals("the mobile bitrate once a format is chosen", mobileRates.first(), settings.summaryOf(mobileRate))
        assertEquals("the Wi-Fi bitrates", rateTitles, settings.optionsOf(wifiRate))
        assertEquals("the mobile bitrates", mobileRates, settings.optionsOf(mobileRate))
        settings.pick(wifiRate, sixtyFour)
        settings.pick(mobileRate, oneTwentyEight)
        assertEquals(listOf(wifiChoice, "64", "mp3", "128"), listOf(
            Preferences.getAudioTranscodeFormatWifi(), Preferences.getMaxBitrateWifi(),
            Preferences.getAudioTranscodeFormatMobile(), Preferences.getMaxBitrateMobile(),
        ))
        settings.leave()
        HomeRobot().waitForLoaded()
        val again = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        assertEquals("the Wi-Fi format after reopening", opus, again.summaryOf(wifiFormat))
        assertEquals("the Wi-Fi bitrate after reopening", sixtyFour, again.summaryOf(wifiRate))
        assertEquals("the mobile format after reopening", mp3, again.summaryOf(mobileFormat))
        assertEquals("the mobile bitrate after reopening", oneTwentyEight, again.summaryOf(mobileRate))
        again.leave()
        step("choice kept")

        // A song played now streams with the choice of the network in use.
        val page = SearchRobot().open().submit(ALBUM_DUO).openAlbum(ALBUM_DUO)
        val title = songsOf(ALBUM_DUO).first().title!!
        page.playTrack(title)
        PlayerRobot().waitForMiniPlayer().waitForTitle(title)
        val playback = connectProbe()
        val (format, bitrate) = playback.currentTranscoding()
        assertNotNull("the playing item carries no address", format)
        assertEquals("the format of the stream is not the app's choice for this network", MusicUtil.getTranscodingFormatPreference(), format)
        assertEquals("the bitrate of the stream is not the app's choice for this network", MusicUtil.getBitratePreference(), bitrate)
        assertTrue("the stream asks for a format that is neither choice ($format $bitrate)", (format == wifiChoice && bitrate == "64") || (format == "mp3" && bitrate == "128"))
        step("stream asks for $format at $bitrate")
    }

    // ==== Server log export ====================================================================================

    /**
     * Diagnostics (Settings > About > Troubleshooting): with "Record server errors" on, an error the server returns is
     * recorded, and the exported log (the file the Export row hands to the share sheet) names the request and the result but
     * holds no credential: not the secret, not the user's name, none of the address parameters `u=`, `p=`, `t=`, `s=`, and no
     * address with a query. The share sheet itself is a manual check (MAN-SRV-18): the Export row is tapped and the system's
     * chooser is closed.
     */
    @Test
    fun serverLogExportHoldsNoCredential() {
        startSignedIn()
        // A known state first: this case ran after others and timed out waiting for the About page, and passed alone.
        // Whatever an earlier case left in front of the app (the share sheet of a former run, a Settings page that is
        // still open) goes away, and the app is on Home before Settings is opened.
        repeat(3) {
            if (Ui.device.currentPackageName != Ui.packageName) Ui.back()
        }
        val leftover = SettingsRobot()
        if (leftover.isOpen()) leftover.close()
        HomeRobot().waitForLoaded()
        val settings = SettingsRobot().open()
        // The tap on the row can land while the list is still settling after the scroll, and then no page opens: the row
        // is found and tapped again before the wait for the page is given up.
        val about = R.string.settings_page_about_title
        var opened = false
        for (attempt in 1..3) {
            settings.tapRow(about)
            opened = runCatching {
                Ui.until("the Settings page About", Ui.ACTION_TIMEOUT_MS) { settings.toolbarTitle() == Ui.string(about) }
            }.isSuccess
            if (opened) break
            settings.scrollToRow(R.string.settings_search_hint)
        }
        assertTrue("the Settings page About did not open", opened)
        assertFalse("the server log is on by default", settings.isSwitchOn(R.string.settings_server_log_title))
        cleanups += "the server log" to { com.gesaracino.cithara.diagnostics.ServerLog.clear() }
        settings.toggleSwitch(R.string.settings_server_log_title)
        Ui.until("the log to turn on", Ui.ACTION_TIMEOUT_MS) { Preferences.isServerLogEnabled() }

        // The server answers an error to a request of the app, through its own client: it is recorded.
        api().browsingClient.getAlbum("$tag-no-such-album").execute()
        Ui.until("the error to be recorded", SCREEN_LONG_MS) { settings.summaryOf(R.string.settings_server_log_export_title).startsWith("1 ") }

        // Export from the row: the system's chooser opens (closed again with Back).
        settings.tapRow(R.string.settings_server_log_export_title)
        Ui.until("the share sheet to open", Ui.ACTION_TIMEOUT_MS) { Ui.device.currentPackageName != Ui.packageName || !settings.isOpen() }
        Ui.back()
        Ui.until("the app to be in front again", Ui.ACTION_TIMEOUT_MS) { settings.isOpen() }

        // The file the app exports holds no credential.
        val exported = exportedLog()
        assertTrue("the exported log is empty", exported.isNotBlank())
        assertFalse("the exported log holds the secret", exported.contains(config.secret))
        assertFalse("the exported log holds the user name", exported.contains(config.user))
        for (parameter in listOf("u=", "p=", "t=", "s=", "token=", "password=")) {
            assertFalse("the exported log holds a $parameter parameter", Regex("[?&]" + Regex.escape(parameter)).containsMatchIn(exported))
        }
        assertFalse("the exported log holds an address with a query", Regex("https?://\\S+\\?\\S+").containsMatchIn(exported))
        step("export without credential (${exported.lines().size} lines)")

        // Turn it off again (with an entry the app asks first).
        settings.toggleSwitch(R.string.settings_server_log_title)
        settings.waitForStopRecordingQuestion().answerStopRecording(turnOff = true)
        Ui.until("the log to turn off", Ui.ACTION_TIMEOUT_MS) { !Preferences.isServerLogEnabled() }
        settings.leave()
    }

    /**
     * The formats the app offers for the signed-in server, from its stored profile (the production path): waits until the app
     * has learnt the server's type, which the first start does with a `ping`.
     */
    private fun offeredFormats(): Set<String> {
        val id = Preferences.getServerId().orEmpty()
        val store = ServerProfileStore()
        val end = android.os.SystemClock.elapsedRealtime() + 30_000
        while (store.get(id).type.isNullOrBlank()) {
            if (android.os.SystemClock.elapsedRealtime() > end) throw AssertionError("the app did not learn the type of the server in 30 s: its offer of formats is not known")
            Thread.sleep(500)
        }
        return TranscodeFormats.offeredForActiveServer()
    }

    /** The text the app exports for the share sheet, through the app's own exporter. */
    private fun exportedLog(): String {
        var text: String? = null
        val done = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            com.gesaracino.cithara.diagnostics.ServerLog.export { file ->
                text = file?.readText()
                done.countDown()
            }
        }
        assertTrue("the export did not finish", done.await(SCREEN_LONG_MS, java.util.concurrent.TimeUnit.MILLISECONDS))
        return text ?: throw AssertionError("the app could not write the export")
    }

    // ==== Helpers ==============================================================================================

    private fun startSignedIn() {
        provisioning.signIn(config)
        launchApp()
    }

    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
    }

    private fun connectProbe(): PlaybackProbe {
        probe?.let { return it }
        return PlaybackProbe(instrumentation).also {
            probe = it
            it.connect()
        }
    }

    private fun api() = App.getSubsonicClientInstance(false)

    private fun albumNamed(name: String) = facts.albumNamed(name)

    /** The songs of the album with this title, in play order. */
    private fun songsOf(album: String): List<Child> =
        facts.songsOf(albumNamed(album).id ?: throw AssertionError("the album has no id")).sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 }))

    /** Every song of the artist's albums (the artist page's shuffle reads these). */
    private fun songsOfArtist(name: String): List<Child> {
        val artistId = facts.artistNamed(name).id ?: throw AssertionError("the artist has no id")
        val albums = api().browsingClient.getArtist(artistId).execute().body()?.subsonicResponse?.artist?.albums.orEmpty()
        return albums.flatMap { facts.songsOf(it.id ?: throw AssertionError("an album of the artist has no id")) }.distinctBy { it.id }.sortedBy { it.id }
    }

    /** Creates a playlist named [name] with [songs] on the server and deletes it in [tearDown]. Returns its id. */
    private fun createPlaylist(name: String, songs: List<Child>): String {
        val created = api().playlistClient.createPlaylist(null, name, ArrayList(songs.map { it.id })).execute()
        val id = created.body()?.subsonicResponse?.playlist?.id
            ?: throw AssertionError("the server did not answer the playlist it created (HTTP ${created.code()})")
        cleanups += "the playlist" to { api().playlistClient.deletePlaylist(id).execute() }
        return id
    }

    private fun playlistEntries(id: String): List<Child> =
        api().playlistClient.getPlaylist(id).execute().body()?.subsonicResponse?.playlist?.entries.orEmpty()

    /** From an album page: long press the song, "Add to a playlist", choose the playlist. */
    private fun addToPlaylist(song: String, playlist: String) {
        openSongMenu(song)
        tapMenuEntry("add_to_playlist_text_view")
        PlaylistChooserRobot.choose(playlist)
    }

    private fun longPressArtist(name: String) {
        // The row's more button (the one level with the name) opens the same menu as a long press.
        val title = Ui.await("the artist \"$name\"", Ui.id("artist_name_text_view", name))
        val level = title.visibleBounds.centerY()
        val more = Ui.device.findObjects(Ui.id("artist_more_button")).minByOrNull { kotlin.math.abs(it.visibleBounds.centerY() - level) }
            ?: Ui.fail("the row of the artist has no more button")
        more.click()
        if (!Ui.appears(Ui.id("play_random_text_view"), Ui.ACTION_TIMEOUT_MS)) title.longClick()
        Ui.await("the artist menu", Ui.id("play_random_text_view"))
    }

    private fun step(text: String) = reportE2e("e017", "$server step $text ok (sdk ${android.os.Build.VERSION.SDK_INT})")

    private fun measure(text: String) = reportE2e("e017", "$server measure $text")

    /**
     * True when [summary] is exactly one of the scan count messages ("Scan finished: 12 songs", "Scanning: counting 12
     * songs"), not just any text with a digit in it.
     */
    private fun isScanCountSummary(summary: String): Boolean {
        val count = Regex("\\d+").find(summary)?.value?.toIntOrNull() ?: return false
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        return listOf(R.plurals.settings_scan_finished_plural, R.plurals.settings_scan_result_plural)
            .any { resources.getQuantityString(it, count, count) == summary }
    }

    private companion object {
        const val ALBUM_DUO = "Two Windows"
        const val ARTIST_QUARTZ = "The Quartz Ensemble"

        const val SCAN_LIMIT_MS = 180_000L
        const val SCAN_QUIET_MS = 6_500L
        const val POLL_MS = 2_000L
        const val QUEUE_TIMEOUT_MS = 30_000L
        const val QUIET_MS = 6_000L
        const val GONE_SCROLL_MS = 12_000L
        const val SCREEN_LONG_MS = 30_000L
    }
}
