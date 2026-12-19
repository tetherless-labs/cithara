package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.ui.offline.OfflineStatusText

/**
 * The notices the car (and any controller) shows from a session error, each defined once: the error code and the
 * text. Where a notice is sent stays with the caller; [sendNotice] is the one way to send it.
 */
@UnstableApi
class SessionNotices(private val context: Context) {

    /** The phone has no network. Also the title of the browse message row. */
    fun noConnection(): SessionError = SessionError(SessionError.ERROR_IO, noConnectionText())

    /**
     * The server did not answer; [serverName] is null or blank when it is not known. [status] is the phone's
     * connection status: the title is the one the phone's offline sheet shows for it (see [serverFailureText]).
     */
    fun serverNotAnswering(serverName: String?, status: ConnectionStatus? = null): SessionError =
        SessionError(SessionError.ERROR_IO, serverFailureText(serverName, status))

    /** The title of the browse message row, and the text of the matching notice. */
    fun serverTitle(noNetwork: Boolean, serverName: String?, status: ConnectionStatus? = null): String =
        if (noNetwork) noConnectionText() else serverFailureText(serverName, status)

    /** A mix that needs the server while the phone has no network ([noNetwork]) or the server does not answer. */
    fun mixOffline(noNetwork: Boolean, serverName: String?, status: ConnectionStatus? = null): SessionError =
        SessionError(SessionError.ERROR_IO, serverTitle(noNetwork, serverName, status))

    /**
     * An instant-mix tap that was rejected (a mix is being fetched or the last one was too recent). Uses
     * [SessionError.ERROR_INVALID_STATE], the documented meaning: the command cannot be completed because the current
     * state is not valid for it. The tap changes nothing; the notice only says why.
     */
    fun mixBusy(): SessionError =
        SessionError(SessionError.ERROR_INVALID_STATE, context.getString(R.string.bottom_sheet_generating_instant_mix))

    /** A mix that was asked for online and could not be fetched: the button and a browse row say the same. */
    fun mixFailed(): SessionError =
        SessionError(SessionError.ERROR_UNKNOWN, context.getString(R.string.home_mix_failed))

    /**
     * The song failed and nothing is retried, as the session says it: [text] is the sentence the phone shows for the
     * reason (`PlaybackFailureText`), the one the car's error state carries too.
     */
    fun playbackFailed(text: String): SessionError = SessionError(SessionError.ERROR_IO, text)

    /** The text the media notification shows when the song failed and nothing is retried. */
    fun playbackStoppedText(): String = context.getString(R.string.playback_stopped_offline_this_song)

    /**
     * The trial ended: playback needs the full app. Keeps [SessionError.ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED]: the
     * Assistant guidance for media apps names `ERROR_CODE_NOT_SUPPORTED` or `ERROR_CODE_PREMIUM_ACCOUNT_REQUIRED` for
     * an action the user cannot take, and the premium-account code matches a locked edition. Android Auto did not
     * display this notice after a refused Play with this code or [SessionError.ERROR_IO] (head-unit check), so the
     * phone notification informs the person.
     */
    fun trialEnded(): SessionError = SessionError(
        SessionError.ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED,
        context.getString(R.string.session_trial_ended)
    )

    /**
     * A voice command found nothing for [query]. Uses [SessionError.ERROR_NOT_SUPPORTED] by the user's decision:
     * Gemini's spoken answer is specific with this code, and [SessionError.ERROR_IO] would misrepresent a
     * search that succeeded and found nothing.
     *
     * App-controlled: the app publishes this code and the phone's sentence ("No results for ...") and does not
     * touch playback.
     *
     * Platform-controlled (Android Auto 18.1 and Gemini, head-unit check): Android Auto draws the app's sentence as a
     * pill; Gemini then adds its own caption and speaks its own answer.
     */
    fun nothingFound(query: String): SessionError =
        SessionError(SessionError.ERROR_NOT_SUPPORTED, context.getString(R.string.search_suggestion_no_results, query))

    /**
     * The sign-in error: the error of the browse sign-in state (a `LibraryResult` error, which Media3 replicates as
     * the fatal session error) and also the non-fatal notice of a voice request or a mix started from the car.
     * [extras] carry the resolution action of the car. Observed on the head unit (Android Auto 18.1), not documented: a
     * non-fatal [SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED] is not displayed.
     */
    fun signIn(extras: Bundle): SessionError =
        SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, context.getString(R.string.aa_sign_in_message), extras)

    /** A favourite that could not be saved. */
    fun heartNotSaved(): SessionError =
        SessionError(SessionError.ERROR_UNKNOWN, context.getString(R.string.favorite_save_failure))

    private fun noConnectionText(): String = context.getString(R.string.offline_sheet_network_title)

    /**
     * The title for a server that failed. For an unreachable server, a gateway error or a non-Subsonic answer it is
     * the title of the phone's offline sheet for [status]; any other status (or none) gives "isn't answering".
     */
    private fun serverFailureText(serverName: String?, status: ConnectionStatus?): String {
        val name = serverName?.takeIf { it.isNotBlank() }
        val sheetTitle = status?.takeIf(::sharesSheetTitle)?.let { OfflineStatusText.of(it, null, name) }
        if (sheetTitle != null) {
            return if (sheetTitle.titleTakesName) context.getString(sheetTitle.title, name)
            else context.getString(sheetTitle.title)
        }
        return if (name != null) context.getString(R.string.offline_sheet_server_title, name)
        else context.getString(R.string.offline_sheet_server_title_no_server)
    }

    private fun sharesSheetTitle(status: ConnectionStatus): Boolean = when (status) {
        is ConnectionStatus.Unreachable -> true
        is ConnectionStatus.ServerProblem ->
            status.problem is ServerProblem.GatewayError || status.problem == ServerProblem.NotSubsonic
        else -> false
    }
}

/** Sends [error] to every controller; a failure is logged, never thrown. */
@UnstableApi
fun sendNotice(session: MediaSession, error: SessionError, tag: String) {
    runCatching { session.sendError(error) }.onFailure { Log.w(tag, "sendError failed: $it") }
}

/**
 * Sends [error] to one controller; a failure is logged, never thrown.
 *
 * Two routes. A Media3 controller gets `sendError(controller, error)`. A platform (legacy) controller, such as
 * Android Auto, is reached through the media notification controller. The `sendError(ControllerInfo, ...)` javadoc
 * contradicts itself for a legacy controller (its body documents it, its `@exception` clause refuses it), so the
 * route documented without contradiction, in that javadoc and in the Media3 guide, is used ("when a nonfatal error
 * is sent to the media notification controller, the error code and error message is replicated to the platform
 * media session"). When that controller is not connected the broadcast `sendError(error)` reaches the platform
 * session too.
 *
 * `LEGACY_CONTROLLER_VERSION` and `getControllerVersion()` are stable API; `sendError` and
 * `getMediaNotificationControllerInfo` are `@UnstableApi` and no stable alternative exists for non-fatal errors.
 */
@UnstableApi
fun sendNotice(session: MediaSession, controller: MediaSession.ControllerInfo, error: SessionError, tag: String) {
    runCatching {
        if (controller.controllerVersion != MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION) {
            session.sendError(controller, error)
        } else {
            val target = session.mediaNotificationControllerInfo
            if (target != null) {
                session.sendError(target, error)
            } else {
                Log.i(tag, "No media notification controller: the notice goes out as a broadcast")
                session.sendError(error)
            }
        }
    }.onFailure { Log.w(tag, "sendError failed: $it") }
}
