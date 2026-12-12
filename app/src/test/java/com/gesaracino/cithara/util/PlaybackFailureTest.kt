package com.gesaracino.cithara.util

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.gesaracino.cithara.util.PlaybackErrorGate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The buffering ring and the error card (finding P1): which reason each error gets, and when an
 * error is shown given the service's recovery of network errors (#682).
 */
class PlaybackFailureTest {

    private fun reason(code: Int, status: Int? = null, online: Boolean = true) =
        PlaybackFailure.reasonOf(code, status, online)

    // ─── The reason ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun networkFailureOffline_isNoConnection() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )) {
            assertEquals("code $code", PlaybackFailureReason.NO_CONNECTION, reason(code, online = false))
        }
    }

    @Test
    fun networkFailureOnline_isTheServerNotAnswering() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )) {
            assertEquals("code $code", PlaybackFailureReason.SERVER_STOPPED, reason(code, online = true))
        }
    }

    @Test
    fun http401And403_areARefusedAccess() {
        for (status in listOf(401, 403)) {
            assertEquals(
                "status $status",
                PlaybackFailureReason.ACCESS_REFUSED,
                reason(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status)
            )
        }
        assertEquals(PlaybackFailureReason.ACCESS_REFUSED, reason(PlaybackException.ERROR_CODE_IO_NO_PERMISSION))
    }

    @Test
    fun http404And410AndAMissingFile_areASongThatIsGone() {
        for (status in listOf(404, 410)) {
            assertEquals(
                "status $status",
                PlaybackFailureReason.NOT_ON_SERVER,
                reason(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, status)
            )
        }
        assertEquals(PlaybackFailureReason.NOT_ON_SERVER, reason(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
    }

    @Test
    fun aKnownStatusWinsOverTheNetworkCode() {
        // Offline cannot be the reason when the server answered with a status.
        assertEquals(
            PlaybackFailureReason.NOT_ON_SERVER,
            reason(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, 404, online = false)
        )
    }

    @Test
    fun decoderAndUnsupportedFormat_areAFormatProblem() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        )) {
            assertEquals("code $code", PlaybackFailureReason.UNSUPPORTED_FORMAT, reason(code))
        }
    }

    @Test
    fun anythingElse_isOther() {
        assertEquals(PlaybackFailureReason.OTHER, reason(PlaybackException.ERROR_CODE_UNSPECIFIED))
        assertEquals(PlaybackFailureReason.OTHER, reason(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW))
        // Other statuses (a 500) have no sentence of their own.
        assertEquals(PlaybackFailureReason.OTHER, reason(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 500))
        assertEquals(PlaybackFailureReason.OTHER, reason(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, null))
    }

    // ─── The HTTP status in the texts of an error ───────────────────────────────────────────────

    @Test
    fun httpStatus_isReadFromTheTextsOfAnError() {
        assertEquals(404, PlaybackFailure.httpStatusOf("Response code: 404"))
        assertEquals(403, PlaybackFailure.httpStatusOf("Source error", "Response code: 403"))
        assertEquals(401, PlaybackFailure.httpStatusOf(null, "HTTP 401 Unauthorized"))
        assertNull(PlaybackFailure.httpStatusOf("Source error", null))
        assertNull(PlaybackFailure.httpStatusOf())
        assertNull(PlaybackFailure.httpStatusOf("Unable to connect to 10.0.2.2:4533"))
    }

    // ─── What the recovery mends ────────────────────────────────────────────────────────────────

    @Test
    fun recoverableErrors_areTheNetworkOnes() {
        assertTrue(PlaybackFailure.isRecoverable(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(PlaybackFailure.isRecoverable(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertTrue(PlaybackFailure.isRecoverable(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertFalse(PlaybackFailure.isRecoverable(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertFalse(PlaybackFailure.isRecoverable(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertFalse(PlaybackFailure.isRecoverable(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    // ─── Gateway errors (OUX-3.04) ──────────────────────────────────────────────────────────────

    @Test
    fun gatewayStatuses_readAsTheServerStoppedAndAreRecoverable() {
        val badStatus = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        for (status in listOf(502, 503, 504)) {
            assertEquals("status $status", PlaybackFailureReason.SERVER_STOPPED, PlaybackFailure.reasonOf(badStatus, status, true))
            assertTrue("status $status", PlaybackFailure.isRecoverable(badStatus, status))
        }
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, PlaybackFailure.reasonOf(badStatus, 503, true))
        // A 500 and a 404 are not the gateway's.
        assertFalse(PlaybackFailure.isRecoverable(badStatus, 500))
        assertFalse(PlaybackFailure.isRecoverable(badStatus, 404))
        assertFalse(PlaybackFailure.isRecoverable(badStatus, null))
    }

    @Test
    fun anExceptionWithA503InItsTextIsRecoverable() {
        val error = PlaybackException("Source error", RuntimeException("Response code: 503"), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertTrue(PlaybackFailure.isRecoverable(error))
        assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackFailure.codeForRetryRules(error))
        val notFound = PlaybackException("Response code: 404", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertFalse(PlaybackFailure.isRecoverable(notFound))
        assertEquals(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackFailure.codeForRetryRules(notFound))
        assertNull(PlaybackFailure.codeForRetryRules(null))
    }

    @Test
    fun aRecoverableErrorWithTheServerKnownUnreachableIsShownAtOnce() {
        val gate = PlaybackErrorGate()
        assertEquals(
            Verdict.SHOW_NOW,
            gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, deviceOnline = true, appOffline = true),
        )
        gate.reset()
        assertEquals(
            Verdict.CHECK_LATER,
            gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, deviceOnline = true, appOffline = false),
        )
    }

    @Test
    fun aGatewayErrorIsWaitedOnLikeANetworkError() {
        val gate = PlaybackErrorGate()
        assertEquals(Verdict.CHECK_LATER, gate.onError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 503))
        assertEquals(Verdict.SHOW_NOW, gate.onError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, httpStatus = 503))
    }

    // ─── When the error is shown ────────────────────────────────────────────────────────────────

    @Test
    fun aRecoverableErrorFirstWaitsToSeeIfTheRecoveryMendsIt() {
        val gate = PlaybackErrorGate()
        assertEquals(Verdict.CHECK_LATER, gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test
    fun aRecoverableErrorThatFailsAgainIsShownAtOnce() {
        val gate = PlaybackErrorGate()
        gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        assertEquals(Verdict.SHOW_NOW, gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(Verdict.SHOW_NOW, gate.onError(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
    }

    @Test
    fun aRecoverableErrorMendedByTheRecoveryDoesNotCountAgainstTheNextOne() {
        val gate = PlaybackErrorGate()
        gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        // Playback came back: ready, playing or another song.
        gate.reset()
        assertEquals(Verdict.CHECK_LATER, gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test
    fun anErrorTheServiceCannotMendIsShownAtOnce() {
        val gate = PlaybackErrorGate()
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        )) {
            assertEquals("code $code", Verdict.SHOW_NOW, gate.onError(code))
        }
    }

    @Test
    fun aNonRecoverableErrorDoesNotUseUpTheRecoverableOnesFirstChance() {
        val gate = PlaybackErrorGate()
        gate.onError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertEquals(Verdict.CHECK_LATER, gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    @Test
    fun aRecoverableErrorOfAnOfflineDeviceIsShownAtOnce() {
        val gate = PlaybackErrorGate()
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )) {
            gate.reset()
            assertEquals("code $code", Verdict.SHOW_NOW, gate.onError(code, deviceOnline = false))
        }
    }

    @Test
    fun theEmulatorSequence_errorThenTheRetryFailingAgain_showsOnTheSecondFailure() {
        // Airplane mode, a song that is not cached: error, the service prepares again, same error.
        val code = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        val gate = PlaybackErrorGate()
        assertFalse(gate.waitingForRetry)
        assertEquals(Verdict.CHECK_LATER, gate.onError(code, deviceOnline = true))
        assertTrue(gate.waitingForRetry)
        assertEquals(Verdict.SHOW_NOW, gate.onError(code, deviceOnline = true))
        assertFalse(gate.waitingForRetry)
    }

    @Test
    fun theWaitForTheRetryEndsWhenPlaybackIsBack() {
        val gate = PlaybackErrorGate()
        gate.onError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        gate.reset()
        assertFalse(gate.waitingForRetry)
    }

    @Test
    fun theRecoveryWindowIsThreeSeconds() {
        assertEquals(3_000L, PlaybackFailure.RECOVERY_WINDOW_MS)
    }

    // ─── The ring ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun theRingShowsOnlyWhileBufferingWithPlayWhenReady() {
        assertTrue(PlaybackFailure.isBuffering(Player.STATE_BUFFERING, playWhenReady = true))
        assertFalse(PlaybackFailure.isBuffering(Player.STATE_BUFFERING, playWhenReady = false))
        assertFalse(PlaybackFailure.isBuffering(Player.STATE_READY, playWhenReady = true))
        assertFalse(PlaybackFailure.isBuffering(Player.STATE_IDLE, playWhenReady = true))
        assertFalse(PlaybackFailure.isBuffering(Player.STATE_ENDED, playWhenReady = true))
    }

    @Test
    fun theRingWaitsHalfASecond() {
        assertEquals(500L, PlaybackFailure.BUFFERING_DELAY_MS)
    }
}
