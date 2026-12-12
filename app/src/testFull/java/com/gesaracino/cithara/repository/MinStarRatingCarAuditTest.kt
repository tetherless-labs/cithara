package com.gesaracino.cithara.repository

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * REM-026 (F-025): the Android Auto mixes and shuffled lists apply the minimum star rating, and plain
 * album and playlist browsing does not. These paths call a server and the media session, so this reads the
 * sources, in the style of NoLeakedObserversAuditTest.
 */
class MinStarRatingCarAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/full/java").isDirectory }

    private fun text(name: String) = File(root, "src/full/java/com/gesaracino/cithara/repository/$name").readText()

    private fun body(source: String, from: String, to: String) = source.substringAfter(from).substringBefore(to)

    @Test
    fun shuffledListsAndRandomSongsApplyTheFilter() {
        val car = text("AutomotiveRepository.java")
        assertTrue(body(car, "private static List<Child> cutSongs", "private static Child pickOpener").contains("MusicUtil.ratingFilter(songs)"))
        assertTrue(body(car, "private ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getStarredSongsFromServer", "public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> getRandomSongs").contains("MusicUtil.ratingFilter(songs)"))
        assertTrue(body(car, "getRandomSongs(int count)", "getRecentlyPlayedSongs").contains("MusicUtil.ratingFilter(songs)"))
        assertTrue(body(car, "getDownloadedSongs()", "getStarredAlbums").contains("MusicUtil.isRatingAccepted(download)"))
        assertTrue(body(car, "private void queueAlbumShuffled", "getPlaylistSongs(String id)").contains("MusicUtil.ratingFilter(tracks)"))
        assertTrue(body(car, "getPlaylistSongsFromServer(String id) {", "getMadeForYou").contains("MusicUtil.ratingFilter(tracks)"))
        assertTrue(body(car, "getSongsByGenre(String genre, int count, boolean shuffle)", "getSongsByGenre(String genre, int count) {").contains("if (shuffle) MusicUtil.ratingFilter(songs)"))
    }

    @Test
    fun mixOpenersPreferASongThatPasses() {
        val car = text("AutomotiveRepository.java")
        assertTrue(car.contains("Child firstTrack = pickOpener(songs, random)"))
        assertTrue(body(car, "private static Child pickOpener", "}\n").contains("MusicUtil.ratingFiltered(songs)"))
    }

    @Test
    fun theMixBuildersSkipASongBelowTheMinimum() {
        assertTrue(text("InstantMixBuilder.java").contains("MusicUtil.ratingFiltered("))
        val made = text("MadeForYouBuilder.java")
        assertTrue(made.contains("MusicUtil.isRatingAccepted(candidate)"))
        assertTrue(made.contains("MusicUtil.isRatingAccepted(track)"))
        assertTrue(made.contains("MusicUtil.ratingFilter(songs)"))
    }

    @Test
    fun plainAlbumBrowsingIsNotFiltered() {
        val car = text("AutomotiveRepository.java")
        assertFalse(body(car, "getAlbumTracks(String id)", "getArtistAlbum(String prefix").contains("ratingFilter"))
        assertFalse(body(car, "private List<MediaItem> savedAlbumTrackItems", "private List<MediaItem> savedArtistAlbumItems").contains("ratingFilter"))
    }
}
