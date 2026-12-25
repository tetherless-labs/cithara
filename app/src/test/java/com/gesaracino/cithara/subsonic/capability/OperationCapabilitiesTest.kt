package com.gesaracino.cithara.subsonic.capability

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerPolicyRule
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.profile.SupportedOperation
import com.gesaracino.cithara.subsonic.profile.UnsupportedOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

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

    // --- the operations of podcasts, shares, the scan and radio ---

    private val twelve = listOf(
        "getPodcasts" to "1.6.0",
        "getNewestPodcasts" to "1.13.0",
        "createPodcastChannel" to "1.9.0",
        "deletePodcastChannel" to "1.9.0",
        "deletePodcastEpisode" to "1.9.0",
        "downloadPodcastEpisode" to "1.9.0",
        "getShares" to "1.6.0",
        "createShare" to "1.6.0",
        "updateShare" to "1.6.0",
        "deleteShare" to "1.6.0",
        "startScan" to "1.15.0",
        "getScanStatus" to "1.15.0",
    )

    private fun operations(declaration: ((ServerProfile, String) -> Boolean)? = null) =
        if (declaration == null) ServerOperations.forServer("srv-a", store)
        else OperationCapabilities(store, { "srv-a" }, { now }, ServerOperations.MANAGED, declaration)

    @Test
    fun theOperationSetHoldsTheTwelveAndTheFourOfRadio() {
        assertEquals(
            twelve.map { it.first }.toSet() + RadioCapabilities.OPERATIONS,
            ServerOperations.MANAGED,
        )
    }

    @Test
    fun anApiVersionOlderThanAnOperationRefusesItAndARisingVersionLiftsThatAtOnce() {
        for ((operation, introduced) in twelve) {
            store.put("srv-a", ServerProfile(apiVersion = "1.5.0"))
            val gate = operations()
            assertEquals(operation, CapabilityState.NOT_SUPPORTED, gate.state(operation))
            assertEquals(operation, false, gate.allows(operation))

            store.update("srv-a") { it.copy(apiVersion = introduced) }

            assertEquals(operation, CapabilityState.UNKNOWN, gate.state(operation))
            assertEquals(operation, true, gate.allows(operation))
        }
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun aDeclarationForTheTypeAndVersionRefusesEachOperationAndOnlyThere() {
        for ((operation, _) in twelve) {
            val rule = ServerPolicyRule(
                id = "sample.lacks", serverType = "sample server", auditedVersion = "1.0",
                reason = "Documented as not implemented.", source = "https://docs.invalid/api", finding = "F-00",
                confirmed = false, documentedUnsupportedOperations = setOf(operation),
                documentedFromVersion = "2.0.0", documentedUntilVersion = "2.9.0",
            )
            val gate = operations { profile, asked -> ServerPolicies.documentsUnsupported(profile, asked, listOf(rule)) }

            store.put("srv-a", ServerProfile(type = "sample server", serverVersion = "2.1.0", apiVersion = "1.16.1"))
            assertEquals(operation, false, gate.allows(operation))
            for ((other, _) in twelve) if (other != operation) assertEquals("$operation: $other", true, gate.allows(other))

            store.put("srv-a", ServerProfile(type = "sample server", serverVersion = "3.0.0", apiVersion = "1.16.1"))
            assertEquals("$operation, a later version", true, gate.allows(operation))
            store.put("srv-a", ServerProfile(type = "another server", serverVersion = "2.1.0", apiVersion = "1.16.1"))
            assertEquals("$operation, another type", true, gate.allows(operation))
        }
    }

    @Test
    fun recordsAnOlderVersionLeftForTheTwelveAreIgnoredAndRemovedAndThePositiveRadioRecordStays() {
        val legacy = twelve.associate { (operation, _) -> operation to UnsupportedOperation(now, "0.64.2") }
        store.put(
            "srv-a",
            ServerProfile(
                serverVersion = "0.64.2",
                apiVersion = "1.16.1",
                unsupportedOperations = legacy,
                supportedOperations = mapOf(read to SupportedOperation(now, "0.64.2")),
            ),
        )
        val gate = operations()

        for ((operation, _) in twelve) assertEquals(operation, true, gate.allows(operation))

        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
        assertEquals(CapabilityState.SUPPORTED, gate.state(read))
    }

    @Test
    fun theEvaluatorBoundToAServerAnswersForThatServerWhateverIsActive() {
        val bound = caps.boundTo("srv-b")
        active = "srv-a"

        bound.record(read, AnswerEvidence.Ok)

        assertEquals(CapabilityState.SUPPORTED, bound.state(read))
        assertEquals(CapabilityState.UNKNOWN, caps.state(read))
        assertEquals(setOf(read), store.get("srv-b").supportedOperations.keys)
    }

    @Test
    fun recordsOfSeveralThreadsLoseNothing() {
        val many = (0 until 80).map { "op$it" }
        val shared = OperationCapabilities(store, { "srv-a" }, { now }, many.toSet())
        val start = CountDownLatch(1)
        val threads = many.chunked(10).map { chunk ->
            thread {
                start.await()
                chunk.forEach { shared.record(it, AnswerEvidence.Ok) }
            }
        }
        start.countDown()
        threads.forEach { it.join() }

        assertEquals(many.toSet(), store.get("srv-a").supportedOperations.keys)
    }
}
