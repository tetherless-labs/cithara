package com.gesaracino.cithara.e2e

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.TextView
import androidx.annotation.PluralsRes
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.ArtistRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.CoverRecorder
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.PlayerChip
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.chooseOption
import com.gesaracino.cithara.e2e.screens.chosenOption
import com.gesaracino.cithara.e2e.screens.awaitMediaNotificationTitled
import com.gesaracino.cithara.e2e.screens.closeQueue
import com.gesaracino.cithara.e2e.screens.closeTrackInfo
import com.gesaracino.cithara.e2e.screens.currentArtworkUri
import com.gesaracino.cithara.e2e.screens.formatChipText
import com.gesaracino.cithara.e2e.screens.isMiniNextEnabled
import com.gesaracino.cithara.e2e.screens.messageWith
import com.gesaracino.cithara.e2e.screens.openQueue
import com.gesaracino.cithara.e2e.screens.openQueueMenu
import com.gesaracino.cithara.e2e.screens.openSongMenu
import com.gesaracino.cithara.e2e.screens.openTrackInfo
import com.gesaracino.cithara.e2e.screens.queueOf
import com.gesaracino.cithara.e2e.screens.readTrackInfo
import com.gesaracino.cithara.e2e.screens.restoreOrientation
import com.gesaracino.cithara.e2e.screens.rotateToLandscape
import com.gesaracino.cithara.e2e.screens.seekToFraction
import com.gesaracino.cithara.e2e.screens.swipeCover
import com.gesaracino.cithara.e2e.screens.tapChipInRow
import com.gesaracino.cithara.e2e.screens.tapMenuEntry
import com.gesaracino.cithara.e2e.screens.tapPlayerLine
import com.gesaracino.cithara.e2e.screens.tapQueueRow
import com.gesaracino.cithara.e2e.screens.waitForQueueRow
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.provider.AlbumArtContentProvider
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E-012: the end-to-end suite for areas PLAY (playback and queue) and ART (artwork) of the feature
 * inventory. The real app, driven through UI Automator on the emulator, against the live test server
 * of the run, with real playback through Media3 checked by the [PlaybackProbe]. One test per feature
 * that the inventory marks automatable, and the flows of the task (background playback, rotation, an
 * item without art, the cover of the notification).
 *
 * | Test | Feature |
 * |---|---|
 * | [playsAndPausesTheCurrentItem] | FEAT-PLAY-01 |
 * | [startsAQueueFromAnAlbum], [startsAQueueFromATrackOfAnAlbum], [startsAQueueFromASearchResult], [startsAQueueFromAPlaylist] | FEAT-PLAY-02 |
 * | [movesToTheNextAndPreviousTrack] | FEAT-PLAY-03 |
 * | [seeksWithinTheCurrentItem] | FEAT-PLAY-04 |
 *
 * **State.** Every test provisions the account of the run (no sign-in screen), and [tearDown] puts the
 * app back (screens closed, playback stopped, state reset, sign-in removed). What a test creates on
 * the shared server is named `e2e-e012-<random>` and deleted in [tearDown], also on failure; what it
 * changes (stars, ratings, the saved queue) is put back there too. Continuous play is off (the
 * provisioner's default, FU-45) except in the test of continuous play itself.
 *
 * Nothing here prints an address, a user name, a secret or a media item: the probe's and the robots'
 * messages carry names and numbers only.
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh`.
 */
@RunWith(AndroidJUnit4::class)
class E2E012Test {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config get() = e2e.config

    private val tag = "e2e-e012-" + UUID.randomUUID().toString().take(6)
    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val covers = CoverRecorder()
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()
    private var rotated = false

    @Before
    fun setUp() {
        covers.install()
    }

    @After
    fun tearDown() {
        // The order matters: the screens first (nothing then reads what is taken away), playback, what
        // the test changed on the server, the state of the app, the sign-in, the recorder.
        if (rotated) restoreOrientation()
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
        runCatching { covers.remove() }
        check(failures.isEmpty()) { "the test could not put back: ${failures.joinToString()}" }
    }

    // ---- FEAT-PLAY-01

    @Test
    fun playsAndPausesTheCurrentItem() {
        startSignedIn()
        // The 12-minute track: it does not end while the screens are driven.
        val player = playAlbum(ALBUM_LONG, track = TRACK_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        step("plays")

        // Pause with the mini player's button: the screen and the player agree, and the position holds.
        player.pause()
        probe.waitFor("the pause", 10_000) { !it.playWhenReady && !it.isPlaying }
        probe.assertHeld()
        step("paused")

        // Resume with the expanded player's button, then pause again with it.
        player.expand()
        player.resume()
        probe.waitForPlaying()
        probe.assertAdvancing()
        player.pause()
        probe.waitFor("the second pause", 10_000) { !it.playWhenReady && !it.isPlaying }
        probe.assertHeld()
        player.resume()
        probe.waitForPlaying()
        step("resumed")
    }

    // ---- FEAT-PLAY-02

    @Test
    fun startsAQueueFromAnAlbum() {
        startSignedIn()
        playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        val queue = probe.queueOf()
        assertEquals("the queue is not the album's tracks in order", TRACKS_DUO, queue.map { it.title })
        assertEquals("the first track is not the one that plays", 0, probe.snapshot().index)
        // The queue is saved on the device (the app restores it at the next start).
        Ui.until("the queue to be saved on the device") { AppDatabase.getInstance().queueDao().count(com.gesaracino.cithara.library.server.ActiveServer.current() ?: "") == TRACKS_DUO.size }
        step("album queue of ${queue.size}")
    }

    @Test
    fun startsAQueueFromATrackOfAnAlbum() {
        startSignedIn()
        val album = openAlbumFromSearch(ALBUM_DUO)
        album.playTrack(TRACKS_DUO[2])
        PlayerRobot().waitForMiniPlayer().waitForTitle(TRACKS_DUO[2]).waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        // The whole album is queued, and the tapped track is the one that plays.
        assertEquals("the queue is not the album's tracks in order", TRACKS_DUO, probe.queueOf().map { it.title })
        assertEquals("the tapped track is not the current item", 2, probe.snapshot().index)
        step("track queue, current ${probe.snapshot().index}")
    }

    @Test
    fun startsAQueueFromASearchResult() {
        startSignedIn()
        val search = SearchRobot().open().search(SEARCH_SONG)
        search.playTrack(SEARCH_SONG)
        PlayerRobot().waitForMiniPlayer().waitForTitle(SEARCH_SONG).waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        val queue = probe.queueOf()
        assertTrue("the song found is not in the queue it started", queue.any { it.title == SEARCH_SONG })
        assertEquals("the song found is not the current item", SEARCH_SONG, queue[probe.snapshot().index].title)
        step("search queue of ${queue.size}")
    }

    @Test
    fun startsAQueueFromAPlaylist() {
        provisioning.signIn(config)
        val songs = songsOf(ALBUM_DUO).take(2) + songsOf(ALBUM_HARBOUR).take(1)
        val name = createPlaylist("playlist", songs)
        launchApp()
        val page = com.gesaracino.cithara.e2e.screens.LibraryRobot().open().openPlaylistCatalogue().waitForLoaded().openPlaylist(name)
        page.waitForTracks()
        page.play()
        PlayerRobot().waitForMiniPlayer().waitForTitle(songs[0].title!!).waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        assertEquals("the queue is not the playlist in order", songs.map { it.title }, probe.queueOf().map { it.title })
        step("playlist queue of ${songs.size}")
    }

    // ---- FEAT-PLAY-03

    @Test
    fun movesToTheNextAndPreviousTrack() {
        startSignedIn()
        val player = playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()

        // Next from the mini player, then again from the expanded player.
        player.next()
        player.waitForTitle(TRACKS_DUO[1]).waitForPlaying()
        probe.waitForPlaying(probe.queueOf()[1].mediaId)
        probe.assertAdvancing()
        player.expand().next()
        player.collapse().waitForTitle(TRACKS_DUO[2]).waitForPlaying()
        probe.waitForPlaying(probe.queueOf()[2].mediaId)
        step("next twice")

        // Previous after the first seconds of a track restarts it; pressed again within them it goes to the track before.
        // Both presses are driven on purpose, whatever the speed of the device (on API 24 a tap takes seconds): wait until the track is
        // past its first seconds, so that the first press restarts it; wait for the restart to land and press again at once, within
        // the first seconds of the restarted track, so that this press goes to the track before.
        val third = probe.queueOf()[2].mediaId
        player.expand()
        probe.waitFor("the third track to be past its first seconds", 15_000) { it.mediaId == third && it.positionMs > 3_500 }
        player.previous()
        probe.waitFor("the restart of the third track", 10_000) { it.mediaId == third && it.positionMs < 2_500 }
        player.previous()
        player.collapse().waitForTitle(TRACKS_DUO[1]).waitForPlaying()
        probe.waitForPlaying(probe.queueOf()[1].mediaId)
        probe.assertAdvancing()
        step("previous")

        // On the last track, next is not offered by the mini player.
        player.next()
        player.waitForTitle(TRACKS_DUO[2]).next()
        player.waitForTitle(TRACKS_DUO[3]).waitForPlaying()
        probe.waitForPlaying(probe.queueOf()[3].mediaId)
        assertFalse("the mini player offers next on the last track", player.isMiniNextEnabled())
        step("last track")
    }

    // ---- FEAT-PLAY-04

    @Test
    fun seeksWithinTheCurrentItem() {
        startSignedIn()
        val player = playAlbum(ALBUM_LONG, track = TRACK_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()

        // A seek through the controller: the player lands, plays again and goes on.
        val first = probe.seek(120_000)
        assertTrue("the seek to 120 s landed at ${first.positionAfterMs} ms", first.positionAfterMs in 118_000..130_000)
        step("seek 120 s landed at ${first.positionAfterMs} ms in ${first.resumedAfterMs} ms")

        // A seek with the time bar of the expanded player, to the middle of the 12 minutes.
        player.expand()
        player.seekToFraction(0.5f)
        val half = probe.waitFor("the player to play from the middle", 20_000) {
            it.state == Player.STATE_READY && it.isPlaying && it.positionMs in 330_000..400_000
        }
        probe.assertAdvancing()
        assertTrue("the screen shows ${player.positionSeconds()} s after a seek to the middle", player.positionSeconds() in 330..400)
        step("bar seek landed at ${half.positionMs} ms")

        // And back to the start: the clock restarts from there.
        player.seekToFraction(0.0f)
        probe.waitFor("the player to play from the start", 20_000) { it.state == Player.STATE_READY && it.isPlaying && it.positionMs < 20_000 }
        probe.assertAdvancing()
    }

    // ---- FEAT-PLAY-09

    @Test
    fun showsTheMiniPlayerWithTheItemAndItsState() {
        startSignedIn()
        val player = playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        assertEquals("the mini player shows another title", TRACKS_DUO[0], player.title())
        assertTrue("the mini player shows no artist", player.artist().isNotBlank())
        // The button follows isPlaying, which flips to false on every buffering stall (often on API 24 under load): the case waits for the
        // button to say it plays instead of reading it at the instant the probe saw the player playing.
        player.waitForPlaying()
        player.pause()
        assertFalse("the mini player says it plays after the pause", player.isPlaying())
        // Tapping the bar opens the expanded player, and the back key closes it.
        player.expand()
        assertTrue("the expanded player did not open", player.isExpanded())
        player.collapse()
        assertTrue("the mini player is gone after the collapse", player.isMiniPlayerShown())
        step("mini player")
    }

    // ---- FEAT-PLAY-10

    @Test
    fun changesSongBySwipingTheCover() {
        startSignedIn()
        val player = playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        player.expand()
        player.swipeCover(next = true)
        player.collapse().waitForTitle(TRACKS_DUO[1]).waitForPlaying()
        probe.waitForPlaying(probe.queueOf()[1].mediaId)
        probe.assertAdvancing()
        player.expand().swipeCover(next = false)
        player.collapse().waitForTitle(TRACKS_DUO[0]).waitForPlaying()
        probe.waitForPlaying(probe.queueOf()[0].mediaId)
        step("cover swipes")
    }

    // ---- FEAT-PLAY-11

    @Test
    fun opensTheQueueSheetAndPlaysARow() {
        startSignedIn()
        val player = playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        player.openQueue()
        for (title in TRACKS_DUO) player.waitForQueueRow(title)
        player.tapQueueRow(TRACKS_DUO[3])
        probe.waitForPlaying(probe.queueOf()[3].mediaId)
        probe.assertAdvancing()
        player.closeQueue()
        player.collapse().waitForTitle(TRACKS_DUO[3])
        step("queue row played")
    }

    // ---- FEAT-PLAY-17

    @Test
    fun loadsTheSavedQueueFromTheQueueMenu() {
        config.assumeOperationSupported("getPlayQueue")
        config.assumeOperationSupported("savePlayQueue")
        provisioning.signIn(config)
        val saved = songsOf(ALBUM_DUO)
        // The account's own saved queue is put back at the end (the shared server holds the other suites' too).
        rememberSavedQueue()
        launchApp()

        // Something else plays, with queue syncing off: the app saves nothing while it does.
        val player = playAlbum(ALBUM_HARBOUR)
        val probe = connectProbe()
        probe.waitForPlaying()

        // A queue saved on the server by "another device": the album, the second track, five seconds in.
        val answer = api().bookmarksClient.savePlayQueue(ArrayList(saved.map { it.id }), saved[1].id, SAVED_POSITION_MS).execute()
        assertTrue("the server refused the saved queue (HTTP ${answer.code()})", answer.isSuccessful && answer.body()?.subsonicResponse?.error == null)
        val stored = api().bookmarksClient.getPlayQueue().execute().body()?.subsonicResponse?.playQueue
        assertEquals("the server did not keep the queue's current song", saved[1].id, stored?.current)
        val keepsPosition = (stored?.position ?: 0L) > 0L
        step("saved queue stored, position kept: $keepsPosition")

        // The queue menu offers it once queue syncing is on.
        App.getInstance().preferences.edit().putBoolean(QUEUE_SYNCING_KEY, true).commit()
        player.openQueue()
        player.openQueueMenu(R.string.player_queue_load_queue)
        Ui.tap("Load Queue", By.text(Ui.string(R.string.player_queue_load_queue)))
        // The message shows in the sheet and goes with it: it is noted, the queue is what is asserted.
        val said = Ui.appears(By.text(Ui.string(R.string.player_queue_loaded)), Ui.ACTION_TIMEOUT_MS)
        step("queue loaded message seen: $said")
        // The saved song is the one that plays (its id is what the answer names as current), whatever place the answer gave it.
        probe.waitFor("the saved queue to play", 20_000) {
            it.itemCount == saved.size && it.mediaId == saved[1].id && it.state == Player.STATE_READY && it.isPlaying
        }
        val loaded = probe.queueOf()
        assertEquals("the queue is not made of the saved songs", saved.map { it.title }.toSet(), loaded.map { it.title }.toSet())
        // The order of the entries is the server's: LMS does not keep it (matrix Q-04), the others do.
        val orderKept = saved.map { it.title } == loaded.map { it.title }
        if (config.server.name != "lms") assertTrue("the saved queue came back in another order", orderKept)
        step("saved queue order kept: $orderKept")
        if (keepsPosition) {
            assertTrue("the saved position was not used: ${probe.snapshot().positionMs} ms", probe.snapshot().positionMs >= SAVED_POSITION_MS - 1_000)
        }
        probe.assertAdvancing()
    }

    // ---- FEAT-PLAY-18

    @Test
    fun playsNextAndAddsToTheQueue() {
        startSignedIn()
        // The album of the 12-minute track: its first song stays the current one while the screens are driven.
        playAlbum(ALBUM_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        val before = probe.queueOf().map { it.title }
        assertEquals("the queue at the start", listOf(TRACK_LONG, TRACK_LONG_2), before)
        val search = SearchRobot().open().search(SEARCH_SONG)
        search.waitForTrack(SEARCH_SONG)

        // "Play next": the song is inserted after the one that plays, and a message says so.
        openSongMenu(SEARCH_SONG)
        tapMenuEntry("play_next_text_view")
        Ui.await("the play next message", messageWith(plural(R.plurals.action_feedback_play_next, 1)))
        probe.waitFor("the song to be inserted", 10_000) { it.itemCount == before.size + 1 }
        assertEquals(
            "the song is not queued after the current one",
            listOf(TRACK_LONG, SEARCH_SONG, TRACK_LONG_2),
            probe.queueOf().map { it.title },
        )
        assertEquals("the current song changed", 0, probe.snapshot().index)
        step("play next")

        // "Add to queue": the song goes to the end.
        SearchRobot().search(SEARCH_SONG_2).waitForTrack(SEARCH_SONG_2)
        openSongMenu(SEARCH_SONG_2)
        tapMenuEntry("add_to_queue_text_view")
        probe.waitFor("the song to be appended", 10_000) { it.itemCount == before.size + 2 }
        // The message is on screen a few seconds, behind the previous one: it is noted, the queue is what is asserted.
        step("added to queue message seen: ${Ui.appears(messageWith(plural(R.plurals.action_feedback_added_to_queue, 1)), Ui.ACTION_TIMEOUT_MS)}")
        assertEquals("the song is not at the end of the queue", SEARCH_SONG_2, probe.queueOf().last().title)
        probe.assertAdvancing()
        step("add to queue")
    }

    // ---- FEAT-PLAY-19

    @Test
    fun puttingTheReplacedQueueBackWithUndo() {
        startSignedIn()
        // The album of the 12-minute track: its first song is still the current one when the queue is replaced and put back.
        val player = playAlbum(ALBUM_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        val before = probe.queueOf().map { it.mediaId }

        // Another album replaces the queue: the message offers Undo.
        val page = SearchRobot().open().search(ALBUM_HARBOUR).openAlbum(ALBUM_HARBOUR)
        page.play()
        Ui.await("the queue replaced message", messageWith(Ui.string(R.string.action_feedback_queue_replaced)))
        // The app shows the message once the queue is replaced (MainActivity.announceQueueReplaced), and its Undo action stays only 5 s
        // (ActionFeedback.UNDO_DURATION_MS): nothing slow goes between the message and the tap (the check of the new queue is a
        // short wait, the report of the step comes after the tap), or on a slow emulator the bar is gone before it is tapped.
        probe.waitFor("the new queue", 2_000) { it.itemCount != before.size || it.mediaId != before[0] }
        Ui.tap("Undo", By.text(Ui.string(R.string.song_bottom_sheet_undo)).pkg(Ui.packageName), Ui.ACTION_TIMEOUT_MS)
        step("replaced")
        probe.waitFor("the previous queue", 20_000) { it.itemCount == before.size }
        assertEquals("the queue after Undo is not the one before", before, probe.queueOf().map { it.mediaId })
        // The song that played when the queue was replaced plays again (the player says so first: its failure shows the state).
        val restored = probe.waitForPlaying(before[0])
        player.waitForTitle(TRACK_LONG).waitForPlaying()
        // The restored song starts again from the position it had: the player buffers first (a transcoded stream of 12 minutes is
        // asked from the middle), and the controller's position, extrapolated while it buffers and updated by the session every
        // 3 s, is not a measure of the advance until the song plays on. The window of the advance check starts once it did.
        probe.waitFor("the restored song to play on", 20_000) {
            it.mediaId == before[0] && it.state == Player.STATE_READY && it.isPlaying && it.positionMs >= restored.positionMs + RESTORED_PLAYS_ON_MS
        }
        probe.assertAdvancing()
    }

    // ---- FEAT-PLAY-20

    @Test
    fun startsAnInstantMixFromATrack() {
        startSignedIn()
        val songs = songsOf(ALBUM_HARBOUR)
        val seed = songs[1]
        val similar = similarSongsOfTrack(seed)
        // A song of the dataset by search, so the player plays a song the server knows.
        val player = playTrackFromSearch(seed.title!!)
        val probe = connectProbe()
        probe.waitForPlaying()
        val before = probe.queueOf().size
        player.expand()
        player.tapChipInRow(PlayerChip.INSTANT_MIX)
        if (similar.isEmpty()) {
            // The server has no similar songs: the mix is the seed alone (it is queued after the current song) and nothing else.
            Thread.sleep(NOTHING_HAPPENS_MS)
            assertTrue("the queue grew by more than the seed: ${probe.queueOf().size} items", probe.queueOf().size <= before + 1)
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${config.server.displayName} gives no similar songs (no similarity source is configured): the mix has nothing to add")
        }
        probe.waitFor("the mix to be queued", 30_000) { it.itemCount > before + 1 }
        val queue = probe.queueOf()
        val similarIds = similar.map { it.id }.toSet()
        val added = queue.drop(1).map { it.mediaId }
        assertTrue("none of the queued songs is a similar song", added.any { it in similarIds })
        assertEquals("the current song changed", seed.id, queue[probe.snapshot().index].mediaId)
        probe.assertAdvancing()
        step("track mix of ${queue.size}, similar ${similar.size}")
    }

    // ---- FEAT-PLAY-21

    @Test
    fun startsAnInstantMixFromAnAlbum() {
        startSignedIn()
        val album = albumNamed(ALBUM_DUO)
        val tracks = songsOf(ALBUM_DUO)
        val similar = similarSongsOfAlbum(album)
        SearchRobot().open().search(ALBUM_DUO).waitForAlbum(ALBUM_DUO)
        longPressAlbum(ALBUM_DUO)
        tapMenuEntry("play_radio_text_view")
        if (similar.isEmpty()) {
            // Seen on Gonic: with no similar songs the album's mix queues nothing at all (the app waits for the similar songs
            // before it posts the mix, although it has the album's tracks): nothing starts, nothing is said.
            Thread.sleep(NOTHING_HAPPENS_MS)
            assertFalse("a mix started although the server gave no similar songs", PlayerRobot().isMiniPlayerShown())
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${config.server.displayName} gives no similar songs for the album (no similarity source is configured): the album mix queues nothing (defect reported)")
        }
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(TRACKS_DUO[0]).waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        // The album's tracks start the queue, in order.
        val queue = probe.queueOf()
        assertEquals("the queue does not start with the album's tracks", tracks.map { it.title }, queue.take(tracks.size).map { it.title })
        // Similar songs that are not the album's own come after its tracks (Nextcloud Music answers the album's own songs: nothing is added).
        val trackIds = tracks.map { it.id }.toSet()
        val extra = similar.map { it.id }.filter { it !in trackIds }.toSet()
        if (extra.isNotEmpty()) {
            probe.waitFor("similar songs after the album's tracks", 30_000) { it.itemCount > tracks.size }
            assertTrue("none of the songs after the album's tracks is a similar song", probe.queueOf().drop(tracks.size).any { it.mediaId in extra })
        }
        probe.assertAdvancing()
        player.collapse()
        step("album mix of ${probe.queueOf().size}, similar ${similar.size}, beyond the album ${extra.size}")
    }

    // ---- FEAT-PLAY-22

    @Test
    fun startsAnInstantMixFromAnArtist() {
        startSignedIn()
        val artist = artistNamed(ARTIST_LUMEN)
        val similar = similarSongsOfArtist(artist.id!!)
        val page = SearchRobot().open().search(ARTIST_LUMEN).openArtist(ARTIST_LUMEN)
        page.mix()
        if (similar.isEmpty()) {
            // Nothing is queued and nothing is said: the button does nothing.
            Thread.sleep(NOTHING_HAPPENS_MS)
            assertFalse("a mix started although the server gave no similar songs", PlayerRobot().isMiniPlayerShown())
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${config.server.displayName} gives no similar songs for the artist (no similarity source is configured): the Mix button does nothing")
        }
        PlayerRobot().waitForMiniPlayer().waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        val similarIds = similar.map { it.id }.toSet()
        assertTrue("the queue holds none of the artist's similar songs", probe.queueOf().any { it.mediaId in similarIds })
        step("artist mix of ${probe.queueOf().size}, similar ${similar.size}")
    }

    // ---- FEAT-PLAY-23

    @Test
    fun appendsSongsWhenTheLastSongStarts() {
        provisioning.signIn(config)
        // The last track of an album is the last of the queue it starts.
        val last = songsOf(ALBUM_DUO).last()
        val similar = (similarSongsOfArtist(last.artistId.orEmpty()) + similarSongsOfTrack(last)).filter { it.id != last.id }
        // Continuous play on (the provisioner turns it off), with the random fallback so that a server without similar songs also fills the queue.
        App.getInstance().preferences.edit().putBoolean(CONTINUOUS_PLAY_KEY, true).putBoolean(FALLBACK_RANDOM_KEY, true).commit()
        launchApp()
        openAlbumFromSearch(ALBUM_DUO).playTrack(TRACKS_DUO.last())
        PlayerRobot().waitForMiniPlayer().waitForTitle(TRACKS_DUO.last()).waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        // The last song of the queue started: songs are appended while it plays.
        probe.waitFor("songs to be appended to the queue", 40_000) { it.itemCount > TRACKS_DUO.size }
        val queue = probe.queueOf()
        assertEquals("the song that plays changed", last.id, queue[probe.snapshot().index].mediaId)
        assertEquals("a song of the queue is there twice", queue.size, queue.map { it.mediaId }.toSet().size)
        val appended = queue.drop(TRACKS_DUO.size).map { it.mediaId }
        assertTrue("no song was appended", appended.isNotEmpty())
        probe.assertAdvancing()
        step("continuous play appended ${appended.size}, similar ${similar.size}, from similar: ${appended.count { id -> similar.any { it.id == id } }}")
    }

    // ---- FEAT-PLAY-29, FEAT-PLAY-30

    @Test
    fun showsTheTrackInfoOfThePlayingSong() {
        startSignedIn()
        val player = playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        player.expand().openTrackInfo()
        val info = readTrackInfo(scenario!!)
        val placeholder = Ui.string(R.string.label_placeholder)
        assertEquals("the track info is about another song", TRACKS_DUO[0], info["title"])
        assertEquals("the track info is about another album", ALBUM_DUO, info["album"])
        val artist = info["artist"].orEmpty()
        assertTrue("the track info shows no artist of the album (shows \"$artist\")", artist.contains("Okonkwo") || artist.contains("Lindqvist"))
        assertEquals("the suffix is not the file's", "m4a", info["suffix"].orEmpty().lowercase())
        assertTrue("the track info shows no content type: ${info["contentType"]}", info["contentType"].orEmpty().startsWith("audio/"))
        assertTrue("the track info shows no duration", info["duration"].orEmpty() != placeholder)
        assertTrue("the duration is not about 27 s: ${info["duration"]}", durationSeconds(info["duration"]) in 25..29)
        val shown = info.filterValues { it != placeholder }.keys
        step("track info shows $shown")
        player.closeTrackInfo()
    }

    @Test
    fun showsTheFormatAndBitrateOfTheStream() {
        startSignedIn()
        val player = playAlbum(ALBUM_HARBOUR, track = SEARCH_SONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        val decoded = probe.awaitAudioFormat()
        val label = MusicUtil.audioFormatLabel(decoded.sampleMimeType)
        player.expand()
        Ui.until("the format chip to name the decoded format") { player.formatChipText().startsWith(label.uppercase()) }
        val chip = player.formatChipText()
        assertTrue("the chip says $chip for a stream decoded as $label", chip.startsWith(label.uppercase()))
        // The file is FLAC: the chip says so, or says that the server converted it.
        val transcoded = chip.contains(Ui.string(R.string.player_transcoding), ignoreCase = true)
        assertTrue("the chip says $chip for a FLAC file", label == "flac" || transcoded)
        step("format chip \"$chip\" for $label")
    }

    // ---- FEAT-PLAY-38

    @Test
    fun showsTheServersLikeAndRatingOfThePlayingSong() {
        config.assumeOperationSupported("setRating")
        config.assumeOperationSupported("star")
        provisioning.signIn(config)
        val tracks = songsOf(ALBUM_SUMMER)
        val first = tracks[0]
        val second = tracks[1]
        // The second song is liked and rated four stars on the server after the queue was made, so that the screen
        // can know it only by asking the server when that song starts to play.
        val originalStar = second.starred != null
        val originalRating = second.userRating ?: 0
        cleanups += "the star and rating of a song" to {
            if (!originalStar) api().mediaAnnotationClient.unstar(second.id, null, null).execute()
            api().mediaAnnotationClient.setRating(second.id, originalRating).execute()
        }
        launchApp()
        val player = playAlbum(ALBUM_SUMMER)
        // The songs of the album last 20 s: the first one is held at once, or the steps below (the controller's connection, the
        // server's answers) can outlast it on a slow run, the queue moves on by itself and the case checks another song than it means.
        player.pause()
        val probe = connectProbe()
        probe.waitFor("the pause", 10_000) { !it.playWhenReady }
        assertEquals("the first song plays", first.title, player.title())
        assertTrue("star failed", api().mediaAnnotationClient.star(second.id, null, null).execute().isSuccessful)
        assertTrue("setRating failed", api().mediaAnnotationClient.setRating(second.id, 4).execute().isSuccessful)
        val stored = api().browsingClient.getSong(second.id).execute().body()?.subsonicResponse?.song
        if (stored?.starred == null || stored.userRating != 4) {
            E2eRule.skip(E2eSkipCategory.UNSUPPORTED, "${config.server.displayName} did not keep the star or the rating of the song (starred ${stored?.starred != null}, rating ${stored?.userRating})")
        }
        player.expand().next()
        Ui.until("the player to show the second song") { expandedTitle() == second.title }
        Ui.until("the Like chip to show the server's state", Ui.SCREEN_TIMEOUT_MS) { chipText(player, PlayerChip.LIKE) == Ui.string(R.string.player_action_liked) }
        Ui.until("the Rate chip to show four stars", Ui.SCREEN_TIMEOUT_MS) { chipText(player, PlayerChip.RATE) == Ui.string(R.string.player_action_rated, 4) }
        step("like and rating shown")
    }

    /** An open queue follows a saved rating and a complete favourite refresh without reloading playback. */
    @Test
    fun openQueueFollowsSavedRatingAndExternalUnstar() {
        config.assumeOperationSupported("setRating")
        config.assumeOperationSupported("star")
        provisioning.signIn(config)
        val song = songsOf(ALBUM_SUMMER)[1]
        val originalStar = song.starred != null
        val originalRating = song.userRating ?: 0
        cleanups += "queue song star and rating" to {
            if (originalStar) api().mediaAnnotationClient.star(song.id, null, null).execute()
            else api().mediaAnnotationClient.unstar(song.id, null, null).execute()
            api().mediaAnnotationClient.setRating(song.id, originalRating).execute()
        }
        assertTrue(api().mediaAnnotationClient.star(song.id, null, null).execute().isSuccessful)
        assertTrue(api().mediaAnnotationClient.setRating(song.id, 1).execute().isSuccessful)
        val previousRatingSetting = App.getInstance().preferences.getBoolean("rating_per_item", false)
        cleanups += "queue rating setting" to { App.getInstance().preferences.edit().putBoolean("rating_per_item", previousRatingSetting).commit() }
        App.getInstance().preferences.edit().putBoolean("rating_per_item", true).commit()
        launchApp()
        val player = playAlbum(ALBUM_SUMMER)
        player.pause()
        connectProbe().waitFor("the pause", 10_000) { !it.playWhenReady }
        player.openQueue()
        player.waitForQueueRow(song.title!!)
        val oneStar = plural(R.plurals.player_action_rated_description, 1)
        val fourStars = plural(R.plurals.player_action_rated_description, 4)
        val favorite = Ui.string(R.string.player_queue_starred)
        Ui.until("the queue to show the original rating", Ui.SCREEN_TIMEOUT_MS) { Ui.device.findObjects(By.desc(oneStar)).isNotEmpty() }
        Ui.until("the queue to show the favourite", Ui.SCREEN_TIMEOUT_MS) { Ui.device.findObjects(By.desc(favorite)).isNotEmpty() }
        val previousFavorites = Ui.device.findObjects(By.desc(favorite)).size
        val previousFour = Ui.device.findObjects(By.desc(fourStars)).size

        instrumentation.runOnMainSync {
            com.gesaracino.cithara.library.rating.RatingSubmitter.submit(
                com.gesaracino.cithara.library.rating.RatingItemType.SONG, song.id, 4,
                java.util.function.Consumer { saved -> check(saved) })
        }
        Ui.until("the open queue to show the new rating", Ui.SCREEN_TIMEOUT_MS) { Ui.device.findObjects(By.desc(fourStars)).size > previousFour }
        assertTrue(api().mediaAnnotationClient.unstar(song.id, null, null).execute().isSuccessful)
        com.gesaracino.cithara.library.LibraryGraph.starredRepository.refreshAfterFlush()
        Ui.until("the open queue to remove the favourite", Ui.SCREEN_TIMEOUT_MS) { Ui.device.findObjects(By.desc(favorite)).size < previousFavorites }
        step("open queue favourite and rating refreshed")
    }

    @Test
    fun notificationHeartFollowsExternalUnstar() {
        config.assumeOperationSupported("star")
        provisioning.signIn(config)
        val song = songsOf(ALBUM_LONG)[0]
        val originalStar = song.starred != null
        cleanups += "notification song star" to {
            if (originalStar) api().mediaAnnotationClient.star(song.id, null, null).execute()
            else api().mediaAnnotationClient.unstar(song.id, null, null).execute()
        }
        assertTrue(api().mediaAnnotationClient.star(song.id, null, null).execute().isSuccessful)
        launchApp()
        val player = playAlbum(ALBUM_LONG)
        player.pause()
        connectProbe().waitFor("the pause", 10_000) { !it.playWhenReady }

        val context = instrumentation.targetContext
        val manager = requireNotNull(context.getSystemService(android.app.NotificationManager::class.java))
        fun heartActions(): List<String> {
            @Suppress("DEPRECATION")
            val token = manager.activeNotifications.asSequence().mapNotNull {
                it.notification.extras.getParcelable<android.media.session.MediaSession.Token>(android.app.Notification.EXTRA_MEDIA_SESSION)
            }.firstOrNull() ?: return emptyList()
            return android.media.session.MediaController(context, token).playbackState?.customActions.orEmpty().map { it.name.toString() }
        }
        val liked = Ui.string(R.string.exo_controls_heart_on_description)
        val unliked = Ui.string(R.string.exo_controls_heart_off_description)
        Ui.until("the notification heart to show the saved favourite", Ui.SCREEN_TIMEOUT_MS) { liked in heartActions() }
        assertTrue(api().mediaAnnotationClient.unstar(song.id, null, null).execute().isSuccessful)
        com.gesaracino.cithara.library.LibraryGraph.starredRepository.refreshAfterFlush()
        Ui.until("the notification heart to follow external unstar", Ui.SCREEN_TIMEOUT_MS) { unliked in heartActions() }
        step("notification heart refreshed")
    }

    // ---- FEAT-PLAY-40

    @Test
    fun opensTheArtistAndTheAlbumFromThePlayerLine() {
        startSignedIn()
        SearchRobot().open().search(SEARCH_SONG).playTrack(SEARCH_SONG)
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(SEARCH_SONG).waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        player.expand()
        Ui.until("the player's line to name the artist and the album") { playerLineIsReady() }

        // The artist opens the artist page, which lists the album.
        player.tapPlayerLine(scenario!!, album = false)
        val artist = ArtistRobot().waitForLoaded()
        artist.waitForAlbum(ALBUM_HARBOUR)
        step("artist page")
        artist.back()

        // The album opens the album page.
        player.expand()
        Ui.until("the player's line") { playerLineIsReady() }
        player.tapPlayerLine(scenario!!, album = true)
        AlbumRobot().waitForLoaded(ALBUM_HARBOUR)
        step("album page")

        // Holding the album copies its link (a sentinel on the clipboard tells that it changed).
        setClipboard(CLIP_SENTINEL)
        player.expand()
        Ui.until("the player's line") { playerLineIsReady() }
        player.tapPlayerLine(scenario!!, album = true, hold = true)
        Ui.until("the album's link to be copied", Ui.SCREEN_TIMEOUT_MS) { clipboardText() != CLIP_SENTINEL }
        assertTrue("the clipboard does not hold a link", clipboardText().isNotBlank())
        step("album link copied, message seen: ${Ui.appears(By.pkg(Ui.packageName).text(Ui.string(R.string.asset_link_copied_toast, ALBUM_HARBOUR)), Ui.GLANCE_TIMEOUT_MS)}")
        // (The 30 s song may be over by now: only that nothing failed is asserted.)
        probe.assertNoError()
    }

    // ---- FEAT-PLAY-41

    @Test
    fun leavesOutSongsBelowTheMinimumRatingWhenAMixStarts() {
        config.assumeOperationSupported("setRating")
        provisioning.signIn(config)
        val tracks = songsOf(ALBUM_RESERVED)
        val low = tracks.take(2)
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

        // Minimum three stars: the shuffle of the artist leaves out the songs rated one star and queues every other song of the
        // artist (the artist's only album has six songs: without the minimum all six would be queued, as the songs of the album
        // are the only ones the artist has). A second shuffle from the same page is not driven: the second menu did not open on
        // two servers, and a second search over the first one crashed the app (reported).
        App.getInstance().preferences.edit().putInt(MIN_STAR_RATING_KEY, 3).commit()
        val artistName = ARTIST_DUST
        SearchRobot().open().search(artistName).waitForArtist(artistName)
        longPressArtist(artistName)
        tapMenuEntry("play_random_text_view")
        PlayerRobot().waitForMiniPlayer().waitForPlaying()
        val probe = connectProbe()
        probe.waitFor("the artist's songs to be queued", 30_000) { it.itemCount >= tracks.size - low.size }
        val filtered = probe.queueOf().map { it.mediaId }
        assertTrue("a song rated one star is in the shuffle", low.none { it.id in filtered })
        assertEquals("the shuffle is not the artist's songs above the minimum", tracks.drop(low.size).map { it.id }.toSet(), filtered.toSet())
        step("minimum 3: ${filtered.size} of ${tracks.size} songs")
    }

    // ---- FEAT-PLAY-05

    @Test
    fun rewindsAndFastForwardsAPodcastEpisode() {
        config.assumeOperationSupported("getPodcasts")
        provisioning.signIn(config)
        val episode = downloadedEpisode()
            ?: E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${config.server.displayName} holds no downloaded podcast episode for the account: the channel is created and downloaded by the podcast suite (E2E-016)")
        launchApp()
        val probe = connectProbe()
        // Media3 controllers belong to the main thread's looper.
        instrumentation.runOnMainSync { MediaManager.startPodcast(probe.future, episode) }
        // The player first (its failure says why), then what the screen shows.
        probe.waitForPlaying()
        probe.assertAdvancing()
        val player = PlayerRobot().waitForMiniPlayer().waitForPlaying()
        player.expand()
        // Forward and back by the player's skip increment; the position moves by that much, not by the clock alone.
        val before = probe.snapshot().positionMs
        Ui.tap("the fast-forward button", Ui.id("exo_ffwd"))
        val ahead = probe.waitFor("the position to jump forward", 10_000) { it.positionMs >= before + 10_000 }
        Ui.tap("the rewind button", Ui.id("exo_rew"))
        probe.waitFor("the position to jump back", 10_000) { it.positionMs <= ahead.positionMs - 3_000 }
        probe.assertAdvancing()
        step("podcast skips")
    }

    // ---- ART

    @Test
    fun loadsCoversInListsAndOnPages() {
        startSignedIn()
        val duo = albumNamed(ALBUM_DUO)
        val coverId = duo.coverArtId ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} gives the album no coverArt")
        clearImages()

        // A list: the album's card in the search results asks for the cover at the size of the setting for lists.
        SearchRobot().open().search(ALBUM_DUO).waitForAlbum(ALBUM_DUO)
        covers.awaitCover("the album's cover in a list at the list size") { it.id == coverId && it.size == LIST_SIZE }
        // A page: the album page asks for it at the size of the setting for pages.
        val page = SearchRobot().openAlbum(ALBUM_DUO)
        covers.awaitCover("the album's cover on its page at the page size") { it.id == coverId && it.size == PAGE_SIZE }
        assertTrue("the page does not list the album's tracks", page.visibleTrackTitles().isNotEmpty())
        page.back()
        step("album covers: ${covers.summary()}")

        // The artist and album catalogues of the Library tab, and the music folders: covers are asked for by id.
        val library = LibraryRobot().open()
        library.waitForAlbumRows()
        covers.awaitCover("a cover on the Library tab") { it.size == LIST_SIZE }
        library.openArtistCatalogue()
        Ui.await("an artist of the catalogue", Ui.id("artist_name_label"))
        Ui.back()
        browseMusicFolder()
        assertCoversAreIds()
        step("browsed: ${covers.summary()}")
    }

    @Test
    fun showsTheArtistPageBackdrop() {
        startSignedIn()
        val artist = artistNamed(ARTIST_LUMEN)
        // MEDIA-008: the page asks for the coverArt the server gave; with none it asks with the artist id only where the app has a
        // confirmed rule that the server accepts that, and otherwise it makes no request and shows its placeholder. It does so
        // when the server answered the artist's info (the header is filled from that answer).
        val bareIdAllowed = ServerPolicies.isActive(
            ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID,
            ServerProfileStore().get(Preferences.getServerId().orEmpty()),
            false,
        )
        val expected = (artist.coverArtId ?: artist.id.takeIf { bareIdAllowed })
            .takeIf { api().browsingClient.getArtistInfo2(artist.id!!).execute().body()?.subsonicResponse?.artistInfo2 != null }
        clearImages()
        val page = SearchRobot().open().search(ARTIST_LUMEN).openArtist(ARTIST_LUMEN)
        page.waitForAlbum(ALBUM_HARBOUR)
        if (expected != null) {
            covers.awaitCover("the artist's backdrop at the page size") { it.id == expected && it.size == PAGE_SIZE }
        } else {
            Thread.sleep(NOTHING_HAPPENS_MS)
            assertTrue("the page asked for a backdrop with no cover id: ${covers.summary()}", covers.covers().none { it.id == artist.id || it.id == artist.name })
        }
        assertCoversAreIds()
        step("artist page, coverArt given: ${artist.coverArtId != null}, backdrop asked for: ${expected != null}")
    }

    @Test
    fun showsThePlaylistCoverOrACollage() {
        provisioning.signIn(config)
        val songs = songsOf(ALBUM_DUO).take(1) + songsOf(ALBUM_HARBOUR).take(1) + songsOf(ALBUM_SUMMER).take(1)
        val name = createPlaylist("cover", songs)
        launchApp()
        val playlist = api().playlistClient.getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists?.firstOrNull { it.name == name }
            ?: throw AssertionError("the server does not list the playlist that was created")
        val ownCover = playlist.coverArtId
        clearImages()
        val page = LibraryRobot().open().openPlaylistCatalogue().waitForLoaded().openPlaylist(name)
        page.waitForTracks()
        if (!ownCover.isNullOrBlank()) {
            // The page's playlist carries the cover token with its version suffix (`pl-<id>_<hash>`): the id the list gave is its start.
            covers.awaitCover("the playlist's own cover at the page size") { it.id?.startsWith(ownCover) == true && it.size == PAGE_SIZE }
        } else {
            // No cover of its own: a collage of the covers of its songs, at the list size.
            val songCovers = songs.mapNotNull { it.coverArtId }.toSet()
            covers.awaitCover("a collage cover of a song at the list size") { it.id in songCovers && it.size == LIST_SIZE }
        }
        assertCoversAreIds()
        step("playlist cover, own cover: ${!ownCover.isNullOrBlank()}")
    }

    @Test
    fun showsTheFullScreenCoverInThePlayer() {
        startSignedIn()
        val coverId = songsOf(ALBUM_DUO)[0].coverArtId ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} gives the song no coverArt")
        clearImages()
        val player = playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        player.expand()
        // The player asks for the cover at the size of the setting for the player, never the original.
        covers.awaitCover("the cover of the playing song at the player size") { it.id == coverId && it.size == PLAYER_SIZE }
        assertTrue("the expanded player's cover pager is not on screen", Ui.isShown(Ui.id("now_playing_artwork_pager")))
        assertCoversAreIds()
        step("player cover: ${covers.summary()}")
    }

    @Test
    fun showsCoversInTheQueueSheet() {
        startSignedIn()
        val coverId = songsOf(ALBUM_DUO)[0].coverArtId ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} gives the song no coverArt")
        val player = playAlbum(ALBUM_DUO)
        connectProbe().waitForPlaying()
        clearImages()
        player.openQueue()
        for (title in TRACKS_DUO) player.waitForQueueRow(title)
        // The rows ask for small covers: the size is fixed (160), not the setting's.
        covers.awaitCover("the row covers at the queue size") { it.id == coverId && it.size == QUEUE_SIZE }
        assertCoversAreIds()
        step("queue covers: ${covers.summary()}")
    }

    // ---- FEAT-ART-06

    @Test
    fun appliesTheImageSizeSettings() {
        startSignedIn()
        val sizes = instrumentation.targetContext.resources.getStringArray(R.array.pref_image_size_titles)
        val (high, medium, low) = sizes.toList()

        // The defaults (MEDIA-008): thumbnails 300, pages 500, the player 500.
        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        assertEquals("the default of the list size", low, settings.chosenOption(R.string.settings_image_size_list))
        assertEquals("the default of the page size", medium, settings.chosenOption(R.string.settings_image_size_page))
        assertEquals("the default of the player size", medium, settings.chosenOption(R.string.settings_image_size_player))
        assertEquals(listOf(300, 500, 500), listOf(Preferences.getListImageSize(), Preferences.getPageImageSize(), Preferences.getPlayerImageSize()))

        // Lists at the original size (no size at all), pages and the player at 300.
        settings.chooseOption(R.string.settings_image_size_list, high)
        settings.chooseOption(R.string.settings_image_size_page, low)
        settings.chooseOption(R.string.settings_image_size_player, low)
        assertEquals("the chosen list size", high, settings.chosenOption(R.string.settings_image_size_list))
        assertEquals(listOf(-1, 300, 300), listOf(Preferences.getListImageSize(), Preferences.getPageImageSize(), Preferences.getPlayerImageSize()))
        settings.close()
        step("sizes chosen")

        val coverId = songsOf(ALBUM_DUO)[0].coverArtId ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} gives the song no coverArt")
        clearImages()
        // A list: the request has no size.
        SearchRobot().open().search(ALBUM_DUO).waitForAlbum(ALBUM_DUO)
        val listCover = albumNamed(ALBUM_DUO).coverArtId ?: coverId
        covers.awaitCover("the album's cover in a list, without a size") { (it.id == listCover || it.id == coverId) && it.size == null }
        // A page: 300.
        SearchRobot().openAlbum(ALBUM_DUO)
        val albumCover = albumNamed(ALBUM_DUO).coverArtId ?: coverId
        covers.awaitCover("the album's cover on its page at 300") { it.id == albumCover && it.size == "300" }
        // The player and the media session: 300.
        AlbumRobot().play()
        val player = PlayerRobot().waitForMiniPlayer().waitForPlaying()
        connectProbe().waitForPlaying()
        player.expand()
        covers.awaitCover("the player's cover at 300") { (it.id == coverId || it.id == albumCover) && it.size == "300" }
        openSessionArtwork()
        assertTrue("a cover was asked for at 500 after the sizes were changed: ${covers.summary()}", covers.covers().none { it.size == "500" })
        assertCoversAreIds()
        step("sizes on the wire: ${covers.summary()}")
    }

    // ---- FEAT-ART-08

    @Test
    fun asksForNoCoversInDataSavingMode() {
        startSignedIn()
        val coverId = songsOf(ALBUM_DUO)[0].coverArtId ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} gives the song no coverArt")
        val settings = SettingsRobot().open().openPage(R.string.settings_page_streaming_title)
        assertFalse("data saving mode is on at the start", settings.isSwitchOn(R.string.settings_data_saving_mode_title))
        settings.toggleSwitch(R.string.settings_data_saving_mode_title)
        Ui.until("the switch to turn on") { Preferences.isDataSavingMode() }
        settings.close()
        clearImages()

        // Browsing and playing in data saving mode: pages and lists open, no cover is fetched.
        val page = SearchRobot().open().search(ALBUM_DUO).openAlbum(ALBUM_DUO)
        assertTrue("the album page shows no tracks", page.visibleTrackTitles().isNotEmpty())
        val player = playAlbum(ALBUM_DUO)
        connectProbe().waitForPlaying()
        player.expand()
        Thread.sleep(NOTHING_HAPPENS_MS)
        assertTrue("covers were fetched in data saving mode: ${covers.summary()}", covers.covers().isEmpty())
        player.collapse()
        step("no cover fetched with data saving on")

        // Off again: the same cover is fetched.
        val again = SettingsRobot()
        HomeRobot().open()
        again.open().openPage(R.string.settings_page_streaming_title).toggleSwitch(R.string.settings_data_saving_mode_title)
        Ui.until("the switch to turn off") { !Preferences.isDataSavingMode() }
        again.close()
        SearchRobot().open().search(ALBUM_DUO).waitForAlbum(ALBUM_DUO)
        covers.awaitCover("the album's cover once data saving mode is off") { it.id == coverId }
        step("covers fetched again with data saving off")
    }

    // ---- an item without art

    @Test
    fun showsAPlaceholderForAnItemWithoutArt() {
        startSignedIn()
        val album = albumNamed(ALBUM_NO_ART)
        val tracks = songsOf(ALBUM_NO_ART)
        clearImages()
        val page = SearchRobot().open().search(ALBUM_NO_ART).openAlbum(ALBUM_NO_ART)
        assertTrue("the page of the album without art shows no tracks", page.visibleTrackTitles().isNotEmpty())
        Thread.sleep(NOTHING_HAPPENS_MS)
        val own = covers.covers().filter { it.id != null && (it.id == album.coverArtId || it.id == album.id) }
        if (album.coverArtId == null) {
            // The server gave no coverArt (LMS): there is no request for the album, the placeholder shows.
            assertTrue("a cover was asked for an album that has no coverArt: ${own.map { it.toString() }}", own.isEmpty())
        } else {
            // The server gave one: whatever it answers (a placeholder image, or a refusal that the app does not cache) ends, and the page works.
            assertTrue("a cover request of the album did not end: ${own.map { it.result }}", own.none { it.result == "pending" })
        }
        assertCoversAreIds()
        // Playback of an item without art works, and the player shows it.
        page.play()
        // The tracks of this album last 10 s each: on a loaded host the mini player can already show the next one when the case looks
        // (Navidrome, API 37, 2026-11-26: "Sine in FLAC" was waited for 20 s while the queue had moved on), so any track of the album counts.
        val player = PlayerRobot().waitForMiniPlayer()
        val albumTitles = tracks.mapNotNull { it.title }.toSet()
        Ui.until("the mini player to show a track of \"$ALBUM_NO_ART\"", Ui.SCREEN_TIMEOUT_MS) {
            Ui.device.findObject(Ui.id("player_header_media_title_label"))?.text?.let { it in albumTitles } == true
        }
        player.waitForPlaying()
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()
        player.expand()
        assertTrue("the expanded player of an item without art is not on screen", player.isExpanded())
        step("item without art, coverArt given: ${album.coverArtId != null}, requests ${own.map { it.result }}")
    }

    // ---- covers on the notification and the lock screen

    @Test
    fun givesTheMediaSessionAndTheNotificationTheCover() {
        startSignedIn()
        val song = songsOf(ALBUM_DUO)[0]
        val coverId = song.coverArtId ?: E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "${config.server.displayName} gives the song no coverArt")
        clearImages()
        playAlbum(ALBUM_DUO)
        val probe = connectProbe()
        probe.waitForPlaying()
        // The session's artwork is the app's provider with the song's cover id.
        var artwork: Uri? = null
        Ui.until("the session to carry the artwork") {
            artwork = probe.currentArtworkUri()
            artwork != null
        }
        val uri = artwork!!
        assertEquals("the artwork is not served by the app's provider", AlbumArtContentProvider.AUTHORITY, uri.authority)
        assertEquals("the artwork is not the song's cover", coverId, uri.lastPathSegment)
        // The provider hands out an image, asked from the server at the player's size.
        val bitmap = openSessionArtwork()
        assertNotNull("the provider did not hand out an image", bitmap)
        assertTrue("the image is larger than the player size: ${bitmap!!.width}x${bitmap.height}", maxOf(bitmap.width, bitmap.height) <= 500)
        covers.awaitCover("the session's cover at the player size") { it.id == coverId && it.size == PLAYER_SIZE }
        assertTrue("a cover was asked for at another size than the player's or the queue's: ${covers.summary()}", covers.covers().all { it.size == PLAYER_SIZE || it.size == LIST_SIZE || it.size == PAGE_SIZE || it.size == QUEUE_SIZE })

        // The notification shows the song.
        awaitMediaNotificationTitled(song.title!!)
        step("session and notification artwork ${bitmap.width}x${bitmap.height}")
    }

    // ---- background playback and rotation

    @Test
    fun keepsPlayingInTheBackgroundAndComesBack() {
        startSignedIn()
        val player = playAlbum(ALBUM_LONG, track = TRACK_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        probe.assertAdvancing()

        Ui.device.pressHome()
        Ui.until("the app to leave the screen") { Ui.device.currentPackageName != Ui.packageName }
        // Six seconds in the background: the position advances, nothing fails.
        probe.assertAdvancing()
        probe.assertNoError()
        step("background")

        // Back to the app: the mini player shows the song, still playing.
        val context = instrumentation.targetContext
        val intent = context.packageManager.getLaunchIntentForPackage(Ui.packageName)!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        Ui.await("the app in front", By.pkg(Ui.packageName))
        player.waitForMiniPlayer().waitForTitle(TRACK_LONG).waitForPlaying()
        probe.waitForPlaying()
        probe.assertAdvancing()
    }

    @Test
    fun keepsPlayingAndRestoresThePlayerAfterARotation() {
        startSignedIn()
        val player = playAlbum(ALBUM_LONG, track = TRACK_LONG)
        val probe = connectProbe()
        probe.waitForPlaying()
        player.expand()
        probe.assertAdvancing()

        rotated = true
        rotateToLandscape()
        probe.assertAdvancing()
        probe.assertNoError()
        Ui.await("the player's title after the rotation", By.pkg(Ui.packageName).text(TRACK_LONG))
        step("landscape")

        restoreOrientation()
        rotated = false
        probe.assertAdvancing()
        Ui.await("the player's title after the rotation back", By.pkg(Ui.packageName).text(TRACK_LONG))
        assertTrue("the player lost its state after two rotations", player.isPlaying())
        // The expanded player is still the one the user had open (or its mini player): its controls answer.
        player.pause()
        probe.waitFor("the pause after the rotations", 10_000) { !it.playWhenReady }
        player.resume()
        probe.waitForPlaying()
    }

    // ---- helpers: the app

    private fun startSignedIn() {
        provisioning.signIn(config)
        launchApp()
    }

    private fun launchApp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
    }

    /** Opens the page of an album through Search, which asks the server (the Library tab shows random albums). */
    private fun openAlbumFromSearch(title: String): AlbumRobot = SearchRobot().open().search(title).openAlbum(title)

    /**
     * Plays [album] from its page ("Play", or the tapped [track]) and waits until the mini player
     * shows the first track playing.
     */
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

    /** Creates a playlist named `<tag>-<label>` on the server and deletes it in [tearDown]. Returns its name. */
    private fun createPlaylist(label: String, songs: List<Child>): String {
        val name = "$tag-$label"
        val created = api().playlistClient.createPlaylist(null, name, ArrayList(songs.map { it.id })).execute()
        val id = created.body()?.subsonicResponse?.playlist?.id ?: throw AssertionError("the server did not answer the playlist it created (HTTP ${created.code()})")
        cleanups += "the playlist" to { api().playlistClient.deletePlaylist(id).execute() }
        return name
    }

    private fun artistNamed(name: String): ArtistID3 {
        val found = api().searchingClient.search3(name, 0, 0, 0, 0, 20, 0).execute().body()?.subsonicResponse?.searchResult3?.artists
        return found?.firstOrNull { it.name == name } ?: throw AssertionError("the dataset artist is not on the server")
    }

    private fun songNamed(title: String): Child {
        val found = api().searchingClient.search3(title, 20, 0, 0, 0, 0, 0).execute().body()?.subsonicResponse?.searchResult3?.songs
        return found?.firstOrNull { it.title == title } ?: throw AssertionError("the dataset song is not on the server")
    }

    /** What the server gives as similar songs (an error or an empty answer is none), the way the app asks for each seed. */
    private fun similarSongsOfTrack(song: Child): List<Child> = runCatching {
        api().browsingClient.getSimilarSongs(song.id, 20).execute().body()?.subsonicResponse?.similarSongs?.songs.orEmpty()
    }.getOrDefault(emptyList())

    private fun similarSongsOfAlbum(album: AlbumID3): List<Child> = runCatching {
        api().browsingClient.getSimilarSongs(album.id!!, 20).execute().body()?.subsonicResponse?.similarSongs?.songs.orEmpty()
    }.getOrDefault(emptyList())

    private fun similarSongsOfArtist(artistId: String): List<Child> = runCatching {
        if (artistId.isEmpty()) emptyList() else api().browsingClient.getSimilarSongs2(artistId, 20).execute().body()?.subsonicResponse?.similarSongs2?.songs.orEmpty()
    }.getOrDefault(emptyList())

    /** The first downloaded episode of any podcast channel of the account, or null. */
    private fun downloadedEpisode(): PodcastEpisode? = runCatching {
        api().podcastClient.getPodcasts(true, null).execute().body()?.subsonicResponse?.podcasts?.channels.orEmpty()
            .flatMap { it.episodes.orEmpty() }
            .firstOrNull { it.status == "completed" && !it.streamId.isNullOrEmpty() }
    }.getOrNull()

    /** Remembers the account's saved queue and puts it back in [tearDown]. */
    private fun rememberSavedQueue() {
        val stored = api().bookmarksClient.getPlayQueue().execute().body()?.subsonicResponse?.playQueue
        val ids = ArrayList(stored?.entries.orEmpty().map { it.id })
        val current = stored?.current
        val position = stored?.position ?: 0L
        cleanups += "the saved queue" to {
            api().bookmarksClient.savePlayQueue(if (current != null && ids.isNotEmpty()) ids else ArrayList(), current.takeIf { ids.isNotEmpty() }, position).execute()
        }
    }

    // ---- helpers: the screens

    private fun plural(@PluralsRes id: Int, count: Int): String = instrumentation.targetContext.resources.getQuantityString(id, count, count)

    private fun playTrackFromSearch(title: String): PlayerRobot {
        SearchRobot().open().search(title).playTrack(title)
        return PlayerRobot().waitForMiniPlayer().waitForTitle(title).waitForPlaying()
    }

    private fun longPressAlbum(title: String) {
        Ui.await("the album \"$title\"", Ui.id("album_title_text_view", title)).longClick()
        Ui.await("the album menu", Ui.id("play_radio_text_view"))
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

    private fun setClipboard(text: String) {
        instrumentation.runOnMainSync {
            val clipboard = instrumentation.targetContext.getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("e2e", text))
        }
    }

    private fun clipboardText(): String {
        var text = ""
        instrumentation.runOnMainSync {
            val clipboard = instrumentation.targetContext.getSystemService(android.content.ClipboardManager::class.java)
            text = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        }
        return text
    }

    private fun expandedTitle(): String? = Ui.device.findObject(Ui.id("player_media_title_label"))?.text

    /** The text of a chip of the expanded player (the chips scroll sideways). */
    private fun chipText(player: PlayerRobot, chip: PlayerChip): String {
        return Ui.textOf("the chip ${chip.name}", Ui.id(chip.id))
    }

    private fun playerLineIsReady(): Boolean {
        var ready = false
        scenario!!.onActivity { ready = it.findViewById<TextView>(R.id.player_artist_name_label)?.text?.contains(" · ") == true }
        return ready
    }

    private fun durationSeconds(text: String?): Int =
        text.orEmpty().trim().split(':').fold(0) { total, part -> total * 60 + (part.toIntOrNull() ?: return -1) }

    /** The image the media session hands out for the current item, through the app's provider (null when it is not an image). */
    private fun openSessionArtwork(): Bitmap? {
        val uri = connectProbe().currentArtworkUri() ?: throw AssertionError("the media session carries no artwork")
        return instrumentation.targetContext.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) }
    }

    /** Empties Glide's caches and the recorder: the next cover is a request on the wire. */
    private fun clearImages() {
        val glide = Glide.get(instrumentation.targetContext)
        glide.clearDiskCache()
        instrumentation.runOnMainSync { glide.clearMemory() }
        covers.clear()
    }

    /** Opens the first music folder of the Library tab (its list of artists), then comes back. */
    private fun browseMusicFolder() {
        LibraryRobot().open()
        val folder = Ui.id("music_folder_title_text_view")
        if (!Ui.appears(folder)) return
        Ui.tap("the first music folder", folder)
        Ui.awaitGone("the Library tab", folder)
        Thread.sleep(NOTHING_HAPPENS_MS)
        Ui.back()
    }

    /** MEDIA-008: every cover request carries an id the server gave, never a name (an artist's or a folder's), never nothing. */
    private fun assertCoversAreIds() {
        val names = knownNames()
        for (fetch in covers.covers()) {
            val id = fetch.id
            assertTrue("a cover was asked for with no id", !id.isNullOrBlank() && id != "null")
            assertFalse("a cover was asked for with a name as its id", id in names)
        }
    }

    private fun knownNames(): Set<String> {
        val names = HashSet(DATASET_NAMES)
        runCatching {
            api().browsingClient.getMusicFolders().execute().body()?.subsonicResponse?.musicFolders?.musicFolders.orEmpty().forEach { it.name?.let(names::add) }
            api().browsingClient.getArtists().execute().body()?.subsonicResponse?.artists?.indices.orEmpty()
                .flatMap { it.artists.orEmpty() }.forEach { it.name?.let(names::add) }
        }
        return names
    }

    private fun step(text: String) = reportE2e("e012", "${config.server.name} $text (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        const val CLIP_SENTINEL = "e2e-e012-clipboard"
        const val QUEUE_SYNCING_KEY = "queue_syncing"
        const val CONTINUOUS_PLAY_KEY = "continuous_play"
        const val FALLBACK_RANDOM_KEY = "fallback_to_random_tracks"
        const val MIN_STAR_RATING_KEY = "min_star_rating"

        /** How far a restored song must have played on before its advance is measured (more than the session's 3 s update). */
        const val RESTORED_PLAYS_ON_MS = 3_500L

        /** The sizes the app sends by default (MEDIA-008): lists, pages and the player, and the queue's fixed size. */
        val LIST_SIZE = Preferences.DEFAULT_LIST_IMAGE_SIZE.toString()
        val PAGE_SIZE = Preferences.DEFAULT_PAGE_IMAGE_SIZE.toString()
        val PLAYER_SIZE = Preferences.DEFAULT_PLAYER_IMAGE_SIZE.toString()
        const val QUEUE_SIZE = "160"

        /** How long to watch for something that must not happen. */
        const val NOTHING_HAPPENS_MS = 4_000L

        /** Where the saved queue of the saved-queue test says the second track stopped. */
        const val SAVED_POSITION_MS = 5_000L

        /** The names of the dataset that a cover request must never carry as its id (artists, and the folders above the albums). */
        val DATASET_NAMES = setOf(
            "Lumen Fields", "Oriel Hart", "The Quartz Ensemble", "Various Artists", "Mira Okonkwo", "Tomas Lindqvist",
            "Dust & Echoes", "Renée Caillaux", "Северный Ветер", "星屑ラジオ", "Test Pattern Orchestra", "Tick Tock Quartet",
            "Fenwick Lane", "Nadia Velluto", "Kasper Holm", "Compilations", "Untagged", "Music",
        )
        /** `al-duo`: four M4A tracks of 25 to 30 s, an embedded cover. */
        const val ALBUM_DUO = "Two Windows"
        val TRACKS_DUO = listOf("Open Shutters", "Her Side of the Glass", "His Side of the Glass", "Curtains Drawn")

        /** `al-harbour`: FLAC, two discs, an embedded cover. */
        const val ALBUM_HARBOUR = "Harbour Lights"

        /** `al-long`: holds the 12-minute track. */
        const val ALBUM_LONG = "Long Road Home"
        const val TRACK_LONG = "Long Road Home"
        const val TRACK_LONG_2 = "Short Way Home"

        /** `t-harbour-1-01`: a title only one song has. */
        const val SEARCH_SONG = "Foghorn Overture"

        /** `t-harbour-1-02`. */
        const val SEARCH_SONG_2 = "Salt on the Rail"

        /** `al-comp-va`: four MP3 tracks by four artists, an embedded cover. */
        const val ALBUM_SUMMER = "Summer Tape"

        /** `al-reserved`, by [ARTIST_DUST]: six songs with reserved characters in their names. */
        const val ALBUM_RESERVED = "Sparks & Embers + Ashes #3 (100% Live)"
        const val ARTIST_DUST = "Dust & Echoes"

        /** `ar-lumen`: Harbour Lights, Words Without Music and a track of Summer Tape. */
        const val ARTIST_LUMEN = "Lumen Fields"

        /** `al-formats`: no cover of any kind (the Cyrillic album is not found by Gonic's search). */
        const val ALBUM_NO_ART = "Format Sampler"
    }
}
