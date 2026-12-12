package com.gesaracino.cithara.service

import androidx.media3.common.Player
import com.gesaracino.cithara.util.LockedPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.io.File

class LockGuardTest {
    private fun root() = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String) = File(root(), "src/main/java/com/gesaracino/cithara/$path").readText()

    @Test
    fun theGuardNeverPausesWhileAllowed() {
        for (playWhenReady in listOf(false, true)) {
            for (isPlaying in listOf(false, true)) {
                assertFalse(LockGuard.mustPause(playWhenReady, isPlaying, allowed = true))
            }
        }
    }

    @Test
    fun theGuardPausesWhenLockedAndPlaybackStarts() {
        assertTrue(LockGuard.mustPause(playWhenReady = true, isPlaying = false, allowed = false))
        assertTrue(LockGuard.mustPause(playWhenReady = false, isPlaying = true, allowed = false))
        assertTrue(LockGuard.mustPause(playWhenReady = true, isPlaying = true, allowed = false))
    }

    @Test
    fun theGuardLeavesAPausedPlayerAloneWhileLocked() {
        assertFalse(LockGuard.mustPause(playWhenReady = false, isPlaying = false, allowed = false))
    }

    @Test
    fun theListenerPausesAndTellsWhenLockedAndNeverWhenAllowed() {
        val player = mock(Player::class.java)
        var told = 0
        LockGuardListener(player, isAllowed = { true }, onRefused = { told++ })
            .onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        verify(player, never()).pause()
        assertEquals(0, told)

        val locked = LockGuardListener(player, isAllowed = { false }, onRefused = { told++ })
        locked.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        locked.onIsPlayingChanged(false)
        verify(player, never()).pause()
        locked.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
        locked.onIsPlayingChanged(true)
        verify(player, org.mockito.Mockito.times(2)).pause()
        assertEquals(2, told)
    }

    @Test
    fun theServiceRegistersAndRemovesTheGuard() {
        val service = source("service/BaseMediaService.kt")
        assertTrue(service.contains("LockGuardListener("))
        assertTrue(service.contains("player.addListener(guard)"))
        assertTrue(service.contains("player.removeListener(guard)"))
        // Registered with the other listeners, so the cast and UPnP players are covered too.
        val init = service.substringAfter("fun initializePlayerListener(player: Player)")
        assertTrue(init.indexOf("player.addListener(guard)") < init.indexOf("player.addListener(object"))
    }

    @Test
    fun everyScreenPlayEntryPointReturnsEarlyWhileLocked() {
        val manager = source("service/MediaManager.java")
        for (signature in listOf(
            "int startIndex, long startPositionMs) {",
            "ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, Child media) {",
            "MediaItem mediaItem) {",
            "InternetRadioStation internetRadioStation) {",
            "PodcastEpisode podcastEpisode) {",
        )) {
            val at = manager.indexOf(signature)
            assertTrue("signature missing: $signature", at >= 0)
            val body = manager.substring(at, minOf(manager.length, at + signature.length + 200))
            assertTrue("no lock check after: $signature", body.contains("LockedPrompt.playbackBlocked()) return;"))
        }
    }

    @Test
    fun theLockedCheckRefusesAndAsksOnlyWhenNotAllowed() {
        var asked = 0
        assertFalse(LockedPrompt.playbackBlocked(true) { asked++ })
        assertEquals(0, asked)
        assertTrue(LockedPrompt.playbackBlocked(false) { asked++ })
        assertEquals(1, asked)
    }
}
