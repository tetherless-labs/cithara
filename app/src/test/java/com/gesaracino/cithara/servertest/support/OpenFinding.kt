package com.gesaracino.cithara.servertest.support

import org.junit.runner.Description

/**
 * Marks an integration case that covers an open finding of the API assessment (`F-07`, `F-23`, ...).
 *
 * The case still runs, so the day the fix lands it is noticed. [SkipLedger] (the rule every
 * integration class declares) decides the outcome:
 * - the case fails: the failure is swallowed, the case passes, and the ledger gets a row of category
 *   `open finding` with the reason `expected failure (F-xx)`. The failure message is not kept: it
 *   can hold a request or a value from the server;
 * - the case passes: the finding is fixed. The ledger gets `finding fixed: remove the annotation
 *   (F-xx)` and the line is also printed, but the run stays green (see [SkipLedger]);
 * - the case is skipped through [SkipLedger.skip]: the skip is recorded with its own category.
 *
 * Put it on a test method, or on a class when every case of the class covers the same finding.
 * The annotation is removed only by the release tasks REL-001 and REL-002, so the task that fixes a
 * finding never has to edit a suite file.
 *
 * @property value the finding id, `F-` and two or three digits; anything else fails the case
 */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class OpenFinding(val value: String)

/** Reads [OpenFinding] from a test description. */
internal object OpenFindings {
    private val ID = Regex("F-\\d{2,3}")

    /**
     * The finding id that applies to [description] (the method's annotation wins over the class's),
     * or null when the case covers no open finding.
     *
     * @throws AssertionError when the annotation carries something that is not a finding id, so a
     * typo cannot hide a failing case
     */
    fun of(description: Description): String? {
        val annotation = description.getAnnotation(OpenFinding::class.java)
            ?: description.testClass?.getAnnotation(OpenFinding::class.java)
            ?: return null
        if (!ID.matches(annotation.value)) {
            throw AssertionError("@OpenFinding needs a finding id such as F-07, not '${annotation.value}'")
        }
        return annotation.value
    }
}
