package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.ui.offline.OfflineStatusText
import org.junit.Assert.assertEquals
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner

/** Each car-visible session notice: its error code and its text, defined once. */
@RunWith(RobolectricTestRunner::class)
class SessionNoticesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notices = SessionNotices(context)

    private fun check(error: SessionError, code: Int, text: String) {
        assertEquals(code, error.code)
        assertEquals(text, error.message)
    }

    @Test
    fun noConnection() =
        check(notices.noConnection(), SessionError.ERROR_IO, context.getString(R.string.offline_sheet_network_title))

    @Test
    fun serverNotAnswering_withAndWithoutAName() {
        check(
            notices.serverNotAnswering("Home"), SessionError.ERROR_IO,
            context.getString(R.string.offline_sheet_server_title, "Home")
        )
        val none = context.getString(R.string.offline_sheet_server_title_no_server)
        check(notices.serverNotAnswering(null), SessionError.ERROR_IO, none)
        check(notices.serverNotAnswering(" "), SessionError.ERROR_IO, none)
    }

    @Test
    fun serverTitle_isTheTextOfTheNotice() {
        assertEquals(notices.noConnection().message, notices.serverTitle(true, "Home"))
        assertEquals(notices.serverNotAnswering("Home").message, notices.serverTitle(false, "Home"))
        assertEquals(notices.serverNotAnswering(null).message, notices.serverTitle(false, null))
    }

    @Test
    fun mixOffline_saysTheTitleOfTheBrowseMessageRow() {
        check(notices.mixOffline(true, "Home"), SessionError.ERROR_IO, context.getString(R.string.offline_sheet_network_title))
        check(
            notices.mixOffline(false, "Home"), SessionError.ERROR_IO,
            context.getString(R.string.offline_sheet_server_title, "Home")
        )
        check(
            notices.mixOffline(false, null), SessionError.ERROR_IO,
            context.getString(R.string.offline_sheet_server_title_no_server)
        )
    }

    @Test
    fun mixBusy() = check(
        notices.mixBusy(), SessionError.ERROR_INVALID_STATE, context.getString(R.string.bottom_sheet_generating_instant_mix)
    )

    @Test
    fun mixFailed() =
        check(notices.mixFailed(), SessionError.ERROR_UNKNOWN, context.getString(R.string.home_mix_failed))

    @Test
    fun heartNotSaved() =
        check(notices.heartNotSaved(), SessionError.ERROR_UNKNOWN, context.getString(R.string.favorite_save_failure))

    @Test
    fun playbackStoppedTextIsTheOfflineSongSentence() {
        assertEquals(context.getString(R.string.playback_stopped_offline_this_song), notices.playbackStoppedText())
    }

    @Test
    fun playbackFailedCarriesTheGivenSentenceWithTheIoCode() {
        val sentence = com.gesaracino.cithara.ui.feedback.PlaybackFailureText.text(
            context, com.gesaracino.cithara.util.PlaybackFailureReason.NO_CONNECTION, null
        )
        assertEquals(context.getString(R.string.player_error_offline), sentence)
        check(notices.playbackFailed(sentence), SessionError.ERROR_IO, sentence)
    }

    @Test
    fun trialEnded() = check(
        notices.trialEnded(), SessionError.ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED, context.getString(R.string.session_trial_ended)
    )

    @Test
    fun nothingFound() = check(
        notices.nothingFound("abba"), SessionError.ERROR_NOT_SUPPORTED, context.getString(R.string.search_suggestion_no_results, "abba")
    )

    @Test
    fun signIn_carriesTheExtras() {
        val extras = Bundle().apply { putString("k", "v") }
        val error = notices.signIn(extras)
        check(error, SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, context.getString(R.string.aa_sign_in_message))
        assertEquals("v", error.extras.getString("k"))
    }

    @Test
    fun sendNotice_sendsToTheSessionAndSwallowsAFailure() {
        val session = mock<MediaSession>()
        val error = notices.mixBusy()
        sendNotice(session, error, "test")
        verify(session).sendError(error)
        whenever(session.sendError(error)).thenThrow(IllegalStateException("released"))
        sendNotice(session, error, "test")
    }

    // ---- the route of a notice to one controller ----

    private fun controller(version: Int) = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "pkg.$version", 1, 1, version, 0, false, Bundle.EMPTY, false
    )

    @Test
    fun sendNoticeToOne_media3Controller_isSentToThatControllerOnly() {
        val session = mock<MediaSession>()
        val media3 = controller(1)
        val error = notices.heartNotSaved()
        sendNotice(session, media3, error, "test")
        verify(session, times(1)).sendError(media3, error)
        verify(session, never()).sendError(any<SessionError>())
        verify(session, times(1)).sendError(any<MediaSession.ControllerInfo>(), any<SessionError>())
    }

    @Test
    fun sendNoticeToOne_platformController_goesToTheNotificationController() {
        val session = mock<MediaSession>()
        val platform = controller(MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION)
        val notification = controller(1)
        whenever(session.mediaNotificationControllerInfo).thenReturn(notification)
        val error = notices.heartNotSaved()
        sendNotice(session, platform, error, "test")
        verify(session, times(1)).sendError(notification, error)
        verify(session, never()).sendError(platform, error)
        verify(session, never()).sendError(any<SessionError>())
        verify(session, times(1)).sendError(any<MediaSession.ControllerInfo>(), any<SessionError>())
    }

    @Test
    fun sendNoticeToOne_platformControllerWithoutANotificationController_isBroadcastOnce() {
        val session = mock<MediaSession>()
        val platform = controller(MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION)
        whenever(session.mediaNotificationControllerInfo).thenReturn(null)
        val error = notices.heartNotSaved()
        sendNotice(session, platform, error, "test")
        verify(session, times(1)).sendError(error)
        verify(session, never()).sendError(any<MediaSession.ControllerInfo>(), any<SessionError>())
    }

    @Test
    fun sendNoticeToOne_swallowsAFailureOnEveryRoute() {
        val error = notices.heartNotSaved()
        val media3 = controller(1)
        val platform = controller(MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION)
        val notification = controller(1)

        val direct = mock<MediaSession>()
        whenever(direct.sendError(media3, error)).thenThrow(IllegalStateException("released"))
        sendNotice(direct, media3, error, "test")

        val viaNotification = mock<MediaSession>()
        whenever(viaNotification.mediaNotificationControllerInfo).thenReturn(notification)
        whenever(viaNotification.sendError(notification, error)).thenThrow(IllegalStateException("released"))
        sendNotice(viaNotification, platform, error, "test")

        val broadcast = mock<MediaSession>()
        whenever(broadcast.mediaNotificationControllerInfo).thenReturn(null)
        whenever(broadcast.sendError(error)).thenThrow(IllegalStateException("released"))
        sendNotice(broadcast, platform, error, "test")
    }

    // ---- the server title follows the phone's status title ----

    private fun phoneTitle(status: ConnectionStatus, name: String?): String {
        val sheet = OfflineStatusText.of(status, null, name)
        return if (sheet.titleTakesName) context.getString(sheet.title, name) else context.getString(sheet.title)
    }

    @Test
    fun serverTitle_followsTheTitleOfThePhonesSheet() {
        val sameAsPhone = listOf(
            ConnectionStatus.Unreachable(FailureCause.HOST_NOT_FOUND),
            ConnectionStatus.Unreachable(FailureCause.TLS),
            ConnectionStatus.Unreachable(FailureCause.CONNECT_REFUSED),
            ConnectionStatus.ServerProblem(ServerProblem.GatewayError(502)),
            ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic),
        )
        for (status in sameAsPhone) for (name in listOf("Home", null)) {
            val expected = phoneTitle(status, name)
            assertEquals("$status / $name", expected, notices.serverTitle(false, name, status))
            assertEquals("$status / $name", expected, notices.serverNotAnswering(name, status).message)
            assertEquals("$status / $name", expected, notices.mixOffline(false, name, status).message)
        }
        // the host and TLS titles are not the "isn't answering" ones
        assertEquals(false, phoneTitle(sameAsPhone[0], "Home") == notices.serverTitle(false, "Home"))
        assertEquals(false, phoneTitle(sameAsPhone[1], null) == notices.serverTitle(false, null))
    }

    @Test
    fun serverTitle_otherStatusesKeepIsntAnswering() {
        val others = listOf(
            ConnectionStatus.ServerProblem(ServerProblem.AddressRedirects("https://x.example")),
            ConnectionStatus.SignInNeeded,
            ConnectionStatus.Online,
            null,
        )
        for (status in others) {
            assertEquals(
                context.getString(R.string.offline_sheet_server_title, "Home"), notices.serverTitle(false, "Home", status)
            )
            assertEquals(
                context.getString(R.string.offline_sheet_server_title_no_server), notices.serverTitle(false, null, status)
            )
        }
    }

    @Test
    fun serverTitle_noNetworkIsStillNoConnection() {
        assertEquals(
            context.getString(R.string.offline_sheet_network_title),
            notices.serverTitle(true, "Home", ConnectionStatus.Unreachable(FailureCause.TLS))
        )
    }
}
