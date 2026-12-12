package com.gesaracino.cithara.ui.itemmenu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source audit (OUX-1.07): every item action that needs the server goes through a reporting
 * overload, so it ends in songs or in a message and never in nothing. The sheets need `MainActivity`,
 * so what they call is pinned here; what is decided is tested in `ItemActionFeedbackTest`.
 *
 * The non-reporting loads post nothing when they fail: `SongRepository.getInstantMix` (and the
 * album and artist wrappers), `AlbumRepository.getAlbumTracks(id)`, `ArtistRepository.getRandomSong(artist, n)`,
 * `getArtistAllTracksLive`, `SongRepository.getRandomSample(n, from, to)`, `AlbumRepository.getAlbum(id)`
 * and `LiveDataUtils.observePlaylistSongsOnce`. None of the entry points below may call them.
 */
class ServerActionReportingAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private fun source(path: String) = File(base, path).readText()

    private fun region(text: String, from: String, to: String): String {
        assertTrue("$from is in the source", text.contains(from))
        return text.substringAfter(from).substringBefore(to)
    }

    private val sheets = "ui/fragment/bottomsheetdialog"

    private val albumSheet = source("$sheets/AlbumBottomSheetDialog.java")
    private val artistSheet = source("$sheets/ArtistBottomSheetDialog.java")
    private val songSheet = source("$sheets/SongBottomSheetDialog.java")
    private val playlistSheet = source("$sheets/PlaylistRowBottomSheetDialog.java")
    private val artistPage = source("ui/fragment/ArtistPageFragment.java")
    private val homeTab = source("ui/fragment/HomeTabMusicFragment.java")
    private val albumModel = source("viewmodel/AlbumBottomSheetViewModel.java")
    private val artistModel = source("viewmodel/ArtistBottomSheetViewModel.java")
    private val songModel = source("viewmodel/SongBottomSheetViewModel.java")
    private val artistPageModel = source("viewmodel/ArtistPageViewModel.java")
    private val homeModel = source("viewmodel/HomeViewModel.java")

    private fun assertNone(where: String, text: String, vararg forbidden: String) {
        forbidden.forEach { assertFalse("$where must not call $it", text.contains(it)) }
    }

    @Test
    fun theAlbumSheetsInstantMixAndQueueActionsUseTheReportingLoads() {
        val actions = region(albumSheet, "View playRadio", "LiveData<List<Child>> albumTracks")

        assertNone("album sheet actions", actions, "getAlbumTracks(", "getInstantMix(", "albumRepository", "getAlbumInstantMix(activity")
        assertTrue(actions.contains("ItemActions.instantMix("))
        assertTrue(actions.contains("albumBottomSheetViewModel::getAlbumInstantMix"))
        assertTrue("Play random, Play next and Add to queue", Regex("withTracks\\(").findAll(actions).count() == 3)
        assertTrue(albumSheet.contains("ServerActions.withSongs(activity, sheet, albumBottomSheetViewModel::loadAlbumTracks"))
        assertTrue(albumModel.contains("albumRepository.getInstantMixReporting("))
        assertTrue(albumModel.contains("albumRepository.getAlbumTracks(album.getId(), onSongs, onFailed)"))
        assertNone("album view model", albumModel, "albumRepository.getInstantMix(", "getAlbumInstantMix(LifecycleOwner")
    }

    @Test
    fun theArtistSheetUsesTheReportingLoadsForEveryAction() {
        assertNone("artist sheet", artistSheet, "getArtistAllTracks()", "getRandomSong(", "getInstantMix(", "getArtistInstantMix(activity", "ArtistRepository")
        assertTrue(artistSheet.contains("ItemActions.instantMix("))
        assertTrue(artistSheet.contains("getArtistRandomSongs(50, onOutcome)"))
        assertTrue("Play next, Add to queue and Add to playlist", Regex("withArtistTracks\\(loadingButtons").findAll(artistSheet).count() == 3)
        assertTrue(artistModel.contains("artistRepository.getInstantMixReporting("))
        assertTrue(artistModel.contains("artistRepository.getRandomSong(artist, count, onOutcome)"))
        assertTrue(artistModel.contains("artistRepository.getArtistAllSongsReporting("))
        assertNone("artist view model", artistModel, "artistRepository.getInstantMix(", "getArtistAllTracksLive")
    }

    @Test
    fun theSongSheetsInstantMixAndGoToAlbumUseReportingCalls() {
        val mix = region(songSheet, "View playRadio", "View playNext")
        assertNone("song sheet Instant mix", mix, "getInstantMix(activity", "observe(")
        assertTrue(mix.contains("ItemActions.instantMix("))
        assertTrue(songModel.contains("songRepository.getInstantMixReporting(media.getId(), SeedType.TRACK, 30, onOutcome)"))
        assertFalse(songModel.contains("songRepository.getInstantMix(media.getId(), SeedType.TRACK, 30)"))

        val goToAlbum = region(songSheet, "View goToAlbum", "View goToArtist")
        assertNone("Go to album", goToAlbum, "R.string.song_bottom_sheet_error_retrieving_album")
        assertTrue(goToAlbum.contains("AssetLinkOutcome.albumToOpen("))
        assertTrue(songModel.contains("albumRepository.lookupAlbum(song.getAlbumId())"))
        assertFalse(songModel.contains("albumRepository.getAlbum("))
    }

    @Test
    fun thePlaylistRowSheetLoadsItsSongsThroughTheReportingCall() {
        assertNone("playlist row sheet", playlistSheet, "observePlaylistSongsOnce", "LiveDataUtils", "getPlaylistSongs(")
        assertTrue(playlistSheet.contains("playlistRepository.getPlaylistSongsOrSaved("))
        assertTrue(playlistSheet.contains("ServerActions.withSongs(activity, null"))
    }

    @Test
    fun theArtistPageButtonsUseTheReportingLoads() {
        val buttons = region(artistPage, "private void initPlayButtons()", "The rows of Top songs")

        assertNone("artist page buttons", buttons, "getArtistPlayList", "getArtistShuffleList()", "getArtistInstantMix()", ".observe(")
        assertTrue(buttons.contains("artistPageViewModel::loadArtistPlayList"))
        assertTrue(buttons.contains("artistPageViewModel::getArtistShuffleList"))
        assertTrue(buttons.contains("ItemActions.instantMix(activity, null, artistPageViewModel::getArtistInstantMix"))
        assertTrue(artistPageModel.contains("artistRepository.getRandomSong(artist, 50, onOutcome)"))
        assertTrue(artistPageModel.contains("artistRepository.getArtistAllSongsReporting("))
        assertTrue(artistPageModel.contains("artistRepository.getInstantMixReporting(artist, 30, onOutcome)"))
        assertNone("artist page view model", artistPageModel, "getArtistAllTracksLive", "artistRepository.getInstantMix(", "getRandomSong(artist, 50)")
    }

    @Test
    fun theDiscoveryTitleShuffleUsesTheReportingSample() {
        val shuffle = region(homeTab, "bind.discoveryTextViewClickable.setOnClickListener", "bind.starredTracksTextViewClickable")

        assertNone("Discovery title shuffle", shuffle, "getRandomShuffleSample()", ".observe(")
        assertTrue(shuffle.contains("ServerActions.withServerSongs(activity, null, homeViewModel::getRandomShuffleSample"))
        assertTrue(homeModel.contains("songRepository.getRandomSample(100, null, null, onOutcome)"))
        assertFalse(homeModel.contains("songRepository.getRandomSample(100, null, null)"))
    }

    @Test
    fun noEntryPointShowsItsOwnToastOrSnackbar() {
        listOf(albumSheet, artistSheet, songSheet, playlistSheet, artistPage, homeTab).forEach { text ->
            assertFalse(text.contains("Toast.makeText"))
            assertFalse(text.contains("Snackbar.make("))
        }
    }
}
