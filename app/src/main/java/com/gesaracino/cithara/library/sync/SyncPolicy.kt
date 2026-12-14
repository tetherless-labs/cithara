package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import java.util.concurrent.TimeUnit

enum class Freshness { NEVER, FRESH, STALE }

/**
 * Pure decisions about when a resource has to be synchronised again. Holds no state.
 *
 * Freshness (is the data old enough to refresh) and attempt gating (is another attempt allowed
 * right now) are separate decisions. Callers combine them.
 *
 * @param ttlMillis time to live of a successful sync, per resource (OD-3)
 * @param failureCooldownMillis minimum time between attempts after a failed attempt
 * @param changeTokenMaxSkipMillis a matching change token only skips a full pass while the last
 *   full pass is younger than this
 */
class SyncPolicy(
    val ttlMillis: Map<SyncResource, Long> = mapOf(
        SyncResource.ALBUM_CATALOGUE to TimeUnit.HOURS.toMillis(12),
        SyncResource.ALBUM_DETAIL to TimeUnit.HOURS.toMillis(24),
        SyncResource.ALBUM_LIST to TimeUnit.HOURS.toMillis(1),
        SyncResource.ARTIST_INDEX to TimeUnit.HOURS.toMillis(12),
        SyncResource.ARTIST_DETAIL to TimeUnit.HOURS.toMillis(24),
        SyncResource.GENRE_INDEX to TimeUnit.HOURS.toMillis(12),
        SyncResource.PLAYLIST_CATALOGUE to TimeUnit.HOURS.toMillis(12),
        SyncResource.STARRED to TimeUnit.HOURS.toMillis(1),
        SyncResource.BOOKMARKS to TimeUnit.MINUTES.toMillis(5),
    ),
    val failureCooldownMillis: Long = TimeUnit.SECONDS.toMillis(30),
    val changeTokenMaxSkipMillis: Long = TimeUnit.DAYS.toMillis(7),
) {
    /**
     * [Freshness.NEVER] when there is no row or it has no `last_success_at`. Otherwise
     * [Freshness.FRESH] while `now - lastSuccessAt < ttl` (strictly: at exactly the TTL the data
     * is already [Freshness.STALE]), else [Freshness.STALE]. A resource without a TTL entry is
     * always [Freshness.STALE].
     */
    fun freshness(state: LibrarySyncStateEntity?, now: Long): Freshness {
        val lastSuccess = state?.lastSuccessAt ?: return Freshness.NEVER
        val ttl = SyncResource.entries.firstOrNull { it.name == state.resource }
            ?.let { ttlMillis[it] }
            ?: return Freshness.STALE
        return if (now - lastSuccess < ttl) Freshness.FRESH else Freshness.STALE
    }

    /**
     * False only within the cooldown after a failed attempt, unless [force]. An attempt failed
     * when `last_attempt_at` is set and either there was never a success or the attempt is newer
     * than the last success. The cooldown holds while `now - lastAttemptAt < failureCooldownMillis`.
     * Every other case, including no row, returns true.
     */
    fun shouldAttempt(state: LibrarySyncStateEntity?, now: Long, force: Boolean): Boolean {
        if (force || state == null) return true
        val lastAttempt = state.lastAttemptAt ?: return true
        return !(state.lastAttemptFailed() && now - lastAttempt < failureCooldownMillis)
    }

    /**
     * True only when [serverToken] is not null and equals the stored token, a full pass was
     * recorded, and `now - lastFullPassAt < changeTokenMaxSkipMillis`. False otherwise,
     * including when [state] is null.
     */
    fun canSkipWithChangeToken(state: LibrarySyncStateEntity?, serverToken: String?, now: Long): Boolean {
        if (state == null || serverToken == null || serverToken != state.changeToken) return false
        val lastFullPass = state.lastFullPassAt ?: return false
        return now - lastFullPass < changeTokenMaxSkipMillis
    }
}

/**
 * True when the last attempt of this resource failed: `last_attempt_at` is set and either there
 * was never a success or the attempt is newer than the last success. False for no row.
 */
fun LibrarySyncStateEntity?.lastAttemptFailed(): Boolean {
    val lastAttempt = this?.lastAttemptAt ?: return false
    val lastSuccess = lastSuccessAt
    return lastSuccess == null || lastAttempt > lastSuccess
}
