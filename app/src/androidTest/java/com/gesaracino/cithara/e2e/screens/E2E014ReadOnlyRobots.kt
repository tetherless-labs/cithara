package com.gesaracino.cithara.e2e.screens

import com.gesaracino.cithara.R

/*
 * E2E-014, PLAYLIST-004 (F-18): what a playlist's page and menu offer for a playlist the account cannot change (read-only
 * on the server, or another user's) and for one of its own. In a file of its own so that the robots of the other cases stay
 * as they are.
 *
 * Handles (the app's own ids): the page's note `playlist_read_only_label`; in the playlist's menu
 * (`bottom_sheet_playlist_row_dialog`) the rows `edit_playlist_row` (Edit songs), `edit_playlist_details_row` (Rename) and
 * `delete_row`, the row `copy_link_row` that sits between them and the note, and the note `playlist_read_only_note`.
 *
 * No message here carries a playlist's name, an owner or a credential.
 */
internal object E2E014WriteActions {
    /** The rows of the playlist's menu that change the playlist, with what they are called in a message. */
    private val writeRows = listOf("edit_playlist_row" to "Edit songs", "edit_playlist_details_row" to "Rename", "delete_row" to "Delete")

    /** The text of the note, as the app shows it. */
    val noteText: String get() = Ui.string(R.string.playlist_read_only)

    /** True when the playlist page shows its note under the title. */
    fun pageNoteShown(): Boolean = Ui.appears(Ui.id("playlist_read_only_label", noteText), Ui.GLANCE_TIMEOUT_MS)

    /** True when the playlist page shows no note, after a moment for the page to have decided. */
    fun pageNoteAbsent(): Boolean = !Ui.appears(Ui.id("playlist_read_only_label"), Ui.GLANCE_TIMEOUT_MS)

    /**
     * The sheet is taller than its first stop on a small screen: pulled up and scrolled to its end, so that every row of
     * the sheet that exists is on screen, the note (the last entry) included.
     */
    fun pullMenuUp() {
        val x = Ui.device.displayWidth / 2
        repeat(2) {
            Ui.device.swipe(x, (Ui.device.displayHeight * 0.8).toInt(), x, (Ui.device.displayHeight * 0.2).toInt(), 25)
            Ui.device.waitForIdle(500)
        }
    }

    /**
     * The write rows of the open playlist menu that are on screen after [pullMenuUp]. The "Copy link" row must be on screen as
     * well: it sits between the Edit rows and Delete, so a row that is missing while it is shown is hidden, not just off screen.
     */
    fun writeRowsOffered(): List<String> {
        pullMenuUp()
        Ui.await("the Copy link row of the playlist menu", Ui.id("copy_link_row"))
        return writeRows.filter { (id, _) -> Ui.isShown(Ui.id(id)) }.map { it.second }
    }

    /** True when the open playlist menu shows the note, after [pullMenuUp]; it is the last entry of the sheet. */
    fun menuNoteShown(): Boolean {
        pullMenuUp()
        return Ui.appears(Ui.id("playlist_read_only_note", noteText), Ui.GLANCE_TIMEOUT_MS)
    }

    /** True when the open playlist menu has no note. */
    fun menuNoteAbsent(): Boolean {
        pullMenuUp()
        return !Ui.isShown(Ui.id("playlist_read_only_note"))
    }

    /** All three write rows, in the order of [writeRowsOffered]. */
    val allWriteRows: List<String> get() = writeRows.map { it.second }
}
