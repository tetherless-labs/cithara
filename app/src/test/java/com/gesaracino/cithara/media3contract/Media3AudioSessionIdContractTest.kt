package com.gesaracino.cithara.media3contract

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.CarErrorTextPlayer
import com.gesaracino.cithara.service.handOverSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * Media3 contract: the audio session id of the wrapped player reaches the session's player and every controller.
 * Documented contracts relied on: [Player.getAudioSessionId] and [Player.Listener.onAudioSessionIdChanged] (the player
 * reports its audio session id and tells its listeners when it changes); `ForwardingSimpleBasePlayer` forwards the
 * wrapped player's state; a `MediaController` reflects the state of the session's player; and the Media3 1.10.1 release
 * note "Fix handling of onAudioSessionIdChanged in SimpleBasePlayer and ForwardingSimpleBasePlayer".
 *
 * The tests without `@KnownUpstreamDefect` are blocking. They replace the former accepted difference (a) (Media3 1.9.2 reported
 * [C.AUDIO_SESSION_ID_UNSET] on the session's player and on every controller). Cithara never sets, derives or invents an
 * audio session id: the id is the wrapped player's own. All assertions are on the state after the looper has run.
 *
 * UD-3 is a Media3 session limitation, not one of the wrapper: a session's initial player state (creation, setPlayer)
 * carries [C.AUDIO_SESSION_ID_UNSET], so a controller learns the id only from a later change (present in 1.9.2, 1.11.1,
 * 1.12.0-rc01 and main). The annotated tests keep the documented expectation, that a MediaController reflects the
 * session player's state, so an upstream fix shows up as an unexpected pass. Cithara reads no controller's audio session
 * id: the equalizer uses the raw player's.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class Media3AudioSessionIdContractTest : CarErrorTextHarness() {
    @get:Rule
    val contract = Media3ContractRule()

    private class Ids : Player.Listener {
        val ids = mutableListOf<Int>()
        override fun onAudioSessionIdChanged(audioSessionId: Int) { ids += audioSessionId }
    }

    @Test
    fun beforeTheWrappedPlayerHasAnId_everyoneReportsUnset() {
        val rig = Rig()
        settle()

        assertEquals(C.AUDIO_SESSION_ID_UNSET, rig.raw.audioSessionId)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, rig.wrapper.audioSessionId)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, rig.session.player.audioSessionId)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, rig.controller.audioSessionId)
    }

    @Test
    fun anIdTheWrappedPlayerGets_reachesTheWrapperTheSessionsPlayerAndTheController() {
        val rig = Rig()
        val onWrapper = Ids().also { rig.wrapper.addListener(it) }
        val onController = Ids().also { rig.controller.addListener(it) }

        rig.raw.commit { audioId = 42 }
        settle()

        assertEquals(42, rig.wrapper.audioSessionId)
        assertEquals(42, rig.session.player.audioSessionId)
        assertEquals(42, rig.controller.audioSessionId)
        assertTrue("the wrapper's listener is told 42: ${onWrapper.ids}", 42 in onWrapper.ids)
        assertTrue("the controller's listener is told 42: ${onController.ids}", 42 in onController.ids)
    }

    @Test
    fun aChangedId_reachesTheWrapperTheSessionsPlayerAndTheController() {
        val rig = Rig()
        val onWrapper = Ids().also { rig.wrapper.addListener(it) }
        val onController = Ids().also { rig.controller.addListener(it) }
        rig.raw.commit { audioId = 42 }
        settle()

        rig.raw.commit { audioId = 43 }
        settle()

        assertEquals(43, rig.wrapper.audioSessionId)
        assertEquals(43, rig.session.player.audioSessionId)
        assertEquals(43, rig.controller.audioSessionId)
        assertTrue("the wrapper's listener is told 43: ${onWrapper.ids}", 43 in onWrapper.ids)
        assertTrue("the controller's listener is told 43: ${onController.ids}", 43 in onController.ids)
    }

    @Test
    fun aHandOverToAPlayerWithoutAnId_showsUnsetAndHandingBackGivesTheSessionsPlayerTheId() {
        val rig = Rig()
        rig.raw.commit { audioId = 42 }
        settle()
        assertEquals(42, rig.controller.audioSessionId)
        val secondWrapper = CarErrorTextPlayer(LivePlayer(), text = ::sentence) // like a Cast or UPnP player: no audio session

        handOverSession(rig.session, rig.wrapper, secondWrapper) { _, _ -> }
        settle()

        assertEquals(C.AUDIO_SESSION_ID_UNSET, rig.session.player.audioSessionId)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, rig.controller.audioSessionId)

        handOverSession(rig.session, secondWrapper, rig.wrapper) { _, _ -> }
        settle()

        assertEquals(42, rig.session.player.audioSessionId)
    }

    @KnownUpstreamDefect(
        id = "UD-3",
        issue = "androidx/media issue not filed",
        affectedMedia3Versions = ["1.11.1"],
        summary = "a session's initial player state (session creation, setPlayer) carries C.AUDIO_SESSION_ID_UNSET, so a controller learns the audio session id only from a later change (PlayerWrapper.createInitialPlayerInfo)",
        expectedFailureMessage = "^UD-3: the controller reports the session player's audio session id expected:<\\d+> but was:<0>",
    )
    @Test
    fun aHandBackToAPlayerWithAnId_theControllerReportsIt() {
        val rig = Rig()
        rig.raw.commit { audioId = 42 }
        settle()
        val secondWrapper = CarErrorTextPlayer(LivePlayer(), text = ::sentence)
        handOverSession(rig.session, rig.wrapper, secondWrapper) { _, _ -> }
        settle()
        handOverSession(rig.session, secondWrapper, rig.wrapper) { _, _ -> }
        settle()

        assertEquals("UD-3: the controller reports the session player's audio session id", 42, rig.controller.audioSessionId)
    }

    @Test
    fun aFatalErrorAndTheRecoveryOnTheSamePlayer_keepTheId() {
        val rig = Rig()
        rig.raw.commit { audioId = 42 }
        settle()
        rig.running()

        rig.raw.commit { error = http(503); state = Player.STATE_IDLE }
        settle()

        assertEquals(42, rig.wrapper.audioSessionId)
        assertEquals(42, rig.controller.audioSessionId)

        post { rig.raw.prepare() }
        settle()
        rig.raw.commit { state = Player.STATE_READY }
        settle()

        assertEquals(42, rig.wrapper.audioSessionId)
        assertEquals(42, rig.controller.audioSessionId)
    }

    @Test
    fun aNewPlayerInstanceThatAlreadyHasAnId_theWrapperAndTheSessionsPlayerReportIt() {
        val rig = Rig(LivePlayer().apply { audioId = 77 })
        settle()

        assertEquals(77, rig.wrapper.audioSessionId)
        assertEquals(77, rig.session.player.audioSessionId)
    }

    @KnownUpstreamDefect(
        id = "UD-3",
        issue = "androidx/media issue not filed",
        affectedMedia3Versions = ["1.11.1"],
        summary = "a session's initial player state (session creation, setPlayer) carries C.AUDIO_SESSION_ID_UNSET, so a controller learns the audio session id only from a later change (PlayerWrapper.createInitialPlayerInfo)",
        expectedFailureMessage = "^UD-3: the controller reports the session player's audio session id expected:<\\d+> but was:<0>",
    )
    @Test
    fun aNewPlayerInstanceThatAlreadyHasAnId_theControllerReportsIt() {
        val rig = Rig(LivePlayer().apply { audioId = 77 })
        settle()

        assertEquals("UD-3: the controller reports the session player's audio session id", 77, rig.controller.audioSessionId)
    }

    @KnownUpstreamDefect(
        id = "UD-3",
        issue = "androidx/media issue not filed",
        affectedMedia3Versions = ["1.11.1"],
        summary = "a session's initial player state (session creation, setPlayer) carries C.AUDIO_SESSION_ID_UNSET, so a controller learns the audio session id only from a later change (PlayerWrapper.createInitialPlayerInfo)",
        expectedFailureMessage = "^UD-3: the controller reports the session player's audio session id expected:<\\d+> but was:<0>",
    )
    @Test
    fun withoutTheWrapper_aControllerConnectedToAPlayerThatAlreadyHasAnId_reportsIt() {
        val live = LivePlayer().apply { audioId = 77 }
        val session = MediaLibrarySession.Builder(context, live, object : MediaLibrarySession.Callback {})
            .setId("audio-session-id-plain-${sessions.size}").build().also { sessions += it }
        val future = MediaController.Builder(context, session.token).buildAsync()
        controllers += future
        val deadline = System.currentTimeMillis() + 10_000
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        settle()

        assertEquals("UD-3: the controller reports the session player's audio session id", 77, future.get().audioSessionId)
    }
}
