package com.gesaracino.cithara.service

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Looper
import android.widget.EditText
import androidx.compose.ui.platform.ComposeView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.lan.LanReceiverService
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.LibraryRuntime
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.CarLists
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.fragment.HomeTabMusicFragment
import com.gesaracino.cithara.ui.fragment.PlayerBottomSheetFragment
import com.gesaracino.cithara.ui.fragment.PlayerControllerFragment
import com.gesaracino.cithara.ui.queue.PlayerQueueBridge
import com.gesaracino.cithara.viewmodel.MixStart
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel
import com.gesaracino.cithara.viewmodel.PlayerInstantMix
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.ui.itemmenu.ServerActions
import com.gesaracino.cithara.ui.login.LoginActivity
import com.gesaracino.cithara.ui.login.PendingServerSignIn
import com.gesaracino.cithara.ui.offline.SignInAgain
import com.gesaracino.cithara.ui.server.SignedInSession
import com.gesaracino.cithara.util.Preferences
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.AdditionalAnswers
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * The server form saves an edit while music plays. Another user name or address for the server in use, without the
 * person saying it is the same library, ends the session as signing out does, before the main screen is back; nothing of
 * the account that was in use is then saved, recorded or sent. Any other edit leaves playback alone.
 *
 * The real form, playback service, database and outbox; the server is a fake. The main screen is not run: what it does
 * when it comes back is played by [mainScreenComesBack].
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class EditedServerPlaybackTest : CastSessionHarness() {
    // Left running after the test: a send still under way would otherwise find it gone and leave the process offline.
    private val fake = FakeQueueServer()
    private val moved = FakeQueueServer()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var screen: MediaController? = null
    private lateinit var form: ActivityController<LoginActivity>
    private var savesBefore = 0
    private val offlineMode = OfflineModeState()

    @Before
    fun signedInToTheFakeServer() {
        activeServerPreferences().edit().putString("server_id", server).commit()
        Preferences.setServerId(server)
        // The session is the stored preference from here on: leaving it has to be seen.
        activeServer.`when`<String?> { ActiveServer.current() }.thenAnswer { Preferences.getServerId() }
        io { LibraryGraph.database.serverDao().update(Server(server, server, "user", "secret", fake.address, 0, false, null)) }
        Preferences.setPassword("secret")
        signIn(fake.address, "user")
        syncQueue(true)
        keepQueueTimes = true
        // Without it the folder downloads cannot be counted, and the form asks whatever the edit is.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context, Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        PendingServerSignIn.take()
        ShadowDialog.reset()
    }

    @After
    fun forgetWhatOutlivesATest() {
        PendingServerSignIn.take()
        MediaManager.setQueueReplacedListener(null)
        activeServerPreferences().edit().remove("server_id").commit()
        offlineMode.restore()
    }

    // ---- another account or library

    @Test
    fun anotherUserName_endsTheSessionAtTheSave() {
        playing()

        edit(R.id.server_user_field, "another-user")

        assertSessionEnded()
        assertEquals("the main screen is asked to sign in to the edited entry", server, PendingServerSignIn.take())
        assertNotNull("remote control of this phone stops", shadowOf(context as Application).nextStoppedService
            ?.takeIf { it.component?.className == LanReceiverService::class.java.name })
    }

    @Test
    fun anotherUserName_nothingOfTheOldAccountIsSentForTheNewOne() =
        nothingOfTheOldAccountReachesTheNewOne { edit(R.id.server_user_field, "another-user") }

    @Test
    fun anotherUserName_withQueueSyncOff_nothingOfTheOldAccountIsSentForTheNewOne() {
        syncQueue(false)
        nothingOfTheOldAccountReachesTheNewOne { edit(R.id.server_user_field, "another-user") }
    }

    @Test
    fun anotherAddress_endsTheSessionAtTheSave() {
        playing()

        edit(R.id.server_public_url_field, moved.address)

        assertSessionEnded()
        assertEquals(server, PendingServerSignIn.take())
    }

    @Test
    fun discardingTheUnsentChanges_endsTheSessionAtTheSave() {
        waitingLike()
        playing()

        edit(R.id.server_user_field, "another-user", answer = AlertDialog.BUTTON_POSITIVE)

        assertSessionEnded()
        assertEquals("discarded", 0, io { LibraryGraph.database.serverMutationDao().countUnsent(server) })
        assertEquals("no queue is written to the server", savesBefore, fake.saves.size)
    }

    @Test
    fun openedByTheServerList_theSessionEndsAndTheListSignsIn() {
        playing()

        edit(R.id.server_user_field, "another-user", forResult = true)

        assertSessionEnded()
        assertNull("the main screen is asked nothing: the list signs in itself", PendingServerSignIn.take())
    }

    @Test
    fun theCarsListsOfTheOldAccountPlayNothingAfterTheSignInToTheNewOne() {
        playing()
        val asked = CarLists.origin()
        CarLists.browsed(asked, listOf(a), true)
        assertNotNull(CarLists.browsedWith("A"))

        edit(R.id.server_user_field, "another-user")
        assertNull("after the save", CarLists.browsedWith("A"))
        mainScreenComesBack()
        signInTo("another-user")

        assertNull("after the sign-in", CarLists.browsedWith("A"))
    }

    @Test
    fun whileCasting_theReceiverIsStoppedAsOnSigningOut() {
        val link = firstSession()
        forget()

        edit(R.id.server_user_field, "another-user")

        assertTrue("the receiver is told to stop: ${sent.map { it.getString("type") }}",
            sent.any { it.getString("type") == "STOP" })
        // As the receiver answers a stop: it has nothing left to play.
        link.say(org.json.JSONObject().put("type", "MEDIA_STATUS").put("requestId", request("STOP").getInt("requestId"))
            .put("status", org.json.JSONArray()))
        assertEquals("songs on the receiver", 0, cast.mediaItemCount)
        link.end()
        assertEquals("nothing comes back to the phone", 0, session().mediaItemCount)
    }

    // ---- "Undo" of "Queue replaced", pressed after such an edit

    @Test
    fun undoAfterTheUserNameWasEdited_savesAndReportsNothingOfTheOldQueue() {
        val kept = replacedOnAScreen()
        edit(R.id.server_user_field, "another-user")
        mainScreenComesBack()
        signInTo("another-user")
        forget()

        undoAndPlay(kept)

        assertNothingOfTheOldQueueFor { fake.requests.filter { "u=another-user" in it } }
    }

    @Test
    fun undoAfterTheAddressWasEdited_savesAndReportsNothingOfTheOldQueue() {
        val kept = replacedOnAScreen()
        edit(R.id.server_public_url_field, moved.address)
        mainScreenComesBack()
        signInTo("user", moved.address)
        forget()

        undoAndPlay(kept)

        assertNothingOfTheOldQueueFor { moved.requests.toList() }
    }

    @Test
    fun undoBetweenTheSaveAndTheSignIn_savesAndReportsNothingOfTheOldQueue() {
        val kept = replacedOnAScreen()
        edit(R.id.server_user_field, "another-user")
        forget()

        undoAndPlay(kept)
        mainScreenComesBack()
        // And once more from a bar still shown when the main screen has left the server.
        undoAndPlay(kept)
        signInTo("another-user")
        playAndPause()

        assertNothingOfTheOldQueueFor { fake.requests.filter { "u=another-user" in it } }
    }

    // ---- an instant mix asked for before such an edit and answered after it

    @Test
    fun aMixAnsweredAfterTheEditAndTheSignInIsDropped() {
        playing()
        val answer = mixAskedFor()
        edit(R.id.server_user_field, "another-user")
        mainScreenComesBack()
        signInTo("another-user")

        answer()
        settle(); waitSeconds(2)

        assertEquals("saved [] in the player 0", "saved [${saved()}] in the player ${session().mediaItemCount}")
        playAndPause()
        assertEquals("the saved queue", "", saved())
        assertNothingSentForTheNewAccount()
    }

    @Test
    fun aMixAnsweredForTheSameAccountBecomesTheQueue() {
        playing()

        mixAskedFor()()

        await("the mix") { inThePlayer() == "A L" }
        assertEquals("A L", saved())
    }

    // ---- late results: nothing that was asked for under one account changes the queue of another

    @Test
    fun theChipsMixOfTheSameAccountFollowsTheCurrentSong() {
        playing()
        val chip = chip()
        chip.tap()

        chip.answer()
        settle()

        assertEquals("A L N M", inThePlayer())
        assertEquals("A L N M", saved())
        assertEquals(context.resources.getQuantityString(R.plurals.action_feedback_added_to_queue, 1, 1), ShadowToast.getTextOfLatestToast())
        chip.tap()
        assertEquals("the chip works again", 2, chip.asked)
    }

    @Test
    fun theChipsMixAnsweredAfterTheSignInToAnotherAccountIsDropped() {
        playing()
        val chip = chip()
        chip.tap()
        anotherAccountSignsIn()
        ShadowToast.reset()

        chip.answer()

        assertNothingArrives()
        chip.tap()
        assertEquals("the chip works again", 2, chip.asked)
    }

    @Test
    fun theChipsMixWaitingBehindTheServerFormIsDropped() {
        playing()
        val chip = chip()
        chip.tap()
        chip.screen.currentState = Lifecycle.State.CREATED
        chip.answer()
        anotherAccountSignsIn()
        ShadowToast.reset()

        chip.screen.currentState = Lifecycle.State.RESUMED

        assertNothingArrives()
    }

    @Test
    fun theLoadedSavedQueueOfTheSameAccountStartsAtItsSongAndPosition() {
        playing()
        val load = savedQueueLoad()

        load.answer()

        await("the loaded queue") { inThePlayer() == "N O P" }
        await("its song") { session().currentMediaItem?.mediaId == "O" }
        assertEquals(4_000L, session().currentPosition / 1_000 * 1_000)
        assertEquals("N O P", saved())
    }

    @Test
    fun theLoadedSavedQueueWaitingBehindTheServerFormIsDropped() {
        playing()
        val load = savedQueueLoad()
        load.screen.currentState = Lifecycle.State.CREATED
        load.answer()
        anotherAccountSignsIn()
        ShadowToast.reset()

        load.screen.currentState = Lifecycle.State.RESUMED

        assertNothingArrives()
    }

    @Test
    fun theHomeMixOfTheSameAccountBecomesTheQueue() {
        playing()

        homeMix().currentState = Lifecycle.State.RESUMED

        await("the mix") { inThePlayer() == "N O P" }
        assertEquals("N O P", saved())
    }

    @Test
    fun theHomeMixWaitingBehindTheServerFormIsDropped() {
        playing()
        val screen = homeMix()
        anotherAccountSignsIn()
        ShadowToast.reset()

        screen.currentState = Lifecycle.State.RESUMED

        assertNothingArrives()
    }

    @Test
    fun aQueueStartedForTheSameAccountStartsAtItsSongAndPosition() {
        playing()

        MediaManager.startQueue(browser(), nop(), 1, 4_000)

        await("the queue") { inThePlayer() == "N O P" }
        await("its song") { session().currentMediaItem?.mediaId == "O" }
        assertEquals(4_000L, session().currentPosition / 1_000 * 1_000)
        assertEquals("N O P", saved())
    }

    @Test
    fun aQueueBeingPreparedWhenTheAccountChangesIsNotStarted() {
        playing()

        MediaManager.startQueue(browser(), nop(), 1, 4_000)
        signInTo("another-user")
        settle(); waitSeconds(2)

        assertEquals("A L M", inThePlayer())
        assertEquals("A L M", saved())
    }

    @Test
    fun aQueueStartedBetweenTheSaveAndTheSignInIsNotStarted() {
        playing()
        edit(R.id.server_user_field, "another-user")

        // The answer comes now, and the main screen is back before its songs are prepared.
        MediaManager.startQueue(browser(), nop(), 1, 4_000)
        MediaManager.reset(browser(), Preferences.getServerId())
        settle(); waitSeconds(2)

        assertEquals("", inThePlayer())
        assertEquals("", saved())
    }

    @Test
    fun aShuffleOfTheSameAccountReordersPlayerAndSavedQueue() {
        playing()

        shuffleTheUpcoming()
        settle()

        await("the player") { inThePlayer() == "A M L" }
        assertEquals("A M L", saved())
    }

    @Test
    fun aShuffleBeingPreparedWhenTheAccountChangesChangesNothing() {
        playing()

        shuffleTheUpcoming()
        signInTo("another-user")
        settle(); waitSeconds(2)

        assertEquals("A L M", inThePlayer())
        assertEquals("A L M", saved())
    }

    @Test
    fun theSavedQueueReadAtTheServiceStartForTheSameAccountIsRestored() {
        service.restorePlayerFromQueue(session())

        await("the restored queue") { inThePlayer() == "A L M" }
    }

    @Test
    fun theSavedQueueReadAtTheServiceStartForTheEarlierAccountIsNotRestored() {
        idle()
        LibraryWork.withItsThreads { service.restorePlayerFromQueue(session()) }

        theOtherAccountHasSavedN()

        await("a queue in the player") { session().mediaItemCount > 0 }
        assertEquals("the queue of the account in use", "N", inThePlayer())
    }

    @Test
    fun theSavedQueueGivenToTheMainScreenForTheSameAccountIsRestored() {
        MediaManager.init(browser(), listOf("A", "L", "M").map { child(it) })
        settle()

        await("the restored queue") { inThePlayer() == "A L M" }
    }

    @Test
    fun theSavedQueueReadByTheMainScreenForTheEarlierAccountIsNotRestored() {
        val screens = browser()
        MediaManager.init(screens, listOf("A", "L", "M").map { child(it) })

        signInTo("another-user")
        settle(); waitSeconds(2)

        assertEquals("", inThePlayer())
    }

    @Test
    fun aHeadsetResumesTheSavedQueueOfTheSameAccount() {
        val resumption = headsetPlay()
        idle()

        assertEquals("A L M", resumption.get(20, TimeUnit.SECONDS).mediaItems.joinToString(" ") { it.mediaId })
    }

    @Test
    fun aHeadsetResumptionReadForTheEarlierAccountFails() {
        val resumption = headsetPlay()

        signInTo("another-user")
        await("the end of the resumption") { resumption.isDone }

        assertTrue("songs of the earlier account were given", runCatching { resumption.get() }.isFailure)
    }

    @Test
    fun newAddressesAskedForByTheSameAccountReachTheUpcomingSongs() {
        playing()

        remapTheUpcoming()

        await("the new address") { address(2) == "https://example.invalid/new/M" }
    }

    @Test
    fun newAddressesAskedForByTheEarlierAccountDoNotReachTheUpcomingSongs() {
        playing()
        val before = address(2)

        remapTheUpcoming()
        signInTo("another-user")
        waitSeconds(2)

        assertEquals(before, address(2))
    }

    // ---- a radio station that waits for the server's list of stations

    @Test
    fun aStationAnsweredAfterTheEditAndTheSignInStartsNothing() = stationAfterAnotherUserSignedIn(newAccountPlays = false)

    @Test
    fun aStationAnsweredAfterTheEditAndTheSignInLeavesWhatTheNewAccountPlays() =
        stationAfterAnotherUserSignedIn(newAccountPlays = true)

    @Test
    fun aStationAnsweredAfterASignInToAnotherServerStartsNothing() = stationAfterAnotherServerSignedIn(newAccountPlays = false)

    @Test
    fun aStationAnsweredAfterASignInToAnotherServerLeavesWhatItPlays() =
        stationAfterAnotherServerSignedIn(newAccountPlays = true)

    @Test
    fun aStationAnsweredBetweenTheSaveAndTheSignInIsNotThereAfterwards() {
        playing()
        val held = stationStarted()
        theScreenStops()
        edit(R.id.server_user_field, "another-user")
        assertEquals("before the answer", "saved [] player [] playing false", queues { saved() })

        answer(held)
        assertEquals("saved [] player [] playing false", queues { saved() })
        mainScreenComesBack()
        signInTo("another-user")
        theNewAccountHasN(plays = false)

        assertEquals("saved [N] player [N] playing false", queues { saved() })
    }

    @Test
    fun afterADroppedStationTheNewAccountsScreensAreNotBlocked() {
        playing()
        val held = stationStarted()
        theScreenStops()
        anotherAccountSignsIn()
        val mainScreen = browser()
        // The radio page, opened again, connects a controller of its own.
        screen = null
        answer(held)
        assertEquals("saved [] player [] playing false", queues { saved() })

        startStation("ir-9")
        await("the station of the new account") { inThePlayer() == "ir-9" && session().playWhenReady }
        assertEquals("the saved queue", "", saved())

        mainScreen.get().pause()
        await("the main screen to pause") { !session().playWhenReady }
        mainScreen.get().play()
        await("the main screen to play") { session().playWhenReady }

        MediaManager.startQueue(mainScreen, nop(), 0)
        await("the songs of the new account") { inThePlayer() == "N O P" }
        assertEquals("N O P", saved())

        theScreenStops()
        mainScreen.get().release()
    }

    @Test
    fun aStationAnsweredWhileTheFirstAccountsPageIsStillThereStartsNothing() {
        playing()
        val held = stationStarted()
        val page = screen!!
        screen = null
        anotherAccountSignsIn()
        theNewAccountHasN(plays = false)

        assertTheLateStationChangesNothing(held, "saved [N] player [N] playing false", fake) { saved() }
        page.release()
        waitSeconds(2)

        assertEquals("saved [N] player [N] playing false", queues { saved() })
    }

    @Test
    fun aStationAnsweredLateDoesNotInterruptWhatTheNewAccountPlays() {
        playing()
        val held = stationStarted()
        theScreenStops()
        anotherAccountSignsIn()
        MediaManager.startQueue(browser(), nop(), 1)
        await("the songs of the new account") { inThePlayer() == "N O P" && session().playWhenReady }
        waitSeconds(2)
        val position = session().currentPosition
        val interruptions = mutableListOf<String>()
        session().addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                interruptions += "another song"
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                interruptions += "a jump"
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                interruptions += "play or pause"
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) interruptions += "another queue"
            }
        })

        answer(held)

        assertEquals(emptyList<String>(), interruptions)
        assertEquals("saved [N O P] player [N O P] playing true", queues { saved() })
        assertEquals("O", session().currentMediaItem?.mediaId)
        assertTrue("the song started again", session().currentPosition >= position)
    }

    @Test
    fun aStationStillPlaysWhenItsPageIsLeftBeforeTheAnswer() {
        playing()
        val held = stationStarted()
        theScreenStops()

        answer(held)

        await("the station") { inThePlayer() == "ir-1" }
        assertTrue("the station plays", session().playWhenReady)
        assertEquals("the saved queue", "", saved())
    }

    @Test
    fun aStationAnsweredLateForTheSameAccountPlaysAsListed() = stationOfTheSameAccount(listed = true)

    @Test
    fun aStationTheListNoLongerHoldsPlaysAsSent() {
        fake.stations = stationsOfTheServer("ir-2")

        stationOfTheSameAccount(listed = false)
    }

    @Test
    fun aStationPlaysAsSentWhenTheListCannotBeRead() {
        fake.stations = null

        stationOfTheSameAccount(listed = false)
    }

    @Test
    fun undoAfterAStationBringsTheSongsBack() {
        fake.stations = stationsOfTheServer("ir-1")
        val kept = replacedOnAScreen { answer(stationStarted()) }
        await("the station") { inThePlayer() == "ir-1" }

        MediaManager.restoreQueue(browser(), kept)

        await("the songs") { settle(); inThePlayer() == "A L M" }
        assertEquals("A L M", saved())
    }

    // ---- everything else leaves playback alone

    @Test
    fun aNewPassword_playbackGoesOn() {
        playing()

        edit(R.id.server_password_field, "changed")

        assertPlaybackGoesOn()
        assertEquals("changed", Preferences.getPassword())
    }

    @Test
    fun onlyTheSchemeOfTheAddress_playbackGoesOn() {
        playing()
        val secure = fake.address.replace("http://", "https://")

        edit(R.id.server_public_url_field, secure)

        assertPlaybackGoesOn()
        assertEquals(secure, Preferences.getServer())
    }

    @Test
    fun theSameLibraryAtANewAddress_playbackGoesOn() {
        waitingLike()
        playing()

        edit(R.id.server_public_url_field, moved.address, answer = AlertDialog.BUTTON_POSITIVE)

        assertPlaybackGoesOn()
        assertEquals(moved.address, Preferences.getServer())
    }

    @Test
    fun anEditOfAnEntryThatIsNotInUse_playbackGoesOn() {
        io { LibraryGraph.database.serverDao().insertNew(Server("other", "other", "user", "secret", moved.address, 0, false, null)) }
        playing()

        edit(R.id.server_user_field, "another-user", entry = "other")

        assertPlaybackGoesOn()
        assertEquals("user", Preferences.getUser())
    }

    @Test
    fun cancellingTheQuestion_playbackGoesOn() {
        waitingLike()
        playing()

        edit(R.id.server_user_field, "another-user", answer = AlertDialog.BUTTON_NEGATIVE)

        assertPlaybackGoesOn()
        assertEquals("user", Preferences.getUser())
    }

    // ---- the story

    /** [A, L, M] plays at L; with queue sync on, the server has that queue. */
    private fun playing(queue: List<MediaItem> = listOf(a, l, m)) {
        phone.setMediaItems(queue, 1, 30_000); phone.playWhenReady = true; idle()
        phoneReports().onIsPlayingChanged(true); pass(3)
        if (Preferences.isSyncronizationEnabled()) await("the queue at the server; it holds ${fake.ids()}") { fake.ids() == "A L M" }
        savesBefore = fake.saves.size
    }

    /** [A, L, M] plays, a screen starts something else, and what the "Undo" bar keeps is returned. */
    private fun replacedOnAScreen(
        replace: () -> Unit = {
            MediaManager.startQueue(browser(), listOf(Child("N").apply { title = "N"; duration = 200; type = "music" }), 0)
        },
    ): QueueSnapshot {
        var kept: QueueSnapshot? = null
        // As the app's screens have them: the address and the id travel with the request too.
        playing(listOf(a, l, m).map { song ->
            song.buildUpon().setRequestMetadata(
                MediaItem.RequestMetadata.Builder().setMediaUri(song.localConfiguration!!.uri)
                    .setExtras(android.os.Bundle().apply { putString("id", song.mediaId) }).build(),
            ).build()
        })
        MediaManager.setQueueReplacedListener { kept = it.undo }
        replace()
        await("the queue to be replaced") { kept != null }
        settle()
        return kept!!
    }

    /** An instant mix as a sheet asks for it (`ItemActions.instantMix`, without its main screen); the result answers it with [A, L]. */
    private fun mixAskedFor(): () -> Unit {
        // Offline, nothing would be asked; put back after the test.
        offlineMode.establish(online = true)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val screens = browser()
        val live = MutableLiveData<List<Child>>()
        var report: Consumer<Boolean>? = null
        ServerActions.startMix(activity, null, { onOutcome -> report = onOutcome; live }) { songs ->
            MediaManager.startQueue(screens, ArrayList(songs), 0)
        }
        return {
            live.value = listOf("A", "L").map { Child(it).apply { title = it; type = "music"; duration = 200 } }
            report!!.accept(false)
        }
    }

    private fun stationsOfTheServer(id: String) =
        ""","internetRadioStations":{"internetRadioStation":[{"id":"$id","name":"Listed","streamUrl":"http://radio.invalid/listed"}]}"""

    /** A station started on the radio page, as it starts one: the list of stations is asked for and its answer held. */
    private fun stationStarted(): CountDownLatch {
        offlineMode.establish(online = true)
        val held = CountDownLatch(1)
        fake.holds["getInternetRadioStations"] = held
        startStation("ir-1")
        await("the station list is asked for") { "getInternetRadioStations" in fake.asked }
        return held
    }

    private fun startStation(station: String) = MediaManager.startRadio(browser(), InternetRadioStation().apply {
        id = station; name = "Station $station"; streamUrl = "http://radio.invalid/sent"
    })

    /** As the radio page does when it goes out of sight: it releases its controller. */
    private fun theScreenStops() {
        screen?.release()
        screen = null
        idle()
    }

    /** The held answer arrives, and what the app does with it has ended. */
    private fun answer(held: CountDownLatch) {
        // OkHttp names the thread of a call after its address, until the call and its callback have ended.
        fun underWay() = Thread.getAllStackTraces().keys.any { it.name.startsWith("OkHttp ${fake.address}/") }
        assertTrue("the request is under way", underWay())
        LibraryWork.withItsThreads {
            held.countDown()
            await("the end of the request") { !underWay() }
        }
        waitSeconds(3)
    }

    private fun theNewAccountHasN(plays: Boolean) {
        MediaManager.enqueue(browser(), listOf(child("N")), false)
        settle()
        session().playWhenReady = plays
        if (plays) session().prepare()
        idle()
    }

    private fun queues(saved: () -> String) =
        "saved [${saved()}] player [${inThePlayer()}] playing ${session().playWhenReady}"

    private fun stationAfterAnotherUserSignedIn(newAccountPlays: Boolean) {
        playing()
        val held = stationStarted()
        theScreenStops()
        anotherAccountSignsIn()
        theNewAccountHasN(newAccountPlays)
        assertTheLateStationChangesNothing(held, "saved [N] player [N] playing $newAccountPlays", fake) { saved() }
    }

    private fun stationAfterAnotherServerSignedIn(newAccountPlays: Boolean) {
        playing()
        val held = stationStarted()
        theScreenStops()
        SignedInSession.end(context)
        MediaManager.reset(browser(), server)
        idle(); settle()
        io { LibraryGraph.database.serverDao().insertNew(Server("other", "other", "user", "secret", moved.address, 0, false, null)) }
        Preferences.setServerId("other")
        activeServerPreferences().edit().putString("server_id", "other").commit()
        Preferences.setPassword("secret")
        signIn(moved.address, "user")
        theNewAccountHasN(newAccountPlays)
        assertTheLateStationChangesNothing(held, "saved [N] player [N] playing $newAccountPlays", moved) {
            settle()
            io { LibraryGraph.database.queueDao().getAllSimple("other") }.joinToString(" ") { it.id }
        }
    }

    private fun assertTheLateStationChangesNothing(held: CountDownLatch, expected: String, its: FakeQueueServer, saved: () -> String) {
        assertEquals("before the answer", expected, queues(saved))
        val before = its.requests.size

        answer(held)

        assertEquals(expected, queues(saved))
        assertTrue("a request names the station", its.requests.drop(before).none { "ir-1" in it })
        assertTrue("a waiting change names the station", outbox().none { "ir-1" in it.toString() })
    }

    /** The answer comes late, with the radio page still there: the station plays and the saved queue gives way to it. */
    private fun stationOfTheSameAccount(listed: Boolean) {
        if (listed) fake.stations = stationsOfTheServer("ir-1")
        playing()
        val held = stationStarted()

        answer(held)

        await("the station") { inThePlayer() == "ir-1" }
        assertEquals("http://radio.invalid/${if (listed) "listed" else "sent"}", address(0))
        assertTrue("the station plays", session().playWhenReady)
        assertEquals("the saved queue", "", saved())
    }

    private fun child(id: String) = Child(id).apply { title = id; type = "music"; duration = 200 }

    private fun nop() = listOf(child("N"), child("O"), child("P"))

    private fun inThePlayer(): String {
        idle()
        return (0 until session().mediaItemCount).joinToString(" ") { session().getMediaItemAt(it).mediaId }
    }

    private fun address(index: Int) = session().getMediaItemAt(index).localConfiguration?.uri.toString()

    private fun anotherAccountSignsIn() {
        edit(R.id.server_user_field, "another-user")
        mainScreenComesBack()
        signInTo("another-user")
    }

    private fun assertNothingArrives() {
        settle(); waitSeconds(2)
        assertEquals("saved [] in the player []", "saved [${saved()}] in the player [${inThePlayer()}]")
        assertNull("nothing is said", ShadowToast.getTextOfLatestToast())
    }

    /** The view of a screen, resumed until a test says the server form lies on top. */
    private class ScreenOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    private fun set(target: Any, type: Class<*>, name: String, value: Any) =
        type.getDeclaredField(name).apply { isAccessible = true }.set(target, value)

    private fun call(target: Any, type: Class<*>, name: String) =
        type.getDeclaredMethod(name).apply { isAccessible = true }.invoke(target)

    private class Chip(val screen: LifecycleRegistry) {
        var asked = 0
        lateinit var tap: () -> Unit
        lateinit var answer: () -> Unit
    }

    /** The player's Instant mix chip: the real fragment method and the real mix, answered with [N] when the test says. */
    private fun chip(): Chip {
        offlineMode.establish(online = true)
        val owner = ScreenOwner()
        val chip = Chip(owner.registry)
        val live = MutableLiveData<List<Child>>()
        var report: Consumer<Boolean>? = null
        val mix = PlayerInstantMix({ false }) { _, onOutcome -> chip.asked++; report = onOutcome; live }
        val song = MutableLiveData(child("L"))
        val model = mock<PlayerBottomSheetViewModel> {
            on { getLiveMedia() } doReturn song
            on { startInstantMix(any()) } doAnswer { mix.start(it.arguments[0] as Child) }
        }
        val fragment = Mockito.spy(PlayerControllerFragment())
        doReturn(owner).whenever(fragment).viewLifecycleOwner
        doReturn(Robolectric.buildActivity(FragmentActivity::class.java).setup().get()).whenever(fragment).activity
        set(fragment, PlayerControllerFragment::class.java, "playerBottomSheetViewModel", model)
        set(fragment, PlayerControllerFragment::class.java, "mediaBrowserListenableFuture", browser())
        chip.tap = { call(fragment, PlayerControllerFragment::class.java, "startInstantMix") }
        chip.answer = { live.value = listOf(child("N")); report!!.accept(false) }
        return chip
    }

    private class Load(val screen: LifecycleRegistry, val answer: () -> Unit)

    /** "Load saved queue" of the Up next sheet, asked; the server's answer is [N, O at 4 s, P]. */
    private fun savedQueueLoad(): Load {
        val owner = ScreenOwner()
        val live = MutableLiveData<PlayQueue?>()
        val screens = browser()
        val fragment = mock<PlayerBottomSheetFragment> {
            on { getContext() } doReturn context
            on { viewLifecycleOwner } doReturn owner
            on { mediaBrowserListenableFuture } doReturn screens
        }
        val model = mock<PlayerBottomSheetViewModel> { on { getPlayQueue(anyOrNull()) } doReturn live }
        val bridge = PlayerQueueBridge(mock<ComposeView>(), fragment, model, mock())
        call(bridge, PlayerQueueBridge::class.java, "loadSavedQueue")
        return Load(owner.registry) {
            live.value = PlayQueue().apply { entries = nop(); current = "O"; position = 4_000 }
        }
    }

    /** A Home mix already answered with [N, O, P] and waiting for the view of Home to be started again. */
    private fun homeMix(): LifecycleRegistry {
        val owner = ScreenOwner()
        owner.registry.currentState = Lifecycle.State.CREATED
        val fragment = Mockito.spy(HomeTabMusicFragment())
        doReturn(owner).whenever(fragment).viewLifecycleOwner
        set(fragment, HomeTabMusicFragment::class.java, "activity", mock<MainActivity>())
        set(fragment, HomeTabMusicFragment::class.java, "mediaBrowserListenableFuture", browser())
        HomeTabMusicFragment::class.java.getDeclaredMethod("followMix", LiveData::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(fragment, MutableLiveData<MixStart>(MixStart.Play(nop())), R.string.bottom_sheet_generating_instant_mix)
        return owner.registry
    }

    /** As the queue screen shuffles what follows the current song: [L, M] becomes [M, L]. */
    private fun shuffleTheUpcoming() {
        val shown = listOf("A", "L", "M").map { child(it) }
        MediaManager.shuffle(browser(), shown, listOf(shown[0], shown[2], shown[1]), 1, 2)
    }

    /** The other account signs in, without the main looper running, and N is what is saved for it. */
    private fun theOtherAccountHasSavedN() {
        signInTo("another-user")
        runBlocking(Dispatchers.IO) {
            LibraryGraph.database.queueDao().deleteAll(server)
            LibraryGraph.database.queueDao().insertAll(listOf(Queue("N", 0, 0, 0, null, server)))
        }
    }

    /** A headset "play" with the app closed: its queue is read, and nothing on the main thread has run yet. */
    private fun headsetPlay(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        idle()
        val reading = Executors.newSingleThreadExecutor()
        val callback = BaseSessionCallback(context, service, SavedQueueSource.production(), reading)
        val resumption = callback.onPlaybackResumption(mock(), mock(), true)
        reading.submit {}.get(20, TimeUnit.SECONDS)
        reading.shutdown()
        return resumption
    }

    /** The service asks for new addresses of the upcoming songs, and they are computed before the main thread runs. */
    private fun remapTheUpcoming() {
        idle()
        LibraryWork.withItsThreads(LibraryWork.OWN_EXECUTOR) {
            service.updateMediaItems(session()) { old ->
                val uri = Uri.parse("https://example.invalid/new/${old.mediaId}")
                old.buildUpon().setUri(uri).setRequestMetadata(old.requestMetadata.buildUpon().setMediaUri(uri).build()).build()
            }
        }
    }

    /** "Undo", then what a player and a person do with what it put back. */
    private fun undoAndPlay(kept: QueueSnapshot) {
        MediaManager.restoreQueue(browser(), kept)
        await("the songs put back") { settle(); session().mediaItemCount == 3 }
        playAndPause()
    }

    private fun playAndPause() {
        session().play(); idle()
        phoneReports().onIsPlayingChanged(true); pass(3)
        session().pause(); idle()
        phoneReports().onIsPlayingChanged(false)
        LibraryRuntime.deliverNow()
        waitSeconds(5)
    }

    /** No saved row, waiting change, report or request of [ofTheNewAccount] is about a song of the replaced queue. */
    private fun assertNothingOfTheOldQueueFor(ofTheNewAccount: () -> List<String>) {
        val old = listOf("A", "L", "M")
        assertEquals("saved rows", emptyList<String>(), saved().split(' ').filter { it in old })
        assertEquals("waiting changes", emptyList<String>(), outbox().map { it.kind })
        assertEquals("plays, now playing and history", emptyList<String>(), effects.filter { it.substringAfter(':') in old })
        assertEquals("positions", emptyList<String>(), old.filter { Preferences.resumePointForBookmark(server, it, it) != null })
        val naming = Regex("[?& ](id|current)=(A|L|M)(&| |$)")
        // The audio and the covers of what is played are read from the server; nothing else may name these songs.
        val named = ofTheNewAccount().filter { naming.containsMatchIn(it) }
            .map { it.substringAfter("/rest/").substringBefore('?') }
            .filterNot { it.startsWith("stream") || it.startsWith("getCoverArt") }
        assertEquals("requests naming a song of the old queue", emptyList<String>(), named)
    }

    /** A like that the server has not been told of: nothing sends it while the test looks. */
    private fun waitingLike() {
        io { LibraryGraph.database.favoriteDao().insert(Favorite(1L, "7", null, null, true, server)) }
    }

    private fun nothingOfTheOldAccountReachesTheNewOne(save: () -> Unit) {
        playing()

        save()
        // The main screen is not back yet, and the player and the screens still report what they did before.
        phoneReports().onIsPlayingChanged(false)
        QueueRepository().savePlayQueueToServer("L", 45_000)
        MediaManager.setResumePoint(l, 700_000)
        LibraryRuntime.deliverNow()
        waitSeconds(5)
        assertNothingSentForTheNewAccount()
        assertNull("no position of the old account", Preferences.resumePointForBookmark(server, "L", "L"))
        assertSessionEnded()

        mainScreenComesBack()
        signInTo("another-user")
        session().pause(); idle()
        LibraryRuntime.deliverNow()
        waitSeconds(5)

        assertEquals("the queue of the new account", 0, session().mediaItemCount)
        assertEquals("", saved())
        assertNothingSentForTheNewAccount()
    }

    /** Nor is a queue written for the old account, which leaving it must not empty or delete at its server. */
    private fun assertNothingSentForTheNewAccount() {
        // The new account's own ping, once it is signed in, carries nothing of the old one.
        val asNew = fake.requests.filter { "u=another-user" in it }.map { it.substringAfter("/rest/").substringBefore('?') }
            .filterNot { it.startsWith("ping") }
        assertEquals("nothing is sent for the new account", emptyList<String>(), asNew)
        assertEquals("no queue is written to the server", savesBefore, fake.saves.size)
    }

    private fun assertSessionEnded() {
        idle()
        assertEquals("songs in the player", 0, session().mediaItemCount)
        assertTrue("not playing", !session().playWhenReady)
        assertNull(Preferences.getServerId())
        assertNull(Preferences.getUser())
        assertNull(Preferences.getPassword())
        assertNull(Preferences.getToken())
        assertEquals("the saved queue", "", saved())
    }

    private fun assertPlaybackGoesOn() {
        idle()
        assertEquals("songs in the player", 3, session().mediaItemCount)
        assertEquals("L", session().currentMediaItem?.mediaId)
        assertTrue("still playing", session().playWhenReady)
        assertEquals(server, Preferences.getServerId())
        assertNull(PendingServerSignIn.take())
    }

    /** What `MainActivity.quit` does with the player, by the screens' own controller. */
    private fun mainScreenComesBack() {
        MediaManager.reset(browser(), Preferences.getServerId())
        idle()
    }

    private fun signInTo(user: String, address: String = fake.address) {
        Preferences.setServerId(server)
        activeServerPreferences().edit().putString("server_id", server).commit()
        Preferences.setPassword("secret")
        signIn(address, user)
    }

    // ---- the form

    /** [answer]: the button for the form's question. Without one nothing may be unsent, or the form rightly asks. */
    private fun edit(field: Int, value: String, entry: String = server, forResult: Boolean = false, answer: Int? = null) {
        if (answer == null) awaitEverythingSent(entry)
        val intent = SignInAgain.editIntent(context, entry).putExtra(LoginActivity.EXTRA_FOR_RESULT, forResult)
        form = Robolectric.buildActivity(LoginActivity::class.java, intent).setup()
        val activity = form.get()
        fun text(id: Int) = activity.findViewById<EditText>(id)?.text?.toString().orEmpty()
        await("the form to show the entry") { text(R.id.server_user_field).isNotEmpty() }
        activity.findViewById<EditText>(field).setText(value)
        activity.findViewById<android.view.View>(R.id.server_save_button).performClick()
        if (answer != null) {
            await("the question") { (ShadowDialog.getLatestDialog() as? AlertDialog)?.isShowing == true }
            (ShadowDialog.getLatestDialog() as AlertDialog).getButton(answer).performClick()
            idle()
            if (answer == AlertDialog.BUTTON_NEGATIVE) return
        }
        await("the form to close") { activity.isFinishing }
        val written = CountDownLatch(1)
        ServerRepository.afterSaves { written.countDown() }
        await("the write") { written.count == 0L }
        idle()
    }

    // ---- plumbing

    private fun syncQueue(on: Boolean) = App.getInstance().preferences.edit().putBoolean("queue_syncing", on).commit()

    private fun activeServerPreferences(): SharedPreferences {
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        return observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    private fun executor(owner: Class<*>, name: String) =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService

    private fun settle() {
        executor(MediaManager::class.java, "backgroundExecutor").submit {}.get(20, TimeUnit.SECONDS)
        idle()
        executor(QueueRepository::class.java, "dbExecutor").submit {}.get(20, TimeUnit.SECONDS)
        idle()
    }

    private fun waitSeconds(seconds: Int) {
        passAndFinish(seconds.toLong())
        settle()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            assertTrue("never: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun browser(): ListenableFuture<MediaBrowser> {
        val connected = screen ?: run {
            val token = (field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession).token
            val connecting = MediaController.Builder(context, token).buildAsync()
            await("the controller") { connecting.isDone }
            connecting.get().also { screen = it; idle() }
        }
        return Futures.immediateFuture(
            Mockito.mock(MediaBrowser::class.java, AdditionalAnswers.delegatesTo<MediaBrowser>(connected)),
        )
    }

    private fun session() = (field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession).player

    private fun saved(): String {
        settle()
        return io { LibraryGraph.database.queueDao().getAllSimple(server) }.joinToString(" ") { it.id }
    }
}
