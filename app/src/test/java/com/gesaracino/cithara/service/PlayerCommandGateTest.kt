package com.gesaracino.cithara.service

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayerCommandGateTest {
    @Test
    fun everythingIsAllowedWhileUnlocked() {
        for (command in listOf(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_SEEK_TO_NEXT)) {
            for (playWhenReady in listOf(false, true)) {
                assertTrue(playerCommandAllowed(command, playWhenReady, allowed = true))
            }
        }
    }

    @Test
    fun aRequestToStartPlaybackIsRefusedWhileLocked() {
        assertFalse(playerCommandAllowed(Player.COMMAND_PLAY_PAUSE, playWhenReady = false, allowed = false))
    }

    @Test
    fun aRequestToPauseIsAllowedWhileLocked() {
        assertTrue(playerCommandAllowed(Player.COMMAND_PLAY_PAUSE, playWhenReady = true, allowed = false))
    }

    @Test
    fun aPlayRequestAfterTheQueueEndedIsRefusedWhileLockedEvenThoughPlayWhenReadyIsTrue() {
        assertFalse(
            playerCommandAllowed(
                Player.COMMAND_PLAY_PAUSE, playWhenReady = true, allowed = false,
                playbackState = Player.STATE_ENDED,
            )
        )
    }

    @Test
    fun aPauseInAnyLiveStateIsStillAllowedWhileLocked() {
        for (state in listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_READY)) {
            assertTrue(
                playerCommandAllowed(Player.COMMAND_PLAY_PAUSE, playWhenReady = true, allowed = false, playbackState = state)
            )
        }
    }

    @Test
    fun theEndedStateNeverRefusesAnythingWhileUnlocked() {
        assertTrue(
            playerCommandAllowed(
                Player.COMMAND_PLAY_PAUSE, playWhenReady = true, allowed = true,
                playbackState = Player.STATE_ENDED,
            )
        )
    }

    @Test
    fun stopSeekAndSkipAreAllowedWhileLocked() {
        for (command in listOf(
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_CHANGE_MEDIA_ITEMS,
        )) {
            for (playWhenReady in listOf(false, true)) {
                assertTrue(playerCommandAllowed(command, playWhenReady, allowed = false))
            }
        }
    }

    @Test
    fun theSessionCallbackIsWiredToTheGateAndTheResumptionPath() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val source = File(root, "src/main/java/com/gesaracino/cithara/service/BaseSessionCallback.kt").readText()
        assertTrue(source.contains("override fun onPlayerCommandRequest("))
        assertTrue(source.contains("session.player.playbackState,"))
        assertTrue(source.contains("AppAccess.isPlaybackAllowed(),"))
        assertTrue(source.contains("if (isForPlayback && !AppAccess.isPlaybackAllowed())"))
        // The refusal must not use the custom error state, which blocks pause too.
        assertFalse(source.contains("setPlaybackException"))
    }
}
