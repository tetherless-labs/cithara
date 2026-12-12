package com.gesaracino.cithara.library.sync

import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.Keep
import androidx.work.NetworkType
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** The settings that decide the background schedule: the two switches and data-saving mode. */
data class SyncSettings(val enabled: Boolean, val unmeteredOnly: Boolean, val dataSaving: Boolean)

/** Source of [SyncSettings]. [current] is exact, [changes] is eventually consistent. */
interface BackgroundSyncSettings {
    /** The settings right now, read from their store. */
    fun current(): SyncSettings

    /** The settings, emitting again after every change. */
    val changes: Flow<SyncSettings>
}

/** Where the controller remembers the schedule it applied (`library_sync_applied_spec`). */
interface AppliedSpecStore {
    fun get(): String?
    fun set(spec: String)
    fun clear()
}

/** [AppliedSpecStore] on the app preferences. */
object PreferencesAppliedSpecStore : AppliedSpecStore {
    override fun get(): String? = Preferences.getLibrarySyncAppliedSpec()
    override fun set(spec: String) = Preferences.setLibrarySyncAppliedSpec(spec)
    override fun clear() = Preferences.clearLibrarySyncAppliedSpec()
}

/**
 * [BackgroundSyncSettings] on `SharedPreferences`. The change listener lives in a field: the
 * preferences hold their listeners weakly. It reacts only to its three keys (and to a `null` key,
 * which Android 11+ reports for `clear()`).
 *
 * The field must survive R8. Nothing reads it after construction, so R8 treats it as write-only
 * and removes it from release builds. The listener would then be garbage-collected and [changes]
 * would stop updating (the schedule would not follow the switches until a restart). The field is
 * annotated with [Keep], whose AndroidX consumer rule keeps annotated fields. Do not remove it.
 * `LibraryListenerRetentionTest` guards it.
 */
class SharedPreferencesSyncSettings(private val prefs: SharedPreferences) : BackgroundSyncSettings {
    private val state = MutableStateFlow(read())

    @field:Keep
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in KEYS) state.value = read()
    }

    init {
        // Register first, then read again: a write between the two cannot leave the state stale.
        prefs.registerOnSharedPreferenceChangeListener(listener)
        state.value = read()
    }

    override fun current(): SyncSettings = read()

    override val changes: StateFlow<SyncSettings> = state

    private fun read() = SyncSettings(
        enabled = prefs.getBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH, true),
        unmeteredOnly = prefs.getBoolean(Preferences.LIBRARY_BACKGROUND_REFRESH_UNMETERED_ONLY, false),
        dataSaving = prefs.getBoolean(Preferences.DATA_SAVING_MODE, false),
    )

    private companion object {
        val KEYS = setOf(
            Preferences.LIBRARY_BACKGROUND_REFRESH,
            Preferences.LIBRARY_BACKGROUND_REFRESH_UNMETERED_ONLY,
            Preferences.DATA_SAVING_MODE,
        )
    }
}

/**
 * Decides which background jobs exist (D-7, D-8, D-11). It combines the active server, the
 * [settings] and the kill switch, and drives a [SyncScheduler].
 *
 * Decisions are taken one at a time, in order: a single collector handles the combined state, so
 * two decisions never overlap. A burst of changes that arrives while a decision is running is
 * conflated to the latest state, so the final state is always the one decided last.
 *
 * The schedule is touched only when it must change: the applied `"<serverId>|<networkType>"` spec
 * (kept in [appliedSpec], so it survives a restart) differs, or the periodic job is gone. An app
 * restart with the same spec and the job present makes no scheduler call, because how `UPDATE`
 * treats the next run time is not verified.
 *
 * @param killSwitch `LibraryFeatureFlags.BACKGROUND_SYNC`. When false nothing is scheduled and
 *   [start] cancels all four works, including the favorite flush and the play flush.
 */
class BackgroundSyncController(
    private val activeServerId: StateFlow<String?>,
    private val settings: BackgroundSyncSettings,
    private val appliedSpec: AppliedSpecStore,
    private val scheduler: SyncScheduler,
    private val killSwitch: Boolean = LibraryFeatureFlags.BACKGROUND_SYNC,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
) {
    private val started = AtomicBoolean(false)

    /** Idempotent. Starts the single collector that takes the decisions. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        if (!killSwitch) {
            scope.launch { cancelEverything() }
            return
        }
        scope.launch {
            combine(activeServerId, settings.changes) { serverId, current -> serverId to current }
                .collect { (serverId, current) -> decide(serverId, current) }
        }
    }

    /**
     * The network constraint for the state right now, or `null` when background refresh is off,
     * there is no active server, or the kill switch is off. `requestCatchUp` takes it from here.
     */
    fun currentNetworkType(): NetworkType? = networkType(activeServerId.value, settings.current())

    /**
     * The cache of [serverId] was purged (the server was deleted or changed library). If it is the
     * scheduled one, cancels the periodic refresh and the catch-up and clears the spec.
     */
    fun onServerPurged(serverId: String) {
        val spec = appliedSpec.get() ?: return
        if (spec.substringBeforeLast(SEPARATOR) != serverId) return
        try {
            scheduler.cancelPeriodic()
            scheduler.cancelCatchUp()
            Log.i(TAG, "periodic cancelled: server purged")
        } catch (e: Exception) {
            Log.e(TAG, "cancel after purge failed: ${e.javaClass.simpleName}")
        }
        appliedSpec.clear()
    }

    private fun networkType(serverId: String?, current: SyncSettings): NetworkType? =
        if (!killSwitch || serverId == null) {
            null
        } else {
            networkTypeFor(current.enabled, current.unmeteredOnly, current.dataSaving)
        }

    private suspend fun decide(serverId: String?, current: SyncSettings) {
        try {
            val type = networkType(serverId, current)
            if (type == null || serverId == null) {
                cancelIfScheduled()
            } else {
                apply(serverId, type)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep collecting: the next change decides again. The spec was not stored on failure.
            Log.e(TAG, "scheduling decision failed: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun cancelIfScheduled() {
        val hadSpec = appliedSpec.get() != null
        if (hadSpec || scheduler.isPeriodicScheduled()) {
            scheduler.cancelPeriodic()
            scheduler.cancelCatchUp()
            Log.i(TAG, "periodic cancelled")
        }
        if (hadSpec) appliedSpec.clear()
    }

    private suspend fun apply(serverId: String, type: NetworkType) {
        val spec = "$serverId$SEPARATOR${type.name}"
        val applied = appliedSpec.get()
        if (spec == applied && scheduler.isPeriodicScheduled()) return
        // A catch-up queued for the old server or network type would block, through KEEP, the
        // catch-up of the new one. The periodic job covers the gap.
        if (applied != null && applied != spec) {
            scheduler.cancelCatchUp()
            Log.i(TAG, "catch-up cancelled: spec changed")
        }
        scheduler.ensurePeriodic(serverId, type)
        appliedSpec.set(spec)
        Log.i(TAG, "periodic scheduled: $spec")
    }

    private fun cancelEverything() {
        try {
            scheduler.cancelPeriodic()
            scheduler.cancelCatchUp()
            scheduler.cancelFavoriteFlush()
            scheduler.cancelPlayFlush()
        } catch (e: Exception) {
            Log.e(TAG, "kill switch cancel failed: ${e.javaClass.simpleName}")
        }
        appliedSpec.clear()
        Log.i(TAG, "kill switch off: periodic, catch-up, favorite flush and play flush cancelled")
    }

    private companion object {
        const val TAG = "BackgroundSyncCtrl"
        const val SEPARATOR = "|"
    }
}
