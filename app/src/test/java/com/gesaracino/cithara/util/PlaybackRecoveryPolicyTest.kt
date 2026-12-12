package com.gesaracino.cithara.util

import com.gesaracino.cithara.util.PlaybackRecoveryPolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How many times, and how late, the service may prepare a failed player again (BAT-01). */
class PlaybackRecoveryPolicyTest {

    private var now = 0L
    private val policy = PlaybackRecoveryPolicy { now }

    private fun s(seconds: Long) = seconds * 1_000

    /** An error [afterMs] after the previous event. */
    private fun errorAfter(afterMs: Long, playWhenReady: Boolean = true): Verdict {
        now += afterMs
        return policy.onError(playWhenReady)
    }

    /** The retry the verdict asked for starts: at once, or once its wait is over. */
    private fun start(verdict: Verdict) {
        if (verdict is Verdict.RetryAfter) now += verdict.delayMs
    }

    @Test
    fun theFirstErrorIsRetriedAtOnce() {
        assertEquals(Verdict.RetryNow, errorAfter(0))
    }

    @Test
    fun laterErrorsWaitFiveFifteenThenThirtySeconds() {
        assertEquals(Verdict.RetryNow, errorAfter(0))
        assertEquals(Verdict.RetryAfter(s(5)), errorAfter(s(1)))
        assertEquals(Verdict.RetryAfter(s(15)), errorAfter(s(6)))
        assertEquals(Verdict.RetryAfter(s(30)), errorAfter(s(16)))
    }

    @Test
    fun afterFourRetriesItGivesUp() {
        errorAfter(0)
        errorAfter(s(1))
        errorAfter(s(1))
        errorAfter(s(1))
        assertEquals(Verdict.GiveUp, errorAfter(s(1)))
        assertTrue(policy.givenUp)
    }

    @Test
    fun aRetryThatWouldStartAfterTheBudgetIsNotScheduled() {
        // Three retries used, the third attempt fails at 130 s: the fourth would start at 160 s,
        // past the 150 s budget, although a retry is still left.
        errorAfter(0)
        errorAfter(s(60))
        errorAfter(s(40))
        assertEquals(Verdict.GiveUp, errorAfter(s(30)))
        assertTrue(policy.givenUp)
    }

    @Test
    fun aRetryThatStartsExactlyAtTheBudgetIsStillAllowed() {
        errorAfter(0)
        errorAfter(s(60))
        errorAfter(s(40))
        // The error at 120 s plus the wait of 30 s starts the retry at exactly 150 s.
        assertEquals(Verdict.RetryAfter(s(30)), errorAfter(s(20)))
    }

    @Test
    fun aServerThatTimesOutIsGivenUpAfterTwoMinutesFive() {
        // Each attempt fails 35 s after it starts.
        val starts = mutableListOf<Long>()
        var verdict = errorAfter(0)
        start(verdict)
        starts += now
        for (i in 1..2) {
            verdict = errorAfter(s(35))
            start(verdict)
            starts += now
        }
        assertEquals(listOf(0L, s(40), s(90)), starts)
        assertEquals(Verdict.GiveUp, errorAfter(s(35)))
        assertEquals(s(125), now)
    }

    @Test
    fun aServerThatRefusesIsGivenUpAfterAboutAMinute() {
        val starts = mutableListOf<Long>()
        var verdict = errorAfter(0)
        start(verdict)
        starts += now
        for (i in 1..3) {
            verdict = errorAfter(s(3))
            start(verdict)
            starts += now
        }
        assertEquals(listOf(0L, s(8), s(26), s(59)), starts)
        assertEquals(Verdict.GiveUp, errorAfter(s(3)))
        assertEquals(s(62), now)
    }

    @Test
    fun aPausedPlayerGetsOneRetryAndNoMore() {
        assertEquals(Verdict.RetryNow, errorAfter(0, playWhenReady = false))
        assertEquals(Verdict.Stay, errorAfter(s(3), playWhenReady = false))
        assertEquals(Verdict.Stay, errorAfter(s(3), playWhenReady = false))
    }

    @Test
    fun aPausedPlayerIsNeverGivenUp() {
        repeat(10) { errorAfter(s(20), playWhenReady = false) }
        assertFalse(policy.givenUp)
    }

    @Test
    fun aRetryThatComesDueAfterTheBudgetGivesUp() {
        errorAfter(0)
        assertEquals(Verdict.RetryAfter(s(5)), errorAfter(s(3)))
        // The phone slept through the wait.
        now += s(300)
        assertEquals(Verdict.GiveUp, policy.onRetryDue(true))
        assertTrue(policy.givenUp)
    }

    @Test
    fun aRetryThatComesDueInTimeIsRun() {
        errorAfter(0)
        errorAfter(s(3))
        now += s(5)
        assertEquals(Verdict.RetryNow, policy.onRetryDue(true))
        assertFalse(policy.givenUp)
    }

    @Test
    fun aRetryThatComesDueWhilePausedDoesNothing() {
        errorAfter(0)
        errorAfter(s(3))
        now += s(5)
        assertEquals(Verdict.Stay, policy.onRetryDue(false))
        assertFalse(policy.givenUp)
    }

    @Test
    fun afterGivingUpNothingIsAllowedUntilThePlayerLeavesIdle() {
        repeat(5) { errorAfter(s(1)) }
        assertTrue(policy.givenUp)
        assertEquals(Verdict.Stay, policy.onRetryDue(true))
        policy.onItemChanged()
        assertTrue(policy.givenUp)

        policy.onLeftIdleByOthers()
        assertFalse(policy.givenUp)
    }

    @Test
    fun theErrorAfterGivingUpStartsAFreshEpisode() {
        repeat(5) { errorAfter(s(1)) }
        assertTrue(policy.givenUp)

        assertEquals(Verdict.RetryNow, errorAfter(s(1)))
        assertFalse(policy.givenUp)
        assertEquals(Verdict.RetryAfter(s(5)), errorAfter(s(1)))
    }

    @Test
    fun playbackThatHeldForAMinuteGetsAFreshBudget() {
        errorAfter(0)
        errorAfter(s(1))
        errorAfter(s(1))
        policy.onReady()
        assertEquals(Verdict.RetryNow, errorAfter(PlaybackRecoveryPolicy.HELD_MS))
        assertEquals(Verdict.RetryAfter(s(5)), errorAfter(s(1)))
    }

    @Test
    fun aStreamThatPlaysBrieflyBetweenFailuresKeepsItsBudget() {
        errorAfter(0)
        errorAfter(s(1))
        policy.onReady()
        assertEquals(Verdict.RetryAfter(s(15)), errorAfter(PlaybackRecoveryPolicy.HELD_MS - 1))
        // It was ready again for a few seconds only; the budget runs out as it would have.
        policy.onReady()
        errorAfter(s(10))
        assertEquals(Verdict.GiveUp, errorAfter(s(10)))
    }

    @Test
    fun anotherSongStartsAFreshEpisode() {
        errorAfter(0)
        errorAfter(s(1))
        errorAfter(s(1))
        policy.onItemChanged()
        assertEquals(Verdict.RetryNow, errorAfter(s(1)))
        assertEquals(Verdict.RetryAfter(s(5)), errorAfter(s(1)))
    }

    @Test
    fun aPlayerThatLeftIdleForAnotherReasonStartsAFreshEpisode() {
        errorAfter(0)
        errorAfter(s(1))
        policy.onLeftIdleByOthers()
        assertEquals(Verdict.RetryNow, errorAfter(s(1)))
    }
}
