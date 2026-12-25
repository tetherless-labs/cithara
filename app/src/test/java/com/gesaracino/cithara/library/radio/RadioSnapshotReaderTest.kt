package com.gesaracino.cithara.library.radio

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.profile.UnsupportedOperation
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy
import java.net.InetAddress

/**
 * The list read that comes before every radio write. Only the documented API version (or a documented server limit)
 * says a server has no internet radio; an answer that merely looks like it never does, and is never remembered.
 * The bodies are the servers' own: Ampache's generic error 0 "Error creating response." and LMS 3.82.0's error 0
 * "Not implemented".
 */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class RadioSnapshotReaderTest {
    private val serverId = "radio-reader-test"
    private val remote = MockWebServer()
    private val lmsNotImplemented = """{"subsonic-response":{"openSubsonic":true,"serverVersion":"v3.82.0","status":"failed","type":"lms","version":"1.16.1","error":{"code":0,"message":"Not implemented"}}}"""
    private val ampacheError = """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"ampache","serverVersion":"8.4.0","openSubsonic":true,"error":{"code":0,"message":"Error creating response.","helpUrl":"https://host.invalid/api/subsonic"}}}"""
    private val ok = """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"Jazz","streamUrl":"http://stream.test/jazz"}]}}}"""

    @Before fun start() { remote.start(InetAddress.getByName("127.0.0.1"), 0); ServerProfileStore().remove(serverId) }
    @After fun stop() { ServerProfileStore().remove(serverId); remote.close() }

    private fun reader(capabilities: (String) -> OperationCapabilities = { RadioCapabilities.forServer(it) }): RadioSnapshotReader {
        val row = Server(serverId, "reader", "user", "secret", "http://127.0.0.1:${remote.port}", 0, false, null)
        val dao = Proxy.newProxyInstance(ServerDao::class.java.classLoader, arrayOf(ServerDao::class.java)) { _, method, _ ->
            if (method.name == "getById") row else throw UnsupportedOperationException(method.name)
        } as ServerDao
        return RadioSnapshotReader(LibraryRemoteDataSourceFactory(dao), capabilities)
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun text(code: Int, body: String = "") =
        MockResponse.Builder().code(code).addHeader("Content-Type", "text/plain").body(body).build()

    private fun profile() = ServerProfileStore().get(serverId)
    private fun listState() = RadioCapabilities.forServer(serverId).state(RadioCapabilities.LIST)
    private fun nothingIsStored() {
        assertTrue(profile().unsupportedOperations.isEmpty())
        assertTrue(profile().supportedOperations.isEmpty())
        assertEquals(CapabilityState.UNKNOWN, listState())
    }

    private fun assertRead(expected: RadioRead, vararg answers: MockResponse) = runBlocking {
        answers.forEach { remote.enqueue(it) }
        assertEquals(expected, reader().read(serverId))
        nothingIsStored()
    }

    @Test fun anOkAnswerIsFreshAndTheListIsRememberedAsSupported() = runBlocking {
        remote.enqueue(json(ok))
        assertEquals(RadioRead.Fresh(listOf(RadioStationValue("r1", "Jazz", "http://stream.test/jazz", null))), reader().read(serverId))
        assertEquals(CapabilityState.SUPPORTED, listState())
        assertEquals(setOf(RadioCapabilities.LIST), profile().supportedOperations.keys)
    }

    /** The read before a write takes a live answer only: nothing from the HTTP cache, and nothing kept in it. */
    @Test fun theListIsAskedWithNoCacheAndNoStore() = runBlocking {
        remote.enqueue(json(ok))
        reader().read(serverId)
        assertEquals("no-cache, no-store", remote.takeRequest().headers["Cache-Control"])
    }

    @Test fun ampachesErrorZeroIsAServerProblemAndNothingIsStored() =
        assertRead(RadioRead.ServerProblem, json(ampacheError))

    @Test fun lmsErrorZeroNotImplementedIsAServerProblemAndNothingIsStored() = runBlocking {
        assertRead(RadioRead.ServerProblem, json(lmsNotImplemented))
        // And it is asked again: nothing was remembered.
        remote.enqueue(json(lmsNotImplemented))
        assertEquals(RadioRead.ServerProblem, reader().read(serverId))
        assertEquals(2, remote.requestCount)
    }

    @Test fun aMissingRouteWithoutASubsonicBodyIsAServerProblem() {
        for (status in listOf(404, 410, 501)) {
            assertRead(RadioRead.ServerProblem, text(status, "Not found"))
        }
    }

    @Test fun aMissingRouteWithASubsonicBodyIsAServerProblem() {
        for (status in listOf(404, 410, 501)) {
            assertRead(RadioRead.ServerProblem, json(lmsNotImplemented, status))
        }
    }

    @Test fun aServerErrorIsAServerProblem() {
        assertRead(RadioRead.ServerProblem, text(503, "Service Unavailable"))
        assertRead(RadioRead.ServerProblem, text(500))
    }

    private fun failed(code: Int, status: Int = 200) =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""", status)

    @Test fun otherSubsonicErrorsAreServerProblems() {
        // "Not found" of a list and a code without a documented meaning may pass.
        for (code in listOf(70, 75)) assertRead(RadioRead.ServerProblem, failed(code))
    }

    /** What a new attempt cannot change: the same answer would come back. */
    @Test fun aRefusalOfTheListIsRefused() {
        for (code in listOf(10, 20, 30, 43, 60)) assertRead(RadioRead.Refused, failed(code))
        for (status in listOf(400, 403, 413)) assertRead(RadioRead.Refused, text(status, "no"))
        assertRead(RadioRead.Refused, failed(0, 403))
        assertRead(RadioRead.Refused, failed(60, 403))
        assertRead(RadioRead.NotAuthorized, failed(50, 403))
        assertRead(RadioRead.Authentication, failed(40, 403))
    }

    @Test fun anUnhandledOrUnclearAnswerToTheListIsAServerProblem() {
        // The HTTP client asks a read once more after a 408.
        assertRead(RadioRead.ServerProblem, text(408, "later"), text(408, "later"))
        for (status in listOf(421, 425, 429)) assertRead(RadioRead.ServerProblem, text(status, "later"))
    }

    @Test fun anAnswerThatIsNotASubsonicAnswerIsAServerProblem() =
        assertRead(RadioRead.ServerProblem, json("{}"))

    @Test fun anOkAnswerWithUnusableStationsIsAServerProblem() = runBlocking {
        fun list(vararg items: String) = json("""{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[${items.joinToString(",")}]}}}""")
        for (answer in listOf(
            list("""{"name":"A","streamUrl":"http://s/a"}"""),
            list("""{"id":"1","streamUrl":"http://s/a"}"""),
            list("""{"id":"1","name":"A"}"""),
            list("""{"id":"1","name":"A","streamUrl":"http://s/a"}""", """{"id":"1","name":"B","streamUrl":"http://s/b"}"""),
        )) {
            remote.enqueue(answer)
            assertEquals(RadioRead.ServerProblem, reader().read(serverId))
        }
    }

    @Test fun aFailureToReachTheServerIsUnavailableAndNothingIsStored() =
        assertRead(RadioRead.Unavailable, *Array(4) { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build() })

    @Test fun anAuthenticationRefusalIsAuthentication() {
        assertRead(RadioRead.Authentication, text(401))
        assertRead(RadioRead.Authentication, json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}"""))
    }

    @Test fun error50IsNotAuthorized() =
        assertRead(RadioRead.NotAuthorized, json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"not authorized"}}}"""))

    @Test fun aServerWhoseApiPredatesTheListIsUnsupportedWithoutAnyRequest() = runBlocking {
        ServerProfileStore().put(serverId, ServerProfile(apiVersion = "1.8.0"))
        assertEquals(RadioRead.Unsupported, reader().read(serverId))
        assertEquals(0, remote.requestCount)
    }

    @Test fun aDocumentedLimitOfTheServerIsUnsupportedWithoutAnyRequest() = runBlocking {
        val declared = { id: String ->
            OperationCapabilities(ServerProfileStore(), { id }, managed = RadioCapabilities.OPERATIONS,
                declarations = { _, operation -> operation == RadioCapabilities.LIST })
        }
        assertEquals(RadioRead.Unsupported, reader(declared).read(serverId))
        assertEquals(0, remote.requestCount)
    }

    @Test fun aLegacyRecordOfTheListIsIgnoredAndRemoved() = runBlocking {
        ServerProfileStore().put(serverId, ServerProfile(unsupportedOperations =
            mapOf(RadioCapabilities.LIST to UnsupportedOperation(System.currentTimeMillis()))))
        remote.enqueue(json(ok))
        assertTrue(reader().read(serverId) is RadioRead.Fresh)
        assertEquals(1, remote.requestCount)
        assertTrue(profile().unsupportedOperations.isEmpty())
    }

    @Test fun aSupportedListFollowedByAMissingRouteStaysSupported() = runBlocking {
        remote.enqueue(json(ok))
        reader().read(serverId)
        remote.enqueue(text(404))
        assertEquals(RadioRead.ServerProblem, reader().read(serverId))
        assertEquals(CapabilityState.SUPPORTED, listState())
    }
}
