package com.gesaracino.cithara.ui.offline

import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.widget.TextView
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.core.network.NetworkTransport
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.core.network.ServerProblem
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.android.controller.ActivityController
import android.os.Looper

/** The sheet over a fake app state: no network graph, no database, no MainActivity. */
@RunWith(AndroidJUnit4::class)
class OfflineDetailsSheetTest {
    private val saved = OfflineDetailsSheet.environment
    private lateinit var activity: FragmentActivity
    private lateinit var controller: ActivityController<FragmentActivity>
    private var signedOut = 0
    private var signInOpened = 0
    private var editOpened = 0
    private var editOrigin: String? = null
    private var delivered = 0
    private var unsent = 0
    private val waiting = MutableLiveData(0)
    private var listOpened = 0

    @Before
    fun host() {
        controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        activity = controller.setup().get()
    }

    @After
    fun restore() {
        OfflineDetailsSheet.environment = saved
    }

    private val statusLive = MutableLiveData<ConnectionStatus>()
    private val snapshotLive = MutableLiveData<NetworkSnapshot?>(null)
    private var statusNow: ConnectionStatus = ConnectionStatus.NoNetwork
    private var lastReached: Long? = null
    private var libraryUpdated: Long? = null
    private val probes = mutableListOf<ProbeProfile>()
    private var probeGate: CompletableDeferred<Unit>? = null
    private var afterProbe: () -> Unit = {}

    private fun set(status: ConnectionStatus) {
        statusNow = status
        statusLive.value = status
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun open(deviceConnected: Boolean): OfflineDetailsSheet =
        open(if (deviceConnected) ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT) else ConnectionStatus.NoNetwork)

    private fun open(status: ConnectionStatus): OfflineDetailsSheet {
        signedOut = 0
        probes.clear()
        delivered = 0
        editOrigin = null
        statusNow = status
        statusLive.value = status
        OfflineDetailsSheet.environment = OfflineDetailsSheet.Companion.Environment(
            offline = { statusNow is ConnectionStatus.NoNetwork || statusNow is ConnectionStatus.Unreachable },
            status = { statusNow },
            statusChanges = { statusLive },
            snapshotChanges = { snapshotLive },
            lastReachedAtMillis = { lastReached },
            libraryUpdatedAtMillis = { libraryUpdated },
            probe = { profile ->
                probes += profile
                probeGate?.await()
                afterProbe()
            },
            serverAddress = { "https://music.example.org" },
            countUnsent = { done -> done(unsent) },
            canReopenOffline = { done -> done(false) },
            waitingCount = { waiting },
            openPendingChanges = { listOpened++ },
            signOut = { signedOut++ },
            signIn = { signInOpened++ },
            editServer = { _, origin -> editOpened++; editOrigin = origin },
            deliverNow = { delivered++ },
        )
        val sheet = OfflineDetailsSheet.newInstance("Home")
        sheet.show(activity.supportFragmentManager, OfflineDetailsSheet.TAG)
        activity.supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
        return sheet
    }

    private fun switchButton(sheet: OfflineDetailsSheet): View =
        sheet.requireView().findViewById(R.id.offline_switch_server)

    private fun text(sheet: OfflineDetailsSheet, id: Int) = sheet.requireView().findViewById<TextView>(id).text.toString()
    private fun visibility(sheet: OfflineDetailsSheet, id: Int) = sheet.requireView().findViewById<View>(id).visibility

    @Test
    fun theWaitingChangesRowShowsTheCountOnlyAboveZeroAndOpensTheList() {
        waiting.value = 0
        val sheet = open(ConnectionStatus.NoNetwork)
        assertEquals(View.GONE, visibility(sheet, R.id.offline_waiting_changes))

        waiting.value = 3
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_waiting_changes))
        assertEquals("Changes waiting to sync (3)", text(sheet, R.id.offline_waiting_changes))

        waiting.value = 1
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Change waiting to sync (1)", text(sheet, R.id.offline_waiting_changes))

        sheet.requireView().findViewById<View>(R.id.offline_waiting_changes).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, listOpened)

        waiting.value = 0
    }

    @Test
    fun theWaitingChangesRowFollowsTheCountWhileOpen() {
        waiting.value = 2
        val sheet = open(ConnectionStatus.NoNetwork)
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_waiting_changes))

        waiting.value = 0
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, visibility(sheet, R.id.offline_waiting_changes))
    }

    @Test
    fun aCauseChangeWhileOpenRebindsTheSheet() {
        val sheet = open(ConnectionStatus.NoNetwork)
        assertEquals("No connection", text(sheet, R.id.offline_title))
        assertEquals("Not connected", text(sheet, R.id.offline_network))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_try_again))

        snapshotLive.value = NetworkSnapshot(1, NetworkTransport.WIFI, validated = true, captivePortal = false, metered = false)
        set(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        assertEquals("Home isn't answering", text(sheet, R.id.offline_title))
        assertEquals("Connected · Wi-Fi", text(sheet, R.id.offline_network))
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_try_again))
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_switch_server))

        set(ConnectionStatus.Unreachable(FailureCause.TLS))
        assertEquals("Can't connect securely to Home", text(sheet, R.id.offline_title))

        set(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
        assertEquals("Home is having a problem", text(sheet, R.id.offline_title))
        assertTrue(text(sheet, R.id.offline_body).contains("HTTP 503"))
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_try_again))
    }

    @Test
    fun signInNeededSaysSoAndOffersSignInAgain() {
        signInOpened = 0
        val sheet = open(ConnectionStatus.SignInNeeded)
        assertEquals("Sign in to Home again", text(sheet, R.id.offline_title))
        assertEquals(
            "The server didn't accept the saved username and password. Changes made on this phone wait until you sign in.",
            text(sheet, R.id.offline_body),
        )
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_sign_in))
        assertEquals("Sign in again", text(sheet, R.id.offline_sign_in))

        sheet.requireView().findViewById<View>(R.id.offline_sign_in).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, signInOpened)
        assertFalse("the sheet closes when the form opens", sheet.isAdded)
    }

    @Test
    fun aRedirectingAddressNamesTheOriginAndEditServerOpensTheForm() {
        editOpened = 0
        val sheet = open(ConnectionStatus.ServerProblem(ServerProblem.AddressRedirects("https://music.example.test")))
        assertEquals("Home's address redirects", text(sheet, R.id.offline_title))
        assertEquals(
            "The server's address redirects to https://music.example.test. Update the saved address so changes can be sent.",
            text(sheet, R.id.offline_body),
        )
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_edit_server))
        assertEquals("Edit server", text(sheet, R.id.offline_edit_server))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_sign_in))

        set(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(502)))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_edit_server))
        set(ConnectionStatus.ServerProblem(ServerProblem.AddressRedirects("https://music.example.test")))

        sheet.requireView().findViewById<View>(R.id.offline_edit_server).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, editOpened)
        assertEquals("the form gets the redirect origin", "https://music.example.test", editOrigin)
        assertFalse("the sheet closes when the form opens", sheet.isAdded)
    }

    @Test
    fun aRedirectingAddressHasNoTryAgain() {
        val sheet = open(ConnectionStatus.ServerProblem(ServerProblem.AddressRedirects("https://music.example.test")))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_try_again))
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_switch_server))
    }

    @Test
    fun tryAgainThatGetsAnAnswerRequestsTheDeliveryOfTheWaitingChanges() {
        val sheet = open(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a problem that stays still means the server answered", 1, delivered)
        assertEquals(1, probes.size)
    }

    @Test
    fun tryAgainThatEndsTheProblemRequestsTheDeliveryOnceAndClosesTheSheet() {
        val sheet = open(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
        afterProbe = { set(ConnectionStatus.Online) }
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        activity.supportFragmentManager.executePendingTransactions()
        assertFalse(sheet.isAdded)
        assertEquals(1, delivered)
        afterProbe = {}
    }

    @Test
    fun tryAgainThatGetsNoAnswerRequestsNoDelivery() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, delivered)
    }

    @Test
    fun theSignInButtonIsHiddenForEveryOtherStatusAndFollowsTheStatusWhileOpen() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_sign_in))
        set(ConnectionStatus.SignInNeeded)
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_sign_in))
        set(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_sign_in))
    }

    @Test
    fun theNetworkRowFollowsTheSnapshot() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        snapshotLive.value = NetworkSnapshot(1, NetworkTransport.WIFI, validated = false, captivePortal = false, metered = false)
        assertEquals("Connected · Wi-Fi · no internet", text(sheet, R.id.offline_network))
        snapshotLive.value = NetworkSnapshot(1, NetworkTransport.WIFI, validated = false, captivePortal = true, metered = false)
        assertEquals("Wi-Fi needs you to sign in", text(sheet, R.id.offline_network))
    }

    @Test
    fun onlineClosesTheSheet() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        assertTrue(sheet.isAdded)
        set(ConnectionStatus.Online)
        activity.supportFragmentManager.executePendingTransactions()
        assertFalse(sheet.isAdded)
    }

    @Test
    fun libraryUpdatedShowsWhenLastReachedIsUnknown() {
        libraryUpdated = 1_700_000_000_000L
        val sheet = open(ConnectionStatus.NoNetwork)
        assertEquals(View.GONE, visibility(sheet, R.id.offline_row_last_reached))
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_row_library_updated))
        assertTrue(text(sheet, R.id.offline_library_updated).isNotBlank())
    }

    @Test
    fun libraryUpdatedIsHiddenWhenLastReachedIsKnownOrNothingWasSynced() {
        libraryUpdated = 1_700_000_000_000L
        lastReached = System.currentTimeMillis()
        val reached = open(ConnectionStatus.NoNetwork)
        assertEquals(View.VISIBLE, visibility(reached, R.id.offline_row_last_reached))
        assertEquals(View.GONE, visibility(reached, R.id.offline_row_library_updated))
        reached.dismissAllowingStateLoss()
        activity.supportFragmentManager.executePendingTransactions()

        lastReached = null
        libraryUpdated = null
        val none = open(ConnectionStatus.NoNetwork)
        assertEquals(View.GONE, visibility(none, R.id.offline_row_library_updated))
    }

    @Test
    fun tryAgainSendsOneUserProbeAndShowsCheckingThenTheResult() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        probeGate = CompletableDeferred()
        val button = sheet.requireView().findViewById<TextView>(R.id.offline_try_again)

        button.performClick()
        button.performClick() // a second tap while checking sends nothing
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(ProbeProfile.USER), probes)
        assertEquals("Checking…", button.text.toString())
        assertFalse(button.isEnabled)

        probeGate!!.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Try again", button.text.toString())
        assertTrue(button.isEnabled)
        assertEquals("Still no answer. Try again later.", text(sheet, R.id.offline_retry_result))
        probeGate = null
    }

    @Test
    fun tryAgainOnAServerProblemSaysItPersists() {
        val sheet = open(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Still having a problem. Try again later.", text(sheet, R.id.offline_retry_result))
    }

    @Test
    fun theTryAgainResultIsDroppedWhenTheKindOfStatusChanges() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_retry_result))

        set(ConnectionStatus.NoNetwork)
        assertEquals(View.GONE, visibility(sheet, R.id.offline_retry_result))

        set(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_retry_result))

        set(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
        assertEquals(View.GONE, visibility(sheet, R.id.offline_retry_result))
    }

    @Test
    fun aSnapshotChangeWithTheSameStatusKeepsTheTryAgainResult() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_retry_result))

        snapshotLive.value = null
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_retry_result))
        assertEquals("Still no answer. Try again later.", text(sheet, R.id.offline_retry_result))
    }

    @Test
    fun tryAgainWhileSignInIsNeededSaysTheServerStillRefuses() {
        val sheet = open(ConnectionStatus.SignInNeeded)
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "The server still doesn't accept the saved username and password.",
            text(sheet, R.id.offline_retry_result),
        )
    }

    @Test
    fun aProbeThatMovesUnreachableToSignInNeededShowsNoResultLine() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        afterProbe = { set(ConnectionStatus.SignInNeeded) }
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, visibility(sheet, R.id.offline_retry_result))
        afterProbe = {}
    }

    @Test
    fun aProbeThatLeavesUnreachableShowsStillNoAnswer() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        afterProbe = { set(ConnectionStatus.Unreachable(FailureCause.CONNECT_REFUSED)) }
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, visibility(sheet, R.id.offline_retry_result))
        assertEquals("Still no answer. Try again later.", text(sheet, R.id.offline_retry_result))
        afterProbe = {}
    }

    @Test
    fun aProbeDuringWhichTheNetworkIsLostShowsNoResultLine() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        afterProbe = { set(ConnectionStatus.NoNetwork) }
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, visibility(sheet, R.id.offline_retry_result))
        afterProbe = {}
    }

    @Test
    fun tryAgainThatBringsTheAppOnlineLeavesNoResultAndClosesTheSheet() {
        val sheet = open(ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT))
        afterProbe = { set(ConnectionStatus.Online) }
        sheet.requireView().findViewById<View>(R.id.offline_try_again).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        activity.supportFragmentManager.executePendingTransactions()
        assertFalse(sheet.isAdded)
        afterProbe = {}
    }

    @Test
    fun withoutANetworkTheSwitchButtonIsGone() {
        val sheet = open(deviceConnected = false)
        assertEquals(View.GONE, switchButton(sheet).visibility)
    }

    @Test
    fun withANetworkAClickAsksBeforeSigningOut() {
        val sheet = open(deviceConnected = true)
        val button = switchButton(sheet)
        assertEquals(View.VISIBLE, button.visibility)

        // The sheet's own dialog is the latest one; drop it so only the confirmation counts.
        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        assertTrue(dialog is androidx.appcompat.app.AlertDialog)
        assertEquals("not before confirmation", 0, signedOut)

        (dialog as androidx.appcompat.app.AlertDialog).getButton(android.app.Dialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, signedOut)
    }

    private fun assertSwitchAsksBeforeSigningOut(status: ConnectionStatus) {
        val sheet = open(status)
        val button = switchButton(sheet)
        assertEquals(View.VISIBLE, button.visibility)
        assertEquals(0, unsent)

        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog()
        assertTrue(dialog is androidx.appcompat.app.AlertDialog)
        assertEquals("not before confirmation", 0, signedOut)

        (dialog as androidx.appcompat.app.AlertDialog).getButton(android.app.Dialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, signedOut)
    }

    @Test
    fun aServerProblemStillAsksBeforeSigningOut() {
        assertSwitchAsksBeforeSigningOut(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)))
    }

    @Test
    fun aSignInNeededStillAsksBeforeSigningOut() {
        assertSwitchAsksBeforeSigningOut(ConnectionStatus.SignInNeeded)
    }

    @Test
    fun cancellingKeepsTheSession() {
        val sheet = open(deviceConnected = true)
        switchButton(sheet).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        dialog.getButton(android.app.Dialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, signedOut)
    }
}
