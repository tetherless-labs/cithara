package com.gesaracino.cithara.media3contract

/**
 * Marks a Media3 contract test that fails today because of a known defect of the library, not of Cithara. The test keeps
 * its original assertions; [Media3ContractRule] reports its failure on the listed versions as a skipped test that names the
 * defect, never as a pass, and reports an unexpected pass or a failure on any other version for review.
 *
 * @param id the project's identifier of the defect (for example `UD-1`).
 * @param issue the upstream issue, or where it will be filed.
 * @param affectedMedia3Versions the `MediaLibraryInfo.VERSION` values on which the failure is expected.
 * @param summary what the library does wrong, in one sentence.
 * @param expectedFailureMessage a regular expression (searched, not anchored; `.` matches line breaks) that the message of
 *   the defect's own assertion failure matches. Only such an [AssertionError] is the known defect; any other failure of the
 *   test (a setup or precondition check, another assertion) blocks.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class KnownUpstreamDefect(
    val id: String,
    val issue: String,
    val affectedMedia3Versions: Array<String>,
    val summary: String,
    val expectedFailureMessage: String,
)
