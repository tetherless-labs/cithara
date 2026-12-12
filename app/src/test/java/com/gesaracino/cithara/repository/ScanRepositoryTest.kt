package com.gesaracino.cithara.repository

import com.gesaracino.cithara.App
import com.gesaracino.cithara.interfaces.ScanCallback
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.medialibraryscanning.MediaLibraryScanningClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.google.gson.Gson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException

/**
 * LIB-001 (F-05, SUB-BROWSE-003, SUB-RESP-002): `count` is optional in a `scanStatus` (LMS sends it
 * only while a scan runs, Gonic leaves it out for an empty library), so [ScanRepository] hands the
 * callback a nullable count and never throws. Both `startScan` and `getScanStatus` are checked, with
 * answers parsed from JSON the way the server sends them.
 */
class ScanRepositoryTest {
    /** One call of the repository: how to run it, and which client call answers it. */
    private class Operation(
        val name: String,
        val run: (ScanRepository, ScanCallback) -> Unit,
        val stub: (MediaLibraryScanningClient, Call<ApiResponse>) -> Unit,
    )

    private val operations = listOf(
        Operation("startScan", { repo, callback -> repo.startScan(callback) }) { client, call ->
            whenever(client.startScan()).thenReturn(call)
        },
        Operation("getScanStatus", { repo, callback -> repo.getScanStatus(callback) }) { client, call ->
            whenever(client.scanStatus).thenReturn(call)
        },
    )

    /** What a callback received, in order. */
    private class Recorder : ScanCallback {
        val successes = mutableListOf<Pair<Boolean, Long?>>()
        val errors = mutableListOf<String?>()
        val failures = mutableListOf<Pair<ActionResult, Int?>>()
        var requested = 0

        override fun onFailed(result: ActionResult, errorCode: Int?) {
            failures += result to errorCode
        }

        override fun onRequested() {
            requested++
        }

        override fun onSuccess(isScanning: Boolean, count: Long?) {
            successes += isScanning to count
        }

        override fun onError(exception: Exception) {
            errors += exception.message
        }
    }

    private fun run(operation: Operation, call: Call<ApiResponse>): Recorder {
        val client = mock(MediaLibraryScanningClient::class.java)
        operation.stub(client, call)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.mediaLibraryScanningClient).thenReturn(client)

        val recorder = Recorder()
        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            operation.run(ScanRepository(), recorder)
        }
        return recorder
    }

    /** The `subsonic-response` body of a successful answer, as the server sends it. */
    private fun scanStatusAnswer(scanStatusJson: String): Call<ApiResponse> {
        val json = """{"subsonic-response":{"status":"ok","version":"1.16.1","scanStatus":$scanStatusJson}}"""
        return FakeCall(Response.success(Gson().fromJson(json, ApiResponse::class.java)))
    }

    @Test
    fun aCountThatIsPresentIsPassedOn() {
        for (operation in operations) {
            val idle = run(operation, scanStatusAnswer("""{"scanning":false,"count":2659}"""))
            assertEquals(operation.name, listOf(false to 2659L), idle.successes)

            val running = run(operation, scanStatusAnswer("""{"scanning":true,"count":5}"""))
            assertEquals(operation.name, listOf(true to 5L), running.successes)

            assertTrue(operation.name, idle.errors.isEmpty() && running.errors.isEmpty())
        }
    }

    @Test
    fun aCountOfZeroIsACountNotAnAbsentOne() {
        for (operation in operations) {
            val recorder = run(operation, scanStatusAnswer("""{"scanning":false,"count":0}"""))
            assertEquals(operation.name, listOf(false to 0L), recorder.successes)
        }
    }

    /** LMS while a scan runs and Gonic with an empty library: no `count` in the answer. */
    @Test
    fun aScanningStatusWithoutCountReachesTheCallbackWithNoCount() {
        for (operation in operations) {
            val recorder = run(operation, scanStatusAnswer("""{"scanning":true}"""))

            assertEquals(operation.name, listOf<Pair<Boolean, Long?>>(true to null), recorder.successes)
            assertTrue(operation.name, recorder.errors.isEmpty())
        }
    }

    /** LMS idle (the last poll of a finished scan) and Gonic with an empty library. */
    @Test
    fun anIdleStatusWithoutCountReachesTheCallbackWithNoCount() {
        for (operation in operations) {
            val recorder = run(operation, scanStatusAnswer("""{"scanning":false}"""))

            assertEquals(operation.name, listOf<Pair<Boolean, Long?>>(false to null), recorder.successes)
            assertTrue(operation.name, recorder.errors.isEmpty())
        }
    }

    @Test
    fun aStatusWithoutScanningNorCountIsIdleWithNoCount() {
        for (operation in operations) {
            val recorder = run(operation, scanStatusAnswer("{}"))

            assertEquals(operation.name, listOf<Pair<Boolean, Long?>>(false to null), recorder.successes)
        }
    }

    @Test
    fun aFailedStatusAnswerIsAnErrorWithTheServerMessageAndNoSuccess() {
        for (operation in operations) {
            val answer = ApiResponse().apply {
                subsonicResponse.status = ResponseStatus.FAILED
                subsonicResponse.error = Error().apply { message = "Not authorized" }
            }

            val recorder = run(operation, FakeCall(Response.success(answer)))

            assertEquals(operation.name, listOf<String?>("Not authorized"), recorder.errors)
            assertTrue(operation.name, recorder.successes.isEmpty())
        }
    }

    // REM-020: error 50 ("user is not authorized") reaches the screen as such.
    @Test
    fun aNotAuthorizedAnswerCarriesItsErrorCode() {
        for (operation in operations) {
            val answer = ApiResponse().apply {
                subsonicResponse.status = ResponseStatus.FAILED
                subsonicResponse.error = Error().apply { code = 50; message = "User is not authorized for the given operation" }
            }

            val recorder = run(operation, FakeCall(Response.success(answer)))

            assertEquals(operation.name, listOf(ActionResult.FAILED to 50), recorder.failures)
            assertTrue(operation.name, recorder.successes.isEmpty())
        }
    }

    // REM-020: the Ampache stub answers startScan with ok and no scanStatus.
    @Test
    fun startScanAnsweredOkWithoutAStatusIsReportedAsRequested() {
        val answer = ApiResponse().apply { subsonicResponse.status = ResponseStatus.OK }

        val started = run(operations[0], FakeCall(Response.success(answer)))
        val polled = run(operations[1], FakeCall(Response.success(answer)))

        assertEquals(1, started.requested)
        assertTrue(started.successes.isEmpty() && started.failures.isEmpty())
        assertEquals("a status poll with nothing in it says nothing", 0, polled.requested)
    }

    @Test
    fun aRequestThatFailsIsAnError() {
        for (operation in operations) {
            val recorder = run(operation, FakeCall(failure = IOException("timeout")))

            assertEquals(operation.name, listOf<String?>("timeout"), recorder.errors)
            assertTrue(operation.name, recorder.successes.isEmpty())
        }
    }

    @Test
    fun anHttpErrorOrAnEmptyAnswerDoesNotThrow() {
        for (operation in operations) {
            val httpError = run(
                operation,
                FakeCall(Response.error(500, "boom".toResponseBody("text/plain".toMediaType()))),
            )
            // An answer without a scanStatus at all: nothing to report.
            val noStatus = run(operation, FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = ResponseStatus.OK })))

            assertTrue(operation.name, httpError.successes.isEmpty())
            assertTrue(operation.name, noStatus.successes.isEmpty())
        }
    }

    @Test
    fun theModelKeepsAnAbsentCountAsNull() {
        val status = Gson().fromJson("""{"scanning":true}""", ScanStatus::class.java)

        assertNull(status.count)
    }
}
