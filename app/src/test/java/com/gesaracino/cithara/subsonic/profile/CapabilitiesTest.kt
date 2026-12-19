package com.gesaracino.cithara.subsonic.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * EXT-002 (APP-CAP-001, SUB-ERR-003, F-09). An operation a server answered "not supported" to is
 * recorded in that server's profile and not sent again for 7 days, or until the server's version
 * changes. Only NotSupported records; nothing else does. Runs on the JVM with Robolectric over the
 * real [ServerProfileStore].
 */
@RunWith(AndroidJUnit4::class)
class CapabilitiesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var prefs: SharedPreferences
    private lateinit var store: ServerProfileStore

    private var now = 1_700_000_000_000L
    private var active: String? = "srv-a"

    private val caps: Capabilities get() = Capabilities(store, { active }, { now })

    private val day = TimeUnit.DAYS.toMillis(1)

    @Before
    fun setUp() {
        prefs = context.getSharedPreferences(ServerProfileStore.FILE_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = ServerProfileStore(prefs)
        now = 1_700_000_000_000L
        active = "srv-a"
    }

    // --- recording ---

    @Test
    fun nothingIsRecordedAndEverythingIsSentOnAnEmptyProfile() {
        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @SpecRequirement("APP-CAP-001")
    @Test
    fun notSupportedIsRecordedAndStopsTheOperation() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)

        assertFalse(caps.shouldCall("getPodcasts"))
        val record = store.get("srv-a").unsupportedOperations.getValue("getPodcasts")
        assertEquals(now, record.learntAt)
        assertEquals(null, record.serverVersion)
        // Other operations are not affected.
        assertTrue(caps.shouldCall("getNewestPodcasts"))
    }

    @Test
    fun theRecordSurvivesANewInstanceOverTheSameStore() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        assertFalse(Capabilities(ServerProfileStore(prefs), { active }, { now }).shouldCall("getPodcasts"))
    }

    @Test
    fun everyOtherOutcomeRecordsNothing() {
        val others = listOf(
            ApiOutcome.Ok,
            ApiOutcome.NotFound,
            ApiOutcome.NotAuthorized,
            ApiOutcome.WrongCredentials,
            ApiOutcome.MethodRefused(41),
            ApiOutcome.MethodRefused(42),
            ApiOutcome.AuthConflict(43),
            ApiOutcome.AuthConflict(44),
            ApiOutcome.MissingParameter,
            ApiOutcome.VersionMismatch(20),
            ApiOutcome.VersionMismatch(30),
            ApiOutcome.ServerError(0, null),
            ApiOutcome.ServerError(0, "A generic failure"),
            ApiOutcome.ServerError(0, "not implemented"),
            ApiOutcome.ServerError(60, "trial over"),
            ApiOutcome.Http(404),
            ApiOutcome.Http(500),
            ApiOutcome.Http(501),
            ApiOutcome.Network(IOException("timeout")),
            ApiOutcome.CacheOnly,
            ApiOutcome.Malformed,
        )
        for (outcome in others) {
            caps.record("getPodcasts", outcome)
            assertTrue("$outcome must not stop the operation", caps.shouldCall("getPodcasts"))
        }
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
        // Not even a profile was written.
        assertFalse(prefs.contains("srv-a"))
    }

    @Test
    fun aPlainErrorZeroNeverStopsAnOperationThatWasRecordedAsWorking() {
        caps.record("getPodcasts", ApiOutcome.ServerError(0, "Generic error"))
        assertTrue(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun theOperationNameIsKeyedWithoutTheViewSuffix() {
        caps.record("getPodcasts.view", ApiOutcome.NotSupported)

        assertTrue(store.get("srv-a").unsupportedOperations.containsKey("getPodcasts"))
        assertFalse(caps.shouldCall("getPodcasts"))
        assertFalse(caps.shouldCall("getPodcasts.view"))
        assertFalse(caps.shouldCall(" getPodcasts "))
        // Case matters: the wire names are camelCase.
        assertTrue(caps.shouldCall("getpodcasts"))
    }

    @Test
    fun aBlankOperationIsNeverRecordedAndAlwaysSent() {
        caps.record("", ApiOutcome.NotSupported)
        caps.record("  ", ApiOutcome.NotSupported)
        caps.record(".view", ApiOutcome.NotSupported)

        assertTrue(caps.shouldCall(""))
        assertTrue(caps.shouldCall(".view"))
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun recordingKeepsTheRestOfTheProfile() {
        store.put(
            "srv-a",
            ServerProfile(
                openSubsonic = true,
                type = "t",
                serverVersion = "1.0",
                apiVersion = "1.16.1",
                extensions = mapOf("songLyrics" to listOf(1)),
                refreshedAt = 42L,
            ),
        )

        caps.record("getPodcasts", ApiOutcome.NotSupported)

        val profile = store.get("srv-a")
        assertEquals(true, profile.openSubsonic)
        assertEquals("t", profile.type)
        assertEquals("1.0", profile.serverVersion)
        assertEquals("1.16.1", profile.apiVersion)
        assertEquals(mapOf("songLyrics" to listOf(1)), profile.extensions)
        assertEquals(42L, profile.refreshedAt)
        assertEquals(UnsupportedOperation(now, "1.0"), profile.unsupportedOperations.getValue("getPodcasts"))
    }

    @Test
    fun recordingAgainKeepsTheFirstTimeSoTheExpiryIsNotPushedBack() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        val first = now
        now += 3 * day

        caps.record("getPodcasts", ApiOutcome.NotSupported)

        assertEquals(first, store.get("srv-a").unsupportedOperations.getValue("getPodcasts").learntAt)
    }

    // --- expiry on time ---

    @Test
    fun theRecordStopsCountingAfterSevenDays() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)

        now += 7 * day - 1
        assertFalse(caps.shouldCall("getPodcasts"))

        now += 1
        assertTrue(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun anExpiredRecordIsRemovedWhenItIsRead() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        now += 8 * day

        assertTrue(caps.shouldCall("getPodcasts"))

        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun anExpiredRecordIsRemovedWhenAnotherOperationIsRecordedAndTheOperationCanBeRecordedAgain() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        now += 8 * day

        caps.record("getNewestPodcasts", ApiOutcome.NotSupported)

        assertEquals(setOf("getNewestPodcasts"), store.get("srv-a").unsupportedOperations.keys)
        assertTrue(caps.shouldCall("getPodcasts"))

        // The server still lacks it: it is learnt again, with the new time.
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        assertFalse(caps.shouldCall("getPodcasts"))
        assertEquals(now, store.get("srv-a").unsupportedOperations.getValue("getPodcasts").learntAt)
        now += 7 * day - 1
        assertFalse(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun aRecordFromTheFutureDoesNotCount() {
        // The clock was set back after the record: the record cannot be trusted.
        store.put("srv-a", ServerProfile(unsupportedOperations = mapOf("getPodcasts" to UnsupportedOperation(now + day))))

        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    // --- reset on a server version change ---

    @Test
    fun aServerVersionChangeResetsTheRecord() {
        store.put("srv-a", ServerProfile(serverVersion = "0.50.0"))
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        assertFalse(caps.shouldCall("getPodcasts"))
        assertEquals("0.50.0", store.get("srv-a").unsupportedOperations.getValue("getPodcasts").serverVersion)

        // The refresher learns the server was upgraded.
        store.update("srv-a") { it.copy(serverVersion = "0.51.0") }
        now += day

        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun theRecordCountsWhileTheVersionIsTheSame() {
        store.put("srv-a", ServerProfile(serverVersion = "0.50.0"))
        caps.record("getPodcasts", ApiOutcome.NotSupported)

        store.update("srv-a") { it.copy(serverVersion = "0.50.0", refreshedAt = now) }
        now += 6 * day

        assertFalse(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun aVersionLearntAfterTheRecordCountsAsAChange() {
        // Recorded while the version was still unknown; the refresher fills it in later.
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        assertFalse(caps.shouldCall("getPodcasts"))

        store.update("srv-a") { it.copy(serverVersion = "0.50.0") }

        assertTrue(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun aVersionChangeResetsEveryRecordWhenAnotherOneIsRecorded() {
        store.put("srv-a", ServerProfile(serverVersion = "1"))
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        store.update("srv-a") { it.copy(serverVersion = "2") }

        caps.record("createInternetRadioStation", ApiOutcome.NotSupported)

        val records = store.get("srv-a").unsupportedOperations
        assertEquals(setOf("createInternetRadioStation"), records.keys)
        assertEquals("2", records.getValue("createInternetRadioStation").serverVersion)
    }

    // --- per server ---

    @Test
    fun recordsOfOneServerNeverAffectAnother() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)

        active = "srv-b"
        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(store.get("srv-b").unsupportedOperations.isEmpty())

        caps.record("getNewestPodcasts", ApiOutcome.NotSupported)
        assertFalse(caps.shouldCall("getNewestPodcasts"))
        assertEquals(setOf("getNewestPodcasts"), store.get("srv-b").unsupportedOperations.keys)

        active = "srv-a"
        assertFalse(caps.shouldCall("getPodcasts"))
        assertTrue(caps.shouldCall("getNewestPodcasts"))
        assertEquals(setOf("getPodcasts"), store.get("srv-a").unsupportedOperations.keys)
    }

    @Test
    fun expiryAndVersionAreJudgedPerServer() {
        store.put("srv-a", ServerProfile(serverVersion = "1"))
        store.put("srv-b", ServerProfile(serverVersion = "1"))
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        now += 4 * day
        active = "srv-b"
        caps.record("getPodcasts", ApiOutcome.NotSupported)

        // srv-a is upgraded, srv-b is not.
        store.update("srv-a") { it.copy(serverVersion = "2") }
        active = "srv-a"
        assertTrue(caps.shouldCall("getPodcasts"))
        active = "srv-b"
        assertFalse(caps.shouldCall("getPodcasts"))

        // srv-b's record was learnt 4 days after srv-a's, so it holds 7 days from then.
        now += 7 * day - 1
        assertFalse(caps.shouldCall("getPodcasts"))
        now += 1
        assertTrue(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun theServerIsReadAtEveryCall() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        active = "srv-b"
        assertTrue(caps.shouldCall("getPodcasts"))
        active = "srv-a"
        assertFalse(caps.shouldCall("getPodcasts"))
    }

    // --- no active server, unreadable profile ---

    @Test
    fun withNoActiveServerEverythingIsSentAndNothingIsRecorded() {
        active = null

        caps.record("getPodcasts", ApiOutcome.NotSupported)

        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun anUnreadableProfileSendsEverything() {
        prefs.edit().putString("srv-a", "{not json").commit()
        assertTrue(caps.shouldCall("getPodcasts"))

        prefs.edit().putString("srv-a", "[1, 2").commit()
        assertTrue(caps.shouldCall("getPodcasts"))

        prefs.edit().remove("srv-a").putInt("srv-a", 7).commit()
        assertTrue(caps.shouldCall("getPodcasts"))

        prefs.edit().putString("srv-a", "").commit()
        assertTrue(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun aRecordWithoutItsTimeIsIgnored() {
        prefs.edit().putString("srv-a", """{"unsupportedOperations":{"getPodcasts":{"serverVersion":"1"},"getBookmarks":null}}""").commit()

        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(caps.shouldCall("getBookmarks"))
    }

    @Test
    fun recordingOverAnUnreadableProfileRebuildsIt() {
        prefs.edit().putString("srv-a", "{not json").commit()

        caps.record("getPodcasts", ApiOutcome.NotSupported)

        assertFalse(caps.shouldCall("getPodcasts"))
        assertEquals(setOf("getPodcasts"), store.get("srv-a").unsupportedOperations.keys)
    }

    // --- forget (a user's refresh retries an operation) ---

    @Test
    fun forgetDropsOnlyThatOperationOfTheActiveServer() {
        store.put("srv-a", ServerProfile(serverVersion = "1", refreshedAt = 5L))
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        caps.record("getNewestPodcasts", ApiOutcome.NotSupported)
        active = "srv-b"
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        active = "srv-a"

        caps.forget("getPodcasts.view")

        assertTrue(caps.shouldCall("getPodcasts"))
        assertFalse(caps.shouldCall("getNewestPodcasts"))
        assertEquals(setOf("getNewestPodcasts"), store.get("srv-a").unsupportedOperations.keys)
        assertEquals("1", store.get("srv-a").serverVersion)
        assertEquals(5L, store.get("srv-a").refreshedAt)
        active = "srv-b"
        assertFalse(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun forgetWithNothingToForgetWritesNothing() {
        caps.forget("getPodcasts")
        caps.forget("")
        active = null
        caps.forget("getPodcasts")

        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun anOperationForgottenIsRecordedAgainWithTheNewTime() {
        caps.record("getPodcasts", ApiOutcome.NotSupported)
        now += 2 * day
        caps.forget("getPodcasts")

        caps.record("getPodcasts", ApiOutcome.NotSupported)

        assertEquals(now, store.get("srv-a").unsupportedOperations.getValue("getPodcasts").learntAt)
    }

    // --- operations newer than the server's API version (EXT-006, F-22, SUB-REQ-003) ---

    @Test
    fun anOperationNewerThanTheServersApiVersionIsNotCalled() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))

        assertFalse(caps.shouldCall("createInternetRadioStation"))
        assertFalse(caps.shouldCall("createInternetRadioStation.view"))
        assertFalse(caps.shouldCall("updateInternetRadioStation"))
        assertFalse(caps.shouldCall("deleteInternetRadioStation"))
        // Introduced in 1.15.0 or earlier: still called.
        assertTrue(caps.shouldCall("startScan"))
        assertTrue(caps.shouldCall("getInternetRadioStations"))
        assertTrue(caps.shouldCall("getPodcasts"))
    }

    @Test
    fun anOperationIntroducedInTheServersApiVersionIsCalled() {
        store.put("srv-a", ServerProfile(apiVersion = "1.16.1", refreshedAt = 5L))

        assertTrue(caps.shouldCall("createInternetRadioStation"))
        assertTrue(caps.shouldCall("getInternetRadioStations"))
        assertTrue(caps.shouldCall("startScan"))
        assertTrue(caps.shouldCall("getPodcasts"))
        assertTrue(caps.shouldCall("createShare"))
        store.put("srv-a", ServerProfile(apiVersion = "1.16.0", refreshedAt = 5L))
        assertTrue(caps.shouldCall("createInternetRadioStation"))
    }

    @Test
    fun anUnknownApiVersionCallsEverything() {
        // No profile at all.
        assertTrue(caps.shouldCall("createInternetRadioStation"))
        // Profile that never reported a version.
        store.put("srv-a", ServerProfile(serverVersion = "0.50.0", refreshedAt = 5L))
        assertTrue(caps.shouldCall("createInternetRadioStation"))
        // A version that cannot be read.
        for (unreadable in listOf("", "  ", "unknown", "v1", ".", "x.y.z")) {
            store.put("srv-a", ServerProfile(apiVersion = unreadable, refreshedAt = 5L))
            assertTrue("'$unreadable'", caps.shouldCall("createInternetRadioStation"))
        }
        // An unreadable profile.
        prefs.edit().putString("srv-a", "{not json").commit()
        assertTrue(caps.shouldCall("createInternetRadioStation"))
    }

    @Test
    fun withNoActiveServerTheVersionRuleDoesNotApply() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))
        active = null

        assertTrue(caps.shouldCall("createInternetRadioStation"))
    }

    @Test
    fun versionsAreComparedNumericallyPerComponent() {
        // 1.9.0 < 1.10.0 (a text comparison would say the opposite), 1.9.0 < 1.13.0.
        store.put("srv-a", ServerProfile(apiVersion = "1.9.0", refreshedAt = 5L))
        assertFalse(caps.shouldCall("getNewestPodcasts"))
        assertTrue(caps.shouldCall("getGenres"))

        store.put("srv-a", ServerProfile(apiVersion = "1.10.0", refreshedAt = 5L))
        assertFalse(caps.shouldCall("getNewestPodcasts"))
        assertTrue(caps.shouldCall("getGenres"))

        store.put("srv-a", ServerProfile(apiVersion = "1.13.0", refreshedAt = 5L))
        assertTrue(caps.shouldCall("getNewestPodcasts"))
    }

    @Test
    fun theVersionRuleDoesNotRecordAnything() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))

        assertFalse(caps.shouldCall("createInternetRadioStation"))

        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun anUpgradedServerIsCalledAtOnceWithoutWaitingForAnyExpiry() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))
        assertFalse(caps.shouldCall("createInternetRadioStation"))

        // The refresher stores the new version through update().
        store.update("srv-a") { it.copy(apiVersion = "1.16.1", refreshedAt = 6L) }

        assertTrue(caps.shouldCall("createInternetRadioStation"))
    }

    @Test
    fun theVersionRuleKeepsTheRecordsOfOtherOperations() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))
        caps.record("getPodcasts", ApiOutcome.NotSupported)

        assertFalse(caps.shouldCall("createInternetRadioStation"))
        assertFalse(caps.shouldCall("getPodcasts"))
        assertEquals(setOf("getPodcasts"), store.get("srv-a").unsupportedOperations.keys)
    }

    @Test
    fun forgetDoesNotLiftTheVersionRule() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))

        caps.forget("createInternetRadioStation")

        assertFalse(caps.shouldCall("createInternetRadioStation"))
    }

    @Test
    fun theVersionRuleIsPerServer() {
        store.put("srv-a", ServerProfile(apiVersion = "1.15.0", refreshedAt = 5L))
        store.put("srv-b", ServerProfile(apiVersion = "1.16.1", refreshedAt = 5L))

        assertFalse(caps.shouldCall("createInternetRadioStation"))
        active = "srv-b"
        assertTrue(caps.shouldCall("createInternetRadioStation"))
    }

    @Test
    fun anOperationOutsideTheVersionTableIsNeverRefusedByVersion() {
        store.put("srv-a", ServerProfile(apiVersion = "1.0.0", refreshedAt = 5L))

        // OpenSubsonic-only operations are governed by extensions, not by the version.
        assertTrue(caps.shouldCall("getOpenSubsonicExtensions"))
        assertTrue(caps.shouldCall("getLyricsBySongId"))
        assertTrue(caps.shouldCall("someFutureOperation"))
    }

    // --- threads ---

    @Test
    fun concurrentRecordsLoseNothing() {
        val workers = 8
        val perWorker = 10
        val start = CountDownLatch(1)
        val threads = (0 until workers).map { n ->
            thread {
                start.await()
                repeat(perWorker) { i -> caps.record("op$n-$i", ApiOutcome.NotSupported) }
            }
        }
        start.countDown()
        threads.forEach { it.join() }

        val records = store.get("srv-a").unsupportedOperations
        assertEquals(workers * perWorker, records.size)
        for (n in 0 until workers) for (i in 0 until perWorker) assertFalse(caps.shouldCall("op$n-$i"))
    }

    @Test
    fun concurrentRecordsOfTheSameOperationGiveOneRecord() {
        val start = CountDownLatch(1)
        val threads = (0 until 8).map {
            thread {
                start.await()
                repeat(10) { caps.record("getPodcasts", ApiOutcome.NotSupported) }
            }
        }
        start.countDown()
        threads.forEach { it.join() }

        assertEquals(setOf("getPodcasts"), store.get("srv-a").unsupportedOperations.keys)
    }
}
