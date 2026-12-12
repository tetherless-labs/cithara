package com.gesaracino.cithara.library.sync

import androidx.work.NetworkType
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private class RecordingScheduler : SyncScheduler {
    val calls = mutableListOf<String>()

    /** Whether the periodic job exists. `ensurePeriodic` sets it, `cancelPeriodic` clears it. */
    var periodicPresent = false
    var failEnsure = false
    var queryDelayMillis = 0L
    private var active = 0
    var maxConcurrentQueries = 0

    override fun ensurePeriodic(serverId: String, networkType: NetworkType) {
        calls += "ensurePeriodic($serverId,${networkType.name})"
        if (failEnsure) throw IllegalStateException("boom")
        periodicPresent = true
    }

    override fun cancelPeriodic() {
        calls += "cancelPeriodic"
        periodicPresent = false
    }

    override fun requestCatchUp(serverId: String, networkType: NetworkType) {
        calls += "requestCatchUp($serverId,${networkType.name})"
    }

    override fun cancelCatchUp() {
        calls += "cancelCatchUp"
    }

    override fun requestFavoriteFlush() {
        calls += "requestFavoriteFlush"
    }

    override fun cancelFavoriteFlush() {
        calls += "cancelFavoriteFlush"
    }

    override fun requestPlayFlush() {
        calls += "requestPlayFlush"
    }

    override fun cancelPlayFlush() {
        calls += "cancelPlayFlush"
    }

    override suspend fun isPeriodicScheduled(): Boolean {
        active++
        maxConcurrentQueries = maxOf(maxConcurrentQueries, active)
        try {
            if (queryDelayMillis > 0) delay(queryDelayMillis)
            return periodicPresent
        } finally {
            active--
        }
    }
}

private class FakeSettings(initial: SyncSettings = SyncSettings(enabled = true, unmeteredOnly = false, dataSaving = false)) :
    BackgroundSyncSettings {
    val state = MutableStateFlow(initial)
    override fun current() = state.value
    override val changes = state

    fun update(change: SyncSettings.() -> SyncSettings) {
        state.value = state.value.change()
    }
}

private class InMemorySpec(var value: String? = null) : AppliedSpecStore {
    override fun get() = value
    override fun set(spec: String) {
        value = spec
    }

    override fun clear() {
        value = null
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundSyncControllerTest {
    private val scheduler = RecordingScheduler()
    private val settings = FakeSettings()
    private val spec = InMemorySpec()
    private val server = MutableStateFlow<String?>(null)

    private var controllerScope: CoroutineScope? = null

    @After
    fun tearDown() {
        controllerScope?.cancel()
    }

    // Not backgroundScope: advanceUntilIdle does not advance the delays of background tasks.
    private fun TestScope.controller(killSwitch: Boolean = true): BackgroundSyncController {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controllerScope = scope
        return BackgroundSyncController(server, settings, spec, scheduler, killSwitch, scope)
    }

    private fun TestScope.started(killSwitch: Boolean = true): BackgroundSyncController =
        controller(killSwitch).also {
            it.start()
            runCurrent()
        }

    private fun TestScope.settle() = runCurrent()

    @Test
    fun noServerAndNothingScheduledMakesNoCall() = runTest {
        started()
        assertEquals(emptyList<String>(), scheduler.calls)
    }

    @Test
    fun logInEnsuresThePeriodicJobOnce() = runTest {
        started()
        server.value = "s1"
        settle()

        assertEquals(listOf("ensurePeriodic(s1,CONNECTED)"), scheduler.calls)
        assertEquals("s1|CONNECTED", spec.value)
    }

    @Test
    fun restartWithTheSameSpecAndTheJobPresentMakesNoCall() = runTest {
        spec.value = "s1|CONNECTED"
        scheduler.periodicPresent = true
        server.value = "s1"
        started()

        assertEquals(emptyList<String>(), scheduler.calls)
        assertEquals("s1|CONNECTED", spec.value)
    }

    @Test
    fun aMissingJobIsEnsuredAgainWithoutTouchingTheCatchUp() = runTest {
        spec.value = "s1|CONNECTED"
        scheduler.periodicPresent = false
        server.value = "s1"
        started()

        assertEquals(listOf("ensurePeriodic(s1,CONNECTED)"), scheduler.calls)
    }

    @Test
    fun switchingServerCancelsTheCatchUpThenEnsuresTheNewServer() = runTest {
        server.value = "s1"
        started()
        scheduler.calls.clear()

        server.value = "s2"
        settle()

        assertEquals(listOf("cancelCatchUp", "ensurePeriodic(s2,CONNECTED)"), scheduler.calls)
        assertEquals("s2|CONNECTED", spec.value)
    }

    @Test
    fun wifiOnlyOnSwitchesToUnmetered() = runTest {
        server.value = "s1"
        started()
        scheduler.calls.clear()

        settings.update { copy(unmeteredOnly = true) }
        settle()

        assertEquals(listOf("cancelCatchUp", "ensurePeriodic(s1,UNMETERED)"), scheduler.calls)
        assertEquals("s1|UNMETERED", spec.value)
    }

    @Test
    fun dataSavingOnSwitchesToUnmetered() = runTest {
        server.value = "s1"
        started()
        scheduler.calls.clear()

        settings.update { copy(dataSaving = true) }
        settle()

        assertEquals(listOf("cancelCatchUp", "ensurePeriodic(s1,UNMETERED)"), scheduler.calls)
    }

    @Test
    fun switchingOffCancelsBothAndClearsTheSpec() = runTest {
        server.value = "s1"
        started()
        scheduler.calls.clear()

        settings.update { copy(enabled = false) }
        settle()

        assertEquals(listOf("cancelPeriodic", "cancelCatchUp"), scheduler.calls)
        assertNull(spec.value)
    }

    @Test
    fun switchingBackOnSchedulesAgain() = runTest {
        server.value = "s1"
        started()
        settings.update { copy(enabled = false) }
        settle()
        scheduler.calls.clear()

        settings.update { copy(enabled = true) }
        settle()

        // The spec was cleared on cancel, so there is no old catch-up to cancel first.
        assertEquals(listOf("ensurePeriodic(s1,CONNECTED)"), scheduler.calls)
    }

    @Test
    fun logoutCancelsBothAndClearsTheSpec() = runTest {
        server.value = "s1"
        started()
        scheduler.calls.clear()

        server.value = null
        settle()

        assertEquals(listOf("cancelPeriodic", "cancelCatchUp"), scheduler.calls)
        assertNull(spec.value)
    }

    @Test
    fun logoutWithALostSpecButALiveJobStillCancels() = runTest {
        scheduler.periodicPresent = true
        started()

        assertEquals(listOf("cancelPeriodic", "cancelCatchUp"), scheduler.calls)
    }

    @Test
    fun killSwitchOffCancelsAllFourAndNeverSchedules() = runTest {
        spec.value = "s1|CONNECTED"
        server.value = "s1"
        started(killSwitch = false)

        // SYNC-003: the play-outbox work goes with the favorite-outbox work.
        assertEquals(listOf("cancelPeriodic", "cancelCatchUp", "cancelFavoriteFlush", "cancelPlayFlush"), scheduler.calls)
        assertNull(spec.value)

        server.value = "s2"
        settings.update { copy(unmeteredOnly = true) }
        advanceUntilIdle()

        assertEquals("nothing is scheduled after the start", 4, scheduler.calls.size)
    }

    @Test
    fun startIsIdempotent() = runTest {
        val controller = controller()
        controller.start()
        controller.start()
        server.value = "s1"
        controller.start()
        settle()

        assertEquals(listOf("ensurePeriodic(s1,CONNECTED)"), scheduler.calls)
    }

    @Test
    fun aFailingSchedulerDoesNotStopLaterDecisions() = runTest {
        started()
        scheduler.failEnsure = true
        server.value = "s1"
        settle()
        assertNull("a spec that was not applied is not stored", spec.value)

        scheduler.failEnsure = false
        server.value = "s2"
        settle()

        assertEquals("s2|CONNECTED", spec.value)
        assertEquals(listOf("ensurePeriodic(s1,CONNECTED)", "ensurePeriodic(s2,CONNECTED)"), scheduler.calls)
    }

    @Test
    fun purgeOfTheScheduledServerCancelsAndClears() = runTest {
        server.value = "s1"
        val controller = started()
        scheduler.calls.clear()

        controller.onServerPurged("s1")

        assertEquals(listOf("cancelPeriodic", "cancelCatchUp"), scheduler.calls)
        assertNull(spec.value)
    }

    @Test
    fun purgeOfAnotherServerDoesNothing() = runTest {
        server.value = "s1"
        val controller = started()
        scheduler.calls.clear()

        controller.onServerPurged("s2")
        controller.onServerPurged("s")

        assertEquals(emptyList<String>(), scheduler.calls)
        assertEquals("s1|CONNECTED", spec.value)
    }

    @Test
    fun purgeWithoutASpecDoesNothing() = runTest {
        val controller = started()

        controller.onServerPurged("s1")

        assertEquals(emptyList<String>(), scheduler.calls)
    }

    @Test
    fun purgeMatchesAServerIdThatContainsTheSeparator() = runTest {
        server.value = "a|b"
        val controller = started()
        scheduler.calls.clear()

        controller.onServerPurged("a")
        assertEquals(emptyList<String>(), scheduler.calls)
        controller.onServerPurged("a|b")

        assertEquals(listOf("cancelPeriodic", "cancelCatchUp"), scheduler.calls)
    }

    @Test
    fun currentNetworkTypeInEachState() = runTest {
        val controller = controller()
        assertNull("no server", controller.currentNetworkType())

        server.value = "s1"
        assertEquals(NetworkType.CONNECTED, controller.currentNetworkType())

        settings.update { copy(unmeteredOnly = true) }
        assertEquals(NetworkType.UNMETERED, controller.currentNetworkType())

        settings.update { copy(unmeteredOnly = false, dataSaving = true) }
        assertEquals(NetworkType.UNMETERED, controller.currentNetworkType())

        settings.update { copy(dataSaving = false, enabled = false) }
        assertNull("switched off", controller.currentNetworkType())

        server.value = null
        settings.update { copy(enabled = true) }
        assertNull("logged out", controller.currentNetworkType())
    }

    @Test
    fun currentNetworkTypeIsNullWithTheKillSwitchOff() = runTest {
        server.value = "s1"
        assertNull(controller(killSwitch = false).currentNetworkType())
    }

    @Test
    fun rapidChangesAreDecidedSeriallyAndEndInTheFinalState() = runTest {
        scheduler.queryDelayMillis = 10
        // Start from an applied schedule, so that every decision queries the job.
        spec.value = "s1|CONNECTED"
        scheduler.periodicPresent = true
        server.value = "s1"
        started()
        advanceUntilIdle()
        scheduler.calls.clear()

        server.value = "s2"
        settings.update { copy(unmeteredOnly = true) }
        server.value = "s3"
        settings.update { copy(dataSaving = true) }
        advanceUntilIdle()
        server.value = null
        runCurrent()
        server.value = "s4"
        settings.update { copy(enabled = false) }
        settings.update { copy(enabled = true, unmeteredOnly = false, dataSaving = false) }
        advanceUntilIdle()

        assertEquals("decisions never overlap", 1, scheduler.maxConcurrentQueries)
        assertEquals("s4|CONNECTED", spec.value)
        assertEquals("ensurePeriodic(s4,CONNECTED)", scheduler.calls.last())
        assertEquals(true, scheduler.periodicPresent)
    }

    @Test
    fun theSharedPreferencesSettingsFollowTheirThreeKeysAndIgnoreOthers() {
        val prefs = FakeSharedPreferences()
        val source = SharedPreferencesSyncSettings(prefs)
        val defaults = SyncSettings(enabled = true, unmeteredOnly = false, dataSaving = false)
        assertEquals(defaults, source.current())
        assertEquals(defaults, source.changes.value)

        prefs.edit().putBoolean("library_background_refresh_unmetered_only", true).apply()
        assertEquals(SyncSettings(enabled = true, unmeteredOnly = true, dataSaving = false), source.changes.value)

        prefs.edit().putBoolean("data_saving_mode", true).putBoolean("library_background_refresh", false).apply()
        assertEquals(SyncSettings(enabled = false, unmeteredOnly = true, dataSaving = true), source.changes.value)
        assertEquals(source.changes.value, source.current())

        prefs.edit().putString("server_id", "s1").apply()
        assertEquals(SyncSettings(enabled = false, unmeteredOnly = true, dataSaving = true), source.changes.value)

        prefs.edit().clear().apply()
        assertEquals(defaults, source.changes.value)
    }
}
