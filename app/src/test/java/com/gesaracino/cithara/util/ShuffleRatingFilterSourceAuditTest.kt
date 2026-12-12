package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * REM-057 (F-073): the minimum star rating applies to every shuffle and mix, so every entry point that
 * shuffles a list of songs must call the shared filter (`MusicUtil.ratingFiltered`, `ratingFilter` or
 * `isRatingAccepted`). This reads the sources, like [MinStarRatingFilterTest]: the entry points need a
 * player, a server or the car service to run. It lists the known Shuffle entry points and fails when one
 * of them stops calling the filter, or when a new `Collections.shuffle` appears in a UI file that is not
 * on the list (add it to [shuffleFilesInUi] with the decision, and to [entryPoints] if it needs the filter).
 *
 * Plain Play is never filtered and is not listed.
 */
class ShuffleRatingFilterSourceAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val pkg = "com/gesaracino/cithara"

    private fun main(path: String) = File(root, "src/main/java/$pkg/$path").readText()

    private fun full(path: String) = File(root, "src/full/java/$pkg/$path").readText()

    /** The text between [from] and [to]; fails when an anchor is gone, so a renamed method cannot pass silently. */
    private fun between(text: String, from: String, to: String): String {
        val start = text.indexOf(from)
        assertTrue("anchor not found: $from", start >= 0)
        val end = text.indexOf(to, start + from.length)
        assertTrue("anchor not found after '$from': $to", end >= 0)
        return text.substring(start + from.length, end)
    }

    private class EntryPoint(val name: String, val body: String, val filter: String)

    private val filtered = "MusicUtil.ratingFiltered(songs)"

    private val entryPoints: List<EntryPoint>
        get() {
            val album = main("ui/fragment/AlbumPageFragment.java")
            val playlist = main("ui/fragment/PlaylistPageFragment.java")
            val songList = main("ui/fragment/SongListPageFragment.java")
            val download = main("ui/fragment/DownloadFragment.java")
            val artistPage = main("ui/fragment/ArtistPageFragment.java")
            val search = main("ui/fragment/SearchFragment.java")
            val home = main("ui/fragment/HomeTabMusicFragment.java")
            val albumMenu = main("ui/fragment/bottomsheetdialog/AlbumBottomSheetDialog.java")
            val downloadedMenu = main("ui/fragment/bottomsheetdialog/DownloadedBottomSheetDialog.java")
            val playlistRowMenu = main("ui/fragment/bottomsheetdialog/PlaylistRowBottomSheetDialog.java")
            val artistMenu = main("ui/fragment/bottomsheetdialog/ArtistBottomSheetDialog.java")
            val auto = full("repository/AutomotiveRepository.java")

            return listOf(
                EntryPoint("album page Shuffle", between(album, "albumPageShuffleButton.setOnClickListener", "activity.setBottomSheetInPeek"), filtered),
                EntryPoint("playlist page Shuffle", between(playlist, "playlistPageShuffleButton.setOnClickListener", "activity.setBottomSheetInPeek"), filtered),
                EntryPoint("song list page Shuffle", between(songList, "songListShuffleImageView.setOnClickListener", "activity.setBottomSheetInPeek"), filtered),
                EntryPoint("downloads Shuffle all", between(download, "private void setupShuffleButton", "private void setupBackPressing"), filtered),
                EntryPoint("artist page Shuffle", between(artistPage, "artistPageShuffleButton.setOnClickListener", "artistPageMixButton"), "MusicUtil.ratingFiltered(songs)"),
                EntryPoint("search top result artist, saved, shuffled", between(search, "private void playTopResultSaved", "private void playSongs"), filtered),
                EntryPoint("search top result artist, from the server", between(search, "new ArtistRepository().getRandomSong(", "private void playTopResultSaved"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("Home Discovery shuffle", between(home, "discoveryTextViewClickable.setOnClickListener", "starredTracksTextViewClickable.setOnClickListener"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("album menu Shuffle", between(albumMenu, "playRandom.setOnClickListener", "playNext.setOnClickListener"), filtered),
                EntryPoint("Downloads group menu Shuffle", between(downloadedMenu, "playRandom.setOnClickListener(v -> {\n            // The minimum", "playNext.setOnClickListener"), filtered),
                EntryPoint("playlist row menu Shuffle", between(playlistRowMenu, "R.id.play_shuffle_row", "R.id.play_next_row"), filtered),
                EntryPoint("artist menu Play random", between(artistMenu, "playRandom.setOnClickListener", "playNext.setOnClickListener"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("Android Auto starred / playlist lists (cutSongs)", between(auto, "private static List<Child> cutSongs", "private static Child pickOpener"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("Android Auto starred tracks tab", between(auto, "if( !Preferences.isAndroidAutoShuffleStarredTracksEnabled() )", "MappingUtil.mapMediaItems"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("Android Auto playlist tab", between(auto, "if( !Preferences.isAndroidAutoShufflePlaylistsEnabled() ) {\n                                tracks", "setChildrenMetadata(tracks)"), "MusicUtil.ratingFilter(tracks)"),
                EntryPoint("Android Auto downloaded tab", between(auto, "isAndroidAutoShuffleDownloadedTracksEnabled()", "Collections.shuffle(downloads)"), "MusicUtil.isRatingAccepted(download)"),
                EntryPoint("Android Auto Random node", between(auto, "getRandomSongs(int count)", "public ListenableFuture"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("Android Auto genre shuffle", between(auto, "getSongsByGenre(String genre, int count, boolean shuffle)", "getSongsByGenre(String genre, int count) {"), "MusicUtil.ratingFilter(songs)"),
                EntryPoint("Android Auto album shuffled", between(auto, "private void queueAlbumShuffled(", "Collections.shuffle(tracks)"), "MusicUtil.ratingFilter(tracks)"),
                EntryPoint("Made for you random fallback", between(full("repository/MadeForYouBuilder.java"), "private void fallbackToRandomSongs(", "private "), "MusicUtil.ratingFilter(songs)"),
            )
        }

    @Test
    fun everyKnownShuffleEntryPointCallsTheRatingFilter() {
        val missing = entryPoints.filter { !it.body.contains(it.filter) }.map { it.name }
        assertTrue("Shuffle entry points that no longer call the rating filter: $missing", missing.isEmpty())
    }

    /**
     * The UI files that call `Collections.shuffle`. Each is an entry point above or not a shuffle of songs:
     * PlaylistHorizontalAdapter shuffles the playlists it shows, and PlaylistPageFragment also picks cover
     * art at random (its Shuffle button is listed above).
     */
    private val shuffleFilesInUi = setOf(
        "ui/adapter/PlaylistHorizontalAdapter.java",
        "ui/fragment/AlbumPageFragment.java",
        "ui/fragment/DownloadFragment.java",
        "ui/fragment/PlaylistPageFragment.java",
        "ui/fragment/SearchFragment.java",
        "ui/fragment/SongListPageFragment.java",
        "ui/fragment/bottomsheetdialog/AlbumBottomSheetDialog.java",
        "ui/fragment/bottomsheetdialog/DownloadedBottomSheetDialog.java",
        "ui/fragment/bottomsheetdialog/PlaylistRowBottomSheetDialog.java",
    )

    @Test
    fun noUiFileShufflesSongsWithoutBeingOnTheList() {
        val ui = File(root, "src/main/java/$pkg/ui")
        val found = ui.walkTopDown()
            .filter { it.isFile && (it.extension == "java" || it.extension == "kt") }
            .filter { it.readText().contains("Collections.shuffle(") }
            .map { it.relativeTo(File(root, "src/main/java/$pkg")).invariantSeparatorsPath }
            .toSet()
        assertEquals("A UI file shuffles with Collections.shuffle but is not on the audit list", shuffleFilesInUi, found)
    }
}
