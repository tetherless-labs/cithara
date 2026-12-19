package com.gesaracino.cithara.media3contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/** The outcome policy of [Media3ContractRule]: every combination of annotation, listed version and result. */
class Media3ContractRuleTest {
    private class Subject {
        @KnownUpstreamDefect(id = "UD-X", issue = "issue-url", affectedMedia3Versions = ["1.0.0", "1.1.0"], summary = "it breaks",
            expectedFailureMessage = "expected \\d+ but was \\d+")
        fun known() = Unit

        fun plain() = Unit
    }

    private fun description(method: String): Description {
        val annotations = Subject::class.java.getMethod(method).annotations
        return Description.createTestDescription(Subject::class.java, method, *annotations)
    }

    private class Outcome(val thrown: Throwable?, val out: String)

    private fun run(method: String, version: String, body: () -> Unit): Outcome {
        val captured = ByteArrayOutputStream()
        val original = System.out
        System.setOut(PrintStream(captured, true))
        var thrown: Throwable? = null
        try {
            Media3ContractRule(version).apply(object : Statement() {
                override fun evaluate() = body()
            }, description(method)).evaluate()
        } catch (t: Throwable) {
            thrown = t
        } finally {
            System.setOut(original)
        }
        return Outcome(thrown, captured.toString())
    }

    @Test
    fun aTestWithoutTheAnnotation_runsNormally_passAndFailureAreUntouched() {
        val pass = run("plain", "1.0.0") {}
        assertEquals(null, pass.thrown)
        assertEquals("", pass.out)
        val failure = AssertionError("boom")
        assertTrue(run("plain", "1.0.0") { throw failure }.thrown === failure)
    }

    @Test
    fun listedVersion_assertionError_isASkipNamingTheDefect_neverAPass() {
        val outcome = run("known", "1.1.0") { throw AssertionError("expected 1 but was 0") }
        val thrown = outcome.thrown
        assertTrue("an assumption violation, was $thrown", thrown is AssumptionViolatedException)
        assertEquals(
            "KNOWN UPSTREAM DEFECT UD-X (issue-url; Media3 1.1.0): it breaks — expected 1 but was 0",
            thrown!!.message,
        )
        assertEquals("", outcome.out)
    }

    @Test
    fun listedVersion_nonMatchingAssertionError_blocks_andNamesTheAnnotation() {
        val original = AssertionError("the :remote controller connected")
        val thrown = run("known", "1.1.0") { throw original }.thrown
        assertTrue("an AssertionError, was $thrown", thrown is AssertionError)
        assertFalse(thrown is AssumptionViolatedException)
        assertTrue(thrown!!.message!!, thrown.message!!.contains("@KnownUpstreamDefect UD-X"))
        assertTrue(thrown.message!!, thrown.message!!.contains("expected \\d+ but was \\d+"))
        assertTrue(thrown.message!!, thrown.message!!.endsWith("the :remote controller connected"))
        assertTrue(thrown.cause === original)
    }

    @Test
    fun listedVersion_nullMessageAssertionError_blocks() {
        assertTrue(run("known", "1.1.0") { throw AssertionError() }.thrown !is AssumptionViolatedException)
    }

    @Test
    fun listedVersion_illegalStateException_blocks() {
        val error = IllegalStateException("expected 1 but was 0")
        assertTrue(run("known", "1.1.0") { throw error }.thrown === error)
    }

    @Test
    fun listedVersion_anyOtherThrowable_isRethrown() {
        val error = IllegalStateException("not an assertion")
        assertTrue(run("known", "1.0.0") { throw error }.thrown === error)
        val os = OutOfMemoryError("x")
        assertTrue(run("known", "1.0.0") { throw os }.thrown === os)
    }

    @Test
    fun listedVersion_pass_isPrintedAsUnexpectedPass_andPasses() {
        val outcome = run("known", "1.0.0") {}
        assertEquals(null, outcome.thrown)
        assertEquals(
            "MEDIA3-CONTRACT UNEXPECTED-PASS id=UD-X test=Subject#known media3=1.0.0 issue=issue-url",
            outcome.out.trim(),
        )
    }

    @Test
    fun unlistedVersion_failure_blocks() {
        val failure = AssertionError("still broken")
        val outcome = run("known", "2.0.0") { throw failure }
        assertTrue(outcome.thrown === failure)
        assertFalse(outcome.thrown is AssumptionViolatedException)
        assertEquals("", outcome.out)
    }

    @Test
    fun unlistedVersion_pass_isPrintedAsPassOnUnlistedVersion() {
        val outcome = run("known", "2.0.0") {}
        assertEquals(null, outcome.thrown)
        assertEquals(
            "MEDIA3-CONTRACT PASS-ON-UNLISTED-VERSION id=UD-X test=Subject#known media3=2.0.0 issue=issue-url",
            outcome.out.trim(),
        )
    }
}
