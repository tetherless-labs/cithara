package com.gesaracino.cithara.ui.feedback

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every Undo the app offers is shown through ActionFeedback (showUndo, undo, or UNDO_LABEL for the
 * Compose bars), so they share one label and one duration and are changed in one place.
 */
class UndoFeedbackAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val sources: List<File> =
        listOf("src/main/java", "src/full/java", "src/libre/java", "src/play/java")
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList() }

    @Test
    fun theUndoLabelIsUsedOnlyInActionFeedback() {
        val offenders = sources
            .filter { it.name != "ActionFeedback.java" }
            .filter { Regex("""R\.string\.song_bottom_sheet_undo\b""").containsMatchIn(it.readText()) }
            .map { it.name }
        assertTrue("Show Undo through ActionFeedback.showUndo/undo or ActionFeedback.UNDO_LABEL: $offenders", offenders.isEmpty())
    }

    @Test
    fun noSnackbarGetsAnUndoActionByHand() {
        val offenders = sources
            .filter { it.name != "ActionFeedback.java" }
            .filter { Regex("""\.setAction\(\s*(ActionFeedback\.)?UNDO_LABEL""").containsMatchIn(it.readText()) }
            .map { it.name }
        assertTrue("Use ActionFeedback.undo(view, text, onUndo) instead of setAction: $offenders", offenders.isEmpty())
    }
}
