package com.gesaracino.cithara.library.favorites

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * The like's sender keeps the server's classified answer instead of remapping it, so the outbox can
 * tell a conclusive refusal from an authentication answer or a failure that may pass. Real requests to a mock server.
 */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class FavoriteWriteSenderTest {
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    private fun failed(code: Int) =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"m"}}}""")

    private fun answerTo(response: MockResponse, star: Boolean = true): ApiOutcome = runBlocking {
        server.enqueue(response)
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        val changes = ServerChangeCounter()
        FavoriteWriteSender(OutboxWriteClient({ client }, { false }, { retrofit }, io), changes)
            .send("a", Favorite(5L, "song-1", null, null, star, "a"), changes.current("a"))
    }

    @Test fun aConclusiveSubsonicRefusalKeepsItsOwnMeaning() {
        assertEquals(ApiOutcome.NotAuthorized, answerTo(failed(50)))
        assertEquals(ApiOutcome.MissingParameter, answerTo(failed(10)))
        assertEquals(ApiOutcome.VersionMismatch(20), answerTo(failed(20)))
        assertEquals(ApiOutcome.VersionMismatch(30), answerTo(failed(30)))
        assertEquals(ApiOutcome.NotFound, answerTo(failed(70)))
        assertEquals(ApiOutcome.Ok, answerTo(json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")))
    }

    @Test fun aSignInAnswerStaysASignInAnswerWithItsCode() {
        assertEquals(ApiOutcome.WrongCredentials, answerTo(failed(40)))
        assertEquals(ApiOutcome.MethodRefused(41), answerTo(failed(41)))
        assertEquals(ApiOutcome.MethodRefused(42), answerTo(failed(42)))
        assertEquals(ApiOutcome.AuthConflict(44), answerTo(failed(44)))
        assertEquals(ApiOutcome.WrongCredentials, answerTo(json("", 401)))
    }

    @Test fun aSubsonic43OrABare403IsADurableRefusalNotASignInAnswer() {
        // The same refusals as every other kind of change, with the classified reason as the code.
        val o43 = answerTo(failed(43))
        assertEquals(ApiOutcome.AuthConflict(43), o43)
        assertEquals("SUBSONIC_43", FavoriteOutcomePolicy.definitiveRefusal(o43))
        val o403 = answerTo(json("", 403))
        assertEquals(ApiOutcome.Http(403), o403)
        assertEquals("HTTP_403", FavoriteOutcomePolicy.definitiveRefusal(o403))
    }

    @Test fun anAmbiguousOrTemporaryAnswerIsNeverAConclusiveRefusal() {
        // A generic error and an unknown code may pass: a failure with a budget, not a refusal.
        for (code in listOf(0, 7)) assertTrue("error $code", answerTo(failed(code)) is ApiOutcome.Network)
        assertTrue(answerTo(json("{}", 500)) is ApiOutcome.Network)
        assertEquals(ApiOutcome.Http(429), answerTo(json("", 429)))
    }

    @Test fun anExpiredTrialIsADurableRefusalWithItsCodeAsForEveryOtherKind() {
        val outcome = answerTo(failed(60))
        assertEquals(ApiOutcome.ServerError(60, null), outcome)
        assertEquals("SUBSONIC_60", FavoriteOutcomePolicy.definitiveRefusal(outcome))
    }

    @Test fun aLikeIsRefusedExactlyWhereTheGenericClassificationRefuses() {
        // One source: whatever the generic classification calls a refusal is a definitive refusal for a like (but 70, which removes the row).
        fun out(r: com.gesaracino.cithara.library.outbox.WriteResult) = FavoriteWriteSender.outcomeOf(r)
        val refused = { code: String -> com.gesaracino.cithara.library.outbox.WriteResult.Refused("r", code) }
        for (code in listOf("SUBSONIC_50", "SUBSONIC_10", "SUBSONIC_20", "SUBSONIC_30", "SUBSONIC_43", "SUBSONIC_60", "HTTP_403", "HTTP_400", "HTTP_413")) {
            assertEquals(code, FavoriteOutcomePolicy.definitiveRefusal(out(refused(code))))
        }
        assertEquals(null, FavoriteOutcomePolicy.definitiveRefusal(out(refused("SUBSONIC_70"))))
        // Sign-in and may-pass results are never refusals.
        for (result in listOf(
            com.gesaracino.cithara.library.outbox.WriteResult.AuthenticationRequired("r", "SUBSONIC_40"),
            com.gesaracino.cithara.library.outbox.WriteResult.AuthenticationRequired("r", "SUBSONIC_44"),
            com.gesaracino.cithara.library.outbox.WriteResult.AuthenticationRequired("r", "HTTP_401"),
            com.gesaracino.cithara.library.outbox.WriteResult.Retryable("r", "HTTP_429"),
            com.gesaracino.cithara.library.outbox.WriteResult.Retryable("r", "HTTP_421"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "HTTP_404"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "HTTP_410"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "HTTP_408"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "SUBSONIC_0"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "SUBSONIC_61"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "HTTP_500"),
            com.gesaracino.cithara.library.outbox.WriteResult.Uncertain("r", "NETWORK"),
        )) assertEquals("$result", null, FavoriteOutcomePolicy.definitiveRefusal(out(result)))
    }
}
