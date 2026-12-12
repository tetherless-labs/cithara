package com.gesaracino.cithara.ui.offline

import android.app.Dialog
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowDialog

@RunWith(AndroidJUnit4::class)
class SignOutConfirmationTest {
    private lateinit var activity: FragmentActivity
    private var confirmed = 0

    private val problem = ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503))
    private val unreachable = ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT)

    @Before
    fun host() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        activity = controller.setup().get()
        confirmed = 0
    }

    private fun show(status: ConnectionStatus, unsent: Int, reopenable: Boolean = false): Dialog? =
        SignOutConfirmation.show(activity, "Home", status, unsent, reopenable) { confirmed++ }

    @Test
    fun offlineWithASavedServerSaysItCanBeOpenedAgainOffline() {
        for (status in listOf(ConnectionStatus.NoNetwork, unreachable)) {
            val dialog = show(status, unsent = 0, reopenable = true)!!
            assertEquals(activity.getString(R.string.sign_out_confirm_offline_reopenable), messageOf(dialog))
            assertTrue(messageOf(dialog).contains("server list"))
            assertTrue(messageOf(dialog).contains("play queue saved for this server is cleared"))
            dialog.dismiss()
        }
        // Without a stored password or a saved library the old text stays.
        val plain = show(ConnectionStatus.NoNetwork, unsent = 0, reopenable = false)!!
        assertEquals(activity.getString(R.string.sign_out_confirm_offline), messageOf(plain))
        // The other statuses keep their text whatever the saved state.
        assertEquals(
            activity.getString(R.string.sign_out_confirm_server_problem),
            SignOutConfirmation.message(activity, problem, 0, true),
        )
        assertEquals(
            activity.getString(R.string.sign_out_confirm_sign_in_needed),
            SignOutConfirmation.message(activity, ConnectionStatus.SignInNeeded, 0, true),
        )
    }

    private fun messageOf(dialog: Dialog): String =
        dialog.findViewById<TextView>(android.R.id.message).text.toString()

    @Test
    fun onlineWithNothingUnsentSignsOutAtOnceWithoutADialog() {
        assertNull(show(ConnectionStatus.Online, unsent = 0))
        assertEquals(1, confirmed)
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun noNetworkAndUnreachableShowTheOfflineTextAndWaitForConfirmation() {
        for (status in listOf(ConnectionStatus.NoNetwork, unreachable)) {
            val dialog = show(status, unsent = 0)
            assertNotNull(dialog)
            assertEquals(0, confirmed)
            assertEquals(activity.getString(R.string.sign_out_confirm_offline), messageOf(dialog!!))
            dialog.dismiss()
        }
    }

    @Test
    fun theDialogTitleNamesTheServer() {
        val dialog = show(ConnectionStatus.NoNetwork, unsent = 0)!!
        assertEquals(
            activity.getString(R.string.sign_out_confirm_title, "Home"),
            dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle).text.toString(),
        )
    }

    @Test
    fun aServerProblemHasItsOwnText() {
        val dialog = show(problem, unsent = 0)
        assertNotNull(dialog)
        assertEquals(0, confirmed)
        assertEquals(activity.getString(R.string.sign_out_confirm_server_problem), messageOf(dialog!!))
    }

    @Test
    fun signInNeededHasItsOwnText() {
        val dialog = show(ConnectionStatus.SignInNeeded, unsent = 0)
        assertNotNull(dialog)
        assertEquals(0, confirmed)
        assertEquals(activity.getString(R.string.sign_out_confirm_sign_in_needed), messageOf(dialog!!))
    }

    @Test
    fun onlineWithUnsentChangesNamesOnlyTheirNumber() {
        val one = show(ConnectionStatus.Online, unsent = 1)!!
        assertTrue(messageOf(one).startsWith("1 change "))
        one.dismiss()
        val many = show(ConnectionStatus.Online, unsent = 3)!!
        assertTrue(messageOf(many).startsWith("3 changes "))
        assertFalse(messageOf(many).contains("offline"))
        assertFalse(messageOf(many).contains(activity.getString(R.string.sign_out_confirm_offline)))
        assertEquals(0, confirmed)
    }

    @Test
    fun everyStatusSentenceComesFirstThenTheUnsentSentence() {
        val sentences = mapOf(
            ConnectionStatus.NoNetwork to R.string.sign_out_confirm_offline,
            unreachable to R.string.sign_out_confirm_offline,
            problem to R.string.sign_out_confirm_server_problem,
            ConnectionStatus.SignInNeeded to R.string.sign_out_confirm_sign_in_needed,
        )
        for ((status, id) in sentences) {
            val first = activity.getString(id)
            assertEquals(first, SignOutConfirmation.message(activity, status, 0))
            val both = SignOutConfirmation.message(activity, status, 2)
            assertTrue(both.startsWith("$first "))
            assertTrue(both.contains("2 changes"))
        }
        assertEquals("", SignOutConfirmation.message(activity, ConnectionStatus.Online, 0))
    }

    @Test
    fun confirmingRunsTheSignOutAndCancelDoesNot() {
        val cancelled = show(problem, unsent = 0)!! as androidx.appcompat.app.AlertDialog
        cancelled.getButton(Dialog.BUTTON_NEGATIVE).performClick()
        assertEquals(0, confirmed)

        val dialog = show(problem, unsent = 0)!! as androidx.appcompat.app.AlertDialog
        dialog.getButton(Dialog.BUTTON_POSITIVE).performClick()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, confirmed)
    }

    @Test
    fun aFinishedActivityGetsNoDialog() {
        activity.finish()
        assertNull(show(ConnectionStatus.NoNetwork, unsent = 0))
        assertEquals(0, confirmed)
    }
}
