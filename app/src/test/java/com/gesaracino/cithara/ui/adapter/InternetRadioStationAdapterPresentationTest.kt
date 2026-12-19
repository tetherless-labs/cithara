package com.gesaracino.cithara.ui.adapter

import android.app.Activity
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.ui.feedback.ActionMessageCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.GraphicsMode

/** The row of a station with a queued change, for each of the presentations. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class InternetRadioStationAdapterPresentationTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).create().get().also { it.setTheme(R.style.AppTheme) }
    private val kept = mutableListOf<String?>()
    private val discarded = mutableListOf<String?>()

    private fun bind(state: String?, reason: String?, action: String?, sent: Boolean = false): View {
        val adapter = InternetRadioStationAdapter(null, { discarded += it.pendingKey }, { kept += it.pendingKey })
        val station = InternetRadioStation(id = "pending_radio_1", name = "Jazz", streamUrl = "https://stream.test",
            pendingState = state, pendingRevision = "rev", pendingKey = "pending_radio_1", pendingReason = reason, pendingAction = action, pendingSent = sent)
        adapter.setItems(listOf(station))
        val holder = adapter.onCreateViewHolder(FrameLayout(ContextThemeWrapper(activity, R.style.AppTheme)), 0)
        adapter.onBindViewHolder(holder, 0)
        return holder.itemView
    }

    private fun subtitle(row: View) = row.findViewById<TextView>(R.id.internet_radio_station_subtitle_text_view).text.toString()
    private fun card(row: View) = row.findViewById<ActionMessageCard>(R.id.internet_radio_station_conflict_card)
    private fun text(id: Int) = activity.getString(id)
    private fun title(row: View) = card(row).findViewById<TextView>(R.id.action_message_title).text.toString()
    private fun message(row: View) = card(row).findViewById<TextView>(R.id.action_message_description).text.toString()
    private fun primary(row: View) = card(row).findViewById<TextView>(R.id.action_message_primary)
    private fun secondary(row: View) = card(row).findViewById<TextView>(R.id.action_message_secondary)

    private fun assertCard(row: View, title: Int, message: Int, keep: Boolean, discard: Int = R.string.radio_discard_change) {
        assertEquals(View.VISIBLE, card(row).visibility)
        assertEquals(text(title), title(row))
        assertEquals(text(message), message(row))
        assertEquals(text(discard), primary(row).text.toString())
        assertEquals(if (keep) View.VISIBLE else View.GONE, secondary(row).visibility)
        if (keep) assertEquals(text(R.string.radio_keep_on_device), secondary(row).text.toString())
    }

    @Test fun featureNotSupported() {
        val row = bind("refused", RadioDeliveryReason.NOT_SUPPORTED, "create")
        assertTrue(subtitle(row).endsWith(text(R.string.radio_pending_not_supported)))
        assertCard(row, R.string.radio_not_supported_title, R.string.radio_not_supported_message, true)
        assertTrue(message(row).contains("Nothing was sent"))
        assertFalse(message(row).contains("didn’t accept"))
    }

    @Test fun insufficientPermission() {
        val before = bind("refused", RadioDeliveryReason.PERMISSION_BEFORE_SEND, "create")
        assertCard(before, R.string.radio_not_allowed_title, R.string.radio_not_allowed_before_message, true)
        assertTrue(subtitle(before).endsWith(text(R.string.radio_pending_not_allowed)))
        val after = bind("refused", RadioDeliveryReason.PERMISSION_AFTER_SEND, "create")
        assertCard(after, R.string.radio_not_allowed_title, R.string.radio_not_allowed_after_message, true)
    }

    @Test fun authenticationRequiredOffersKeepOnlyForANewStation() {
        val created = bind("auth", null, "create")
        assertTrue(subtitle(created).endsWith(text(R.string.sign_in_needed_waiting)))
        assertCard(created, R.string.radio_sign_in_title, R.string.radio_sign_in_message, true)
        val edited = bind("auth", null, "update")
        assertTrue(subtitle(edited).endsWith(text(R.string.sign_in_needed_waiting)))
        assertCard(edited, R.string.radio_sign_in_title, R.string.radio_sign_in_change_message, false)
        val deleted = bind("delete:auth", null, "delete")
        assertTrue(subtitle(deleted).endsWith(text(R.string.sign_in_needed_waiting)))
        assertFalse(subtitle(deleted).endsWith(text(R.string.radio_pending_delete)))
        assertCard(deleted, R.string.radio_sign_in_title, R.string.radio_sign_in_change_message, false)
    }

    @Test fun keepIsShownOnlyForARefusedNewStationThatNoAttemptCanHaveCreated() {
        // Dispatched and refused without a reason (an older version of the app): the server may have created it.
        val old = bind("refused", null, "create", sent = true)
        assertCard(old, R.string.radio_refused_title, R.string.radio_not_saved_message, false)
        assertEquals(View.GONE, secondary(old).visibility)
        // Dispatched and refused for a reason that guarantees it did not: offered.
        assertCard(bind("refused", RadioDeliveryReason.REFUSED_AFTER_SEND, "create", sent = true), R.string.radio_refused_title, R.string.radio_refused_message, true)
        assertCard(bind("refused", RadioDeliveryReason.PERMISSION_AFTER_SEND, "create", sent = true), R.string.radio_not_allowed_title, R.string.radio_not_allowed_after_message, true)
        // Never dispatched: offered, with or without a reason.
        assertCard(bind("refused", null, "create", sent = false), R.string.radio_refused_title, R.string.radio_not_saved_message_new, true)
    }

    @Test fun serverTemporarilyUnavailable() {
        val row = bind("retry", RadioDeliveryReason.SERVER_PROBLEM, "create")
        assertTrue(subtitle(row).endsWith(text(R.string.radio_pending_server_problem)))
        assertCard(row, R.string.radio_server_problem_title, R.string.radio_server_problem_message, true)
    }

    @Test fun pendingSynchronizationIsUnchangedAndHasNoCard() {
        for ((state, reason) in listOf("pending" to null, "sending" to null, "retry" to null, "retry" to RadioDeliveryReason.UNREACHABLE)) {
            val row = bind(state, reason, "create")
            assertTrue(subtitle(row).endsWith(text(R.string.radio_pending_waiting)))
            assertEquals(View.GONE, card(row).visibility)
        }
    }

    @Test fun refusedAfterSendingSaysTheServerDidNotAcceptIt() {
        val created = bind("refused", RadioDeliveryReason.REFUSED_AFTER_SEND, "create")
        assertTrue(subtitle(created).endsWith(text(R.string.radio_pending_failed)))
        assertCard(created, R.string.radio_refused_title, R.string.radio_refused_message, true)
        val edited = bind("refused", RadioDeliveryReason.NOT_SUPPORTED, "update")
        assertCard(edited, R.string.radio_not_supported_title, R.string.radio_not_supported_message, false)
    }

    @Test fun refusedWithoutAReasonOrWithALocalErrorDoesNotBlameTheServer() {
        for (reason in listOf(null, RadioDeliveryReason.NOT_SENT_INVALID)) {
            val created = bind("refused", reason, "create")
            assertCard(created, R.string.radio_refused_title, R.string.radio_not_saved_message_new, true)
            assertFalse(message(created).contains("didn’t accept"))
            val edited = bind("refused", reason, "update")
            assertCard(edited, R.string.radio_refused_title, R.string.radio_not_saved_message, false)
            assertFalse(message(edited).contains("didn’t accept"))
        }
    }

    @Test fun conflictIsUnchanged() {
        val row = bind("conflict", null, "update")
        assertEquals("https://stream.test", subtitle(row))
        assertCard(row, R.string.radio_pending_conflict, R.string.radio_conflict_message, false, R.string.radio_conflict_discard)
    }

    @Test fun theActionsCallBackWithTheStation() {
        val row = bind("refused", RadioDeliveryReason.NOT_SUPPORTED, "create")
        secondary(row).performClick()
        primary(row).performClick()
        assertEquals(listOf<String?>("pending_radio_1"), kept)
        assertEquals(listOf<String?>("pending_radio_1"), discarded)
    }

    @Test fun aReboundRowDropsTheKeepActionOfTheBefore() {
        val adapter = InternetRadioStationAdapter(null, { }, { })
        val holder = adapter.onCreateViewHolder(FrameLayout(ContextThemeWrapper(activity, R.style.AppTheme)), 0)
        adapter.setItems(listOf(
            InternetRadioStation(id = "a", name = "A", pendingState = "refused", pendingKey = "a", pendingAction = "create", pendingReason = RadioDeliveryReason.NOT_SUPPORTED),
            InternetRadioStation(id = "b", name = "B", pendingState = "conflict", pendingKey = "b", pendingAction = "update")))
        adapter.onBindViewHolder(holder, 0)
        adapter.onBindViewHolder(holder, 1)
        assertEquals(View.GONE, secondary(holder.itemView).visibility)
    }
}
