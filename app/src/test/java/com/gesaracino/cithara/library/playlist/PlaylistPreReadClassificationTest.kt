package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * The playlist pre-reads (the fresh read before a track write, the list read before a create) are
 * classified by what the server said, not always retried: error 50 is a refusal and error 40 (or 44) a sign-in, neither
 * is sent again by itself; a failure that may pass (error 0, a server fault) is retried with the backoff.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistPreReadClassificationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    private val signIns = mutableListOf<String>()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()
    private fun failed(code: Int) = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""").build()

    private fun outboxOver(db: AppDatabase, changes: ServerChangeCounter): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io,
            { signIns += it }) { 100L }
    }

    /** A queued track replacement (its fresh read comes first), and the state its row ends in after [code] on that read. */
    private fun trackReadFails(code: Int): Pair<String, Int> = trackReadAnswered(failed(code))

    private fun trackReadAnswered(answer: MockResponse): Pair<String, Int> {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = listOf(Child("x"))
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, base)
            val changes = ServerChangeCounter(); val outbox = outboxOver(db, changes)
            return runBlocking {
                check(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", base, emptyList(), emptyList(), null))
                server.enqueue(answer)
                outbox.run("a")
                // A second pass: a refusal or a sign-in is not sent again by itself.
                outbox.run("a")
                db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state to server.requestCount
            }
        } finally { db.close() }
    }

    @Test fun aPermissionRefusalOnTheFreshReadIsARefusalSentOnce() {
        assertEquals("refused" to 1, trackReadFails(50))
    }

    @Test fun conflictingAuthenticationParametersOnTheReadAreARefusal() {
        assertEquals("refused" to 1, trackReadFails(43))
    }

    @Test fun invalidCredentialsOnTheReadWaitForASignInAndAreNotRetried() {
        assertEquals("auth" to 1, trackReadFails(40))
        assertEquals(listOf("a"), signIns)
    }

    @Test fun anInvalidApiKeyOnTheReadWaitsForASignIn() {
        assertEquals("auth" to 1, trackReadFails(44))
    }

    @Test fun aGenericFailureOnTheReadIsStillRetriedWithBackoff() {
        // Retried later (the second pass finds it not yet due): one request only.
        assertEquals("retry" to 1, trackReadFails(0))
    }

    @Test fun aMissingRouteOnTheReadIsRetriedNotRefused() {
        // A 404 without a Subsonic body may be a proxy's: nothing was written, so the change is retried (not a refusal that only Discard clears).
        assertEquals("retry" to 1, trackReadAnswered(MockResponse.Builder().code(404).body("not found").build()))
        for (status in listOf(404, 410, 501)) {
            assertEquals("$status", WriteResult.Retryable("r", "READ_FAILED"), OutboxWriteClient.classifyPreRead("r", ApiOutcome.Http(status)))
        }
        // A sent write answered 404, 410, 501 or error 0 may have been applied.
        for (status in listOf(404, 410, 501)) {
            assertEquals("$status", WriteResult.Uncertain("r", "HTTP_$status"), OutboxWriteClient.classify("r", ApiOutcome.Http(status)))
        }
        assertEquals(WriteResult.Uncertain("r", "SUBSONIC_0"), OutboxWriteClient.classify("r", ApiOutcome.ServerError(0, "Not implemented")))
        assertEquals(WriteResult.Retryable("r", "READ_FAILED"), OutboxWriteClient.classifyPreRead("r", ApiOutcome.ServerError(0, "Not implemented")))
    }

    @Test fun aPermissionRefusalOnTheListReadBeforeACreateIsARefusalSentOnce() {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            val changes = ServerChangeCounter(); val outbox = outboxOver(db, changes)
            runBlocking {
                val id = outbox.enqueueCreate("a", changes.current("a"), "New", listOf("s1"))!!
                server.enqueue(failed(50))
                outbox.run("a")
                outbox.run("a")
                assertEquals("refused", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single().state)
                assertEquals(1, server.requestCount)
            }
        } finally { db.close() }
    }
}
