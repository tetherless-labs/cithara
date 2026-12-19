package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.MoreExecutors
import org.junit.After
import androidx.media3.session.LibraryResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.verify
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * A mix that is refused or fails says the same thing whether it was started from a browse row or from the
 * player's instant-mix button: for each cause, the two entry points send the same text and code.
 */
@RunWith(AndroidJUnit4::class)
class MixNoticeParityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notices = SessionNotices(context)

    private enum class Cause { NO_NETWORK, UNREACHABLE_NAMED, UNREACHABLE_UNNAMED, FAILED_ONLINE }

    private data class Expected(val code: Int, val text: String)

    private fun expected(cause: Cause): Expected = when (cause) {
        Cause.NO_NETWORK ->
            Expected(SessionError.ERROR_IO, context.getString(com.gesaracino.cithara.R.string.offline_sheet_network_title))
        Cause.UNREACHABLE_NAMED -> Expected(
            SessionError.ERROR_IO,
            context.getString(com.gesaracino.cithara.R.string.offline_sheet_server_title, SERVER)
        )
        Cause.UNREACHABLE_UNNAMED ->
            Expected(SessionError.ERROR_IO, context.getString(com.gesaracino.cithara.R.string.offline_sheet_server_title_no_server))
        Cause.FAILED_ONLINE ->
            Expected(SessionError.ERROR_UNKNOWN, context.getString(com.gesaracino.cithara.R.string.home_mix_failed))
    }

    @After
    fun dropTheHandler() {
        MediaServiceExtensionRegistry.handler = null
    }

    private fun lastError(session: MediaSession): SessionError {
        val captor = ArgumentCaptor.forClass(SessionError::class.java)
        verify(session, atLeast(1)).sendError(captor.capture())
        assertEquals(1, captor.allValues.size)
        return captor.value
    }

    /** The notice the browse-row mix sends for [cause]. */
    private fun fromBrowseRow(cause: Cause): SessionError {
        val repository = mock<AutomotiveRepository>()
        val session = mock<MediaSession>()
        val connected = cause != Cause.NO_NETWORK
        val unreachable = cause == Cause.UNREACHABLE_NAMED || cause == Cause.UNREACHABLE_UNNAMED
        val name = if (cause == Cause.UNREACHABLE_UNNAMED) null else SERVER
        if (cause == Cause.FAILED_ONLINE) {
            whenever(repository.getMadeForYou(anyString(), anyInt()))
                .thenReturn(Futures.immediateFailedFuture(java.io.IOException("timeout")))
        }
        val callback = MediaLibrarySessionCallback(
            context, mock(), repository,
            CarBrowseInputs(
                isSignedIn = { true },
                isDeviceConnected = { connected },
                serverName = { name },
                openAppIntent = { mock<PendingIntent>() },
                executor = MoreExecutors.directExecutor(),
                mainExecutor = MoreExecutors.directExecutor(),
                isServerUnreachable = { unreachable },
            )
        )
        val mix = MediaItem.Builder().setMediaId(ConstantsAA.MADE_FOR_YOU_SOURCE + "[15]" + "quick")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("mix").setIsBrowsable(false).setIsPlayable(true).build()).build()
        runCatching { callback.onSetMediaItems(session, mock(), listOf(mix), C.INDEX_UNSET, C.TIME_UNSET).get() }
        return lastError(session)
    }

    /** The notice the player's instant-mix button sends for [cause]. */
    private fun fromButton(cause: Cause): SessionError {
        val session = mock<MediaSession>()
        require(cause != Cause.FAILED_ONLINE) { "the failed-online button is covered by a source audit" }
        whenever(session.player).thenReturn(mock<Player>())
        val name = if (cause == Cause.UNREACHABLE_UNNAMED) null else SERVER
        val previous = OfflineNotice.offlineSource
        OfflineNotice.offlineSource = { true }
        try {
            BaseSessionCallback(
                context, mock<BaseMediaService>(),
                isDeviceConnected = { cause != Cause.NO_NETWORK },
                serverName = { name },
                lookupExecutor = MoreExecutors.directExecutor(),
                mainExecutor = MoreExecutors.directExecutor(),
            ).onCustomCommand(session, mock(), SessionCommand(Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, Bundle.EMPTY), Bundle.EMPTY).get()
        } finally {
            OfflineNotice.offlineSource = previous
        }
        return lastError(session)
    }

    @Test
    fun bothEntryPointsSayTheSameForEveryCause() {
        for (cause in Cause.values()) {
            val want = expected(cause)
            // The failed-online button cannot be driven here (the service fetches the mix): see the source audit below.
            val entries = listOfNotNull(
                "browse row" to fromBrowseRow(cause),
                if (cause == Cause.FAILED_ONLINE) null else "button" to fromButton(cause)
            )
            for ((entry, error) in entries) {
                assertEquals("$entry, $cause: text", want.text, error.message)
                assertEquals("$entry, $cause: code", want.code, error.code)
            }
        }
    }

    /**
     * The button's "mix failed online" row: the failure callback of `BaseMediaService.onInstantMix` sends
     * `notices.mixFailed()`, the notice the browse row sends, so the row fails if either changes.
     */
    @Test
    fun theButtonsFailureCallbackSendsTheMixFailedNotice() {
        val root = listOf(".", "app").map { java.io.File(it) }.first { java.io.File(it, "src/main/java").isDirectory }
        val source = java.io.File(root, "src/main/java/com/gesaracino/cithara/service/BaseMediaService.kt").readText()
        val body = source.substring(source.indexOf("fun onInstantMix("))
        val head = body.substring(0, body.indexOf("\n    }\n"))
        assertTrue("onInstantMix sends notices.mixFailed()", head.contains("sendNotice(session, notices.mixFailed(), TAG)"))
        assertEquals("the failure notice is the only one onInstantMix sends", 1, Regex("""sendNotice\(""").findAll(head).count())
        assertEquals(SessionError.ERROR_UNKNOWN, notices.mixFailed().code)
        assertEquals(expected(Cause.FAILED_ONLINE).text, notices.mixFailed().message)
    }

    private fun signInCallback(signedIn: Boolean) = MediaLibrarySessionCallback(
        context, mock(), repositoryForSignIn,
        CarBrowseInputs(
            isSignedIn = { signedIn },
            isDeviceConnected = { true },
            serverName = { SERVER },
            openAppIntent = { mock<PendingIntent>() },
            executor = MoreExecutors.directExecutor(),
            mainExecutor = MoreExecutors.directExecutor(),
            isServerUnreachable = { false },
        )
    )

    private val repositoryForSignIn = mock<AutomotiveRepository>()

    /** A voice request while signed out and a mix the server refuses (sign-in) send the same SessionError. */
    @Test
    fun voiceAndMixSendTheSameSignInNotice() {
        val voiceSession = mock<MediaSession>()
        val voice = MediaItem.Builder().setMediaId("")
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("adele").build()).build()
        runCatching { signInCallback(false).onSetMediaItems(voiceSession, mock(), listOf(voice), C.INDEX_UNSET, C.TIME_UNSET).get() }
        val fromVoice = lastError(voiceSession)

        val mixSession = mock<MediaSession>()
        whenever(repositoryForSignIn.getMadeForYou(anyString(), anyInt())).thenReturn(
            Futures.immediateFuture(LibraryResult.ofError(SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, "x")))
        )
        val mix = MediaItem.Builder().setMediaId(ConstantsAA.MADE_FOR_YOU_SOURCE + "[15]" + "quick")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("mix").setIsBrowsable(false).setIsPlayable(true).build()).build()
        runCatching { signInCallback(true).onSetMediaItems(mixSession, mock(), listOf(mix), C.INDEX_UNSET, C.TIME_UNSET).get() }
        val fromMix = lastError(mixSession)

        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, fromVoice.code)
        assertEquals(fromMix.code, fromVoice.code)
        assertEquals(context.getString(com.gesaracino.cithara.R.string.aa_sign_in_message), fromVoice.message)
        assertEquals(fromMix.message, fromVoice.message)
        assertEquals(fromMix.extras.keySet(), fromVoice.extras.keySet())
        assertTrue("the resolution extras are there", fromVoice.extras.size() > 0)
    }

    private companion object {
        const val SERVER = "Home server"
    }
}
