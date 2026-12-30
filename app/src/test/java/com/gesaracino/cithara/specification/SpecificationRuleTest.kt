package com.gesaracino.cithara.specification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** The outcome policy of [SpecificationRule]: every combination of marker and result. */
class SpecificationRuleTest {
    @Suppress("unused")
    private class Subject {
        fun plain() = Unit

        @KnownDeviation("BS-003-006", "expected \\d+ but was \\d+")
        fun known() = Unit

        @KnownDeviation("BS-003-006", "first.second")
        fun knownOverTwoLines() = Unit

        @Observation("BS-003-007", "the offered actions")
        fun observed() = Unit

        @KnownDeviation("BS-003-006", "x")
        @Observation("BS-003-007", "y")
        fun both() = Unit

        @KnownDeviation("BS-3-6", "x")
        fun badIdentifierOfADeviation() = Unit

        @Observation("BS-003-006 and more", "y")
        fun badIdentifierOfAnObservation() = Unit

        @KnownDeviation("BS-003-006", "")
        fun emptyPattern() = Unit

        @Observation("BS-003-007", " ")
        fun emptySubject() = Unit
    }

    private class Outcome(val thrown: Throwable?, val ran: Boolean)

    private val rule = SpecificationRule()

    private fun run(method: String, body: () -> Unit = {}): Outcome {
        val annotations = Subject::class.java.getMethod(method).annotations
        val description = Description.createTestDescription(Subject::class.java, method, *annotations)
        var ran = false
        val statement = object : Statement() {
            override fun evaluate() {
                ran = true
                body()
            }
        }
        var thrown: Throwable? = null
        try {
            rule.apply(statement, description).evaluate()
        } catch (t: Throwable) {
            thrown = t
        }
        return Outcome(thrown, ran)
    }

    private fun assertFails(outcome: Outcome, vararg parts: String): Throwable {
        val thrown = outcome.thrown
        assertTrue("a failure, never a skip, was $thrown", thrown is AssertionError)
        val message = thrown?.message.orEmpty()
        parts.forEach { assertTrue("'$it' in: $message", message.contains(it)) }
        return thrown!!
    }

    private fun assertSkips(outcome: Outcome, message: String) {
        assertTrue("an assumption violation, was ${outcome.thrown}", outcome.thrown is AssumptionViolatedException)
        assertEquals(message, outcome.thrown!!.message)
    }

    @Test
    fun aTestWithoutAMarker_isUntouched() {
        assertNull(run("plain") { rule.record("ignored") }.thrown)
        val failure = AssertionError("boom")
        assertTrue(run("plain") { throw failure }.thrown === failure)
        val skip = AssumptionViolatedException("not here")
        assertTrue(run("plain") { throw skip }.thrown === skip)
    }

    @Test
    fun knownDeviation_theRecordedFailure_isASkipNamingIt_neverAPass() {
        assertSkips(
            run("known") { throw AssertionError("expected 1 but was 0") },
            "KNOWN DEVIATION BS-003-006: expected 1 but was 0",
        )
    }

    @Test
    fun knownDeviation_thePatternIsSearched_andADotMatchesALineBreak() {
        assertSkips(
            run("knownOverTwoLines") { throw AssertionError("the first\nsecond line") },
            "KNOWN DEVIATION BS-003-006: the first\nsecond line",
        )
    }

    @Test
    fun knownDeviation_anotherAssertionError_fails() {
        val original = AssertionError("the request was not sent")
        val thrown = assertFails(
            run("known") { throw original },
            "@KnownDeviation BS-003-006",
            "expected \\d+ but was \\d+",
            "the request was not sent",
        )
        assertTrue(thrown.cause === original)
    }

    @Test
    fun knownDeviation_anAssertionErrorWithoutAMessage_fails() {
        val original = AssertionError()
        assertTrue(assertFails(run("known") { throw original }, "@KnownDeviation BS-003-006").cause === original)
    }

    @Test
    fun knownDeviation_anotherThrowable_fails_alsoWithTheExpectedMessage() {
        val original = IllegalStateException("expected 1 but was 0")
        assertTrue(assertFails(run("known") { throw original }, "@KnownDeviation BS-003-006").cause === original)
    }

    @Test
    fun knownDeviation_aFailedAssumption_fails_andIsNoSilentSkip() {
        assertFails(run("known") { assumeTrue("expected 1 but was 0", false) }, "@KnownDeviation BS-003-006")
    }

    @Test
    fun knownDeviation_aPass_fails() {
        assertFails(
            run("known"),
            "UNEXPECTED PASS BS-003-006",
            "Remove the marker and raise the state in docs/testing/specifications",
        )
    }

    @Test
    fun observation_aPassWithRecordedValues_isASkipNamingThem_neverAPass() {
        assertSkips(
            run("observed") {
                rule.record("retry")
                rule.record("discard")
            },
            "OBSERVATION BS-003-007: the offered actions: retry; discard",
        )
    }

    @Test
    fun observation_aPassWithoutARecordedValue_fails_alsoAfterAnEarlierRecord() {
        run("observed") { rule.record("an earlier run") }
        assertFails(run("observed"), "@Observation BS-003-007", "recorded no value")
        assertFails(run("observed") { rule.record("  ") }, "recorded no value")
    }

    @Test
    fun observation_anyThrowable_fails_alsoWithARecordedValue() {
        for (original in listOf(AssertionError("boom"), IllegalStateException("boom"), AssumptionViolatedException("no"))) {
            val outcome = run("observed") {
                rule.record("retry")
                throw original
            }
            assertTrue(assertFails(outcome, "@Observation BS-003-007").cause === original)
        }
    }

    @Test
    fun aWrongMarker_failsWithoutRunningTheTest() {
        val cases = mapOf(
            "both" to "not both",
            "badIdentifierOfADeviation" to "BS-nnn-nnn",
            "badIdentifierOfAnObservation" to "BS-nnn-nnn",
            "emptyPattern" to "expectedFailureMessage is empty",
            "emptySubject" to "subject is empty",
        )
        for ((method, message) in cases) {
            val outcome = run(method)
            assertFails(outcome, message)
            assertTrue("the body of $method did not run", !outcome.ran)
        }
    }
}
