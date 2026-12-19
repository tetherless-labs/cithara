package com.gesaracino.cithara.subsonic.capability

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.profile.SupportedOperation
import com.gesaracino.cithara.subsonic.profile.UnsupportedOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationCapabilitiesTest {
    private lateinit var prefs: SharedPreferences
    private lateinit var store: ServerProfileStore
    private var now = 1_700_000_000_000L
    private var active: String? = "srv-a"
    private var declared: (ServerProfile, String) -> Boolean = { _, _ -> false }

    private val managed = setOf("getInternetRadioStations", "createInternetRadioStation")
    private val caps: OperationCapabilities
        get() = OperationCapabilities(store, { active }, { now }, managed) { p, o -> declared(p, o) }

    private val read = "getInternetRadioStations"
    private val write = "createInternetRadioStation"

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        prefs = context.getSharedPreferences(ServerProfileStore.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = ServerProfileStore(prefs)
        now = 1_700_000_000_000L
        active = "srv-a"
        declared = { _, _ -> false }
    }

    @Test
    fun nothingKnownIsUnknown() {
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
    }

    @Test
    fun okMakesItSupportedAndOnlyForThatOperation() {
        caps.record(read, AnswerEvidence.Ok)
        assertEquals(CapabilityState.SUPPORTED, caps.state(read))
        assertEquals(CapabilityState.SUPPORTED, caps.state("$read.view"))
        // Nothing is inferred from a read to a write.
        assertEquals(CapabilityState.UNKNOWN, caps.state(write))
        assertEquals(SupportedOperation(now, null), store.get("srv-a").supportedOperations.getValue(read))
    }

    @Test
    fun everyOtherEvidenceStoresNothing() {
        val others = listOf(
            AnswerEvidence.CacheOnly, AnswerEvidence.NoRoute(404), AnswerEvidence.NoRoute(501), AnswerEvidence.HttpError(500),
            AnswerEvidence.Authentication(true), AnswerEvidence.Authorization(true), AnswerEvidence.MissingParameter(true),
            AnswerEvidence.VersionMismatch(20, true), AnswerEvidence.NotFound(true), AnswerEvidence.ServerError(0, true),
            AnswerEvidence.Malformed, AnswerEvidence.Network,
        )
        for (e in others) {
            caps.record(read, e)
            assertEquals(e.toString(), CapabilityState.UNKNOWN, caps.state(read))
        }
        assertTrue(store.get("srv-a").supportedOperations.isEmpty())
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun aFailureAfterOkKeepsSupported() {
        caps.record(read, AnswerEvidence.Ok)
        caps.record(read, AnswerEvidence.ServerError(0, true))
        caps.record(read, AnswerEvidence.NoRoute(404))
        caps.record(read, AnswerEvidence.Network)
        assertEquals(CapabilityState.SUPPORTED, caps.state(read))
    }

    @Test
    fun aServerVersionChangeStopsTheRecordCountingAndPrunesIt() {
        store.put("srv-a", ServerProfile(serverVersion = "1.0"))
        caps.record(read, AnswerEvidence.Ok)
        assertEquals(CapabilityState.SUPPORTED, caps.state(read))

        store.update("srv-a") { it.copy(serverVersion = "1.1") }
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
        assertTrue(store.get("srv-a").supportedOperations.isEmpty())
    }

    @Test
    fun anUnknownVersionThatBecomesKnownIsAChange() {
        caps.record(read, AnswerEvidence.Ok)
        store.update("srv-a") { it.copy(serverVersion = "2.0") }
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
    }

    @Test
    fun aWriteAlsoPrunesStaleRecords() {
        store.put("srv-a", ServerProfile(serverVersion = "1.0"))
        caps.record(read, AnswerEvidence.Ok)
        store.update("srv-a") { it.copy(serverVersion = "1.1") }
        caps.record(write, AnswerEvidence.Ok)
        assertEquals(setOf(write), store.get("srv-a").supportedOperations.keys)
    }

    @Test
    fun serversAreIsolated() {
        caps.record(read, AnswerEvidence.Ok)
        active = "srv-b"
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
        caps.record(write, AnswerEvidence.Ok)
        active = "srv-a"
        assertEquals(CapabilityState.UNKNOWN, caps.state(write))
        assertEquals(CapabilityState.SUPPORTED, caps.state(read))
    }

    @Test
    fun anOlderApiVersionIsNotSupported() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0"))
        assertEquals(CapabilityState.NOT_SUPPORTED, caps.state(write))
        // The read exists since 1.9.0.
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
        store.put("srv-a", ServerProfile(apiVersion = "1.16.1"))
        assertEquals(CapabilityState.UNKNOWN, caps.state(write))
    }

    @Test
    fun anApiVersionNeverGivesSupported() {
        store.put("srv-a", ServerProfile(apiVersion = "1.16.1"))
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
    }

    @Test
    fun aDeclarationIsNotSupported() {
        declared = { _, o -> o == read }
        assertEquals(CapabilityState.NOT_SUPPORTED, caps.state(read))
        assertEquals(CapabilityState.UNKNOWN, caps.state(write))
    }

    @Test
    fun supportedBeatsNotSupported() {
        caps.record(read, AnswerEvidence.Ok)
        declared = { _, _ -> true }
        store.update("srv-a") { it.copy(apiVersion = "1.0.0") }
        assertEquals(CapabilityState.SUPPORTED, caps.state(read))
        assertEquals(CapabilityState.NOT_SUPPORTED, caps.state(write))
    }

    @Test
    fun legacyUnsupportedRecordsOfManagedOperationsAreIgnoredAndRemoved() {
        store.put(
            "srv-a",
            ServerProfile(
                unsupportedOperations = mapOf(
                    read to UnsupportedOperation(now, null),
                    "getPodcasts" to UnsupportedOperation(now, null),
                ),
            ),
        )
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
        assertEquals(setOf("getPodcasts"), store.get("srv-a").unsupportedOperations.keys)
    }

    @Test
    fun legacyRecordsAreAlsoRemovedByAWrite() {
        store.put("srv-a", ServerProfile(unsupportedOperations = mapOf(write to UnsupportedOperation(now, null))))
        caps.record(read, AnswerEvidence.Ok)
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
        assertEquals(CapabilityState.SUPPORTED, caps.state(read))
    }

    @Test
    fun unmanagedOrBlankOrUnknownServerIsUnknownAndNothingIsStored() {
        caps.record("getPodcasts", AnswerEvidence.Ok)
        assertEquals(CapabilityState.UNKNOWN, caps.state("getPodcasts"))
        caps.record("  ", AnswerEvidence.Ok)
        assertEquals(CapabilityState.UNKNOWN, caps.state(""))
        active = null
        caps.record(read, AnswerEvidence.Ok)
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
        active = "srv-a"
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun aStoreThatFailsNeverThrows() {
        val broken = OperationCapabilities(store, { error("no id") }, { now }, managed)
        assertEquals(CapabilityState.UNKNOWN, broken.state(read))
        broken.record(read, AnswerEvidence.Ok)
        val throwing = OperationCapabilities(store, { active }, { now }, managed) { _, _ -> error("boom") }
        assertEquals(CapabilityState.UNKNOWN, throwing.state(read))
    }
}
