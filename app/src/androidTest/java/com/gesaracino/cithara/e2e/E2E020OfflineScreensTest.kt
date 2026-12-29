package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.AlertButtons
import com.gesaracino.cithara.e2e.screens.Airplane
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.ArtistRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.DownloadEntries
import com.gesaracino.cithara.e2e.screens.DownloadStore
import com.gesaracino.cithara.e2e.screens.FaultProxy
import com.gesaracino.cithara.e2e.screens.HomePart
import com.gesaracino.cithara.e2e.screens.HomeParts
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.HomeTabs
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.Messages
import com.gesaracino.cithara.e2e.screens.OfflineRobot
import com.gesaracino.cithara.e2e.screens.Pages
import com.gesaracino.cithara.e2e.screens.PodcastTabRobot
import com.gesaracino.cithara.e2e.screens.ProxyRule
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.SectionShows
import com.gesaracino.cithara.e2e.screens.ServerFacts
import com.gesaracino.cithara.e2e.screens.ServerOutage
import com.gesaracino.cithara.e2e.screens.Shell
import com.gesaracino.cithara.e2e.screens.ShareEntries
import com.gesaracino.cithara.e2e.screens.StatusChip
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.appText
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.screens.tapScrolled
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.activity.MainActivity
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E-020: the offline screens and messages, on a device. The real app, driven through UI Automator on the emulator against
 * the live test server of the run, in each fault the offline UX plan (OUX-4.01) names. Every text is asserted by its string
 * resource, never as typed text, so a reworded message breaks the case that pins it and nothing else.
 *
 * | Test | Plan item, findings |
 * |---|---|
 * | [aSectionNeverOpenedSaysNothingIsSavedWhenTheAppStartsOffline] | saved / never-opened / known-empty sections (RUN-03, TST-04) |
 * | [aSavedSectionKeepsItsItemsWhenTheAppStartsOffline] | the same: a saved section shows its items |
 * | [aKnownEmptySectionSaysNoContentWhenTheAppStartsOffline] | the same: a known-empty section says "No content" (RUN-03) |
 * | [folderBrowsingKeepsWhatWasOpenedAndLeavesNoBlankPageOffline] | folder browsing offline (OTH-02) |
 * | [thePodcastTabKeepsWhatWasLoadedWhenTheAppStartsOffline] | the Podcast tab offline (OTH-01); skipped on a server without podcasts |
 * | [aSearchOfflineFindsASongDownloadedBefore] | offline search over downloads (OTH-03) |
 * | [theStarredArtistsListOpenedOfflineIsNeverBlank] | the Starred artists list page offline (SCR-11) |
 * | [homeSaysLoadingWhileTheServerIsSlow] | "Loading…" under latency, Home (F4; TST-07) |
 * | [anAlbumPageSaysLoadingWhileItsTracksAreSlow] | "Loading…" under latency, a never-opened album page (F4; SCR-12, RT-20) |
 * | [oneStalledEndpointDoesNotTurnTheAppOffline] | one stalled endpoint (F5; CON-02, RT-21, TST-07) |
 * | [aGatewayErrorShowsTheServerProblemChip] | a 502 answer (F6 standing in for F9; CON-08, TST-06) |
 * | [refusedCredentialsAskForASignInAndTheChangeWaitingIsSentAfterwards] | credentials refused (F7; CON-06, SYN-01, TST-08) |
 * | [anInstantMixOfflineGivesOneMessage] | action messages offline (SCR-04, TST-14) |
 * | [aShareOfflineGivesOneMessage] | the same; skipped on a server without sharing |
 * | [creatingAPlaylistOfflineGivesOneMessage] | the same (SYN-01) |
 * | [anUnlikeOfflineGivesOneMessage] | the same |
 * | [aPullToRefreshOfflineGivesOneMessage] | the same |
 * | [theChipClearsByItselfWhenTheNetworkReturns] | recovery without a tap after a read failed in the outage (CON-01, TST-02) |
 * | [aPullOnAnotherTabBringsTheAppBackOnceTheServerIsBack] | server refused, pull, server back, pull on another tab: the chip clears (CON-04, RT-18) |
 *
 * **Faults.** The device's network goes with airplane mode ([Airplane], F1). The server alone goes with an iptables rule
 * that answers the app's connections with a reset ([ServerOutage], F2); both are the ones of E2E015. The cases that need a
 * server that answers badly (latency, one stalled endpoint, a 502, a refused sign-in) go through the **fault proxy**
 * (`tools/api-compat/faultproxy`, F4 to F7): it runs on the host (`run-e2e.sh <server> <serial> --fault-proxy --class ...`
 * starts it with the server of the run as its upstream), the case sends its rules to the control port at 10.0.2.2:4598
 * ([FaultProxy]) and puts in the emulator's NAT rule that sends the app's traffic for the server's port to it (the rule of
 * `emulator-rules.sh nat-on`), so the app keeps its configured address. A case that needs the proxy skips with the reason
 * `needs configuration` when the proxy is not running. Rules, NAT rule, outage rule and airplane mode are all taken out in
 * [tearDown] and in the case's own `finally`, also when the case fails.
 *
 * **Deviations from the plan's wording** (decisions of the orchestrator, 2026-12-04):
 * - A 502 from the reverse proxy with its upstream stopped (F9) is stood in for by the fault proxy's `status: 502` on every
 *   endpoint: no container is stopped.
 * - "Credentials changed on a Docker server" is stood in for by the fault proxy's `subsonic_error: 40` on every endpoint: **no
 *   password is changed on any server**, so no admin API call exists in this class. The case checks "Sign in needed", lifts the
 *   rule, checks that the chip clears after the next authenticated answer (the user's "Try again" probe), and that a like
 *   made meanwhile reaches the server.
 * - **Latency (F4).** Home is checked under a delay of [SLOW_MS] on **every** endpoint (the sections say "Loading…", then end
 *   loaded, no chip). The album page is checked under the same delay on `getAlbum` **only** (a rule with `match`): the search that
 *   leads to the page would otherwise take 8 s too. The page must say "Loading…" on its track area while it waits, then show its
 *   tracks, with no chip. No other list page is checked under latency.
 * - **Stalled endpoint (F5).** The stall is on `getAlbum` only; the watch is [STALL_WATCH_MS] (the app's 30 s read timeout plus
 *   20 s). Asserted: no chip throughout, offline mode off at the end, the page in its failed state, Home and Library loading.
 *   The number of `ping` requests is not read (the proxy's control port has no counters).
 * - **Starred artists page (SCR-11)** is opened offline after Home was loaded online, with the account's own starred artists (none
 *   is starred or unstarred); it must show rows, "No content" or the offline sentence. A page with no state view is the failure.
 * - **Recovery.** CON-01's trigger (a failed read during the outage) is sent by the test through the app's own client, as no
 *   screen action fails offline by itself; CON-04's two pulls are real pulls, with the server refused by [ServerOutage] (F2).
 * - Airplane mode is switched only on an emulator ([Airplane.requireEmulator] skips the case on any other device, as
 *   recorded as `not applicable`).
 *
 * **State.** Every case provisions the account of the run (no sign-in screen). [tearDown] closes the screens, resets the app
 * (the outbox is emptied **before** the network comes back, so a change made offline is never delivered behind the case's
 * back), then takes out every rule and puts back what the case changed on the server (a star, a playlist made by the case,
 * named `e2e-e020-<random>`).
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh ... --fault-proxy`.
 */
@OfflineSuite
@RunWith(AndroidJUnit4::class)
class E2E020OfflineScreensTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val facts = ServerFacts()

    /** What the case made on the server or changed on the device, undone in reverse order when it ends (the network is back by then). */
    private val cleanups = ArrayList<() -> Unit>()

    private val server: String get() = e2e.config.server.name
    private val serverDisplay: String get() = e2e.config.server.displayName
    private val serverName: String get() = provisioning.server?.serverName ?: PROVISIONED_NAME
    private val outage by lazy { ServerOutage(e2e.config.server.port) }
    private val proxy by lazy { FaultProxy(e2e.config.server.port) }
    private val client get() = App.getSubsonicClientInstance(false)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /**
     * Whatever the previous case left on the device's network (a failed case, a teardown that did not run or timed out) is taken
     * out before this case starts, so one failed case cannot break the ones after it. Nothing is printed when the state is clean.
     */
    @Before
    fun cleanNetworkState() {
        val found = ArrayList<String>()
        runCatching { if (proxy.isRouted()) found += "the fault proxy's NAT rule" }
        runCatching { proxy.end() }
        if (Shell.hasRoot()) {
            runCatching { if (outage.isBlocking) found += "the server outage rule" }
            runCatching { outage.stop() }
        }
        runCatching {
            if (Airplane.isOn()) {
                found += "airplane mode"
                Airplane.disable()
                Airplane.awaitValidated(Airplane.NETWORK_BACK_MS)
            }
        }
        if (found.isNotEmpty()) reportE2e("e020", "leftover from the previous case: ${found.joinToString()}; removed")
    }

    @After
    fun tearDown() {
        runCatching { scenario?.close() }
        scenario = null
        // The app first: its outbox is emptied while the network is still away, so nothing queued by the case is delivered.
        if (provisioning.server != null) runCatching { StateReset(provisioning).reset(forgetServerProfile = true) }
        // Then every fault, the proxy's rules before its NAT rule.
        runCatching { proxy.end() }
        if (Shell.hasRoot()) runCatching { outage.stop() }
        runCatching { if (Airplane.isOn()) Airplane.disable() }
        runCatching { Airplane.awaitValidated(Airplane.NETWORK_BACK_MS) }
        runCatching { runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) } }
        // Every cleanup runs; a failed one is reported at the end, never swallowed (a star left on the server changes the next case).
        val failures = ArrayList<String>()
        for ((index, cleanup) in cleanups.asReversed().withIndex()) {
            try {
                cleanup()
            } catch (e: Throwable) {
                failures += "cleanup ${index + 1} of ${cleanups.size} (${e.javaClass.simpleName})"
            }
        }
        cleanups.clear()
        runCatching { provisioning.restore() }
        check(failures.isEmpty()) { "the case could not put back what it changed on the server: ${failures.joinToString()}" }
    }

    // ==== Saved, never-opened and known-empty sections ==========================================================

    /**
     * A section that was never loaded says "You're offline, and nothing is saved on your device yet": the app starts with the
     * server closed to it, from a state with nothing saved. Home's three starred sections and the Library tab's Albums say it.
     */
    @Test
    fun aSectionNeverOpenedSaysNothingIsSavedWhenTheAppStartsOffline() {
        requireRoot()
        signInWithRetry()
        // Independent of the cases before it: whatever they left saved (starred songs, a synced catalogue, a sync still
        // running in the process) is cleared, so that nothing of the account was ever opened.
        StateReset(provisioning).reset()
        outage.start()
        launchApp()
        OfflineRobot.awaitChip()
        val nothingSaved = Ui.string(R.string.section_offline_nothing_saved)
        for (part in listOf(HomePart.STARRED_TRACKS, HomePart.STARRED_ALBUMS, HomePart.STARRED_ARTISTS)) {
            HomeParts.scrollTo(part)
            Ui.until("the Home section ${part.name} to say nothing is saved", Ui.ACTION_TIMEOUT_MS) { HomeParts.shows(part) == SectionShows.OFFLINE }
        }
        LibraryRobot().open()
        Ui.until("the Library tab's Albums to say nothing is saved", Ui.ACTION_TIMEOUT_MS) {
            Ui.device.findObject(Ui.id("album_notice"))?.text == nothingSaved
        }
        step("never-opened sections offline")
    }

    /** A section that was loaded keeps its items when the app starts offline: the Library tab's Albums, and an album page opened from it. */
    @Test
    fun aSavedSectionKeepsItsItemsWhenTheAppStartsOffline() {
        requireRoot()
        startApp()
        HomeRobot().waitForLoaded()
        LibraryRobot().open().waitForAlbumRows()
        waitForLibraryCache()
        outage.start()
        scenario?.close()
        launchApp()
        OfflineRobot.awaitChip()
        LibraryRobot().open().waitForAlbumRows()
        assertFalse(
            "the Albums section of the Library tab says nothing is saved although its albums are saved",
            Ui.device.findObject(Ui.id("album_notice"))?.text == Ui.string(R.string.section_offline_nothing_saved),
        )
        step("saved section offline")
    }

    /**
     * A section whose last load was an empty answer says "No content" offline, not the offline sentence (RUN-03). The section is
     * whichever of Home's three starred sections the account has nothing in; without one the case is not applicable.
     */
    @Test
    fun aKnownEmptySectionSaysNoContentWhenTheAppStartsOffline() {
        requireRoot()
        signInWithRetry()
        val starred = facts.ok("getStarred2", client.albumSongListClient.getStarred2()).starred2
        val part = when {
            starred?.songs.orEmpty().isEmpty() -> HomePart.STARRED_TRACKS
            starred?.albums.orEmpty().isEmpty() -> HomePart.STARRED_ALBUMS
            starred?.artists.orEmpty().isEmpty() -> HomePart.STARRED_ARTISTS
            else -> E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the account of $serverDisplay has starred songs, albums and artists: no section is known to be empty")
        }
        launchApp()
        ensureOnline()
        assertEquals("the section does not say \"No content\" online", SectionShows.EMPTY, HomeParts.settled(part))

        outage.start()
        scenario?.close()
        launchApp()
        OfflineRobot.awaitChip()
        HomeParts.scrollTo(part)
        Ui.until("the Home section ${part.name} to say \"No content\" offline", Ui.ACTION_TIMEOUT_MS) { HomeParts.shows(part) == SectionShows.EMPTY }
        step("known-empty section offline: ${part.name}")
    }

    // ==== Folder browsing and the Podcast tab offline ===========================================================

    /**
     * Folder browsing offline (OTH-02). A folder, its artist entry and the entry's folders are opened online. Offline, the same
     * pages open from what was saved; a folder that was not opened shows its rows or the offline sentence, never a blank page.
     */
    @Test
    fun folderBrowsingKeepsWhatWasOpenedAndLeavesNoBlankPageOffline() {
        requireRoot()
        e2e.config.assumeOperationSupported("getMusicDirectory")
        e2e.config.assumeOperationSupported("getIndexes")
        startApp()
        val folderName = facts.musicFolders().firstOrNull { folder -> folderHasEntry(folder.id!!, FOLDER_ARTIST) }?.name
            ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "$serverDisplay lists no folder '$FOLDER_ARTIST' in its folder index")
        openFolderEntry(folderName)
        Ui.await("the album folder of the artist", Ui.id("music_directory_title_text_view", FOLDER_ALBUM))

        outage.start()
        scenario?.close()
        launchApp()
        OfflineRobot.awaitChip()
        openFolderEntry(folderName)
        Ui.tap("the album folder", Ui.id("music_directory_title_text_view", FOLDER_ALBUM))
        // The entry page and the folder page share one layout and the entry page also lists other rows: wait until the entry's
        // own row of the folder has gone, so that the page before can never satisfy the check below (P4-J-08).
        Ui.awaitGone("the entry page's row of the album folder (the folder page to replace the entry page)", Ui.id("music_directory_title_text_view", FOLDER_ALBUM), Ui.SCREEN_TIMEOUT_MS)
        val message = Ui.id("directory_message_text_view")
        Ui.until("the album folder to show its files or the offline sentence", Ui.SCREEN_TIMEOUT_MS) {
            Ui.isShown(message) || Ui.textsOf(Ui.id("music_directory_title_text_view")).any { it != FOLDER_ALBUM }
        }
        if (Ui.isShown(message)) {
            assertEquals("the unopened folder's message", Ui.string(R.string.section_offline_nothing_saved), Ui.textOf("the folder's message", message))
        }
        step("folder browsing offline")
    }

    /**
     * The Podcast tab offline (OTH-01): whatever the tab showed online (channels, or "No podcasts yet" for a server that really has
     * none) it shows again when the app starts offline, and never the offline sentence or a failure. Skipped on a server without
     * podcasts.
     */
    @Test
    fun thePodcastTabKeepsWhatWasLoadedWhenTheAppStartsOffline() {
        requireRoot()
        e2e.config.assumeOperationSupported("getPodcasts")
        startApp()
        PodcastTabRobot().open()
        val settled = setOf(PodcastShows.CHANNELS, PodcastShows.EMPTY, PodcastShows.NOTHING_SAVED, PodcastShows.FAILED)
        var online = PodcastShows.LOADING
        Ui.until("the Podcast tab to settle online", Ui.SCREEN_TIMEOUT_MS) { podcastShows().also { online = it } in settled }
        assertTrue("the Podcast tab did not load online (it shows $online)", online == PodcastShows.CHANNELS || online == PodcastShows.EMPTY)

        outage.start()
        scenario?.close()
        launchApp()
        OfflineRobot.awaitChip()
        PodcastTabRobot().open()
        // OUX-2.06: a channel list that was loaded is shown again; an empty answer is not remembered as "no podcasts" (the server
        // may have some it did not show), so offline the tab says nothing is saved, never "No podcasts yet", with no Hide tab.
        val expectedOffline = if (online == PodcastShows.CHANNELS) PodcastShows.CHANNELS else PodcastShows.NOTHING_SAVED
        Ui.until("the Podcast tab to show $expectedOffline offline (it showed $online online)", Ui.SCREEN_TIMEOUT_MS) { podcastShows() == expectedOffline }
        assertFalse("the Podcast tab shows \"No podcasts yet\" offline", podcastShows() == PodcastShows.EMPTY)

        // The server is back: its own answer shows again, with no tap on the tab.
        outage.stop()
        runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
        Ui.until("the Podcast tab to show the server's answer again ($online)", Ui.SCREEN_TIMEOUT_MS) { podcastShows() == online }
        step("podcast tab offline: $expectedOffline, back to $online")
    }

    // ==== Offline search ========================================================================================

    /** A song is downloaded online; offline, searching for its title finds it (OTH-03). */
    @Test
    fun aSearchOfflineFindsASongDownloadedBefore() {
        requireRoot()
        startApp()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        openAlbumPage(DUO_ALBUM)
        ShareEntries.openSongMenu(DUO_SONG)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the song")

        goOfflineInPlace()
        // Offline the search view lists suggestions from what is saved (no "See all results" row exists), with one message line.
        SearchRobot().open().waitForLoaded()
        val field = Ui.id("open_search_view_edit_text")
        if (!Ui.appears(field)) Ui.tap("the search bar", Ui.id("search_bar"))
        Ui.type("the search field", field, DUO_SONG)
        Ui.await("the suggestion of the downloaded song", Ui.id("search_suggestion_title", DUO_SONG))
        Ui.await("the offline message of the search", Ui.id("search_message", Ui.string(R.string.offline_refresh)))
        step("offline search")
    }

    // ==== Latency, a stalled endpoint, a gateway error, refused credentials ======================================

    /** Under 8 s of latency per request the sections say "Loading…" (not a blank page) and end up loaded, with no offline chip (F4). */
    @Test
    fun homeSaysLoadingWhileTheServerIsSlow() {
        requireProxy()
        signInWithRetry()
        try {
            ensureOnline()
            proxy.begin(ProxyRule(delayMs = SLOW_MS))
            launchApp()
            Ui.await("\"Loading…\" on Home", appText(Ui.string(R.string.section_loading)), Ui.SCREEN_TIMEOUT_MS)
            assertFalse("the app says it is offline only because the server is slow", StatusChip.isShown())
            Ui.awaitGone("\"Loading…\" on Home", appText(Ui.string(R.string.section_loading)), SLOW_LOAD_MS)
            assertFalse("a status chip shows after the slow server answered", StatusChip.isShown())
        } finally {
            proxy.end()
        }
        step("loading under latency")
    }

    /**
     * SCR-12 (RT-20): a never-opened album page whose answer is delayed by [SLOW_MS] (the latency fault F4, on `getAlbum` only so
     * that the search that leads to the page is not slowed too) says "Loading…" on its track area, not a blank area, and then the
     * tracks appear, with no offline chip at any time.
     */
    @Test
    fun anAlbumPageSaysLoadingWhileItsTracksAreSlow() {
        requireProxy()
        signInWithRetry()
        StateReset(provisioning).reset()
        launchApp()
        ensureOnline()
        HomeRobot().waitForLoaded()
        try {
            proxy.begin(ProxyRule(match = "^getAlbum$", delayMs = SLOW_MS))
            SearchRobot().open().submit(DUO_ALBUM)
            tapScrolled("the album \"$DUO_ALBUM\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("album_title_text_view", DUO_ALBUM))
            Ui.await("the album page", Ui.id("album_name_label", DUO_ALBUM))
            Ui.await("\"Loading…\" on the album's track area", Ui.id("album_tracks_message_text_view", Ui.string(R.string.section_loading)), Ui.ACTION_TIMEOUT_MS)
            assertFalse("the app says it is offline only because the server is slow", StatusChip.isShown())
            AlbumRobot().waitForLoaded(DUO_ALBUM)
            assertFalse("a status chip shows after the slow server answered", StatusChip.isShown())
        } finally {
            proxy.end()
        }
        step("album page loading under latency")
    }

    /**
     * SCR-11: the Starred artists list page (Home, "Starred artists", Show all; `ArtistListPageFragment` in its starred mode) opened
     * while the server is closed shows one of its state views, never a blank page: artist rows, "No content" or the offline
     * sentence. The "Show all" chevron is on Home whether or not an artist is starred, so no artist is starred or unstarred here
     * and the account's server state is not touched.
     */
    @Test
    fun theStarredArtistsListOpenedOfflineIsNeverBlank() {
        requireRoot()
        startApp()
        HomeRobot().waitForLoaded()
        outage.start()
        scenario?.close()
        launchApp()
        OfflineRobot.awaitChip()
        HomeParts.seeAll(HomePart.STARRED_ARTISTS)
        // The swipe layout is always on this page; the list itself is hidden while the message shows.
        Ui.await("the starred artists list", Ui.id("artist_list_swipe_refresh"), Ui.ACTION_TIMEOUT_MS)
        val message = Ui.id("artist_list_message_text_view")
        val allowed = setOf(Ui.string(R.string.section_empty), Ui.string(R.string.section_offline_nothing_saved))
        var shown = "nothing"
        Ui.until("the starred artists list to show rows, \"No content\" or the offline sentence, not a blank page", Ui.SCREEN_TIMEOUT_MS) {
            val text = Ui.device.findObject(message)?.text
            shown = if (text != null) "\"${Ui.safe(text)}\"" else if (Ui.isShown(Ui.id("artist_name_text_view"))) "rows" else "nothing"
            shown == "rows" || (text != null && text in allowed)
        }
        step("starred artists list offline: $shown")
    }

    /**
     * One endpoint that never answers (`getAlbum`, F5) does not turn the app offline (CON-02, RT-21). The never-opened album page
     * stays open for [STALL_WATCH_MS], longer than the app's read timeout ([READ_TIMEOUT_MS], `RetrofitClient`) plus the confirming
     * ping that follows a failed request, so the request really fails while the watch runs. Asserted: no chip during the whole
     * watch and after the timeout fired, offline mode still off, the page ends in its failed state ("Couldn't update"), and
     * Home and the Library tab still load with no chip. The proxy has no counters on its control port, so the number of `ping`
     * requests sent is not reported.
     */
    @Test
    fun oneStalledEndpointDoesNotTurnTheAppOffline() {
        requireProxy()
        signInWithRetry()
        // Nothing of the account was ever opened: whatever an earlier case saved (this album's tracks) is cleared.
        StateReset(provisioning).reset()
        launchApp()
        ensureOnline()
        HomeRobot().waitForLoaded()
        LibraryRobot().open().waitForAlbumRows()
        try {
            proxy.begin(ProxyRule(match = "^getAlbum$", stall = true))
            SearchRobot().open().submit(DUO_ALBUM)
            tapScrolled("the album \"$DUO_ALBUM\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("album_title_text_view", DUO_ALBUM))
            Ui.await("the album page", Ui.id("album_name_label", DUO_ALBUM))
            val polls = StatusChip.assertNoneFor(STALL_WATCH_MS, "while an album request is stalled and after its read timeout")
            // The request has failed by now: the page says so (first load, nothing saved), and the app did not conclude it is offline.
            val failed = Ui.string(R.string.section_update_failed)
            Ui.until("the album page to end in its failed state (\"$failed\")", Ui.SCREEN_TIMEOUT_MS) {
                Ui.device.findObject(Ui.id("album_tracks_message_text_view"))?.text == failed ||
                    Ui.device.findObject(Ui.id("album_tracks_notice_text_view"))?.text == failed
            }
            assertFalse("the app went offline because one endpoint stalled", NetworkGraph.offlineMode.current())
            StatusChip.assertNoneFor(AFTER_SWITCH_WATCH_MS, "after the stalled request failed")
            Ui.back()
            HomeTabs.goHome()
            Pages.pullToRefresh(Ui.id("fragment_home_nested_scroll_view"))
            HomeRobot().waitForLoaded()
            assertFalse("a status chip shows on Home after a pull while one endpoint stalls", StatusChip.isShown())
            LibraryRobot().open().waitForAlbumRows()
            assertFalse("a status chip shows on the Library tab while one endpoint stalls", StatusChip.isShown())
            reportE2e("e020", "$server stalled getAlbum: no chip in $polls polls over ${STALL_WATCH_MS / 1000} s")
        } finally {
            proxy.end()
        }
        step("one stalled endpoint")
    }

    /**
     * A 502 on every endpoint (F6; the stand-in for the reverse proxy with its upstream stopped, F9) shows "Server problem · <server>"
     * and its sheet says the answer's status; once the proxy answers normally again, "Try again" clears it.
     */
    @Test
    fun aGatewayErrorShowsTheServerProblemChip() {
        requireProxy()
        startApp()
        HomeRobot().waitForLoaded()
        try {
            proxy.begin(ProxyRule(status = 502))
            pullHomeUntilChip()
            assertEquals("the chip's text", Ui.string(R.string.problem_chip_label, serverName), StatusChip.await())
            val sheet = OfflineRobot.openSheet()
            assertEquals("the sheet's title", Ui.string(R.string.offline_sheet_problem_title, serverName), sheet.title())
            assertEquals("the sheet's cause", Ui.string(R.string.offline_sheet_problem_body, 502), sheet.body())

            proxy.change()
            sheet.tryAgain()
            runCatching { sheet.awaitGone() }
            StatusChip.awaitGone(Ui.SCREEN_TIMEOUT_MS)
        } finally {
            proxy.end()
        }
        step("server problem chip")
    }

    /**
     * Refused credentials (F7, error 40 on every endpoint): the chip says "Sign in needed · <server>", a like made meanwhile says
     * it is saved and sent after the sign-in, and once the server answers normally again the next authenticated answer (the
     * user's "Try again" probe) clears the chip and the like reaches the server. No password is changed anywhere.
     */
    @Test
    fun refusedCredentialsAskForASignInAndTheChangeWaitingIsSentAfterwards() {
        requireProxy()
        e2e.config.assumeOperationSupported("star")
        startApp()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        val wasStarred = isStarred(song.id)
        cleanups += { if (wasStarred) star(song.id) else unstar(song.id) }
        if (wasStarred) unstar(song.id)
        openAlbumPage(DUO_ALBUM)
        try {
            proxy.begin(ProxyRule(subsonicError = 40))
            runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
            val expected = Ui.string(R.string.sign_in_chip_label, serverName)
            Ui.until("the chip to say \"Sign in needed\"", Ui.SCREEN_TIMEOUT_MS) { StatusChip.text() == expected }

            ShareEntries.openSongMenu(DUO_SONG)
            Ui.tap("the heart of the song menu", Ui.id("button_favorite"))
            assertEquals("the messages after a like while sign-in is needed", listOf(Ui.string(R.string.sign_in_needed_saved)), Messages.watch(MESSAGE_WINDOW_MS, knownMessages()))
            Ui.back()

            proxy.change()
            runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
            StatusChip.awaitGone(Ui.SCREEN_TIMEOUT_MS)
            Ui.until("the like to reach the server", RECONNECT_FLUSH_MS) { isStarred(song.id) }
        } finally {
            proxy.end()
        }
        step("sign-in needed, then resumed")
    }

    // ==== Each server-dependent action offline gives one message =================================================

    /** The artist page's Mix, offline: at once "You're offline. This needs your server..." and nothing else (SCR-04). */
    @Test
    fun anInstantMixOfflineGivesOneMessage() {
        requireRoot()
        startApp()
        openArtistPage(ARTIST)
        goOfflineInPlace()
        ArtistRobot().mix()
        assertOneMessage("tapping Mix offline", Ui.string(R.string.home_mix_offline))
        step("instant mix offline")
    }

    /** A song's Share, offline: one message that sharing needs the server. Skipped on a server without sharing. */
    @Test
    fun aShareOfflineGivesOneMessage() {
        requireRoot()
        e2e.config.assumeOperationSupported("createShare")
        signInWithRetry()
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
        launchApp()
        ensureOnline()
        openAlbumPage(DUO_ALBUM)
        goOfflineInPlace()
        ShareEntries.openSongMenu(DUO_SONG).share()
        assertOneMessage("sharing a song offline", Ui.string(R.string.share_offline))
        step("share offline")
    }

    /** A new playlist made offline from a song's menu: one message, that the playlist is saved on the phone for later (SYN-01). */
    @Test
    fun creatingAPlaylistOfflineGivesOneMessage() {
        requireRoot()
        e2e.config.assumeOperationSupported("createPlaylist")
        startApp()
        // A playlist that reached the server through a change queued here is removed at the end, by its name.
        cleanups += {
            val playlists = facts.ok("getPlaylists", client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty()
            for (playlist in playlists) if (playlist.name?.startsWith(RUN_PREFIX) == true) client.playlistClient.deletePlaylist(playlist.id).execute()
        }
        openAlbumPage(DUO_ALBUM)
        goOfflineInPlace()
        ShareEntries.openSongMenu(DUO_SONG)
        Ui.tap("Add to playlist in the song menu", Ui.id("add_to_playlist_text_view"))
        Ui.tap("New playlist in the chooser", Ui.id("playlist_chooser_dialog_create_button"))
        Ui.type("the playlist's name", Ui.id("playlist_name_text_view"), runId())
        AlertButtons.positive("Save in the playlist dialog")
        assertOneMessage("creating a playlist offline", Ui.string(R.string.playlist_create_pending))
        step("create playlist offline")
    }

    /** The heart of a liked song, offline: one message that the like is removed on this phone only (the song is liked on the server first). */
    @Test
    fun anUnlikeOfflineGivesOneMessage() {
        requireRoot()
        e2e.config.assumeOperationSupported("star")
        signInWithRetry()
        val song = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }
        val wasStarred = isStarred(song.id)
        cleanups += { if (wasStarred) star(song.id) else unstar(song.id) }
        if (!wasStarred) star(song.id)
        launchApp()
        ensureOnline()
        openAlbumPage(DUO_ALBUM)
        goOfflineInPlace()
        ShareEntries.openSongMenu(DUO_SONG)
        assertTrue("the song's heart is not on although the server lists the song as liked", Ui.isChecked("the song heart", Ui.id("button_favorite")))
        Ui.tap("the heart of the song menu", Ui.id("button_favorite"))
        assertOneMessage("unliking a song offline", Ui.string(R.string.offline_like_removed))
        step("unlike offline")
    }

    /** A pull on Home while the server refuses connections: one message, "Can't reach the server". */
    @Test
    fun aPullToRefreshOfflineGivesOneMessage() {
        requireRoot()
        startApp()
        HomeRobot().waitForLoaded()
        goOfflineInPlace()
        Pages.pullToRefresh(Ui.id("fragment_home_nested_scroll_view"))
        assertOneMessage("a pull offline", Ui.string(R.string.pull_unreachable_title))
        step("pull offline")
    }

    // ==== Recovery without a tap =================================================================================

    /**
     * The offline chip shows in airplane mode and clears by itself within 15 s of the network's return, with no tap and no
     * foregrounding (CON-01, TST-02). CON-01's trigger is **a request that failed during the outage**: while airplane mode is on
     * the app's own client sends the playback read (`getSongForPlayback` of a dataset song, `no-cache, no-store`, so the offline
     * cache rule never answers it, through the client that has the reachability interceptor) and it must throw an
     * `IOException` (a network failure), before the network returns.
     */
    @Test
    fun theChipClearsByItselfWhenTheNetworkReturns() {
        signInWithRetry()
        val songId = songsOf(DUO_ALBUM).first { it.title == DUO_SONG }.id
        launchApp()
        ensureOnline()
        HomeRobot().waitForLoaded()
        assertFalse("the offline chip shows while the phone is online", StatusChip.isShown())
        Airplane.enable()
        Ui.until("the device to lose its network", Ui.SCREEN_TIMEOUT_MS) { Airplane.isDisconnected() }
        OfflineRobot.awaitChip()
        // The CON-01 trigger: a read of the app's own client fails while there is no network.
        // The playback read carries no-cache, no-store, so the offline cache rule never answers it: it must throw.
        val failure = runCatching { client.browsingClient.getSongForPlayback(songId).execute() }.exceptionOrNull()
        assertTrue(
            "the read sent during the outage did not fail on the network (threw $failure), so the case did not reproduce the CON-01 trigger",
            failure is IOException,
        )

        Airplane.disable()
        assertTrue("the emulator's network did not come back validated", Airplane.awaitValidated())
        val backAt = SystemClock.elapsedRealtime()
        OfflineRobot.awaitChipGone(CHIP_CLEAR_MS)
        reportE2e("e020", "$server the chip cleared ${SystemClock.elapsedRealtime() - backAt} ms after the network was validated, with no tap")
        step("chip clears by itself")
    }

    /**
     * CON-04 (RT-18): the server refuses connections (F2), a pull on Home turns the app offline with the one message;
     * the rule is lifted; a pull on the Library tab brings the app back: the chip clears within [CHIP_CLEAR_MS] of the pull with
     * no "Try again" and no backgrounding, and the pull itself ends with no message of a failed or offline pull.
     */
    @Test
    fun aPullOnAnotherTabBringsTheAppBackOnceTheServerIsBack() {
        requireRoot()
        startApp()
        HomeRobot().waitForLoaded()
        outage.start()
        Pages.pullToRefresh(Ui.id("fragment_home_nested_scroll_view"))
        assertOneMessage("a pull while the server refuses connections", Ui.string(R.string.pull_unreachable_title))
        Ui.until("the app to be offline after the pull", Ui.ACTION_TIMEOUT_MS) { NetworkGraph.offlineMode.current() }
        StatusChip.await()

        outage.stop()
        LibraryRobot().open()
        val pulledAt = SystemClock.elapsedRealtime()
        Pages.pullToRefresh(Ui.id("fragment_library_nested_scroll_view"))
        val messages = Messages.watch(MESSAGE_WINDOW_MS, knownMessages())
        val bad = messages.filter { message -> (pullMessages + R.string.offline_refresh + R.string.refresh_failed).any { message == Ui.string(it) } }
        assertTrue("the pull that found the server back ended with an offline or failed message: $messages", bad.isEmpty())
        val left = CHIP_CLEAR_MS - (SystemClock.elapsedRealtime() - pulledAt)
        StatusChip.awaitGone(maxOf(left, Ui.GLANCE_TIMEOUT_MS))
        assertFalse("the app is still offline after the pull", NetworkGraph.offlineMode.current())
        reportE2e("e020", "$server the chip cleared ${SystemClock.elapsedRealtime() - pulledAt} ms after the pull on the Library tab, no Try again")
        step("pull on another tab recovers")
    }

    // ==== helpers: the app ======================================================================================

    private fun startApp() {
        signInWithRetry()
        launchApp()
        ensureOnline()
    }

    /**
     * Every case runs in one app process and nothing polls, so a case after an outage case can start with the app still marked
     * offline. One user probe brings it back; the case fails with a clear message if it does not. Only for cases that start online.
     */
    private fun ensureOnline() {
        if (!NetworkGraph.offlineMode.current()) return
        runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
        val deadline = SystemClock.elapsedRealtime() + Ui.ACTION_TIMEOUT_MS
        while (NetworkGraph.offlineMode.current() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(250)
        assertFalse("the case started with the app offline and one probe did not bring it back", NetworkGraph.offlineMode.current())
    }

    /** The provisioner's sign-in ping, twice at most: the shared servers are used by other suites at the same time. */
    private fun signInWithRetry() {
        try {
            provisioning.signIn(e2e.config)
        } catch (first: IllegalStateException) {
            reportE2e("signin", "the sign-in ping failed once (${first.message?.take(80)}): trying again")
            provisioning.restore()
            Thread.sleep(3_000)
            provisioning.signIn(e2e.config)
        }
    }

    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
    }

    /** The Search tab's album page of [title]. */
    private fun openAlbumPage(title: String): AlbumRobot {
        try {
            SearchRobot().open()
        } catch (_: AssertionError) {
            HomeTabs.goHome()
            SearchRobot().open()
        }
        SearchRobot().submit(title)
        tapScrolled("the album \"$title\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("album_title_text_view", title))
        return AlbumRobot().waitForLoaded(title)
    }

    /** The Search tab's artist page of [name]; a failure says what the screen shows. */
    private fun openArtistPage(name: String) {
        try {
            SearchRobot().open().submit(name)
            tapScrolled("the artist \"$name\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("artist_name_text_view", name))
            ArtistRobot().waitForLoaded()
        } catch (e: AssertionError) {
            val shown = Ui.textsOf(By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+")))
            throw AssertionError("${e.message}; on screen: ${Ui.safe(shown.take(14).joinToString(" | "))}")
        }
    }

    /** Library, the music folder [folderName], its entry [FOLDER_ARTIST]: the entry's own page (its folders). */
    private fun openFolderEntry(folderName: String) {
        LibraryRobot().open()
        tapScrolled("the music folder $folderName", Ui.id("fragment_library_nested_scroll_view"), Ui.id("music_folder_title_text_view", folderName))
        Ui.await("the folder index", Ui.id("index_recycler_view"))
        tapScrolled("the entry $FOLDER_ARTIST", Ui.id("index_recycler_view"), Ui.id("music_index_title_text_view", FOLDER_ARTIST))
    }

    private fun folderHasEntry(folderId: String, entry: String): Boolean =
        facts.ok("getIndexes", client.browsingClient.getIndexes(folderId, null)).indexes?.indices.orEmpty()
            .flatMap { it.artists.orEmpty() }.any { it.name == entry }

    /** What the Podcast tab shows now. */
    private enum class PodcastShows { LOADING, CHANNELS, EMPTY, NOTHING_SAVED, FAILED, UNKNOWN }

    private fun podcastShows(): PodcastShows {
        // The empty layout with Retry says that no list came: a failure, not "No podcasts yet".
        if (Ui.isShown(Ui.id("empty_podcast_layout"))) {
            return if (Ui.device.findObject(Ui.id("empty_podcast_retry")) != null) PodcastShows.FAILED else PodcastShows.EMPTY
        }
        return when (Ui.device.findObject(Ui.id("podcast_channels_notice"))?.text) {
            Ui.string(R.string.section_loading) -> PodcastShows.LOADING
            Ui.string(R.string.section_offline_nothing_saved) -> PodcastShows.NOTHING_SAVED
            Ui.string(R.string.section_update_failed) -> PodcastShows.FAILED
            Ui.string(R.string.section_empty) -> PodcastShows.EMPTY
            else -> if (Ui.isShown(Ui.id("podcast_channel_title_text_view"))) PodcastShows.CHANNELS else PodcastShows.UNKNOWN
        }
    }

    /** Pulls Home until a status chip shows (the app learns of a server that answers badly from a request; three pulls at most). */
    private fun pullHomeUntilChip() {
        var pulls = 0
        while (pulls < 3 && !Ui.appears(Ui.id("toolbar_offline_chip"), PULL_WAIT_MS)) {
            pulls++
            Pages.pullToRefresh(Ui.id("fragment_home_nested_scroll_view"))
        }
        StatusChip.await()
    }

    /**
     * Closes the server and makes the app notice without leaving the page that is open (a page has no toolbar chip): the probe of
     * "Try again" is sent from the process (the app sends no request by itself while offline).
     */
    private fun goOfflineInPlace() {
        outage.start()
        runBlocking { NetworkGraph.serverReachability.probeNow() }
        Ui.until("the app to go offline", Ui.ACTION_TIMEOUT_MS) { NetworkGraph.offlineMode.current() }
    }

    /** Waits for the library cache to hold the dataset's albums (the Library tab reads it offline). */
    private fun waitForLibraryCache() {
        val deadline = SystemClock.elapsedRealtime() + Ui.SCREEN_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val count = runCatching {
                AppDatabase.getInstance().openHelper.readableDatabase.query("SELECT COUNT(*) FROM library_album").use { if (it.moveToFirst()) it.getInt(0) else 0 }
            }.getOrDefault(CACHED_ALBUMS)
            if (count >= CACHED_ALBUMS) return
            Thread.sleep(500)
        }
    }

    /** The messages the app shows for [MESSAGE_WINDOW_MS] after [what] are exactly [expected], once. */
    private fun assertOneMessage(what: String, expected: String) {
        assertEquals("the messages shown after $what", listOf(expected), Messages.watch(MESSAGE_WINDOW_MS, knownMessages()))
    }

    /** Every text the message bar of a pull can show. */
    private val pullMessages = listOf(
        R.string.offline_sheet_network_title,
        R.string.pull_unreachable_title,
        R.string.offline_sheet_host_title_no_server,
        R.string.offline_sheet_tls_title_no_server,
        R.string.offline_sheet_server_title_no_server,
        R.string.pull_partial_title,
        R.string.section_update_failed,
        R.string.pull_scanning_body,
    )

    /** The app's own action messages: a message that shows besides the expected one (or instead of it) is a second message. */
    private fun knownMessages(): List<String> = listOf(
        R.string.home_mix_offline,
        R.string.action_needs_server_offline,
        R.string.home_mix_failed,
        R.string.bottom_sheet_generating_instant_mix,
        R.string.share_offline,
        R.string.share_failed,
        R.string.offline_refresh,
        R.string.refresh_failed,
        R.string.playlist_create_pending,
        R.string.playlist_editor_dialog_action_save_failure,
        R.string.offline_like_added,
        R.string.offline_like_removed,
        R.string.sign_in_needed_saved,
    ).plus(pullMessages).map { Ui.string(it) }

    // ==== helpers: the environment ==============================================================================

    private fun requireRoot() {
        if (!Shell.hasRoot()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "this device has no su for the shell user: the server cannot be closed with iptables (use an emulator image of a userdebug build)")
        }
    }

    private fun requireProxy() {
        requireRoot()
        if (!proxy.isRunning()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the fault proxy does not answer on its control port: start the run with run-e2e.sh --fault-proxy")
        }
        // Never send traffic through a proxy that may forward to the developer's own server (P4-J-13): its upstream must be reported
        // and must not be port 4533. run-e2e.sh --fault-proxy starts it with the run's own server as upstream.
        val upstream = proxy.upstream()
        if (upstream == null) {
            Ui.fail("the fault proxy does not report its upstream on GET /__fault (an old or foreign proxy): not sending any traffic through it; start the run with run-e2e.sh --fault-proxy")
        }
        if (upstream.substringAfterLast(':') == "4533") {
            Ui.fail("the fault proxy's upstream is $upstream, the developer's own server: not sending any traffic through it; start the run with run-e2e.sh --fault-proxy")
        }
    }

    // ==== helpers: the server, through the app's own client =====================================================

    private fun songsOf(albumTitle: String): List<Child> = facts.songsOf(facts.albumNamed(albumTitle).id!!)

    private fun isStarred(songId: String): Boolean = facts.ok("getSong", client.browsingClient.getSong(songId)).song?.starred != null

    private fun star(songId: String) {
        facts.ok("star", client.mediaAnnotationClient.star(songId, null, null))
    }

    private fun unstar(songId: String) {
        facts.ok("unstar", client.mediaAnnotationClient.unstar(songId, null, null))
    }

    private fun runId(): String = "$RUN_PREFIX${UUID.randomUUID().toString().replace("-", "").take(10)}"

    private fun step(name: String) = reportE2e("e020", "$server step $name ok (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        const val RUN_PREFIX = "e2e-e020-"
        const val PROVISIONED_NAME = "Cithara E2E"

        const val DUO_ALBUM = "Two Windows"
        const val DUO_SONG = "Open Shutters"
        const val ARTIST = "Renée Caillaux"
        const val FOLDER_ARTIST = "Lumen Fields"
        const val FOLDER_ALBUM = "Words Without Music"
        const val CACHED_ALBUMS = 10

        const val SLOW_MS = 8_000
        const val SLOW_LOAD_MS = 75_000L
        /** The app's OkHttp read timeout (`RetrofitClient`, 30 s): a stalled request fails after it. */
        const val READ_TIMEOUT_MS = 30_000L

        /** The read timeout plus the confirming ping and a margin: long enough for a stalled request to fail inside the watch. */
        const val STALL_WATCH_MS = READ_TIMEOUT_MS + 20_000L
        const val PULL_WAIT_MS = 8_000L
        const val MESSAGE_WINDOW_MS = 5_000L

        /** The network's return to the end of offline mode: a debounce of 1.5 s, one ping, and the UI. */
        const val CHIP_CLEAR_MS = 15_000L
        const val RECONNECT_FLUSH_MS = 30_000L
        const val AFTER_SWITCH_WATCH_MS = 3_000L
    }
}
