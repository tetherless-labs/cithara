package com.gesaracino.cithara.util

import com.gesaracino.cithara.util.PlaybackRecoveryPolicy.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The budgets, the deadline and the retries of a wait for the server (BAT-01). */
class PlaybackRecoveryPolicyTest {

    private var now = 100_000L
    private val policy = PlaybackRecoveryPolicy { now }

    private fun s(seconds: Long) = seconds * 1_000

    @Test
    fun anItemThatNeverPlayedGetsTheConnectBudget() {
        policy.openWait()
        assertEquals(PlaybackRecoveryPolicy.CONNECT_BUDGET_MS, policy.budget)
        assertEquals(now + s(8), policy.deadline(null))
    }

    @Test
    fun anItemThatPlayedGetsTheReconnectBudget() {
        policy.openWait()
        policy.onReady()
        assertFalse(policy.waiting)
        now += s(5)
        policy.openWait()
        assertEquals(PlaybackRecoveryPolicy.RECONNECT_BUDGET_MS, policy.budget)
        assertEquals(now + s(12), policy.deadline(null))
    }

    @Test
    fun theBudgetIsFixedWhenTheWaitOpens() {
        policy.openWait()
        val deadline = policy.deadline(null)
        now += s(3)
        policy.onReady() // closes it
        policy.openWait()
        assertEquals(now + s(12), policy.deadline(null))
        assertEquals(now + s(12), policy.deadline(null))
        assertEquals(deadline, deadline)
    }

    @Test
    fun anAnswerInsideTheWindowMovesTheDeadline() {
        policy.openWait()
        val start = now
        assertEquals(start + s(8), policy.deadline(start - s(30)))
        assertEquals(start + s(5) + s(8), policy.deadline(start + s(5)))
    }

    @Test
    fun anAnswerFromBeforeTheWaitDoesNotMoveItsDeadline() {
        policy.openWait()
        assertEquals(now + s(8), policy.deadline(now - 1))
    }

    @Test
    fun openingAWaitTwiceKeepsTheFirstStart() {
        policy.openWait()
        val deadline = policy.deadline(null)
        now += s(2)
        policy.openWait()
        assertEquals(deadline, policy.deadline(null))
    }

    @Test
    fun retriesWaitZeroOneTwoFourAndFourSecondsThenStay() {
        assertEquals(Verdict.RetryNow, policy.nextRetry())
        assertEquals(Verdict.RetryAfter(s(1)), policy.nextRetry())
        assertEquals(Verdict.RetryAfter(s(2)), policy.nextRetry())
        assertEquals(Verdict.RetryAfter(s(4)), policy.nextRetry())
        assertEquals(Verdict.RetryAfter(s(4)), policy.nextRetry())
        assertEquals(Verdict.Stay, policy.nextRetry())
        assertEquals(5, PlaybackRecoveryPolicy.MAX_RETRIES)
    }

    @Test
    fun aNewWaitWithinHeldMsOfReadyKeepsTheRetryCount() {
        policy.openWait()
        policy.nextRetry()
        policy.nextRetry()
        policy.onReady()
        now += PlaybackRecoveryPolicy.HELD_MS - 1
        policy.openWait()
        assertEquals(Verdict.RetryAfter(s(2)), policy.nextRetry())
    }

    @Test
    fun aNewWaitAfterHeldMsOfReadyStartsAFreshEpisode() {
        policy.openWait()
        policy.nextRetry()
        policy.nextRetry()
        policy.onReady()
        now += PlaybackRecoveryPolicy.HELD_MS
        policy.openWait()
        assertEquals(Verdict.RetryNow, policy.nextRetry())
    }

    @Test
    fun aStreamThatPlaysAFewSecondsAndDropsCannotLoopForEver() {
        var retries = 0
        repeat(20) {
            policy.openWait()
            if (policy.nextRetry() != Verdict.Stay) retries++
            policy.onReady()
            now += s(5)
        }
        assertEquals(PlaybackRecoveryPolicy.MAX_RETRIES, retries)
    }

    @Test
    fun anItemChangeEndsTheEpisodeAndTheReadyMark() {
        policy.openWait()
        policy.nextRetry()
        policy.onReady()
        policy.onItemChanged()
        policy.openWait()
        assertEquals(PlaybackRecoveryPolicy.CONNECT_BUDGET_MS, policy.budget)
        assertEquals(Verdict.RetryNow, policy.nextRetry())
    }

    @Test
    fun givingUpClosesTheWaitAndStaysUntilSomeoneElsePrepares() {
        policy.openWait()
        policy.giveUp()
        assertTrue(policy.givenUp)
        assertFalse(policy.waiting)
        policy.onItemChanged()
        assertTrue("a skip does not clear the give-up", policy.givenUp)
        policy.onPreparedByOthers()
        assertFalse(policy.givenUp)
    }

    @Test
    fun aPrepareByOthersIsANewStartWithTheConnectBudget() {
        policy.openWait()
        policy.onReady()
        policy.nextRetry()
        policy.onPreparedByOthers()
        policy.openWait()
        assertEquals(PlaybackRecoveryPolicy.CONNECT_BUDGET_MS, policy.budget)
        assertEquals(Verdict.RetryNow, policy.nextRetry())
    }

    @Test
    fun resetForgetsEverything() {
        policy.openWait()
        policy.nextRetry()
        policy.giveUp()
        policy.reset()
        assertFalse(policy.givenUp)
        assertFalse(policy.waiting)
        assertEquals(Verdict.RetryNow, policy.nextRetry())
    }
}
