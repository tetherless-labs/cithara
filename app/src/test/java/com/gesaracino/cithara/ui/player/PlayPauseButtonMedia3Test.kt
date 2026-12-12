package com.gesaracino.cithara.ui.player

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Media3's PlayerControlView, with a player set, leaves the full player's play/pause button alone: its
 * icon and name are set by PlayPauseRule (PlayerControllerFragment), and a tap is not its own
 * play/pause action either. Under its own id `exo_play_pause`, the view would be overwritten with Play
 * after each failed attempt of the retries.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "port")
@androidx.annotation.OptIn(UnstableApi::class)
class PlayPauseButtonMedia3Test {
    private val themed: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    /** A player that is playing a song and counts the play/pause commands it gets. */
    private class PlayingPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var playWhenReadyCommands = 0

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist(listOf(MediaItemData.Builder("song").setMediaItem(MediaItem.fromUri("https://example.org/a")).build()))
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(Player.STATE_READY)
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            playWhenReadyCommands++
            return Futures.immediateVoidFuture()
        }
    }

    @Test
    fun mediaThreeDoesNotTouchTheButtonAndItsTapIsNotMedia3sAction() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controls = LayoutInflater.from(themed).inflate(R.layout.inner_fragment_player_controller, null) as PlayerControlView
        activity.addContentView(controls, ViewGroup.LayoutParams(1080, 1920))

        val player = PlayingPlayer()
        controls.setPlayer(player)
        ShadowLooper.idleMainLooper()

        val button = controls.findViewById<ImageButton>(R.id.player_play_pause)
        assertNull(controls.findViewById<View>(R.id.exo_play_pause))
        // Media3 would have set "Pause" for a playing song; the layout's "Play" is untouched.
        assertEquals(themed.getString(R.string.player_control_play), button.contentDescription.toString())

        // Its tap is the fragment's (PlayPauseRule), not Media3's play/pause action.
        button.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(0, player.playWhenReadyCommands)
    }
}
