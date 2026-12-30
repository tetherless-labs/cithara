package com.gesaracino.cithara.specification

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The outcome policy of the tests that carry [KnownDeviation] or [Observation]. A test with neither runs as usual. A
 * marked test never passes: it is skipped with a message that says what it is, or it fails.
 *
 * - [KnownDeviation]: an [AssertionError] whose message matches the recorded pattern becomes the skip
 *   "KNOWN DEVIATION". Every other throwable fails, a failed assumption included, and so does a pass. The failure may
 *   come from the test or from its setup, so the pattern has to be specific to the deviation. Only for deterministic
 *   failures: a test that sometimes passes must not carry the marker.
 * - [Observation]: a test that passes and recorded a value becomes the skip "OBSERVATION". It fails if it throws or
 *   recorded nothing.
 *
 * Both markers on one test, a specification that is not `BS-nnn-nnn`, or an empty pattern or subject fail the test
 * without running it.
 */
class SpecificationRule : TestRule {
    private val values = CopyOnWriteArrayList<String>()

    /** Records what an [Observation] test saw. A blank value is not a value. */
    fun record(value: String) {
        if (value.isNotBlank()) values.add(value)
    }

    override fun apply(base: Statement, description: Description): Statement {
        val deviation = description.getAnnotation(KnownDeviation::class.java)
        val observation = description.getAnnotation(Observation::class.java)
        if (deviation == null && observation == null) return base
        return object : Statement() {
            override fun evaluate() {
                values.clear()
                when {
                    deviation != null && observation != null ->
                        throw AssertionError("A test carries @KnownDeviation or @Observation, not both.")
                    deviation != null -> evaluate(base, deviation)
                    observation != null -> evaluate(base, observation)
                }
            }
        }
    }

    private fun evaluate(base: Statement, marker: KnownDeviation) {
        val name = "@KnownDeviation ${marker.specification}"
        requireSpecification(name, marker.specification)
        val pattern = marker.expectedFailureMessage
        if (pattern.isBlank()) throw AssertionError("$name: expectedFailureMessage is empty.")
        val expected = Regex("(?s)$pattern")
        try {
            base.evaluate()
        } catch (e: Throwable) {
            val message = (e as? AssertionError)?.message
            if (message != null && expected.containsMatchIn(message)) {
                throw AssumptionViolatedException("KNOWN DEVIATION ${marker.specification}: $message")
            }
            throw AssertionError(
                "NOT THE KNOWN DEVIATION: the test is marked $name, but this failure is not the recorded one " +
                    "(expectedFailureMessage /$pattern/): $e",
                e,
            )
        }
        throw AssertionError(
            "UNEXPECTED PASS ${marker.specification}: the test is marked as a known deviation and passed. " +
                "Remove the marker and raise the state in docs/testing/specifications.",
        )
    }

    private fun evaluate(base: Statement, marker: Observation) {
        val name = "@Observation ${marker.specification}"
        requireSpecification(name, marker.specification)
        if (marker.subject.isBlank()) throw AssertionError("$name: subject is empty.")
        try {
            base.evaluate()
        } catch (e: Throwable) {
            throw AssertionError("$name: the test failed before it could report its observation: $e", e)
        }
        if (values.isEmpty()) throw AssertionError("$name: the test recorded no value. Call record(...).")
        throw AssumptionViolatedException(
            "OBSERVATION ${marker.specification}: ${marker.subject}: ${values.joinToString("; ")}",
        )
    }

    private fun requireSpecification(name: String, specification: String) {
        if (!SPECIFICATION.matches(specification)) {
            throw AssertionError("$name: the specification is not of the form BS-nnn-nnn.")
        }
    }

    private companion object {
        val SPECIFICATION = Regex("""BS-\d{3}-\d{3}""")
    }
}
