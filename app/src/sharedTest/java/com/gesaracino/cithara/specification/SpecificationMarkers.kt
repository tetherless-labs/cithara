package com.gesaracino.cithara.specification

/**
 * Marks a test that asserts the approved behaviour of a specification which the app does not meet today. The test keeps
 * its assertions; [SpecificationRule] reports its recorded failure as a skipped test named "KNOWN DEVIATION", never as
 * a pass. Any other failure blocks, and a pass fails: then remove the marker and raise the state of the specification.
 *
 * Only for deterministic failures: a test that sometimes passes must not carry it.
 *
 * @param specification the identifier of the specification, `BS-nnn-nnn`.
 * @param expectedFailureMessage a regular expression (searched, not anchored; `.` matches line breaks) that the message
 *   of the deviation's own [AssertionError] matches.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class KnownDeviation(val specification: String, val expectedFailureMessage: String)

/**
 * Marks a test that records what happens where the expected behaviour is not decided. It asserts nothing about the
 * recorded value: it records it with [SpecificationRule.record], and the rule reports the test as a skipped test named
 * "OBSERVATION", never as a pass. It fails if it throws or records nothing.
 *
 * @param specification the identifier of the specification, `BS-nnn-nnn`.
 * @param subject what is recorded, in a few words.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Observation(val specification: String, val subject: String)
