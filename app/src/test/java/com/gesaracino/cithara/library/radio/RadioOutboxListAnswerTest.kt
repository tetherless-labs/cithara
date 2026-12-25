@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.radio

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.ScriptedSubsonicServer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress

/**
 * A waiting radio change against every station list that cannot be used, before and after the change
 * is sent (V-08): it stays waiting or uncertain, nothing is sent for it again, and it is neither
 * confirmed nor put in conflict. The production outbox, list reader and write client against a mock
 * server and a real database; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class RadioOutboxListAnswerTest(private val form: Form) {

    enum class Form(val payload: String) {
        CONTAINER_MISSING(""),
        CONTAINER_NULL(""","internetRadioStations":null"""),
        CONTAINER_ARRAY(""","internetRadioStations":[]"""),
        CONTAINER_TEXT(""","internetRadioStations":"none""""),
        LIST_NULL(""","internetRadioStations":{"internetRadioStation":null}"""),
        STATION_WITHOUT_ID(""","internetRadioStations":{"internetRadioStation":[{"name":"Saved","streamUrl":"http://s/a1"}]}"""),
        STATION_WITHOUT_NAME(""","internetRadioStations":{"internetRadioStation":[{"id":"a1","streamUrl":"http://s/a1"}]}"""),
        STATION_WITHOUT_ADDRESS(""","internetRadioStations":{"internetRadioStation":[{"id":"a1","name":"Saved"}]}"""),

        /** The HTTP cache holds a list, and the server cannot be reached. */
        STORED_LIST(""),
    }

    private val fixture = RadioOutboxFixture()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(fixture.mock, serverId = RadioOutboxFixture.SERVER)

    @Before
    fun setUp() = fixture.start(subsonic)

    @After
    fun tearDown() = fixture.stop()

    private fun serveTheUnusableList() {
        if (form == Form.STORED_LIST) fixture.storedListAndNoServer() else fixture.list { fixture.ok(form.payload) }
    }

    private val reason = if (form == Form.STORED_LIST) RadioDeliveryReason.UNREACHABLE else RadioDeliveryReason.SERVER_PROBLEM

    private fun assertWaitsUnsent(change: String) {
        serveTheUnusableList()
        val rows = fixture.cacheRows()

        fixture.deliver()

        val row = fixture.row()
        assertNotNull("$form $change: the change is not done", row)
        assertEquals("$form $change: it waits to be tried again", OutboxProcessor.RETRY, row!!.state)
        assertEquals("$form $change", reason, fixture.payload("reason"))
        assertEquals("$form $change: nothing is written", emptyList<String>(), fixture.writes())
        assertEquals("$form $change: the saved stations", rows, fixture.cacheRows())
        assertFalse("$form $change: the list is not recorded as supported", fixture.listSupported())
    }

    @Test
    fun aWaitingCreationIsNotSent() {
        fixture.create()

        assertWaitsUnsent("create")
    }

    @Test
    fun aWaitingUpdateIsNeitherSentNorAConflict() {
        fixture.update()

        assertWaitsUnsent("update")
    }

    @Test
    fun aWaitingDeletionIsNeitherSentNorDone() {
        fixture.delete()

        assertWaitsUnsent("delete")
    }

    private fun assertStaysUncertain(created: MockResponse) {
        fixture.create()
        // The list is empty before the request; from the request on it cannot be used.
        fixture.list { fixture.ok(RadioOutboxFixture.EMPTY) }
        fixture.server.on("createInternetRadioStation") {
            serveTheUnusableList()
            created
        }

        fixture.deliver()

        assertEquals("$form: the outcome is unknown", OutboxProcessor.UNCERTAIN, fixture.row()!!.state)
        assertNull("$form: no candidate", fixture.payload("candidateId"))

        fixture.deliver() // the next pass reconciles with the same kind of list

        assertEquals("$form", OutboxProcessor.UNCERTAIN, fixture.row()!!.state)
        assertNull("$form: no candidate", fixture.payload("candidateId"))
        assertEquals("$form: sent once", listOf("createInternetRadioStation"), fixture.writes())
    }

    @Test
    fun aSentCreationWhoseListCannotBeUsedStaysUncertain() {
        assertStaysUncertain(fixture.ok(""))
    }

    @Test
    fun aCreationWhoseAnswerWasLostStaysUncertain() {
        assertStaysUncertain(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build())
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases() = Form.values().map { arrayOf<Any>(it) }
    }
}

/** The controls of V-08: a list that is really empty, and one that holds the new station. */
@RunWith(RobolectricTestRunner::class)
class RadioOutboxEmptyListTest {
    private val fixture = RadioOutboxFixture()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(fixture.mock, serverId = RadioOutboxFixture.SERVER)

    @Before
    fun setUp() {
        fixture.start(subsonic)
        fixture.list { fixture.ok(RadioOutboxFixture.EMPTY) }
    }

    @After
    fun tearDown() = fixture.stop()

    @Test
    fun aDeletionIsDoneWithoutAWrite() {
        fixture.delete()

        fixture.deliver()

        assertNull(fixture.row())
        assertEquals(emptyList<String>(), fixture.writes())
        assertEquals(emptyList<String>(), fixture.cacheRows())
        assertTrue("a real list is recorded as supported", fixture.listSupported())
    }

    @Test
    fun anUpdateOfAStationThatIsGoneIsAConflict() {
        fixture.update()

        fixture.deliver()

        assertEquals("conflict", fixture.row()!!.state)
        assertEquals(emptyList<String>(), fixture.writes())
    }

    @Test
    fun aCreationIsSentOnce() {
        fixture.create()
        fixture.server.on("createInternetRadioStation") { fixture.ok("") }

        fixture.deliver()
        fixture.deliver()

        assertEquals(listOf("createInternetRadioStation"), fixture.writes())
        assertEquals(OutboxProcessor.UNCERTAIN, fixture.row()!!.state)
    }

    @Test
    fun aListWithTheNewStationConfirmsTheCreation() {
        fixture.create()
        fixture.server.on("createInternetRadioStation") {
            fixture.list { fixture.ok(RadioOutboxFixture.WITH_THE_NEW_STATION) }
            fixture.ok("")
        }

        fixture.deliver()

        assertNull(fixture.row())
        assertEquals(listOf("createInternetRadioStation"), fixture.writes())
        assertEquals(listOf("a1:Saved", "n1:New"), fixture.cacheRows())
    }
}

/** One server with one saved station, and the production radio outbox over it. */
internal class RadioOutboxFixture {
    val mock = MockWebServer()
    val server = ScriptedSubsonicServer()

    private lateinit var db: AppDatabase
    private lateinit var profiles: ServerProfileStore
    private lateinit var factory: LibraryRemoteDataSourceFactory
    private lateinit var radio: RadioOutbox
    private lateinit var processor: OutboxProcessor
    private val changes = ServerChangeCounter()
    private var clock = System.currentTimeMillis()

    fun start(subsonic: SubsonicClientRule) {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mock.dispatcher = server
        db = TestDatabases.inMemory(App.getContext())
        db.serverDao().insert(subsonic.server())
        db.internetRadioStationDao()
            .insertFor(SERVER, InternetRadioStationCache(id = "a1", name = "Saved", streamUrl = "http://s/a1"))
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        profiles = ServerProfileStore(FakeSharedPreferences())
        val capabilities = OperationCapabilities(profiles, { SERVER }, managed = RadioCapabilities.OPERATIONS)
        val reader = RadioSnapshotReader(factory) { capabilities }
        val writer = OutboxWriteClient(factory)
        radio = RadioOutbox(db, changes, reader::read, writer::send, { false }, { capabilities }, writer::sendAnswer)
        processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(radio), clock = { clock })
    }

    fun stop() {
        db.close()
        mock.shutdown()
    }

    fun listSupported() = profiles.get(SERVER).supportedOperations.containsKey(RadioCapabilities.LIST)

    fun ok(payload: String, cacheControl: String? = null) = okAnswer(payload, cacheControl)

    fun list(answer: () -> MockResponse) = server.on("getInternetRadioStations") { answer() }

    fun storedListAndNoServer() {
        connectivity(true)
        list { ok(WITH_THE_NEW_STATION, "max-age=86400") }
        runBlocking { factory.clientForServer(SERVER)!! }.internetRadioClient.getInternetRadioStations().execute()
        list { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }
        connectivity(false)
    }

    fun create() = runBlocking { assertNotNull(radio.create(SERVER, changes.current(SERVER), "New", "http://s/n1", null)) }

    fun update() = runBlocking { check(radio.edit(SERVER, changes.current(SERVER), "a1", "Edited", "http://s/a1", null)) }

    fun delete() = runBlocking { check(radio.delete(SERVER, changes.current(SERVER), "a1")) }

    /** One pass of the outbox, after any backoff. */
    fun deliver() {
        clock += 3_600_000
        runBlocking { processor.run(SERVER) }
    }

    fun row() = runBlocking { db.outboxDao().forServer(SERVER).singleOrNull { it.kind == RadioOutbox.KIND } }

    fun payload(member: String): String? =
        JsonParser.parseString(row()!!.payload).asJsonObject.get(member)?.takeUnless { it.isJsonNull }?.asString

    /** The operations that were not reads of the list, in order. */
    fun writes() = server.operations.filter { it != "getInternetRadioStations" }

    fun cacheRows() = db.internetRadioStationDao().getAll(SERVER).map { "${it.id}:${it.name}" }.sorted()

    private fun connectivity(online: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertEquals(online, CacheUtil.isConnected())
    }

    companion object {
        const val SERVER = "srv-radio-outbox-form"
        const val EMPTY = ""","internetRadioStations":{}"""
        const val WITH_THE_NEW_STATION = ""","internetRadioStations":{"internetRadioStation":[""" +
            """{"id":"a1","name":"Saved","streamUrl":"http://s/a1"},{"id":"n1","name":"New","streamUrl":"http://s/n1"}]}"""
    }
}
