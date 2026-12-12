package com.gesaracino.cithara.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * REM-026 (F-025): the minimum star rating applies to every mix and shuffle. 0 is off, a song with no
 * rating or a rating of 0 ("not rated" on some servers) stays, and only a real rating below the minimum
 * drops the song. The queue-building paths are checked in the second half by reading their sources, because
 * they need the whole app (a player, a server, the car service) to run.
 */
@RunWith(AndroidJUnit4::class)
class MinStarRatingFilterTest {
    private fun song(id: String, rating: Int?) = Child(id).apply { userRating = rating }

    private fun ids(songs: List<Child>) = songs.map { it.id }

    @Test
    fun zeroTurnsTheFilterOff() {
        val songs = mutableListOf(song("a", 1), song("b", null), song("c", 5))
        MusicUtil.ratingFilter(songs, 0)
        assertEquals(listOf("a", "b", "c"), ids(songs))
    }

    @Test
    fun aSongWithNoRatingIsKept() {
        val songs = mutableListOf(song("a", null))
        MusicUtil.ratingFilter(songs, 4)
        assertEquals(listOf("a"), ids(songs))
    }

    @Test
    fun aRatingOfZeroMeansNotRatedAndIsKept() {
        val songs = mutableListOf(song("a", 0), song("b", 1))
        MusicUtil.ratingFilter(songs, 3)
        assertEquals(listOf("a"), ids(songs))
    }

    @Test
    fun aRatingBelowTheMinimumIsDroppedAndTheMinimumItselfStays() {
        val songs = mutableListOf(song("a", 2), song("b", 3), song("c", 5))
        MusicUtil.ratingFilter(songs, 3)
        assertEquals(listOf("b", "c"), ids(songs))
    }

    @Test
    fun isRatingAcceptedFollowsTheSameRules() {
        assertTrue(MusicUtil.isRatingAccepted(null, 4))
        assertTrue(MusicUtil.isRatingAccepted(0, 4))
        assertTrue(MusicUtil.isRatingAccepted(1, 0))
        assertFalse(MusicUtil.isRatingAccepted(1, 2))
        assertTrue(MusicUtil.isRatingAccepted(2, 2))
    }

    // --- the paths that build a queue, read from their sources ---

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String) = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    @Test
    fun theArtistPageShuffleAndMixApplyTheFilter() {
        val text = source("ui/fragment/ArtistPageFragment.java")
        assertTrue(text.contains("MediaManager.startQueue(mediaBrowserListenableFuture, MusicUtil.ratingFiltered(songs), 0)"))
        assertTrue(text.contains("artistPageViewModel::getArtistInstantMix, true, null"))
    }

    @Test
    fun theArtistPagePlayDoesNotFilterTheListTheUserPicked() {
        val text = source("ui/fragment/ArtistPageFragment.java")
        val play = text.substringAfter("artistPagePlayButton.setOnClickListener").substringBefore("artistPageShuffleButton")
        assertFalse(play.contains("ratingFilter"))
    }

    @Test
    fun theAlbumPlaylistAndSongListPageShuffleButtonsApplyTheFilterAndPlayDoesNot() {
        val album = source("ui/fragment/AlbumPageFragment.java")
        val albumShuffle = album.substringAfter("albumPageShuffleButton.setOnClickListener").substringBefore("activity.setBottomSheetInPeek")
        assertTrue(albumShuffle.contains("MusicUtil.ratingFiltered(songs)"))
        val albumPlay = album.substringAfter("albumPagePlayButton.setOnClickListener").substringBefore("albumPageShuffleButton.setOnClickListener")
        assertFalse(albumPlay.contains("ratingFilter"))

        val playlist = source("ui/fragment/PlaylistPageFragment.java")
        val playlistShuffle = playlist.substringAfter("playlistPageShuffleButton.setOnClickListener").substringBefore("activity.setBottomSheetInPeek")
        assertTrue(playlistShuffle.contains("MusicUtil.ratingFiltered(songs)"))
        val playlistPlay = playlist.substringAfter("playlistPagePlayButton.setOnClickListener").substringBefore("playlistPageShuffleButton.setOnClickListener")
        assertFalse(playlistPlay.contains("ratingFilter"))

        val songList = source("ui/fragment/SongListPageFragment.java")
        val songListShuffle = songList.substringAfter("songListShuffleImageView.setOnClickListener").substringBefore("activity.setBottomSheetInPeek")
        assertTrue(songListShuffle.contains("MusicUtil.ratingFiltered(songs)"))
    }

    @Test
    fun downloadsShuffleAllAppliesTheFilter() {
        val text = source("ui/fragment/DownloadFragment.java")
        val shuffle = text.substringAfter("private void setupShuffleButton").substringBefore("private void setupBackPressing")
        assertTrue(shuffle.contains("MusicUtil.ratingFiltered(songs)"))
    }

    @Test
    fun continuousPlayFiltersWhatItAppendsSimilarAndRandom() {
        val text = source("service/MediaManager.java")
        val run = text.substringAfter("public static void continuousPlay(").substringBefore("private static ContinuousPlayRun continuousPlayRun")
        assertTrue(run.contains("dedupAgainstQueue(com.gesaracino.cithara.util.MusicUtil.ratingFiltered(media), queueTarget)"))
        assertTrue(run.contains("dedupAgainstQueue(com.gesaracino.cithara.util.MusicUtil.ratingFiltered(random), queueTarget)"))
        // The current track is never touched: the filter only sees the appended candidates.
        assertFalse(run.contains("ratingFilter(player"))
    }

    @Test
    fun theNotificationAndCarInstantMixAppliesTheFilter() {
        val text = source("service/MediaManager.java")
        val replace = text.substringAfter("private static void replaceUpcoming").substringBefore("private static List<Child> dedupAgainstQueue")
        assertTrue(replace.contains("MusicUtil.isRatingAccepted(song)"))
    }
}
