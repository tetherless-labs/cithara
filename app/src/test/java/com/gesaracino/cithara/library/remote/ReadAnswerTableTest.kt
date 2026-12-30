@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Response

/**
 * BS-000-504: one table of error codes and HTTP statuses for the three classifiers of reads: the
 * general one ([ApiOutcomeClassifier]), the one of the capability reads such as radio
 * ([AnswerEvidenceClassifier]) and the one of the library reads ([LibraryRemoteDataSource]). Every
 * answer comes over the real client from a mock server.
 *
 * An error inside HTTP 200 has the meaning of its code. A documented code (not 0) has that meaning
 * under every other status too; code 0 and no code leave the answer to the status.
 */
@RunWith(RobolectricTestRunner::class)
class ReadAnswerTableTest : SavedListTest() {
    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var answer = MockResponse()

    @Before
    fun script() {
        server.on("ping") { answer }
        server.on("getAlbumList2") { answer }
    }

    // ---- an error inside HTTP 200

    @Test
    fun anErrorInsideA200HasTheMeaningOfItsCode() {
        for (code in DOCUMENTED + 0) {
            assertEquals("library, code $code", RemoteError.Subsonic(code), library(200, code))
            assertEquals("general, code $code", general(code), generalOf(200, code))
            assertEquals("capability reads, code $code", evidence(code), evidenceOf(200, code))
        }
    }

    // ---- the general classifier

    @Test
    fun generalReadsTakeADocumentedCodeUnderEveryStatus() = everyCase(DOCUMENTED) { status, code ->
        assertEquals("$status with code $code", general(code!!), generalOf(status, code))
    }

    @Test
    fun generalReadsLeaveCodeZeroAndNoCodeToTheStatus() = everyCase(listOf(0, null)) { status, code ->
        assertEquals("$status with code $code", ApiOutcome.Http(status), generalOf(status, code))
    }

    // ---- the capability reads

    @Test
    fun capabilityReadsTakeADocumentedCodeUnderEveryStatus() = everyCase(DOCUMENTED) { status, code ->
        assertEquals("$status with code $code", evidence(code!!), evidenceOf(status, code))
    }

    @Test
    fun capabilityReadsLeaveAnAnswerWithoutACodeToTheStatus() = everyCase(listOf(null)) { status, code ->
        val expected = when (status) {
            401 -> AnswerEvidence.Authentication(false)
            404, 410, 501 -> AnswerEvidence.NoRoute(status)
            else -> AnswerEvidence.HttpError(status)
        }
        assertEquals("$status", expected, evidenceOf(status, code))
    }

    @Test
    fun capabilityReadsLeaveCodeZeroUnderASignInStatusToTheStatus() {
        assertEquals(AnswerEvidence.Authentication(true), evidenceOf(401, 0))
        assertEquals(AnswerEvidence.HttpError(403), evidenceOf(403, 0))
    }

    @KnownDeviation(
        "BS-000-504",
        "statuses under which code 0 wins over the status expected:<\\[\\]> " +
            "but was:<\\[400, 404, 408, 410, 429, 500, 501, 502, 503, 504\\]>",
    )
    @Test
    fun capabilityReadsNeverTakeCodeZeroOverTheStatus() {
        val taken = (STATUSES - SIGN_IN_STATUSES).filter { status ->
            when (val read = evidenceOf(status, 0)) {
                is AnswerEvidence.ServerError -> {
                    assertEquals("$status: the code", 0, read.code)
                    true
                }
                else -> {
                    assertTrue("$status: $read", read == AnswerEvidence.HttpError(status) || read == AnswerEvidence.NoRoute(status))
                    false
                }
            }
        }
        assertEquals("statuses under which code 0 wins over the status", emptyList<Int>(), taken)
    }

    // ---- the library reads

    @Test
    fun libraryReadsTakeADocumentedCodeUnderASignInStatus() {
        for (status in SIGN_IN_STATUSES) for (code in DOCUMENTED) {
            assertEquals("$status with code $code", RemoteError.Subsonic(code), library(status, code))
        }
    }

    @Test
    fun libraryReadsLeaveCodeZeroAndNoCodeToTheStatus() = everyCase(listOf(0, null)) { status, code ->
        assertEquals("$status with code $code", RemoteError.Http(status), library(status, code))
    }

    @KnownDeviation(
        "BS-000-504",
        "statuses under which a documented code does not decide expected:<\\[\\]> " +
            "but was:<\\[400, 404, 408, 410, 429, 500, 501, 502, 503, 504\\]>",
    )
    @Test
    fun libraryReadsTakeADocumentedCodeUnderEveryOtherStatus() {
        val ignored = (STATUSES - SIGN_IN_STATUSES).filter { status ->
            val read = DOCUMENTED.map { code -> code to library(status, code) }
            read.forEach { (code, error) ->
                assertTrue("$status with code $code: $error", error == RemoteError.Subsonic(code) || error == RemoteError.Http(status))
            }
            read.any { (code, error) -> error != RemoteError.Subsonic(code) }
        }
        assertEquals("statuses under which a documented code does not decide", emptyList<Int>(), ignored)
    }

    // ---- no answer, and an answer that cannot be read

    @Test
    fun anAnswerThatCannotBeReadAndNoAnswerAreFailuresForTheLibrary() {
        answer = body(200, "not a Subsonic answer")
        assertEquals("unreadable", RemoteError.Malformed, libraryError())
        answer = body(200, "{}")
        libraryError() // no wrapper: a failure, whatever its kind
        answer = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()
        assertEquals("no answer", RemoteError.Network, libraryError())
    }

    // ---- the answers and the three readings

    private fun everyCase(codes: List<Int?>, check: (status: Int, code: Int?) -> Unit) {
        for (status in STATUSES) for (code in codes) check(status, code)
    }

    private fun body(status: Int, text: String) = MockResponse.Builder()
        .code(status)
        .addHeader("Content-Type", "application/json")
        .addHeader("Cache-Control", "no-store")
        .body(text)
        .build()

    private fun scripted(status: Int, code: Int?) = body(
        status,
        if (code == null) "gateway text"
        else """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"scripted"}}}""",
    )

    private fun read(status: Int, code: Int?): Response<ApiResponse> {
        answer = scripted(status, code)
        val response = subsonic.client().systemClient.ping().execute()
        assertEquals("the status of the answer", status, response.code())
        return response
    }

    private fun generalOf(status: Int, code: Int?) = ApiOutcomeClassifier.DEFAULT.classify(read(status, code))

    private fun evidenceOf(status: Int, code: Int?) = AnswerEvidenceClassifier.classify(read(status, code))

    private fun library(status: Int, code: Int?): RemoteError {
        answer = scripted(status, code)
        return libraryError()
    }

    private fun libraryError(): RemoteError = runBlocking {
        val result = remote().getAlbumListPage("newest", 20, 0, null)
        assertTrue("a failure, never a list: $result", result is RemoteResult.Failure)
        (result as RemoteResult.Failure).error
    }

    private fun general(code: Int): ApiOutcome = when (code) {
        10 -> ApiOutcome.MissingParameter
        20, 30 -> ApiOutcome.VersionMismatch(code)
        40 -> ApiOutcome.WrongCredentials
        41, 42 -> ApiOutcome.MethodRefused(code)
        43, 44 -> ApiOutcome.AuthConflict(code)
        50 -> ApiOutcome.NotAuthorized
        70 -> ApiOutcome.NotFound
        else -> ApiOutcome.ServerError(code, "scripted")
    }

    private fun evidence(code: Int): AnswerEvidence = when (code) {
        10 -> AnswerEvidence.MissingParameter(true)
        20, 30 -> AnswerEvidence.VersionMismatch(code, true)
        40, 41, 42, 44 -> AnswerEvidence.Authentication(true)
        50 -> AnswerEvidence.Authorization(true)
        70 -> AnswerEvidence.NotFound(true)
        else -> AnswerEvidence.ServerError(code, true)
    }

    private companion object {
        val DOCUMENTED = listOf(10, 20, 30, 40, 41, 42, 43, 44, 50, 60, 70)
        val SIGN_IN_STATUSES = listOf(401, 403)
        val STATUSES = listOf(400, 401, 403, 404, 408, 410, 429, 500, 501, 502, 503, 504)
    }
}
