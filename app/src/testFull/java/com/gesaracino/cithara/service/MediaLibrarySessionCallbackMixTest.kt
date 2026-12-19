package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

/**
 * A mix started from the car (Made for you, an artist's instant mix): no request while the server
 * cannot be asked, a failed request keeps what is playing, and the driver is told why once.
 */
@RunWith(AndroidJUnit4::class)
class MediaLibrarySessionCallbackMixTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = mock<AutomotiveRepository>()
    private val session = mock<MediaSession>()
    private val openApp = mock<PendingIntent>()

    private var connected = true
    private var unreachable = false
    private val posted = mutableListOf<Runnable>()
    private val mainExecutor = Executor { posted.add(it) }

    private val callback by lazy {
        MediaLibrarySessionCallback(
            context,
            mock(),
            repository,
            CarBrowseInputs(
                isSignedIn = { true },
                isDeviceConnected = { connected },
                serverName = { "Home server" },
                openAppIntent = { openApp },
                executor = MoreExecutors.directExecutor(),
                mainExecutor = mainExecutor,
                isServerUnreachable = { unreachable },
            )
        )
    }

    @After
    fun dropTheHandler() {
        MediaServiceExtensionRegistry.handler = null
    }

    private fun mixItem(id: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle("mix").setIsBrowsable(false).setIsPlayable(true).build())
        .build()

    private val madeForYou = mixItem(ConstantsAA.MADE_FOR_YOU_SOURCE + "[15]" + "quick")
    private val instantMix = mixItem(ConstantsAA.INSTANTMIX_SOURCE + "[12]" + "ar1")
    private val song = MediaItem.Builder().setMediaId("s1")
        .setMediaMetadata(MediaMetadata.Builder().setTitle("s1").setIsBrowsable(false).setIsPlayable(true).build()).build()

    private enum class Mix(val label: String) { MADE_FOR_YOU("made for you"), INSTANT("instant mix") }

    private fun itemOf(mix: Mix) = if (mix == Mix.MADE_FOR_YOU) madeForYou else instantMix

    private fun mixAnswers(mix: Mix, answer: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>) {
        when (mix) {
            Mix.MADE_FOR_YOU -> whenever(repository.getMadeForYou(anyString(), anyInt())).thenReturn(answer)
            Mix.INSTANT -> whenever(repository.getInstantMix(anyString(), anyInt())).thenReturn(answer)
        }
    }

    private fun verifyNoRequest(mix: Mix) {
        when (mix) {
            Mix.MADE_FOR_YOU -> verify(repository, never()).getMadeForYou(anyString(), anyInt())
            Mix.INSTANT -> verify(repository, never()).getInstantMix(anyString(), anyInt())
        }
    }

    private fun error(code: Int): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        Futures.immediateFuture(LibraryResult.ofError(SessionError(code, "error")))

    private fun set(mix: Mix) =
        callback.onSetMediaItems(session, mock(), listOf(itemOf(mix)), C.INDEX_UNSET, C.TIME_UNSET)

    private fun add(mix: Mix) = callback.onAddMediaItems(session, mock(), listOf(itemOf(mix)))

    private fun sentErrors(): List<SessionError> {
        posted.toList().also { posted.clear() }.forEach { it.run() }
        val captor = ArgumentCaptor.forClass(SessionError::class.java)
        verify(session, org.mockito.Mockito.atLeast(0)).sendError(captor.capture())
        return captor.allValues
    }

    private fun assertOneServerError(message: String, code: Int = SessionError.ERROR_IO) {
        val errors = sentErrors()
        assertEquals(1, errors.size)
        assertEquals(code, errors[0].code)
        assertEquals(message, errors[0].message)
    }

    private val mixFailedMessage get() = context.getString(R.string.home_mix_failed)

    private val noNetworkMessage get() = context.getString(R.string.offline_sheet_network_title)
    private val serverMessage get() = context.getString(R.string.offline_sheet_server_title, "Home server")

    // ── 1: offline, no network ──

    private fun noNetworkSendsNothing(mix: Mix) {
        connected = false
        val result = set(mix)
        verifyNoRequest(mix)
        assertThrows(ExecutionException::class.java) { result.get() }
        assertOneServerError(noNetworkMessage)
        assertNull(MediaServiceExtensionRegistry.handler)
    }

    @Test
    fun madeForYouWithNoNetworkSendsNoRequestAndFails() = noNetworkSendsNothing(Mix.MADE_FOR_YOU)

    @Test
    fun instantMixWithNoNetworkSendsNoRequestAndFails() = noNetworkSendsNothing(Mix.INSTANT)

    // ── 2: offline, server unreachable ──

    private fun unreachableSendsNothing(mix: Mix) {
        connected = true
        unreachable = true
        val result = set(mix)
        verifyNoRequest(mix)
        assertThrows(ExecutionException::class.java) { result.get() }
        assertOneServerError(serverMessage)
        assertNull(MediaServiceExtensionRegistry.handler)
    }

    @Test
    fun madeForYouWithServerUnreachableSendsNoRequestAndNamesTheServer() = unreachableSendsNothing(Mix.MADE_FOR_YOU)

    @Test
    fun instantMixWithServerUnreachableSendsNoRequestAndNamesTheServer() = unreachableSendsNothing(Mix.INSTANT)

    // ── 3: offline through onAddMediaItems ──

    private fun addOffline(mix: Mix) {
        connected = false
        val result = add(mix)
        verifyNoRequest(mix)
        assertThrows(ExecutionException::class.java) { result.get() }
        assertOneServerError(noNetworkMessage)
        assertNull(MediaServiceExtensionRegistry.handler)
    }

    @Test
    fun madeForYouAddedWithNoNetworkSendsNoRequestAndFails() = addOffline(Mix.MADE_FOR_YOU)

    @Test
    fun instantMixAddedWithNoNetworkSendsNoRequestAndFails() = addOffline(Mix.INSTANT)

    // ── 4: online, the request throws ──

    private fun requestThrows(mix: Mix) {
        mixAnswers(mix, Futures.immediateFailedFuture(java.io.IOException("timeout")))
        val result = set(mix)
        assertThrows(ExecutionException::class.java) { result.get() }
        assertOneServerError(mixFailedMessage, SessionError.ERROR_UNKNOWN)
    }

    @Test
    fun madeForYouThatThrowsFailsAndTellsTheDriver() = requestThrows(Mix.MADE_FOR_YOU)

    @Test
    fun instantMixThatThrowsFailsAndTellsTheDriver() = requestThrows(Mix.INSTANT)

    // ── 5: online, an error answer ──

    private fun errorAnswerFails(mix: Mix, add: Boolean) {
        mixAnswers(mix, error(SessionError.ERROR_IO))
        val result = if (add) add(mix) else set(mix)
        assertThrows(ExecutionException::class.java) { result.get() }
        assertOneServerError(mixFailedMessage, SessionError.ERROR_UNKNOWN)
    }

    @Test
    fun madeForYouErrorAnswerFailsInsteadOfClearingThePlayer() = errorAnswerFails(Mix.MADE_FOR_YOU, add = false)

    @Test
    fun instantMixErrorAnswerFailsInsteadOfClearingThePlayer() = errorAnswerFails(Mix.INSTANT, add = false)

    @Test
    fun madeForYouAddedWithErrorAnswerFails() = errorAnswerFails(Mix.MADE_FOR_YOU, add = true)

    // ── 6: online, sign-in refused ──

    private fun signInRefused(mix: Mix) {
        mixAnswers(mix, error(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED))
        val result = set(mix)
        assertThrows(ExecutionException::class.java) { result.get() }
        val errors = sentErrors()
        assertEquals(1, errors.size)
        // the documented code for an expired sign-in, as the browse sign-in state uses
        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, errors[0].code)
        assertEquals(context.getString(R.string.aa_sign_in_message), errors[0].message)
    }

    @Test
    fun madeForYouWithSignInRefusedFailsAndAsksToSignIn() = signInRefused(Mix.MADE_FOR_YOU)

    @Test
    fun instantMixWithSignInRefusedFailsAndAsksToSignIn() = signInRefused(Mix.INSTANT)

    // ── unknown id keeps today's behaviour ──

    @Test
    fun instantMixOfAnUnknownIdIsAnEmptyListWithoutAnError() {
        mixAnswers(Mix.INSTANT, error(SessionError.ERROR_BAD_VALUE))
        val result = set(Mix.INSTANT).get()
        assertTrue(result.mediaItems.isEmpty())
        assertTrue(sentErrors().isEmpty())
    }

    // ── 7: online success ──

    private fun success(mix: Mix) {
        mixAnswers(mix, Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(song), null)))
        val result = set(mix).get()
        assertEquals(listOf(song), result.mediaItems)
        assertTrue(sentErrors().isEmpty())
        assertTrue(MediaServiceExtensionRegistry.handler is TracksChangedExtension)
    }

    @Test
    fun madeForYouOnlineReturnsTheItems() = success(Mix.MADE_FOR_YOU)

    @Test
    fun instantMixOnlineReturnsTheItems() = success(Mix.INSTANT)

    // ── the queue is left alone by a refused or failed mix ──

    private fun <T> noQueueTouched(block: () -> T) {
        org.mockito.Mockito.mockConstruction(com.gesaracino.cithara.repository.QueueRepository::class.java).use { mocked ->
            block()
            // saveQueue and the radio branch both build a QueueRepository: none was built, so nothing was saved or cleared
            assertTrue("the queue must not be touched", mocked.constructed().isEmpty())
        }
    }

    @Test
    fun aRefusedMixLeavesTheSavedQueueAlone() {
        for (mix in Mix.values()) {
            noQueueTouched {
                connected = false
                assertThrows(ExecutionException::class.java) { set(mix).get() }
            }
        }
    }

    @Test
    fun aFailedMixLeavesTheSavedQueueAlone() {
        for (mix in Mix.values()) {
            noQueueTouched {
                connected = true
                mixAnswers(mix, error(SessionError.ERROR_IO))
                assertThrows(ExecutionException::class.java) { set(mix).get() }
            }
        }
    }

    @Test
    fun aMixThatSucceedsDoesSaveTheQueue() {
        // the control of the two tests above: the same probe sees the queue being saved
        org.mockito.Mockito.mockConstruction(com.gesaracino.cithara.repository.QueueRepository::class.java).use { mocked ->
            mixAnswers(Mix.MADE_FOR_YOU, Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(song), null)))
            set(Mix.MADE_FOR_YOU).get()
            assertTrue("a saved queue builds a QueueRepository", mocked.constructed().isNotEmpty())
        }
    }

    // ── 7b: online success through onAddMediaItems ──

    @Test
    fun madeForYouAddedOnlineReturnsTheItemsAndSendsNoError() {
        mixAnswers(Mix.MADE_FOR_YOU, Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(song), null)))
        val result = add(Mix.MADE_FOR_YOU).get()
        assertEquals(listOf(song), result)
        assertTrue(sentErrors().isEmpty())
    }
}
