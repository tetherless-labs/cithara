package com.gesaracino.cithara.ui.feedback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Offline playlist creation remains guarded at entry points; queueable playlist edits can be saved
 * locally. Like toggles still report their offline behavior.
 */
class OfflineNoticeAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private fun sources(): List<File> =
        listOf("src/main/java", "src/full/java", "src/libre/java", "src/play/java")
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList() }

    private fun name(file: File) = file.relativeToOrSelf(base).path

    /** Files that open the chooser, the editor dialog or the editor screen, but are not those classes. */
    private val opensPlaylistChange = Regex(
        """\bnew\s+Playlist(Chooser|Editor)Dialog\s*\(|(?<![\w.])Playlist(Chooser|Editor)Dialog\(\)|navigate\(\s*R\.id\.playlistEditorFragment"""
    )

    /** OUX-2.09 (Q1): every playlist change queues offline, so nothing refuses one for being offline. */
    @Test
    fun noPlaylistEntryPointRefusesOffline() {
        val gone = Regex("""blocksPlaylistChange|playlistChangeBlockedMessage|playlistFailureMessage|Kind\.PLAYLIST_CHANGE\b|offline_playlist_change""")
        val refusing = sources().flatMap { file ->
            file.readLines().filter { gone.containsMatchIn(it) }.map { "${name(file)}: ${it.trim()}" }
        }
        assertTrue("these still refuse or special-case a playlist change offline: $refusing", refusing.isEmpty())
        val res = File(root, "src/main/res")
        val onlyOnline = res.walkTopDown().filter { it.isFile && it.name == "strings.xml" && it.readText().contains("only online") }.toList()
        assertTrue("these say a change works only online: $onlyOnline", onlyOnline.isEmpty())
    }

    @Test
    fun thePatternStillFindsTheEntryPoints() {
        val guarded = sources().filter { opensPlaylistChange.containsMatchIn(it.readText()) }
        assertTrue("no file opens a playlist dialog: the pattern is stale", guarded.size >= 8)
    }

    /** The enqueue callbacks choose their text from the status (QueuedActionText), not a fixed pending text. */
    @Test
    fun theEnqueueCallbacksChooseTheirTextByStatus() {
        for (path in listOf(
            "ui/feedback/PlaylistEditText.kt", "ui/dialog/PlaylistEditorDialog.java",
            "ui/fragment/bottomsheetdialog/PlaylistRowBottomSheetDialog.java", "viewmodel/RatingViewModel.java",
        )) {
            assertTrue("$path does not use QueuedActionText", File(base, path).readText().contains("QueuedActionText."))
        }
        // The edits of a playlist take their text from PlaylistEditText, which starts from QueuedActionText.
        for (path in listOf(
            "viewmodel/PlaylistChooserViewModel.java", "ui/dialog/PlaylistEditorDialog.java", "viewmodel/PlaylistEditorViewModel.java",
            "ui/fragment/bottomsheetdialog/SongBottomSheetDialog.java",
        )) {
            assertTrue("$path does not use PlaylistEditText", File(base, path).readText().contains("PlaylistEditText.after("))
        }
    }

    /**
     * Every in-app like toggle passes the listener from OfflineNotice.likeTapped: it says the like
     * is kept on the phone at the tap when offline, and after a failed request when the app finds
     * out it is offline only then.
     */
    @Test
    fun everyInAppLikeToggleReportsItOffline() {
        val toggles = Regex("""[vV]iewModel\.setFavorite\(""")
        val silent = sources().flatMap { file ->
            file.readLines().filter { toggles.containsMatchIn(it) && !it.contains("OfflineNotice.likeTapped") }
                .map { "${name(file)}: ${it.trim()}" }
        }
        assertTrue("these toggle a like without OfflineNotice.likeTapped: $silent", silent.isEmpty())
        assertTrue("no file toggles a like: the pattern is stale", sources().count { toggles.containsMatchIn(it.readText()) } >= 6)
    }

    /** A failed playlist write shows its plain failure text: a refused save is not "offline" (the change is queued). */
    @Test
    fun theFailureTextsOfPlaylistWritesStayPlain() {
        val generic = Regex("""R\.string\.(playlist_editor_dialog_action_save_failure|playlist_editor_dialog_action_delete_failure|song_bottom_sheet_undo_failure|playlist_chooser_dialog_toast_remove_failure|playlist_chooser_dialog_toast_add_failure)\b""")
        val found = sources().sumOf { file -> file.readLines().count { generic.containsMatchIn(it) } }
        assertTrue("no failure site found: the pattern is stale", found >= 6)
    }

    /**
     * An unreachable server is told by the Offline badge and its sheet, not by a dialog over the
     * screen: the ping at start-up opens nothing when it fails.
     */
    @Test
    fun anUnreachableServerIsToldByTheBadgeNotADialog() {
        assertFalse(File(base, "ui/dialog/ServerUnreachableDialog.java").exists())
        val activity = File(base, "ui/activity/MainActivity.java").readText()
        val ping = activity.substringAfter("private void pingServer()").substringBefore("private void checkConnectionType(")
        assertFalse("the start-up ping opens a dialog", Regex("""Dialog\b|\.show(Now)?\(""").containsMatchIn(ping))
    }
}
