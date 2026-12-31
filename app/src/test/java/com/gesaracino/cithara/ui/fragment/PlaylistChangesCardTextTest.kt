package com.gesaracino.cithara.ui.fragment

import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.playlist.PlaylistConflictRef
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistPendingState
import com.gesaracino.cithara.library.playlist.PlaylistVisibilityQuestion
import com.gesaracino.cithara.library.playlist.PlaylistVisibilityReason
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy
import com.gesaracino.cithara.ui.fragment.PlaylistChangesCard.Button
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The playlist page's attention card: the sign-in text wins over every conflict text. */
class PlaylistChangesCardTextTest {
    private fun conflict(state: String, kind: String = PlaylistMetadataOutbox.KIND) =
        PlaylistConflictRef("op", "rev", state, kind, "a", 1L)

    private fun state(
        conflict: PlaylistConflictRef?,
        create: Boolean = false,
        delete: Boolean = false,
    ) = PlaylistPendingState("p", true, false, create, delete, true, null, null, conflict, null, null)

    @Test
    fun aRowWaitingForSignInSaysSoAndOffersSignInAgain() {
        val text = PlaylistChangesCard.textFor(state(conflict("auth")), review = false)
        assertEquals(R.string.playlist_sign_in_title, text.title)
        assertEquals(R.string.playlist_sign_in_message, text.message)
        assertEquals(Button.SIGN_IN_AGAIN, text.primary)
        assertEquals(Button.NONE, text.secondary)
    }

    @Test
    fun theSignInTextAlsoReplacesTheBlockedCreateAndDeleteTexts() {
        for ((create, delete) in listOf(true to false, false to true, true to true)) {
            val text = PlaylistChangesCard.textFor(state(conflict("auth", PlaylistMetadataOutbox.CREATE), create, delete), review = false)
            assertEquals("create=$create delete=$delete", R.string.playlist_sign_in_title, text.title)
            assertEquals("create=$create delete=$delete", Button.SIGN_IN_AGAIN, text.primary)
        }
    }

    @Test
    fun aConflictKeepsItsTextAndTheTwoResolutionButtons() {
        val text = PlaylistChangesCard.textFor(state(conflict("conflict")), review = false)
        assertEquals(R.string.playlist_metadata_attention, text.title)
        assertEquals(R.string.playlist_conflict_message, text.message)
        assertEquals(Button.USE_SERVER_VERSION, text.primary)
        assertEquals(Button.APPLY_MY_EDIT, text.secondary)
    }

    @Test
    fun anEmptyReplaceOffersOnlyTheServerVersionAndAVisibilityQuestionOffersTheChoice() {
        val question = PlaylistVisibilityQuestion(false, PlaylistWritePolicy.SETS, PlaylistVisibilityReason.EVERY_CHANGE,
            mayMakePrivate = true, changes = 1, token = listOf("op:rev"))
        val visibility = PlaylistChangesCard.textFor(state(conflict("conflict_visibility").copy(question = question)), review = false)
        assertEquals(R.string.playlist_visibility_state_private, visibility.message)
        assertEquals(Button.APPLY_AND_MAKE_PRIVATE, visibility.primary)
        assertEquals(Button.APPLY_AND_MAKE_PUBLIC, visibility.secondary)
        assertEquals(Button.USE_SERVER_VERSION, visibility.tertiary)
        val empty = PlaylistChangesCard.textFor(state(conflict("conflict_empty")), review = false)
        assertEquals(R.string.playlist_conflict_empty, empty.message)
        assertEquals(Button.USE_SERVER_VERSION, empty.primary)
        assertEquals(Button.NONE, empty.secondary)
        assertEquals(Button.NONE, empty.tertiary)
    }

    @Test
    fun aCreationConflictOffersTheCandidateReview() {
        val text = PlaylistChangesCard.textFor(state(conflict("conflict", PlaylistMetadataOutbox.CREATE), create = true), review = false)
        assertEquals(R.string.playlist_create_blocked, text.title)
        assertNull(text.message)
        assertEquals(Button.REVIEW_CANDIDATES, text.primary)
    }

    @Test
    fun aBlockedDeletionNeedsNoButton() {
        val text = PlaylistChangesCard.textFor(state(conflict("uncertain"), delete = true), review = false)
        assertEquals(R.string.playlist_delete_attention, text.title)
        assertNull(text.message)
        assertEquals(Button.NONE, text.primary)
    }

    private fun missing(conflict: PlaylistConflictRef?, create: Boolean = false, delete: Boolean = false) =
        PlaylistPendingState("p", true, false, create, delete, true, null, null, conflict, null, null, missingOnServer = true)

    @Test
    fun aPlaylistTheServerDeletedSaysSoAndOffersOnlyDiscardChanges() {
        for (state in listOf("conflict", "refused", "uncertain", "conflict_visibility")) {
            val text = PlaylistChangesCard.textFor(missing(conflict(state)), review = false)
            assertEquals(state, R.string.playlist_deleted_on_server_title, text.title)
            assertEquals(state, R.string.playlist_deleted_on_server_message, text.message)
            assertEquals(state, Button.DISCARD_CHANGES, text.primary)
            assertEquals(state, Button.NONE, text.secondary)
        }
    }

    @Test
    fun theSignInTextStillWinsOverTheDeletedOnServerText() {
        val text = PlaylistChangesCard.textFor(missing(conflict("auth")), review = false)
        assertEquals(R.string.playlist_sign_in_title, text.title)
        assertEquals(Button.SIGN_IN_AGAIN, text.primary)
    }

    @Test
    fun aCardWithoutTheMissingMarkKeepsTheTwoResolutionButtons() {
        val text = PlaylistChangesCard.textFor(state(conflict("refused")), review = false)
        assertEquals(Button.USE_SERVER_VERSION, text.primary)
        assertEquals(Button.APPLY_MY_EDIT, text.secondary)
    }

    @Test
    fun aRowThatIsNotFirstInTheQueueLeavesTheCardOnItsGenericText() {
        val text = PlaylistChangesCard.textFor(state(null), review = false)
        assertEquals(R.string.playlist_metadata_attention, text.title)
        assertEquals(R.string.playlist_conflict_message, text.message)
        assertEquals(Button.NONE, text.primary)
    }
}
