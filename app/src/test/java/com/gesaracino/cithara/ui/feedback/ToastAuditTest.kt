package com.gesaracino.cithara.ui.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a user does on a screen is answered with [ActionFeedback] (a snackbar, with an action where
 * there is one), not a toast. The toasts that are left are listed here with the reason, so a new one
 * has to be a decision: add it to the list, or use [ActionFeedback].
 */
class ToastAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    /** File (under src/main/java/com/gesaracino/cithara) to how many toasts it may keep, and why. */
    private val kept: Map<String, Int> = mapOf(
        // ActionFeedback itself: the fallback when there is no main screen to show a snackbar on.
        "ui/feedback/ActionFeedback.java" to 1,
        // No screen of the main activity: the crash screen, background work.
        "ui/crash/CrashExportFragment.java" to 1,
        "lan/LanRemoteSession.kt" to 1,
        "util/StarredSync.java" to 1,
        "ui/fragment/PlaylistPageFragment.java" to 1, // the automatic sync of a kept-synced playlist
        // A dialog that stays open on top of the screen would cover a snackbar (an open sheet shows
        // its message inside itself, ActionFeedback.showInSheet).
        "ui/dialog/PlaylistEditorDialog.java" to 1,
        "ui/dialog/TrackInfoDialog.java" to 1,
        "ui/dialog/PlaylistChooserDialog.java" to 1,
        // The directory search error moved into the popup (OUX-2.03); one is left (the save error).
        "ui/dialog/RadioEditorDialog.java" to 1,
        // Not the result of an action: the echo of a typed search, an error the view model also publishes.
        "ui/fragment/ArtistCatalogueFragment.java" to 1,
        "viewmodel/PodcastChannelEditorViewModel.java" to 1,
    )

    private fun sources(): List<File> =
        listOf("src/main/java", "src/full/java", "src/libre/java", "src/play/java")
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList() }

    private fun toastsIn(file: File): Int = Regex("""\bToast\.makeText\b""").findAll(file.readText()).count()

    @Test
    fun theOnlyToastsLeftAreTheOnesListed() {
        val base = File(root, "src/main/java/com/gesaracino/cithara")
        val found = sources().associateWith { toastsIn(it) }.filterValues { it > 0 }
            .mapKeys { (file, _) -> file.relativeToOrSelf(base).path }

        assertEquals("toasts per file", kept.toSortedMap(), found.toSortedMap())
    }

    @Test
    fun theListHasNoStaleEntries() {
        val base = File(root, "src/main/java/com/gesaracino/cithara")
        for ((path, count) in kept) {
            val file = File(base, path)
            assertTrue("$path does not exist", file.isFile)
            assertTrue("$path has fewer than $count toasts", toastsIn(file) >= count)
        }
    }
}
