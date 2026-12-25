@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.PreparedWriteAnswer
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * One table for a refused or failed write: the classification every write uses, the evidence the radio features read
 * from the same answer, and what the radio outbox stores for it, cell by cell over HTTP statuses and Subsonic codes.
 */
@RunWith(AndroidJUnit4::class)
class RadioClassificationAgreementTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Volatile private var status = 200
    @Volatile private var code: Int? = null

    @Before fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.pathSegments.last() == "getInternetRadioStations") return json(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"original","streamUrl":"https://stream.test"}]}}}""", 200)
                val failed = code?.let {
                    """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$it,"message":"x"}}}"""
                }
                return if (failed != null) json(failed, status)
                else MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After fun tearDown() = mock.shutdown()

    private fun json(body: String, status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    /** The one table: a code with a documented meaning decides, whatever the status; otherwise the status does. */
    private fun expected(status: Int, code: Int?): WriteResult = when (code) {
        41 -> WriteResult.AuthenticationRequired(REVISION, "SUBSONIC_41")
        43, 50, 60 -> WriteResult.Refused(REVISION, "SUBSONIC_$code")
        else -> when (status) {
            401 -> WriteResult.AuthenticationRequired(REVISION, "HTTP_401")
            404, 501 -> WriteResult.Uncertain(REVISION, "HTTP_$status")
            421, 425, 429 -> WriteResult.Retryable(REVISION, "HTTP_$status")
            else -> WriteResult.Refused(REVISION, "HTTP_$status")
        }
    }

    private val statuses = listOf(401, 403, 404, 501, 400, 409, 413, 421, 425, 429)
    private val codes = listOf(null, 0, 1, 7, 41, 43, 50, 60, 75)

    /** What the radio outbox does with one cell: the row's state and reason. */
    private fun radio(newStation: Boolean): Pair<String, String?> = runBlocking {
        val db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        try {
            db.serverDao().insertNew(Server("a", "a", "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
            db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://stream.test"))
            val changes = ServerChangeCounter()
            val factory = LibraryRemoteDataSourceFactory(db.serverDao())
            val outbox = RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
            val key = if (newStation) outbox.create("a", 0, "new", "https://new.test", null)!!
            else "r1".also { check(outbox.edit("a", 0, "r1", "edited", "https://stream.test", null)) }
            OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
            val shown = outbox.overlay("a", emptyList()).single { it.pendingKey == key }
            db.outboxDao().get("a", "radio:$key")!!.state to shown.pendingReason
        } finally {
            db.close()
        }
    }

    private fun answer(): PreparedWriteAnswer = runBlocking {
        val db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        try {
            db.serverDao().insertNew(Server("a", "a", "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
            OutboxWriteClient(LibraryRemoteDataSourceFactory(db.serverDao()))
                .sendAnswer("a", REVISION, WriteOperation.UPDATE_INTERNET_RADIO_STATION, listOf("id" to "r1"))
        } finally {
            db.close()
        }
    }

    @Test fun bothClassifiersAndTheRadioOutboxAgreeInEveryCell() {
        val wrong = mutableListOf<String>()
        fun expect(what: String, want: Any?, got: Any?) { if (want != got) wrong += "$what: expected $want but was $got" }
        for (s in statuses) for (c in codes) {
            status = s
            code = c
            val cell = "HTTP $s, code $c"
            val table = expected(s, c)
            val answer = answer()
            expect("$cell, write", table, answer.result)
            expect("$cell, evidence says sign-in", table is WriteResult.AuthenticationRequired, answer.evidence is AnswerEvidence.Authentication)
            expect("$cell, evidence says permission", table.code == "SUBSONIC_50", answer.evidence is AnswerEvidence.Authorization)

            val state = when (table) {
                is WriteResult.AuthenticationRequired -> OutboxProcessor.AUTH to RadioDeliveryReason.AUTHENTICATION_AFTER_SEND
                is WriteResult.Refused -> OutboxProcessor.REFUSED to
                    (if (table.code == "SUBSONIC_50") RadioDeliveryReason.PERMISSION_AFTER_SEND else RadioDeliveryReason.REFUSED_AFTER_SEND)
                is WriteResult.Retryable -> OutboxProcessor.RETRY to RadioDeliveryReason.SERVER_PROBLEM
                else -> OutboxProcessor.UNCERTAIN to null
            }
            expect("$cell, station edit", state, radio(newStation = false))
            // The exceptions of a new station: an unexplained 403 does not say whether it was created, and 429 stays unknown.
            val created = if (table.code == "HTTP_403" || table.code == "HTTP_429") OutboxProcessor.UNCERTAIN to null else state
            expect("$cell, new station", created, radio(newStation = true))
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    private companion object {
        const val REVISION = "revision-1"
    }
}
