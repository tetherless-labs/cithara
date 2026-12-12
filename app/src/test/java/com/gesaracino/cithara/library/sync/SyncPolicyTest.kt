package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPolicyTest {
    private val policy = SyncPolicy()
    private val now = 10_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun state(
        resource: SyncResource = SyncResource.ALBUM_CATALOGUE,
        lastAttemptAt: Long? = null,
        lastSuccessAt: Long? = null,
        lastFullPassAt: Long? = null,
        changeToken: String? = null,
    ) = LibrarySyncStateEntity(
        serverId = "A",
        resource = resource.name,
        scope = "all",
        lastAttemptAt = lastAttemptAt,
        lastSuccessAt = lastSuccessAt,
        lastFullPassAt = lastFullPassAt,
        lastError = null,
        generation = 1,
        changeToken = changeToken,
    )

    @Test
    fun defaultTtlsFollowOd3() {
        assertEquals(12L * 3_600_000, policy.ttlMillis[SyncResource.ALBUM_CATALOGUE])
        assertEquals(24L * 3_600_000, policy.ttlMillis[SyncResource.ALBUM_DETAIL])
        assertEquals(3_600_000L, policy.ttlMillis[SyncResource.ALBUM_LIST])
        assertEquals(30_000L, policy.failureCooldownMillis)
        assertEquals(7 * day, policy.changeTokenMaxSkipMillis)
    }

    @Test
    fun artistTtlsFollowD4() {
        assertEquals(12L * 3_600_000, policy.ttlMillis[SyncResource.ARTIST_INDEX])
        assertEquals(24L * 3_600_000, policy.ttlMillis[SyncResource.ARTIST_DETAIL])
    }

    @Test
    fun genreAndPlaylistCatalogueTtlsAreTwelveHours() {
        val ttl = 12L * 3_600_000
        for (resource in listOf(SyncResource.GENRE_INDEX, SyncResource.PLAYLIST_CATALOGUE)) {
            assertEquals(ttl, policy.ttlMillis[resource])
            assertEquals(Freshness.FRESH, policy.freshness(state(resource, lastSuccessAt = now - ttl + 1), now))
            assertEquals(Freshness.STALE, policy.freshness(state(resource, lastSuccessAt = now - ttl), now))
        }
    }

    @Test
    fun starredTtlIsOneHour() {
        assertEquals(3_600_000L, policy.ttlMillis[SyncResource.STARRED])
    }

    @Test
    fun neverWhenNoRowOrNoSuccess() {
        assertEquals(Freshness.NEVER, policy.freshness(null, now))
        assertEquals(Freshness.NEVER, policy.freshness(state(lastAttemptAt = now - 1), now))
    }

    @Test
    fun freshAndStaleAroundTheTtlForEveryResourceWithATtl() {
        for (resource in SyncResource.entries.filter { it in policy.ttlMillis }) {
            val ttl = policy.ttlMillis.getValue(resource)
            assertEquals(
                "$resource fresh at ttl-1",
                Freshness.FRESH,
                policy.freshness(state(resource, lastSuccessAt = now - (ttl - 1)), now),
            )
            assertEquals(
                "$resource stale at ttl",
                Freshness.STALE,
                policy.freshness(state(resource, lastSuccessAt = now - ttl), now),
            )
            assertEquals(
                "$resource stale at ttl+1",
                Freshness.STALE,
                policy.freshness(state(resource, lastSuccessAt = now - (ttl + 1)), now),
            )
        }
    }

    @Test
    fun onlyTheOutboxesHaveNoTtlAndAreAlwaysStale() {
        // SYNC-003: the play outbox is the second single-flight-only key, with no TTL and no state row.
        assertEquals(
            listOf(SyncResource.FAVORITE_OUTBOX, SyncResource.PLAY_OUTBOX, SyncResource.SERVER_FINGERPRINT),
            SyncResource.entries.filter { it !in policy.ttlMillis },
        )
        for (outbox in listOf(SyncResource.FAVORITE_OUTBOX, SyncResource.PLAY_OUTBOX)) {
            assertEquals(Freshness.STALE, policy.freshness(state(outbox, lastSuccessAt = now), now))
        }
    }

    @Test
    fun freshDataKeepsItsScanTokenSkip() {
        val s = state(lastSuccessAt = now - 100, lastFullPassAt = now - 100, changeToken = "same")
        assertEquals(Freshness.FRESH, policy.freshness(s, now))
        assertTrue(policy.canSkipWithChangeToken(s, "same", now))
        assertFalse(policy.canSkipWithChangeToken(s, "different", now))
    }

    @Test
    fun unknownResourceNameIsStale() {
        val unknown = state(lastSuccessAt = now).copy(resource = "FUTURE_RESOURCE")
        assertEquals(Freshness.STALE, policy.freshness(unknown, now))
    }

    @Test
    fun attemptAllowedWithoutRowOrAttempt() {
        assertTrue(policy.shouldAttempt(null, now, force = false))
        assertTrue(policy.shouldAttempt(state(), now, force = false))
    }

    @Test
    fun cooldownAfterFailedAttemptBlocksUnlessForced() {
        // Never succeeded, attempted 29.999 s ago.
        val neverSucceeded = state(lastAttemptAt = now - 29_999)
        assertFalse(policy.shouldAttempt(neverSucceeded, now, force = false))
        assertTrue(policy.shouldAttempt(neverSucceeded, now, force = true))

        // Succeeded long ago, the later attempt failed.
        val failedAfterSuccess = state(lastAttemptAt = now - 1_000, lastSuccessAt = now - 100_000)
        assertFalse(policy.shouldAttempt(failedAfterSuccess, now, force = false))
        assertTrue(policy.shouldAttempt(failedAfterSuccess, now, force = true))
    }

    @Test
    fun cooldownExpiresAfter30Seconds() {
        assertTrue(policy.shouldAttempt(state(lastAttemptAt = now - 30_000), now, force = false))
        assertTrue(policy.shouldAttempt(state(lastAttemptAt = now - 60_000), now, force = false))
    }

    @Test
    fun noCooldownAfterASuccessfulAttempt() {
        // The attempt ended in a success (same ms or later).
        assertTrue(policy.shouldAttempt(state(lastAttemptAt = now - 1_000, lastSuccessAt = now - 1_000), now, false))
        assertTrue(policy.shouldAttempt(state(lastAttemptAt = now - 2_000, lastSuccessAt = now - 1_000), now, false))
    }

    @Test
    fun changeTokenSkipWhenEqualAndRecentFullPass() {
        val s = state(lastFullPassAt = now - 7 * day + 1, changeToken = "t1")
        assertTrue(policy.canSkipWithChangeToken(s, "t1", now))
    }

    @Test
    fun changeTokenNoSkipCases() {
        val s = state(lastFullPassAt = now - day, changeToken = "t1")
        assertFalse("different token", policy.canSkipWithChangeToken(s, "t2", now))
        assertFalse("null server token", policy.canSkipWithChangeToken(s, null, now))
        assertFalse(
            "null state token",
            policy.canSkipWithChangeToken(state(lastFullPassAt = now - day, changeToken = null), "t1", now),
        )
        assertFalse(
            "no full pass",
            policy.canSkipWithChangeToken(state(lastFullPassAt = null, changeToken = "t1"), "t1", now),
        )
        assertFalse(
            "full pass at 7 days",
            policy.canSkipWithChangeToken(state(lastFullPassAt = now - 7 * day, changeToken = "t1"), "t1", now),
        )
        assertFalse(
            "full pass over 7 days",
            policy.canSkipWithChangeToken(state(lastFullPassAt = now - 8 * day, changeToken = "t1"), "t1", now),
        )
        assertFalse("null state", policy.canSkipWithChangeToken(null, "t1", now))
    }
}
