package com.gesaracino.cithara.util

import android.content.Context
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.File

/**
 * REM-011 (F-011): a saved star starts a download when the switch of its kind is on, from every
 * place that stars. The decision is tested alone; the call sites are checked in the source, as
 * the other audit tests of this package do, because the view models need the whole app to run.
 */
class StarredAutoDownloadTest {
    private val context = mock(Context::class.java)

    private class Recorder : StarredAutoDownload.Downloader {
        val calls = mutableListOf<String>()
        override fun song(context: Context, song: Child) { calls += "song:${song.id}" }
        override fun album(context: Context, albumId: String, force: Boolean) { calls += "album:$albumId:force=$force" }
        override fun artist(context: Context, artistId: String, force: Boolean) { calls += "artist:$artistId:force=$force" }
    }

    @Test
    fun aConfirmedStarIsForcedAndAnOnlineStarIsNot() {
        val recorder = Recorder()
        assertTrue(StarredAutoDownload.decide(StarredAutoDownload.Kind.ALBUM, null, "al1", true, context, recorder, force = true))
        assertTrue(StarredAutoDownload.decide(StarredAutoDownload.Kind.ARTIST, null, "ar1", true, context, recorder, force = true))
        assertTrue(StarredAutoDownload.decide(StarredAutoDownload.Kind.ALBUM, null, "al2", true, context, recorder))
        assertEquals(listOf("album:al1:force=true", "artist:ar1:force=true", "album:al2:force=false"), recorder.calls)
    }

    @Test
    fun aConfirmedStarStillRespectsTheSwitchAndNeedsAnId() {
        val recorder = Recorder()
        assertFalse(StarredAutoDownload.decide(StarredAutoDownload.Kind.ALBUM, null, "al1", false, context, recorder, force = true))
        assertFalse(StarredAutoDownload.decide(StarredAutoDownload.Kind.ARTIST, null, "", true, context, recorder, force = true))
        assertEquals(emptyList<String>(), recorder.calls)
    }

    @Test
    fun theConfirmationEntryPointsReadTheirOwnSwitchAndForce() {
        val text = File(File(root(), "src/main/java/com/gesaracino/cithara"), "util/StarredAutoDownload.kt").readText()
        assertTrue(text.contains("decide(Kind.ALBUM, null, albumId, Preferences.isStarredAlbumsSyncEnabled(), context, real, force = true)"))
        assertTrue(text.contains("decide(Kind.ARTIST, null, artistId, Preferences.isStarredArtistsSyncEnabled(), context, real, force = true)"))
        val graph = File(File(root(), "src/main/java/com/gesaracino/cithara"), "library/LibraryGraph.kt").readText()
        assertTrue(graph.contains("StarredAutoDownload.onAlbumStarConfirmed("))
        assertTrue(graph.contains("StarredAutoDownload.onArtistStarConfirmed("))
    }

    private fun root(): File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    @Test
    fun aSongStarWithItsSwitchOnDownloadsTheSong() {
        val recorder = Recorder()
        assertTrue(StarredAutoDownload.decide(StarredAutoDownload.Kind.SONG, Child("s1"), null, true, context, recorder))
        assertEquals(listOf("song:s1"), recorder.calls)
    }

    @Test
    fun anAlbumStarWithItsSwitchOnDownloadsTheAlbum() {
        val recorder = Recorder()
        assertTrue(StarredAutoDownload.decide(StarredAutoDownload.Kind.ALBUM, null, "al1", true, context, recorder))
        assertEquals(listOf("album:al1:force=false"), recorder.calls)
    }

    @Test
    fun anArtistStarWithItsSwitchOnDownloadsTheArtist() {
        val recorder = Recorder()
        assertTrue(StarredAutoDownload.decide(StarredAutoDownload.Kind.ARTIST, null, "ar1", true, context, recorder))
        assertEquals(listOf("artist:ar1:force=false"), recorder.calls)
    }

    @Test
    fun withTheSwitchOffNothingIsDownloaded() {
        val recorder = Recorder()
        for (kind in StarredAutoDownload.Kind.values()) {
            assertFalse(StarredAutoDownload.decide(kind, Child("s1"), "x", false, context, recorder))
        }
        assertEquals(emptyList<String>(), recorder.calls)
    }

    @Test
    fun aStarWithNothingToDownloadIsIgnored() {
        val recorder = Recorder()
        assertFalse(StarredAutoDownload.decide(StarredAutoDownload.Kind.SONG, null, null, true, context, recorder))
        assertFalse(StarredAutoDownload.decide(StarredAutoDownload.Kind.ALBUM, null, null, true, context, recorder))
        assertFalse(StarredAutoDownload.decide(StarredAutoDownload.Kind.ARTIST, null, "", true, context, recorder))
        assertEquals(emptyList<String>(), recorder.calls)
    }

    // ---- the call sites ----

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")
    private fun source(path: String) = File(base, path).readText()

    /** The text of one method, from its signature to the next method of the same indentation. */
    private fun method(text: String, signature: String): String {
        val start = text.indexOf(signature)
        assertTrue("missing $signature", start >= 0)
        val end = text.indexOf("\n    }\n", start)
        return text.substring(start, end)
    }

    @Test
    fun everyStarPathOnASheetOrPageCallsTheDecisionOnline_andOffline() {
        val paths = mapOf(
            "viewmodel/SongBottomSheetViewModel.java" to "onSongStarred(",
            "viewmodel/PlayerBottomSheetViewModel.java" to "onSongStarred(",
            "viewmodel/AlbumBottomSheetViewModel.java" to "onAlbumStarred(",
            "viewmodel/AlbumPageViewModel.java" to "onAlbumStarred(",
            "viewmodel/ArtistBottomSheetViewModel.java" to "onArtistStarred(",
            "viewmodel/ArtistPageViewModel.java" to "onArtistStarred(",
        )
        for ((file, call) in paths) {
            val text = source(file)
            for (name in listOf("void setFavoriteOnline(", "void setFavoriteOffline(")) {
                val body = method(text, name)
                assertTrue("$file $name does not call StarredAutoDownload.$call", body.contains("StarredAutoDownload.$call"))
                assertTrue("$file $name must wait for the saved star", body.contains("if (result.getSaved())"))
            }
            // The old inline copies are gone: the switch is read in one place only.
            assertFalse("$file still reads a sync switch", text.contains("isStarredSyncEnabled") || text.contains("isStarredAlbumsSyncEnabled") || text.contains("isStarredArtistsSyncEnabled"))
        }
    }

    @Test
    fun theNotificationAndCarHeartCallsTheDecisionOnlyWhenStarringAndSaved() {
        val text = source("service/BaseSessionCallback.kt")
        val body = text.substring(text.indexOf("override fun onSetRating(\n        session: MediaSession,\n        controller: MediaSession.ControllerInfo,\n        mediaId"))
        val call = body.indexOf("StarredAutoDownload.onSongStarred(")
        assertTrue(call > 0)
        val savedBranch = body.indexOf("if (saved) {")
        val starringGuard = body.indexOf("if (isStarring) {")
        assertTrue(savedBranch in 0 until starringGuard)
        assertTrue(starringGuard in 0 until call)
        assertTrue(call < body.indexOf("} else {", savedBranch))
    }
}
