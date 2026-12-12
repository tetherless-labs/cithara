package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * OUX-2.07 (PLB-13): a song change sends no request whose answer nothing uses. The player used to
 * ask `getAlbum` and `getArtist` for every song and nothing observed the answers.
 */
class PlayerUnusedRequestsAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val main = File(root, "src/main/java/com/gesaracino/cithara")

    private fun source(path: String): String = File(main, path).readText()

    @Test
    fun theBottomSheetAsksNoAlbumOrArtistOnSongChange() {
        val fragment = source("ui/fragment/PlayerBottomSheetFragment.java")
        assertFalse(fragment.contains("setLiveAlbum"))
        assertFalse(fragment.contains("setLiveArtist"))
    }

    @Test
    fun theViewModelHasNoAlbumOrArtistRequest() {
        val viewModel = source("viewmodel/PlayerBottomSheetViewModel.java")
        assertFalse(viewModel.contains("AlbumRepository"))
        assertFalse(viewModel.contains("ArtistRepository"))
        assertFalse(viewModel.contains("getLiveAlbum"))
        assertFalse(viewModel.contains("getLiveArtist"))
    }

    @Test
    fun theLyricsPaneStillObservesTheDescription() {
        val lyrics = source("ui/fragment/PlayerLyricsFragment.java")
        assertTrue(lyrics.contains("getLiveDescription().observe("))
    }

    @Test
    fun theLegacyNetworkCheckIsGone() {
        assertFalse(File(main, "util/NetworkUtil.java").exists())
    }
}
