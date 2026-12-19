package com.gesaracino.cithara.service

import android.os.Looper
import androidx.media3.cast.CastPlayer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.TaskCompletionSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.MockedConstruction
import org.mockito.MockedStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowLooper

/**
 * The real Full-flavour [MediaService] with a controlled cast context: Play services availability, `CastContext` and
 * `CastPlayer` are mocked (Mockito inline), and the test completes the cast context's task when it chooses.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class MediaServiceCastInitTest {
    private lateinit var availability: MockedStatic<GoogleApiAvailability>
    private lateinit var castContextStatic: MockedStatic<CastContext>
    private lateinit var castPlayers: MockedConstruction<CastPlayer>
    private val constructedOnMain = mutableListOf<Boolean>()
    private var sessionAvailableAtCreation = false
    private val tasks = mutableListOf<TaskCompletionSource<CastContext>>()

    @Before
    fun setUp() {
        val api = mock<GoogleApiAvailability> {
            on { isGooglePlayServicesAvailable(any()) } doReturn ConnectionResult.SUCCESS
        }
        availability = Mockito.mockStatic(GoogleApiAvailability::class.java)
        availability.`when`<GoogleApiAvailability> { GoogleApiAvailability.getInstance() }.thenReturn(api)
        castContextStatic = Mockito.mockStatic(CastContext::class.java)
        castContextStatic.`when`<Any> { CastContext.getSharedInstance(any(), any()) }.thenAnswer {
            TaskCompletionSource<CastContext>().also { tasks += it }.task
        }
        castPlayers = Mockito.mockConstruction(CastPlayer::class.java) { player, _ ->
            constructedOnMain += (Looper.myLooper() == Looper.getMainLooper())
            Mockito.`when`(player.isCastSessionAvailable).thenReturn(sessionAvailableAtCreation)
            stubForTheSessionWrapper(player)
        }
    }

    /** The wrapper around the session's player (CarErrorTextPlayer) reads the wrapped player's state; a bare mock has none. */
    private fun stubForTheSessionWrapper(player: CastPlayer) {
        Mockito.`when`(player.applicationLooper).thenReturn(Looper.getMainLooper())
        Mockito.`when`(player.availableCommands).thenReturn(Player.Commands.EMPTY)
        Mockito.`when`(player.currentTimeline).thenReturn(Timeline.EMPTY)
        Mockito.`when`(player.currentTracks).thenReturn(Tracks.EMPTY)
        Mockito.`when`(player.playbackParameters).thenReturn(PlaybackParameters.DEFAULT)
        Mockito.`when`(player.mediaMetadata).thenReturn(MediaMetadata.EMPTY)
        Mockito.`when`(player.playlistMetadata).thenReturn(MediaMetadata.EMPTY)
        Mockito.`when`(player.trackSelectionParameters).thenReturn(TrackSelectionParameters.DEFAULT)
        Mockito.`when`(player.audioAttributes).thenReturn(AudioAttributes.DEFAULT)
        Mockito.`when`(player.videoSize).thenReturn(VideoSize.UNKNOWN)
        Mockito.`when`(player.currentCues).thenReturn(CueGroup.EMPTY_TIME_ZERO)
        Mockito.`when`(player.deviceInfo).thenReturn(DeviceInfo.UNKNOWN)
        Mockito.`when`(player.surfaceSize).thenReturn(Size.UNKNOWN)
        Mockito.`when`(player.playbackState).thenReturn(Player.STATE_IDLE)
    }

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.destroy() } }
        castPlayers.close()
        castContextStatic.close()
        availability.close()
    }

    private val controllers = mutableListOf<ServiceController<MediaService>>()

    private fun create(): ServiceController<MediaService> =
        Robolectric.buildService(MediaService::class.java).create().also { controllers += it }

    private fun deliverCastContext(index: Int) {
        tasks[index].setResult(mock())
        ShadowLooper.idleMainLooper()
    }

    private fun castPlayer() = castPlayers.constructed().single()

    @Test
    fun aliveServiceBuildsOneCastPlayerOnTheMainThread() {
        val controller = create()
        deliverCastContext(0)
        assertEquals(1, castPlayers.constructed().size)
        assertEquals(listOf(true), constructedOnMain)
        controller.destroy()
    }

    @Test
    fun aServiceDestroyedBeforeTheCastContextArrivesBuildsNoCastPlayer() {
        val controller = create()
        controller.destroy()
        deliverCastContext(0)
        assertEquals(0, castPlayers.constructed().size)
    }

    @Test
    fun aRecreatedServiceBuildsOneCastPlayerForItself() {
        val first = create()
        first.destroy()
        deliverCastContext(0)
        assertEquals(0, castPlayers.constructed().size)

        val second = create()
        assertEquals(2, tasks.size)
        deliverCastContext(1)
        assertEquals(1, castPlayers.constructed().size)
        assertEquals(listOf(true), constructedOnMain)
        second.destroy()
    }

    @Test
    fun connectingAndDisconnectingMovesPlaybackToTheCastPlayerAndBack() {
        val controller = create()
        deliverCastContext(0)
        val cast = castPlayer()
        val service = controller.get()

        service.onCastSessionAvailable()
        Mockito.verify(cast).setMediaItems(any<List<androidx.media3.common.MediaItem>>(), Mockito.anyInt(), Mockito.anyLong())
        Mockito.verify(cast).prepare()

        Mockito.clearInvocations(cast)
        service.onCastSessionUnavailable()
        Mockito.verify(cast).stop()
        controller.destroy()
    }

    @Test
    fun aCastSessionAlreadyAvailableAtCreationTakesOverAtOnce() {
        sessionAvailableAtCreation = true
        val controller = create()
        deliverCastContext(0)
        val cast = castPlayer()
        // setPlayer(sessionPlayer, castPlayer): the Cast player gets the queue and is prepared
        Mockito.verify(cast).setMediaItems(any<List<androidx.media3.common.MediaItem>>(), Mockito.anyInt(), Mockito.anyLong())
        Mockito.verify(cast).prepare()
        controller.destroy()
    }
}
