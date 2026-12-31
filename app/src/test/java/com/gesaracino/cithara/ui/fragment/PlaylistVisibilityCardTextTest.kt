package com.gesaracino.cithara.ui.fragment

import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import org.junit.runner.RunWith

/** BS-000-740: what the card says and offers while the edits of a playlist wait for the user's choice. */
@RunWith(AndroidJUnit4::class)
class PlaylistVisibilityCardTextTest {
    private val resources: Resources = ApplicationProvider.getApplicationContext<android.app.Application>().resources

    private fun card(
        shown: Boolean?,
        reason: PlaylistVisibilityReason,
        mayMakePrivate: Boolean = true,
        changes: Int = 1,
        state: String = "conflict_visibility",
        missing: Boolean = false,
        delete: Boolean = false,
    ): PlaylistChangesCard.Text {
        val question = PlaylistVisibilityQuestion(shown, PlaylistWritePolicy.SETS, reason, mayMakePrivate, changes, listOf("op:rev"))
        val conflict = PlaylistConflictRef("op", "rev", state, PlaylistMetadataOutbox.KIND, "a", 1L, question = question)
        return PlaylistChangesCard.textFor(
            PlaylistPendingState("p", true, false, false, delete, true, null, null, conflict, null, null, missing), review = false,
        )
    }

    private fun message(text: PlaylistChangesCard.Text) = PlaylistChangesCard.message(resources, text).toString()

    private fun expected(state: Int, reason: Int, changes: Int) = listOf(
        resources.getString(state), resources.getString(reason), resources.getString(R.string.playlist_visibility_consequences),
        resources.getQuantityString(R.plurals.playlist_visibility_covers, changes, changes),
    ).joinToString("\n\n")

    @Test
    fun everyReasonShownValueAndCountHasItsOwnText() {
        val shownTexts = listOf(
            true to R.string.playlist_visibility_state_public,
            false to R.string.playlist_visibility_state_private,
            null to R.string.playlist_visibility_state_unknown,
        )
        val reasons = mapOf(
            PlaylistVisibilityReason.EVERY_CHANGE to R.string.playlist_visibility_reason_every_change,
            PlaylistVisibilityReason.NOT_GUARANTEED to R.string.playlist_visibility_reason_not_guaranteed,
            PlaylistVisibilityReason.WHOLE_LIST to R.string.playlist_visibility_reason_whole_list,
            PlaylistVisibilityReason.WOULD_PUBLISH to R.string.playlist_visibility_reason_would_publish,
            PlaylistVisibilityReason.WOULD_MAKE_PRIVATE to R.string.playlist_visibility_reason_would_make_private,
        )
        for ((shown, state) in shownTexts) {
            for ((reason, reasonText) in reasons) {
                for (changes in listOf(1, 3)) {
                    val text = card(shown, reason, changes = changes)
                    assertEquals("$shown $reason $changes", R.string.playlist_metadata_attention, text.title)
                    assertEquals("$shown $reason $changes", expected(state, reasonText, changes), message(text))
                }
            }
        }
    }

    /** Of a server whose behaviour is not known nothing is claimed; what Ampache does is said of Ampache only. */
    @Test
    fun theReasonForAServerThatIsNotEstablishedClaimsNothingAboutIt() {
        assertEquals(
            "Cithara cannot guarantee that this change will preserve the playlist's current visibility. Choose how to proceed.",
            resources.getString(R.string.playlist_visibility_reason_not_guaranteed),
        )
        assertEquals(
            "This server makes a playlist public or private with every change. " +
                "Choose which one it will be once your changes are applied.",
            resources.getString(R.string.playlist_visibility_reason_every_change),
        )
        assertEquals(
            expected(R.string.playlist_visibility_state_public, R.string.playlist_visibility_reason_not_guaranteed, 1),
            message(card(true, PlaylistVisibilityReason.NOT_GUARANTEED)),
        )
    }

    @Test
    fun theThreeChoicesInTheirOrder() {
        val text = card(false, PlaylistVisibilityReason.EVERY_CHANGE)
        assertEquals(
            listOf(Button.APPLY_AND_MAKE_PRIVATE, Button.APPLY_AND_MAKE_PUBLIC, Button.USE_SERVER_VERSION),
            listOf(text.primary, text.secondary, text.tertiary),
        )
    }

    @Test
    fun withoutMakePrivateThereAreTwo() {
        val text = card(false, PlaylistVisibilityReason.WHOLE_LIST, mayMakePrivate = false)
        assertEquals(
            listOf(Button.APPLY_AND_MAKE_PUBLIC, Button.USE_SERVER_VERSION, Button.NONE),
            listOf(text.primary, text.secondary, text.tertiary),
        )
    }

    @Test
    fun aQuestionChangesNoOtherCard() {
        val signIn = card(true, PlaylistVisibilityReason.EVERY_CHANGE, state = "auth")
        assertEquals(Button.SIGN_IN_AGAIN, signIn.primary)
        assertNull(signIn.question)
        val gone = card(true, PlaylistVisibilityReason.EVERY_CHANGE, missing = true)
        assertEquals(Button.DISCARD_CHANGES, gone.primary)
        assertEquals(resources.getString(R.string.playlist_deleted_on_server_message), message(gone))
        assertNull(card(true, PlaylistVisibilityReason.EVERY_CHANGE, delete = true).question)
        val conflict = card(true, PlaylistVisibilityReason.EVERY_CHANGE, state = "conflict")
        assertEquals(resources.getString(R.string.playlist_conflict_message), message(conflict))
        assertEquals(Button.APPLY_MY_EDIT, conflict.secondary)
        val empty = card(true, PlaylistVisibilityReason.EVERY_CHANGE, state = "conflict_empty")
        assertEquals(resources.getString(R.string.playlist_conflict_empty), message(empty))
        assertEquals(listOf(Button.USE_SERVER_VERSION, Button.NONE, Button.NONE), listOf(empty.primary, empty.secondary, empty.tertiary))
    }
}
