package com.gesaracino.cithara.util

import androidx.work.ListenableWorker.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class FolderTransferOutcomesTest {
    @Test
    fun aSuccessfulStatusIsNotAFailure() {
        for (code in listOf(200, 206, 301, 304)) assertNull("HTTP $code", FolderTransferOutcomes.forHttpStatus(code))
    }

    @Test
    fun aClientErrorIsGivenUpBecauseTheSameRequestWillNotChangeIt() {
        for (code in listOf(400, 401, 403, 404, 410, 499)) {
            assertEquals("HTTP $code", FolderTransferOutcome.GIVE_UP, FolderTransferOutcomes.forHttpStatus(code))
        }
    }

    @Test
    fun aServerErrorIsRetriedBecauseTheServerMayComeBack() {
        for (code in listOf(500, 502, 503, 504)) {
            assertEquals("HTTP $code", FolderTransferOutcome.RETRY, FolderTransferOutcomes.forHttpStatus(code))
        }
    }

    @Test
    fun anIoErrorFromTheServerIsRetried() {
        assertEquals(FolderTransferOutcome.RETRY, FolderTransferOutcomes.forFailure(IOException("reset"), remoteSource = true))
        assertEquals(FolderTransferOutcome.RETRY, FolderTransferOutcomes.forFailure(UnknownHostException("host"), remoteSource = true))
    }

    @Test
    fun aTimeoutIsRetried() {
        assertEquals(FolderTransferOutcome.RETRY, FolderTransferOutcomes.forFailure(SocketTimeoutException("read"), remoteSource = true))
    }

    @Test
    fun anIoErrorFromALocalSourceIsGivenUpBecauseReadingItAgainReadsTheSame() {
        assertEquals(FolderTransferOutcome.GIVE_UP, FolderTransferOutcomes.forFailure(FileNotFoundException("gone"), remoteSource = false))
    }

    @Test
    fun aBadAddressIsGivenUpEvenFromTheServer() {
        assertEquals(FolderTransferOutcome.GIVE_UP, FolderTransferOutcomes.forFailure(MalformedURLException("no protocol"), remoteSource = true))
    }

    @Test
    fun aFolderTheAppCannotWriteAndAnythingUnexpectedAreGivenUp() {
        assertEquals(FolderTransferOutcome.GIVE_UP, FolderTransferOutcomes.forFailure(SecurityException("revoked"), remoteSource = true))
        assertEquals(FolderTransferOutcome.GIVE_UP, FolderTransferOutcomes.forFailure(IllegalStateException("bug"), remoteSource = true))
    }

    @Test
    fun aSavedSongAndOneAlreadyThereAreDone() {
        assertEquals(FolderDownloadStep.DONE, FolderTransferOutcomes.step(FolderTransferOutcome.SAVED, 0))
        assertEquals(FolderDownloadStep.DONE, FolderTransferOutcomes.step(FolderTransferOutcome.ALREADY_PRESENT, 0))
    }

    @Test
    fun aRetryIsAskedForWhileTheRunCountIsBelowTheCap() {
        for (attempt in 0 until FolderTransferOutcomes.MAX_ATTEMPTS) {
            assertEquals("run $attempt", FolderDownloadStep.WAIT_AND_RETRY, FolderTransferOutcomes.step(FolderTransferOutcome.RETRY, attempt))
        }
    }

    @Test
    fun aRetryBecomesAFailureAtTheCap() {
        assertEquals(FolderDownloadStep.FAIL, FolderTransferOutcomes.step(FolderTransferOutcome.RETRY, FolderTransferOutcomes.MAX_ATTEMPTS))
        assertEquals(FolderDownloadStep.FAIL, FolderTransferOutcomes.step(FolderTransferOutcome.RETRY, FolderTransferOutcomes.MAX_ATTEMPTS + 3))
    }

    @Test
    fun givingUpFailsAtOnceWhateverTheRunCount() {
        assertEquals(FolderDownloadStep.FAIL, FolderTransferOutcomes.step(FolderTransferOutcome.GIVE_UP, 0))
        assertEquals(FolderDownloadStep.FAIL, FolderTransferOutcomes.step(FolderTransferOutcome.GIVE_UP, 3))
    }

    @Test
    fun aStoppedTransferIsNotDoneAndNotFailed() {
        assertEquals(FolderDownloadStep.STOP, FolderTransferOutcomes.step(FolderTransferOutcome.STOPPED, 0))
    }

    @Test
    fun theStepsMapToTheWorkerResults() {
        assertEquals(Result.success(), FolderTransferOutcomes.result(FolderDownloadStep.DONE))
        assertEquals(Result.retry(), FolderTransferOutcomes.result(FolderDownloadStep.WAIT_AND_RETRY))
        assertEquals(Result.failure(), FolderTransferOutcomes.result(FolderDownloadStep.FAIL))
        assertEquals(Result.failure(), FolderTransferOutcomes.result(FolderDownloadStep.STOP))
    }

    @Test
    fun theCapIsSmall() {
        assertEquals(5, FolderTransferOutcomes.MAX_ATTEMPTS)
    }
}
