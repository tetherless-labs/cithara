package com.gesaracino.cithara.testutil.subsonic

/**
 * Names the requirements of the catalogue (`API_TEST_COVERAGE_PLAN.md` section 4, copied to
 * `app/src/test/resources/subsonic/requirements.txt`) that a test covers.
 *
 * On a method it covers that test; on a class it covers every `@Test` method of the class, and is
 * added to the ids of the method's own annotation. `SpecTraceabilityReportTest` scans the compiled
 * tests, rejects an id that is not in the catalogue (a typo fails the build) and writes
 * `app/build/reports/spec-traceability.md`.
 *
 * Kotlin: `@SpecRequirement("SUB-AUTH-001", "SUB-REQ-001")`.
 * Java: `@SpecRequirement(ids = {"SUB-AUTH-001", "SUB-REQ-001"})`, or `ids = "SUB-AUTH-001"` for one.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
annotation class SpecRequirement(vararg val ids: String)
