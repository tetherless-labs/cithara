package com.gesaracino.cithara.util

import android.content.Context
import android.util.Log
import com.gesaracino.cithara.App
import com.gesaracino.cithara.BuildConfig

/** What the app lets the user do. Only the Google Play edition is ever anything but [Unlocked]. */
sealed class AccessState {
    /** Full access: the one-time purchase was confirmed, or the edition has no trial. */
    object Unlocked : AccessState()

    /** Inside the seven-day trial; everything works. */
    data class Trial(val daysLeft: Int, val hoursLeft: Int) : AccessState()

    /** The trial is over and nothing was bought: playback and new downloads are refused. */
    object Locked : AccessState()
}

/** The Play-only half of [AppAccess], loaded by reflection so main never links BillingClient. */
interface PlayAccessProvider {
    /** Answers at once from local data (cached purchase, first install time); never waits for Play. */
    fun state(context: Context): AccessState

    /** Asks Google Play once, off the caller's thread, and refreshes the cached purchase. */
    fun refresh(context: Context)
}

/**
 * The pure decision. [trialExpired] and the time left come from the first install; an
 * [unlockConfirmed] purchase beats an expired trial. The full and libre editions are never locked.
 */
internal fun decideAccess(
    isPlayFlavour: Boolean,
    unlockConfirmed: Boolean,
    trialExpired: Boolean,
    trialDaysLeft: Int = 0,
    trialHoursLeft: Int = 0,
): AccessState = when {
    !isPlayFlavour -> AccessState.Unlocked
    unlockConfirmed -> AccessState.Unlocked
    trialExpired -> AccessState.Locked
    else -> AccessState.Trial(trialDaysLeft, trialHoursLeft)
}

/** Whether playback may start in [state]. Pause, stop and seek never ask. */
internal fun isPlaybackAllowed(state: AccessState): Boolean = state != AccessState.Locked

/** Whether new downloads may be queued in [state]. Downloads already on the phone are untouched. */
internal fun isDownloadAllowed(state: AccessState): Boolean = state != AccessState.Locked

/** Resolves the edition's access; a missing Play class (a build error) must not lock anybody. */
internal fun resolveAccess(flavor: String, provider: PlayAccessProvider?, context: Context): AccessState {
    if (flavor != "play") return AccessState.Unlocked
    return provider?.let { runCatching { it.state(context) }.getOrNull() } ?: AccessState.Unlocked
}

/** The flavour-neutral access check: playback and new downloads stop after the Play trial. */
object AppAccess {
    private const val IMPLEMENTATION = "com.gesaracino.cithara.util.PlayAccessProviderImpl"
    private const val TAG = "AppAccess"

    private val provider: PlayAccessProvider? by lazy {
        if (BuildConfig.FLAVOR != "play") {
            null
        } else {
            runCatching {
                Class.forName(IMPLEMENTATION).getDeclaredConstructor().newInstance() as PlayAccessProvider
            }.onFailure { Log.w(TAG, "Play access class missing, treating as unlocked", it) }.getOrNull()
        }
    }

    @JvmStatic
    fun state(): AccessState = resolveAccess(BuildConfig.FLAVOR, provider, App.getContext())

    @JvmStatic
    fun isPlaybackAllowed(): Boolean = isPlaybackAllowed(state())

    @JvmStatic
    fun isDownloadAllowed(): Boolean = isDownloadAllowed(state())

    /** Play only: refreshes the cached purchase once per process start. No-op elsewhere. */
    @JvmStatic
    fun refresh(context: Context) {
        val p = provider ?: return
        runCatching { p.refresh(context.applicationContext) }
            .onFailure { Log.w(TAG, "Purchase refresh failed", it) }
    }
}
