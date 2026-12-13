package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.Airplane
import com.gesaracino.cithara.e2e.screens.ArtistRobot
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.CountedOutage
import com.gesaracino.cithara.e2e.screens.DownloadEntries
import com.gesaracino.cithara.e2e.screens.DownloadStore
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.LibraryNav
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.MediaNotice
import com.gesaracino.cithara.e2e.screens.MediaSessionDump
import com.gesaracino.cithara.e2e.screens.OfflineRobot
import com.gesaracino.cithara.e2e.screens.OutboxServer
import com.gesaracino.cithara.e2e.screens.PageHeart
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.PlaylistRobot
import com.gesaracino.cithara.e2e.screens.QueueAddresses
import com.gesaracino.cithara.e2e.screens.QueueWatch
import com.gesaracino.cithara.e2e.screens.RevalidatorLog
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.ServerOutage
import com.gesaracino.cithara.e2e.screens.Shell
import com.gesaracino.cithara.e2e.screens.SongMenu
import com.gesaracino.cithara.e2e.screens.StatusChip
import com.gesaracino.cithara.e2e.screens.SynCounter
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.awaitMessage
import com.gesaracino.cithara.e2e.screens.emptyStreamingCache
import com.gesaracino.cithara.e2e.screens.jumpToItem
import com.gesaracino.cithara.e2e.screens.openSongMenu
import com.gesaracino.cithara.e2e.screens.restartPlaybackService
import com.gesaracino.cithara.e2e.screens.setStarsAfterLoad
import com.gesaracino.cithara.e2e.screens.shownStars
import com.gesaracino.cithara.e2e.screens.startSongs
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.screens.tapScrolled
import com.gesaracino.cithara.e2e.screens.isPopupRetryShown
import com.gesaracino.cithara.e2e.screens.waitForPopup
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.OpenFinding
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy
import com.gesaracino.cithara.util.FavoriteRegistry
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
 * E2E-021: offline playback, delivery after a reconnect, a restart while offline, and an unstable link, on a device (OUX-4.02).
 * The real app through UI Automator and the player's own controller, against the live Docker test server of the run.
 *
 * | Test | Plan item, findings |
 * |---|---|
 * | [aMixedQueueStartedOnASongThatIsNotOnThePhoneStopsAtOnceAndSkipsNothing] | mixed queue offline: no other song plays, the player pauses at once with the popup and the notification line (TST-05; OUX-3.04) |
 * | [aQueueOfRemoteSongsPausesWithTheReasonAndTriesNothingWithoutANetwork] | remote-only queue: reason, no retry, no packet (TST-05) |
 * | [aSongDownloadedAfterItWasQueuedPlaysOffline] | re-map of a queued song that was downloaded later (OUX-3.02) |
 * | [changesMadeOfflineReachTheServerAfterTheReconnectWithoutARestart] | a rating, a playlist edit and the play queue delivered with no restart (TST-10) |
 * | [anArtistPageComesBackWithItsPendingChangesAfterTheAppLosesItsMemory] | restart offline on an artist page (TST-11; see the deviation below) |
 * | [tenServerToggles2sApartSettleAndSendABoundedNumberOfRequests] | flapping, and the CON-20 check (TST-13) |
 * | [aDownloadedSongPlaysToItsEndBeforeARemoteOne] | the PLB-12 check, then the pause on the remote song (no skip) |
 * | [theRetryWaitShowsOneStateInTheAppTheNotificationAndTheSession] | the PLB-11 check |
 *
 * **The three checks (acceptance criterion 3).** Each is a case that asserts the behaviour the finding calls expected, so a
 * failing case is the finding confirmed (a follow-up task) and a pass closes it with its evidence:
 * - CON-20: in the flapping case, a marker line is written in the device log before each rise; per rise the "back online" passes
 *   of the revalidators are at most one line per revalidator and revalidate no more keys than the first rise did (each key at
 *   most once per rise); a marker missing from the log fails the case. The connections to the server are below an explicit
 *   bound (see [CONNECTIONS_PER_CYCLE]).
 * - PLB-12: [aDownloadedSongPlaysToItsEndBeforeARemoteOne]: the downloaded song is left within [END_SLACK_MS] of its end.
 * - PLB-11: [theRetryWaitShowsOneStateInTheAppTheNotificationAndTheSession] samples the app's play button, the media
 *   notification's button and `dumpsys media_session` once a second through a retry wait. Manual form: refuse the server
 *   (`su 0 iptables -I OUTPUT -p tcp -d 10.0.2.2 --dport <port> -j REJECT --reject-with tcp-reset`), play a song that is not
 *   cached, and during a wait compare the mini player with `adb shell dumpsys media_session` (the `state=` of the app's
 *   `package=`) and the notification.
 *
 * **Deviation: process death (F10).** The instrumentation runs in the app's own process, so `run-as <package> kill <pid>`
 * from the test ends the test run as well; no test can survive the death it causes. [anArtistPageComesBackWithItsPendingChangesAfterTheAppLosesItsMemory]
 * therefore stands in for it as closely as one process allows: screens closed, controllers released, the playback service
 * stopped, the in-memory like registry cleared, the app started again with everything it holds in memory gone but its
 * database (the pending changes) kept. The real kill is a manual check: offline, on the artist page, like the artist and rate a
 * song, then `adb -s <serial> shell run-as <package> kill <pid>` (`am kill` does not stop a foreground playback service),
 * relaunch offline, open the artist page again (Library, Artists): the page shows, the heart is on, the song's rating dialog
 * shows the queued stars, "Changes waiting to sync" lists both; switch the network on: both reach the server.
 *
 * **Faults.** Airplane mode (F1) for the cases about "no network"; the server's port refused (F2, `iptables` through `su`) for
 * the flapping and PLB-11 cases. Every case undoes them in `finally`/[tearDown]. Requests are counted by the count-only rule
 * of [CountedOutage] (connections, not requests).
 *
 * **State.** Every case provisions the account of the run. [tearDown] resets the app **before** the network returns (the outbox
 * is emptied, so nothing queued by a case reaches the server behind its back), then removes the faults, then puts back what the
 * case changed on the server (a rating, a star, a playlist named `e2e-e021-<random>`, the saved queue). Songs are the short
 * ones of the dataset's "Summer Tape". Scrobbling stays off; nothing here writes a bookmark.
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh <server> <serial> --class ...`.
 */
@OfflineSuite
@RunWith(AndroidJUnit4::class)
class E2E021OfflinePlaybackSyncTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val api = OutboxServer()
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()
    private val watchers = ArrayList<() -> Unit>()
    private val run = "e2e-e021-" + UUID.randomUUID().toString().replace("-", "").take(10)

    private val server: String get() = e2e.config.server.name
    private val port: Int get() = e2e.config.server.port
    private val outage by lazy { ServerOutage(port) }
    private val counted by lazy { CountedOutage(port) }
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /**
     * Whatever the previous case left on the device's network (a failed case, a teardown that did not run or timed out) is taken
     * out before this case starts, so one failed case cannot break the ones after it. Nothing is printed when the state is clean.
     */
    @Before
    fun cleanNetworkState() {
        val found = ArrayList<String>()
        if (Shell.hasRoot()) {
            runCatching { if (outage.isBlocking) found += "the server outage rule" }
            runCatching { counted.remove() }
            runCatching { outage.stop() }
        }
        runCatching {
            if (Airplane.isOn()) {
                found += "airplane mode"
                Airplane.disable()
                Airplane.awaitValidated(Airplane.NETWORK_BACK_MS)
            }
        }
        if (found.isNotEmpty()) reportE2e("e021", "leftover from the previous case: ${found.joinToString()}; removed")
    }

    @After
    fun tearDown() {
        runCatching { scenario?.close() }
        scenario = null
        for (stop in watchers) runCatching(stop)
        watchers.clear()
        runCatching { probe?.close() }
        probe = null
        // The app first, with the network still away: its outbox is emptied, so nothing a case queued is delivered later.
        if (provisioning.server != null) runCatching { StateReset(provisioning).reset(forgetServerProfile = true) }
        FavoriteRegistry.clear()
        if (Shell.hasRoot()) {
            runCatching { counted.remove() }
            runCatching { outage.stop() }
        }
        runCatching { if (Airplane.isOn()) Airplane.disable() }
        runCatching { Airplane.awaitValidated(Airplane.NETWORK_BACK_MS) }
        runCatching { runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) } }
        val failures = ArrayList<String>()
        if (provisioning.server != null) {
            for ((what, undo) in cleanups.asReversed()) {
                try {
                    undo()
                } catch (e: Throwable) {
                    failures += "$what (${e.javaClass.simpleName})"
                }
            }
        }
        cleanups.clear()
        runCatching { provisioning.restore() }
        check(failures.isEmpty()) { "the case could not put back: ${failures.joinToString()}" }
    }

    // ==== Mixed and remote-only queues offline ==================================================================

    /**
     * [D1, R1, D2] offline (airplane mode), D1 and D2 downloaded, R1 not on the phone, started on R1: no other song plays (the
     * queue is not moved to D1 or D2), the player pauses at once (well under the connect budget: the app knows it is offline and
     * R1 has no copy), the popup says "You're offline. Couldn't play this song." with Retry, and the media notification carries
     * the line "Playback stopped: this song isn't available offline." The streaming cache is emptied first so that R1 is truly
     * remote. (The case that passed over the song and moved to the next one is gone: no song is skipped any more.)
     */
    @Test
    fun aMixedQueueStartedOnASongThatIsNotOnThePhoneStopsAtOnceAndSkipsNothing() {
        val songs = threeSongs()
        val (d1, r1, d2) = songs
        startApp()
        downloadFromAlbum(d1, d2)
        emptyStreamingCache()
        goOfflineByAirplane()
        val player = connectProbe()
        val begin = SystemClock.elapsedRealtime()
        startSongs(player, listOf(d1, r1, d2), index = 1)
        val text = PlayerRobot().waitForPopup(PlaybackRecoveryPolicy.CONNECT_BUDGET_MS)
        val stoppedAfter = SystemClock.elapsedRealtime() - begin
        assertEquals("the popup says another thing", offlineText(), text)
        assertTrue("the popup has no Retry", PlayerRobot().isPopupRetryShown())
        val stopped = Ui.string(R.string.playback_stopped_offline_this_song)
        MediaNotice.await(stopped, Ui.ACTION_TIMEOUT_MS)
        Ui.until("the player to be paused", Ui.ACTION_TIMEOUT_MS) { !player.snapshot().playWhenReady }
        // Nothing else plays: the current song stays R1 and the player stays paused, for as long as the old skip could have taken.
        val deadline = SystemClock.elapsedRealtime() + NO_SKIP_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val now = player.snapshot()
            assertEquals("another song became the current one: ${now.describe()}", r1.id, now.mediaId)
            assertFalse("the player plays or is set to play: ${now.describe()}", now.isPlaying || now.playWhenReady)
            Thread.sleep(500)
        }
        step("mixed queue started on R1: popup $stoppedAfter ms after the start, paused on R1, no other song played")
    }

    /**
     * [R1, R2] offline with no network: playback pauses at once on R1 with the popup and "Playback stopped: this song isn't available offline.",
     * the player stays paused for 25 s (the old retry came at about 18 s), and the count-only firewall rule on the server's port
     * sees no connection attempt.
     *
     * **What really asserts "no retry".** With no network at all (airplane mode) a `connect()` fails at routing, before the
     * `OUTPUT` chain, so the SYN counter cannot see an attempt whether or not the player retries: its equality is expected to hold
     * regardless. The real assertion is the player-state check (not playing and not play-when-ready for [QUIET_MS]), which is
     * what a retry would break. Airplane mode is switched only on an emulator ([Airplane.requireEmulator] skips the case on any
     * other device).
     */
    @Test
    fun aQueueOfRemoteSongsPausesWithTheReasonAndTriesNothingWithoutANetwork() {
        requireRoot()
        val songs = albumSongs()
        val (r1, r2) = songs
        startApp()
        emptyStreamingCache()
        val counter = SynCounter(port)
        counter.start()
        cleanups += "the counting rule" to { counter.stop() }
        goOfflineByAirplane()
        val player = connectProbe()
        val before = counter.connections()
        startSongs(player, listOf(r1, r2))
        val stopped = Ui.string(R.string.playback_stopped_offline_this_song)
        assertEquals("the popup says another thing", offlineText(), PlayerRobot().waitForPopup(STOP_NOTICE_MS))
        MediaNotice.await(stopped, STOP_NOTICE_MS)
        Ui.until("the player to be paused", Ui.ACTION_TIMEOUT_MS) { !player.snapshot().playWhenReady }
        val deadline = SystemClock.elapsedRealtime() + QUIET_MS
        var looks = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            val now = player.snapshot()
            assertFalse("the player played or went on trying while there is no network: ${now.describe()}", now.isPlaying || now.playWhenReady)
            looks++
            Thread.sleep(500)
        }
        val after = counter.connections()
        assertEquals("connections to the server tried while the phone had no network", before, after)
        assertTrue("the stop notice went away by itself", MediaNotice.isShown(stopped))
        step("remote queue: paused with the reason, $looks looks over ${QUIET_MS / 1000} s, connections tried $before -> $after")
    }

    /**
     * A song that is queued online and downloaded afterwards plays offline (OUX-3.02): its queue item's address changes from
     * `stream` to `download` when the download completes, and with the network gone the song plays from the phone.
     */
    @Test
    fun aSongDownloadedAfterItWasQueuedPlaysOffline() {
        val (a, b) = albumSongs()
        startApp()
        emptyStreamingCache()
        val player = connectProbe()
        startSongs(player, listOf(a, b))
        player.waitForPlaying(a.id, START_MS)
        player.pause()
        assertEquals("the queued second song does not stream before its download", "stream", QueueAddresses.kinds(player).getOrNull(1))
        downloadFromAlbum(b)
        Ui.until("the queued song to take the address of its copy on the phone", REMAP_MS) { QueueAddresses.kinds(player).getOrNull(1) == "download" }
        goOfflineByAirplane()
        jumpToItem(player, 1)
        player.play()
        player.waitForPlaying(b.id, START_MS)
        player.assertAdvancing()
        step("re-map: item 1 is now ${QueueAddresses.kinds(player).getOrNull(1)}, played offline at ${player.snapshot().positionMs} ms")
    }

    // ==== Delivery after a reconnect ============================================================================

    /**
     * A rating, a playlist edit and the play queue made offline reach the server after the network returns, with **no restart**
     * (same process, same screen, no tap): the song's rating, the playlist's entries and the saved queue are read from the server
     * (through the app's own client) and compared with what they were before. Setup is online: a playlist of four songs is opened,
     * the fourth song is downloaded (so that it can play offline and the queue can be saved); offline: the second song is rated, the
     * first is removed from the playlist and the downloaded song is played and paused, with queue syncing on.
     */
    @Test
    fun changesMadeOfflineReachTheServerAfterTheReconnectWithoutARestart() {
        for (operation in listOf("createPlaylist", "updatePlaylist", "getPlaylist", "setRating", "getSong", "savePlayQueue", "getPlayQueue")) {
            e2e.config.assumeOperationSupported(operation)
        }
        val songs = albumSongs()
        val (first, rated, _, queued) = songs
        signInWithRetry()
        val name = "$run playlist"
        cleanups += "the playlist" to { api.deletePlaylistsStartingWith(run) }
        val playlistId = api.createPlaylist(name, songs.map { it.id })
        val ratingBefore = 2
        val originalRating = api.rating(rated.id)
        cleanups += "the rating" to { api.setRating(rated.id, originalRating) }
        api.setRating(rated.id, ratingBefore)
        val savedBefore = api.playQueue()
        cleanups += "the saved queue" to {
            val ids = savedBefore?.entries.orEmpty().map { it.id }
            api.savePlayQueue(ids, savedBefore?.current.takeIf { ids.isNotEmpty() }, savedBefore?.position ?: 0L)
        }
        App.getInstance().preferences.edit().putBoolean(QUEUE_SYNCING, true).commit()
        launchApp()
        openPlaylistPage(name)
        downloadOnPage(queued)
        val entriesBefore = api.entryIds(playlistId)
        val process = android.os.Process.myPid()

        goOfflineByAirplane()
        val rating = ratingAfter(ratingBefore)
        openSongMenu(rated.title!!)
        SongMenu.rate().setStarsAfterLoad(scenario!!, ratingBefore, rating).save()
        awaitMessage(Ui.string(R.string.rating_offline_saved))
        openSongMenu(first.title!!)
        SongMenu.removeFromPlaylist()
        Ui.awaitGone("the removed song", Ui.id("search_result_song_title_text_view", first.title!!), Ui.SCREEN_TIMEOUT_MS)
        val player = connectProbe()
        startSongs(player, listOf(queued))
        player.waitForPlaying(queued.id, START_MS)
        player.waitForPosition(2_500)
        player.pause()
        val waiting = pendingKinds()
        assertTrue("no rating is waiting to be sent: $waiting", "rating" in waiting)
        assertTrue("no playlist change is waiting to be sent: $waiting", waiting.any { it.startsWith("playlist") })

        networkBack()
        val expectedEntries = entriesBefore.filter { it != first.id }
        Ui.until("the rating, the playlist edit and the queue to reach the server", DELIVERY_MS) {
            api.rating(rated.id) == rating &&
                api.entryIds(playlistId) == expectedEntries &&
                api.playQueue()?.let { saved -> saved.current == queued.id && saved.entries.orEmpty().map { it.id } == listOf(queued.id) } == true
        }
        assertEquals("the app was restarted", process, android.os.Process.myPid())
        step("delivered with no restart: rating $ratingBefore -> $rating, playlist ${entriesBefore.size} -> ${expectedEntries.size}, queue saved")
    }

    /**
     * An artist page with a like and a rating made offline, then the app starts again with its memory gone (see the class note: a
     * stand-in for process death, which a test in the app's own process cannot survive): the artist page opens from what was
     * saved, the heart is on, the song's rating dialog shows the queued stars, the rating is still in the outbox, and when the
     * network returns both reach the server.
     */
    @Test
    fun anArtistPageComesBackWithItsPendingChangesAfterTheAppLosesItsMemory() {
        for (operation in listOf("star", "unstar", "getStarred2", "setRating", "getSong")) e2e.config.assumeOperationSupported(operation)
        startApp()
        val artist = api.artistNamed(ARTIST)
        val artistId = artist.id!!
        val starredBefore = api.isArtistStarred(artistId)
        cleanups += "the artist's star" to { api.setArtistStarred(artistId, starredBefore) }
        if (starredBefore) api.setArtistStarred(artistId, false)
        // The top songs section can be empty (Navidrome ranks them from an external service): the rating is made on a song
        // of the artist's EP, opened once online through Search so its track list is saved, then reached offline from the
        // Library tab's saved albums.
        val song = api.firstSongOfAlbumOf(artistId, ARTIST_ALBUM)
        val title = song.title!!
        val ratingBefore = api.rating(song.id)
        cleanups += "the song's rating" to { api.setRating(song.id, ratingBefore) }
        val rating = ratingAfter(ratingBefore)
        openAlbumPage(ARTIST_ALBUM)
        Ui.back()
        LibraryRobot().open()
        LibraryNav.openArtist(ARTIST)

        goOfflineByAirplane()
        PageHeart.toggle()
        Ui.until("the heart to be on", Ui.ACTION_TIMEOUT_MS) { PageHeart.isLiked() }
        openSavedAlbumPage(ARTIST_ALBUM)
        openSongMenu(title)
        SongMenu.rate().setStarsAfterLoad(scenario!!, ratingBefore, rating).save()
        awaitMessage(Ui.string(R.string.rating_offline_saved))
        Ui.back()
        LibraryRobot().open()
        LibraryNav.openArtist(ARTIST)
        ArtistRobot().waitForLoaded()

        loseTheMemoryOfTheApp()
        launchApp()
        OfflineRobot.awaitChip()
        LibraryRobot().open()
        LibraryNav.openArtist(ARTIST)
        Ui.until("the heart to be on after the restart", Ui.ACTION_TIMEOUT_MS) { PageHeart.isLiked() }
        openSavedAlbumPage(ARTIST_ALBUM)
        openSongMenu(title)
        val dialog = SongMenu.rate()
        Ui.until("the dialog to show the queued rating", Ui.ACTION_TIMEOUT_MS) { dialog.shownStars(scenario!!) == rating }
        dialog.cancel()
        assertTrue("the rating is no longer in the outbox after the restart: ${pendingKinds()}", "rating" in pendingKinds())

        networkBack()
        Ui.until("the like and the rating to reach the server", DELIVERY_MS) { api.isArtistStarred(artistId) && api.rating(song.id) == rating }
        step("artist page after the restart: like and rating (stars $ratingBefore -> $rating) delivered")
    }

    // ==== Flapping ==============================================================================================

    /**
     * Ten toggles of the server's port, two seconds apart (refused on odd toggles, open on even ones), with the app's probe sent
     * after each (the way "Try again" and the foreground ping reach for the server). It checks that:
     * - the chip changes at most once per toggle (plus two: the first look and the end), never flickers inside a window;
     * - after the last toggle (the server open) one probe clears the chip and it stays away for 3 s;
     * - the "back online" passes of the revalidators (CON-20), counted per rise (a marker before each of the five rises): at most one
     *   line per revalidator, and no more keys than the first rise revalidated;
     * - the connections the app tried to open stay below [CONNECTIONS_PER_CYCLE] for each of the five cycles plus one more for
     *   the end. **How the bound was chosen:** RT-14 and RT-16 measured 1 to 7 requests after a recovery and 8 at a cold start;
     *   Home registers fewer than ten keys; the test's own probes add 2 per cycle. 20 per cycle is two and a half times the
     *   largest measured recovery: a storm (every key refreshed again at every rise, plus retries) breaks it, the measured
     *   behaviour does not. The count is of connections ([CountedOutage]), a floor for requests, because a refusal resets the
     *   open connections.
     */
    @Test
    fun tenServerToggles2sApartSettleAndSendABoundedNumberOfRequests() {
        requireRoot()
        startApp()
        HomeRobot().waitForLoaded()
        counted.install()
        cleanups += "the flapping rules" to { counted.remove() }
        val marker = RevalidatorLog.mark("flap")
        // One marker per rise (written just before the server is let through), so that the passes of each rise are counted apart.
        val riseMarkers = ArrayList<String>()
        val before = counted.connections()
        val samples = ArrayList<String?>()
        try {
            for (toggle in 1..TOGGLES) {
                if (toggle % 2 == 1) {
                    counted.refuse()
                    runBlocking { NetworkGraph.serverReachability.probeNow() }
                } else {
                    riseMarkers += RevalidatorLog.mark("rise$toggle")
                    counted.allow()
                    runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
                }
                val windowEnd = SystemClock.elapsedRealtime() + TOGGLE_MS
                while (SystemClock.elapsedRealtime() < windowEnd) {
                    samples += StatusChip.text()
                    Thread.sleep(SAMPLE_MS)
                }
            }
        } finally {
            counted.allow()
        }
        runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
        StatusChip.awaitGone(Ui.SCREEN_TIMEOUT_MS)
        StatusChip.assertNoneFor(3_000, "after the flapping ended with the server open")
        val tried = counted.connections() - before
        // Every marker must be in the log: a missing one fails here, it never reads as "no pass".
        val passes = RevalidatorLog.passesSince(marker)
        val perRise = riseMarkers.indices.map { rise -> RevalidatorLog.passesSince(riseMarkers[rise], riseMarkers.getOrNull(rise + 1)) }
        val transitions = samples.zipWithNext().count { (a, b) -> a != b }
        reportE2e("e021", "$server flapping: ${samples.size} chip looks, $transitions changes; $tried connections tried; ${passes.size} revalidation passes (${passes.joinToString("; ")}); refused ${counted.refused()} in the last refusal")
        assertTrue("the chip never showed while the server was refused: nothing was flapping", samples.any { it != null })
        assertTrue("the chip changed $transitions times for $TOGGLES toggles (flicker)", transitions <= TOGGLES + 2)
        // CON-20 counts passes per sync key per rise, not log lines: the app has four independent revalidators
        // (LibraryGraph, StarredRepository, AlbumLibraryRepository, ArtistLibraryRepository), each logs one line per rise
        // when it has keys, and each key belongs to exactly one of them. The first run measured 3 lines per rise with
        // keys 1, 1 and 4: 6 keys, each revalidated once. So per rise: at most one line per revalidator, and no more keys than
        // the first rise revalidated (each key at most once per rise: a key revalidated twice, or a storm, raises the count).
        val keysPerRise = perRise.map { rise -> rise.sumOf { RevalidatorLog.keysOf(it) } }
        reportE2e("e021", "$server CON-20 keys per rise: ${keysPerRise.joinToString(" ")}; lines per rise: ${perRise.joinToString(" ") { it.size.toString() }}")
        assertEquals("the flapping case made ${TOGGLES / 2} rises", TOGGLES / 2, perRise.size)
        val firstRiseKeys = keysPerRise.first()
        perRise.forEachIndexed { rise, lines ->
            assertTrue("rise ${rise + 1}: ${lines.size} revalidation lines, more than $REVALIDATORS revalidators (CON-20): ${lines.joinToString("; ")}", lines.size <= REVALIDATORS)
            assertTrue(
                "rise ${rise + 1}: ${keysPerRise[rise]} keys revalidated, more than the $firstRiseKeys of the first rise (a key more than once per rise, CON-20): ${lines.joinToString("; ")}",
                keysPerRise[rise] <= firstRiseKeys,
            )
        }
        val bound = (TOGGLES / 2 + 1) * CONNECTIONS_PER_CYCLE
        assertTrue("the app tried $tried connections to the server during the flapping (bound $bound: $CONNECTIONS_PER_CYCLE per cycle) (CON-20)", tried <= bound)
    }

    // ==== PLB-12 and PLB-11 =====================================================================================

    /**
     * PLB-12: [D, R] offline, D downloaded, R not on the phone. D is moved to [TAIL_MS] before its end and must be left within
     * [END_SLACK_MS] of its end (not cut short by the failure of the next item); then R becomes current and the player
     * pauses on it with "Playback stopped: this song isn't available offline." (no song is skipped).
     */
    @Test
    fun aDownloadedSongPlaysToItsEndBeforeARemoteOne() {
        val (d, r) = albumSongs()
        startApp()
        downloadFromAlbum(d)
        emptyStreamingCache()
        goOfflineByAirplane()
        val player = connectProbe()
        val watch = watchQueue(player)
        startSongs(player, listOf(d, r))
        player.waitForPlaying(d.id, START_MS)
        val duration = player.snapshot().durationMs
        assertTrue("the downloaded song has no duration", duration > TAIL_MS)
        player.seekTo(duration - TAIL_MS)
        val stopped = Ui.string(R.string.playback_stopped_offline_this_song)
        var furthest = 0L
        val deadline = SystemClock.elapsedRealtime() + TAIL_MS + 20_000
        while (!MediaNotice.isShown(stopped) && SystemClock.elapsedRealtime() < deadline) {
            val now = player.snapshot()
            if (now.mediaId == d.id) furthest = maxOf(furthest, now.positionMs)
            Thread.sleep(100)
        }
        val left = watch.departuresFrom(0).filter { it.reason != 1 }.firstOrNull()?.fromPositionMs
        val reached = maxOf(furthest, left ?: 0L)
        val gap = duration - reached
        reportE2e("e021", "$server PLB-12: duration $duration ms, left at ${left ?: "never"}, furthest sampled $furthest, gap $gap ms; moves: ${watch.describe()}")
        assertTrue("PLB-12 confirmed: the downloaded song was left $gap ms before its end (more than $END_SLACK_MS ms); moves: ${watch.describe()}", gap <= END_SLACK_MS)
        // Then the pause on the remote song, with its line: nothing is skipped to another song.
        MediaNotice.await(stopped, Ui.ACTION_TIMEOUT_MS)
        Ui.until("the player to be paused on the remote song", Ui.ACTION_TIMEOUT_MS) {
            val now = player.snapshot()
            now.mediaId == r.id && !now.playWhenReady
        }
    }

    /**
     * PLB-11: the server's port is refused (F2) and a song that is not cached is played, so the player fails and waits to retry
     * (pauses of 0, 1, 2, 4 and 4 s, until the connect budget of 8 s is spent and it pauses). For 22 s, once a second, the mini player's button, the media notification's button and the media
     * session's state are read. They must agree: the app shows "Pause" exactly when the session says PLAYING or BUFFERING, and the
     * notification shows "Pause" in the same samples. A disagreement that lasts two samples in a row is the finding. The case
     * also fails, with its own message, when no session state could be read at all or when the player was never in its retry wait
     * (play-when-ready and not playing) in any sample: agreement among samples that measured nothing proves nothing.
     *
     * PLB-11 was confirmed on 2026-12-04 (device run) and is tracked as a follow-up task, not fixed here: the case is an open finding.
     */
    @OpenFinding("PLB-11")
    @Test
    fun theRetryWaitShowsOneStateInTheAppTheNotificationAndTheSession() {
        requireRoot()
        val (r) = albumSongs()
        startApp()
        emptyStreamingCache()
        val player = connectProbe()
        outage.start()
        startSongs(player, listOf(r))
        // A song that never plays does not peek the player sheet by itself; a user's tap that starts playback does it explicitly.
        scenario!!.onActivity { (it as MainActivity).setBottomSheetInPeek(true) }
        val miniPlayer = PlayerRobot().waitForMiniPlayer()
        val pause =Ui.string(R.string.exo_controls_pause_description)
        var worstRun = 0
        var run = 0
        var sessionReads = 0
        var retryWaitSamples = 0
        val lines = ArrayList<String>()
        repeat(RETRY_SAMPLES) {
            val session = MediaSessionDump.stateOfApp()
            if (session != null) sessionReads++
            // A retry wait: the player is meant to play (play-when-ready) and is not playing, whether it is buffering or idle with its error.
            val inRetryWait = runCatching { player.snapshot() }.getOrNull()?.let { it.playWhenReady && !it.isPlaying } == true
            if (inRetryWait) retryWaitSamples++
            val inApp = runCatching { miniPlayer.isPlaying() }.getOrDefault(false)
            val actions = MediaNotice.mediaActionTitles()
            val inNotification = actions.any { it.contains(pause, ignoreCase = true) }
            val sessionPlaying = MediaSessionDump.isPlayingLike(session)
            val agree = inApp == sessionPlaying && sessionPlaying == inNotification
            run = if (agree) 0 else run + 1
            worstRun = maxOf(worstRun, run)
            lines += "${if (inApp) "Pause" else "Play"}/${MediaSessionDump.nameOf(session)}/${if (inNotification) "Pause" else "Play"}"
            Thread.sleep(1_000)
        }
        outage.stop()
        reportE2e("e021", "$server PLB-11 samples (app/session/notification): ${lines.joinToString(" ")}; session read in $sessionReads of $RETRY_SAMPLES, retry wait in $retryWaitSamples")
        // The check measures nothing unless the session was found and the player was in its wait: say which was missing.
        assertTrue("PLB-11 not measured: no state of the app's media session could be read from `dumpsys media_session` in $RETRY_SAMPLES samples: ${lines.joinToString(" ")}", sessionReads >= 1)
        assertTrue("PLB-11 not measured: the player was never in a retry wait (play-when-ready and not playing) in $RETRY_SAMPLES samples, so the states cannot be compared: ${lines.joinToString(" ")}", retryWaitSamples >= 1)
        assertTrue("PLB-11 confirmed: the app, the media session and the notification disagreed for $worstRun samples in a row (app/session/notification): ${lines.joinToString(" ")}", worstRun < 2)
    }

    // ==== helpers: the app ======================================================================================

    /** The popup's text for a song that cannot play offline (a connectivity reason), built as the app builds it. */
    private fun offlineText(): String =
        PlaybackFailureText.text(instrumentation.targetContext, PlaybackFailureReason.NO_CONNECTION, null)

    private fun startApp() {
        signInWithRetry()
        launchApp()
    }

    /** The provisioner's sign-in ping, twice at most: the shared servers are used by other suites at the same time. */
    private fun signInWithRetry() {
        if (provisioning.server != null) return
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
        HomeRobot().waitForLoaded()
    }

    private fun connectProbe(): PlaybackProbe {
        probe?.let { return it }
        return PlaybackProbe(instrumentation).also {
            probe = it
            it.connect()
        }
    }

    private fun watchQueue(player: PlaybackProbe): QueueWatch = QueueWatch(player).also { watch ->
        watch.start()
        watchers += { watch.stop() }
    }

    /** The Search tab's album page of [title] ([ALBUM] by default). */
    private fun openAlbumPage(title: String = ALBUM): AlbumRobot {
        SearchRobot().open().submit(title)
        tapScrolled("the album \"$title\" in the results", Ui.id("search_result_nested_scroll_view"), Ui.id("album_title_text_view", title))
        return AlbumRobot().waitForLoaded(title)
    }

    /** The album page of [title] reached from the Library tab's saved albums (offline search shows no suggestion list). */
    private fun openSavedAlbumPage(title: String): AlbumRobot {
        LibraryRobot().open()
        LibraryNav.openAlbum(title)
        return AlbumRobot().waitForLoaded(title)
    }

    /** Downloads [songs] from the album's page (their menus) and waits until both stores hold them. */
    private fun downloadFromAlbum(vararg songs: Child) {
        openAlbumPage()
        for (song in songs) {
            openSongMenu(song.title!!)
            DownloadEntries.tapSongDownload()
            Ui.awaitGone("the song menu", Ui.id("download_text_view"), Ui.ACTION_TIMEOUT_MS)
        }
        DownloadStore.awaitComplete(songs.map { it.id }, what = "the songs")
        Ui.back()
    }

    /** Downloads [song] from the open page's row menu. */
    private fun downloadOnPage(song: Child) {
        openSongMenu(song.title!!)
        DownloadEntries.tapSongDownload()
        DownloadStore.awaitComplete(listOf(song.id), what = "the song")
        Ui.awaitGone("the song menu", Ui.id("download_text_view"), Ui.ACTION_TIMEOUT_MS)
    }

    private fun openPlaylistPage(name: String) {
        try {
            LibraryRobot().open().openPlaylistCatalogue().waitForLoaded()
        } catch (e: AssertionError) {
            BottomBar.select(com.gesaracino.cithara.e2e.screens.Tab.HOME)
            LibraryRobot().open().openPlaylistCatalogue().waitForLoaded()
        }
        val page = PlaylistRobot().openPlaylist(name)
        page.waitForTracks()
        Ui.until("the four songs of the playlist", Ui.SCREEN_TIMEOUT_MS) { page.visibleTrackTitles().size >= 4 }
    }

    /** Airplane mode on; waits until the device has no network and the app says so. */
    private fun goOfflineByAirplane() {
        Airplane.enable()
        Ui.until("the device to lose its network", Ui.SCREEN_TIMEOUT_MS) { Airplane.isDisconnected() }
        Ui.until("the app to go offline", Ui.SCREEN_TIMEOUT_MS) { NetworkGraph.offlineMode.current() }
    }

    /** Airplane mode off; waits for the network to be validated again. No tap, no probe: the app finds its way back itself. */
    private fun networkBack() {
        Airplane.disable()
        assertTrue("the emulator's network did not come back validated", Airplane.awaitValidated())
    }

    /** Stands in for process death: nothing the app holds in memory survives, the database does. */
    private fun loseTheMemoryOfTheApp() {
        scenario?.close()
        scenario = null
        for (stop in watchers) runCatching(stop)
        watchers.clear()
        runCatching { probe?.close() }
        probe = null
        assertTrue("the playback service did not stop", restartPlaybackService())
        FavoriteRegistry.clear()
        App.getSubsonicClientInstance(true)
    }

    /** The kinds of the rows waiting in the outbox of the active server. */
    private fun pendingKinds(): List<String> {
        val serverId = provisioning.server!!.serverId
        return runBlocking { AppDatabase.getInstance().outboxDao().forServer(serverId).map { it.kind } }
    }

    private fun ratingAfter(before: Int): Int = if (before == 3) 4 else 3

    /** The songs of [ALBUM]; signs in first, because the server is asked through the app's own client. */
    private fun albumSongs(): List<Child> {
        signInWithRetry()
        return api.songsOf(ALBUM)
    }

    private fun threeSongs(): Triple<Child, Child, Child> {
        val songs = albumSongs()
        return Triple(songs[0], songs[1], songs[2])
    }

    private fun requireRoot() {
        if (!Shell.hasRoot()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "this device has no su for the shell user: the server cannot be refused with iptables (use an emulator image of a userdebug build)")
        }
    }

    private fun step(text: String) = reportE2e("e021", "$server step $text (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        /** Four short songs (19 to 30 s): a compilation. */
        const val ALBUM = "Summer Tape"
        const val ARTIST = "Renée Caillaux"

        /** An EP of [ARTIST] (dataset `al-accents`, album artist = the artist): the artist page lists it under her own albums. */
        const val ARTIST_ALBUM = "Café Nocturne"

        /** The preference key of "Queue syncing". */
        const val QUEUE_SYNCING = "queue_syncing"

        const val START_MS = 30_000L
        const val TAIL_MS = 4_000L

        /** How long the player is watched after it stopped on a song that is not on the phone, to see that no other song plays. */
        const val NO_SKIP_MS = 6_000L

        /** How far from its end a downloaded song may be left (the position's own resolution and the session's report). */
        const val END_SLACK_MS = 1_500L
        const val STOP_NOTICE_MS = 30_000L
        const val QUIET_MS = 25_000L
        const val REMAP_MS = 20_000L
        const val DELIVERY_MS = 120_000L

        const val TOGGLES = 10
        const val TOGGLE_MS = 2_000L
        const val SAMPLE_MS = 250L
        const val CONNECTIONS_PER_CYCLE = 20

        /** The `ReconnectRevalidator` instances of the app. */
        const val REVALIDATORS = 4
        const val RETRY_SAMPLES = 22
    }
}
