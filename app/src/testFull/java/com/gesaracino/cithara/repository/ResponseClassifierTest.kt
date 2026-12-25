package com.gesaracino.cithara.repository

import android.content.Context
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response
import com.gesaracino.cithara.subsonic.models.Error as SubsonicError

/** A list the server left out of a successful answer is empty, and only a real failure is an error. */
@RunWith(AndroidJUnit4::class)
class ResponseClassifierTest {
    private fun answer(status: String, errorCode: Int? = null, errorMessage: String? = null): Response<ApiResponse> {
        val body = ApiResponse().apply {
            subsonicResponse = SubsonicResponse().apply {
                this.status = status
                if (errorCode != null) {
                    error = SubsonicError().apply {
                        code = errorCode
                        message = errorMessage
                    }
                }
            }
        }
        return Response.success(body)
    }

    @Test
    fun okAnswerIsNotAFailure() {
        assertNull(ResponseClassifier.classify(answer(ResponseStatus.OK)))
    }

    @Test
    fun okAnswerWithNothingInItIsAnEmptyList() {
        val result = ResponseClassifier.emptyOrError(answer(ResponseStatus.OK))

        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        assertTrue(result.value!!.isEmpty())
    }

    @Test
    fun httpErrorIsAnIoError() {
        val response = Response.error<ApiResponse>(500, "".toResponseBody("text/plain".toMediaType()))

        val error = ResponseClassifier.classify(response)

        assertNotNull(error)
        assertEquals(SessionError.ERROR_IO, error!!.code)
        assertEquals(SessionError.ERROR_IO, ResponseClassifier.emptyOrError(response).resultCode)
    }

    @Test
    fun missingBodyIsAnIoError() {
        val error = ResponseClassifier.classify(Response.success<ApiResponse>(null))

        assertEquals(SessionError.ERROR_IO, error!!.code)
    }

    @Test
    fun subsonicFailureThatIsNotAboutCredentialsIsAnIoError() {
        val response = answer(ResponseStatus.FAILED, errorCode = 70, errorMessage = "Data not found")

        val error = ResponseClassifier.classify(response)

        assertEquals(SessionError.ERROR_IO, error!!.code)
        assertEquals("Data not found", error.message)
        assertEquals(SessionError.ERROR_IO, ResponseClassifier.emptyOrError(response).resultCode)
    }

    @Test
    fun subsonicFailureWithoutAnErrorIsAnIoError() {
        assertEquals(SessionError.ERROR_IO, ResponseClassifier.classify(answer(ResponseStatus.FAILED))!!.code)
    }

    @Test
    fun answerWithoutASubsonicResponseIsAnIoError() {
        // what the body holds when "subsonic-response" is missing: the default, which is a failure
        val response = Response.success(ApiResponse())

        assertEquals(SessionError.ERROR_IO, ResponseClassifier.classify(response)!!.code)
    }

    @Test
    fun wrongCredentialsAreAnAuthenticationFailure() {
        val response = answer(ResponseStatus.FAILED, errorCode = 40, errorMessage = "Wrong username or password")

        val result = ResponseClassifier.emptyOrError(response)

        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, result.resultCode)
        assertEquals("Wrong username or password", result.sessionError!!.message)
    }

    @Test
    fun errors40To42And44AreAuthenticationFailures() {
        for (code in listOf(40, 41, 42, 44)) {
            val error = ResponseClassifier.classify(answer(ResponseStatus.FAILED, errorCode = code))
            assertEquals("code $code", SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, error!!.code)
        }
    }

    @Test
    fun errorsAround40To44AreNotAuthenticationFailures() {
        for (code in listOf(10, 39, 43, 45, 50, 70)) {
            val error = ResponseClassifier.classify(answer(ResponseStatus.FAILED, errorCode = code))
            assertEquals("code $code", SessionError.ERROR_IO, error!!.code)
        }
    }

    @Test
    fun errors41And42SayTheServerDoesNotSupportTokenSignIn() {
        val text = ApplicationProvider.getApplicationContext<Context>().getString(R.string.signin_token_refused)
        for (code in listOf(41, 42)) {
            val error = ResponseClassifier.classify(answer(ResponseStatus.FAILED, errorCode = code, errorMessage = "server's own words"))
            assertEquals("code $code", text, error!!.message)
        }
    }

    @Test
    fun errors40And43And44KeepTheServersMessage() {
        for (code in listOf(40, 43, 44)) {
            val error = ResponseClassifier.classify(answer(ResponseStatus.FAILED, errorCode = code, errorMessage = "server's own words"))
            assertEquals("code $code", "server's own words", error!!.message)
        }
    }
}
