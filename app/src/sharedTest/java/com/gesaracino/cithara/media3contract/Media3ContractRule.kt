package com.gesaracino.cithara.media3contract

import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.util.UnstableApi
import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * The outcome policy of the Media3 contract tests (see [KnownUpstreamDefect]). A test without the annotation runs as
 * usual: any failure blocks. A test with it, on a listed Media3 version: an [AssertionError] whose message matches
 * [KnownUpstreamDefect.expectedFailureMessage] becomes a skip that names the defect (never a pass); any other
 * [AssertionError] blocks, rethrown with a message that names the annotation and the expected pattern (original as cause);
 * any other throwable is rethrown as is (blocking), a pass is printed as `MEDIA3-CONTRACT UNEXPECTED-PASS`
 * for review. On an unlisted version the test runs as usual (a failure blocks, so a Media3 upgrade forces a review) and a
 * pass is printed as `MEDIA3-CONTRACT PASS-ON-UNLISTED-VERSION`.
 *
 * @param version the library version under test; the constructor's default is Media3's own.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Media3ContractRule(private val version: String = MediaLibraryInfo.VERSION) : TestRule {
    override fun apply(base: Statement, description: Description): Statement {
        val defect = description.getAnnotation(KnownUpstreamDefect::class.java) ?: return base
        return object : Statement() {
            override fun evaluate() {
                val test = "${description.className.substringAfterLast('.').substringAfterLast('$')}#${description.methodName}"
                val listed = version in defect.affectedMedia3Versions
                if (!listed) {
                    base.evaluate()
                    println("MEDIA3-CONTRACT PASS-ON-UNLISTED-VERSION id=${defect.id} test=$test media3=$version issue=${defect.issue}")
                    return
                }
                try {
                    base.evaluate()
                } catch (e: AssertionError) {
                    val message = e.message.orEmpty()
                    if (!Regex("(?s)${defect.expectedFailureMessage}").containsMatchIn(message)) {
                        throw AssertionError(
                            "NOT THE KNOWN UPSTREAM DEFECT: the test is annotated @KnownUpstreamDefect ${defect.id} (Media3 $version) " +
                                "but this failure does not match its expectedFailureMessage /${defect.expectedFailureMessage}/, " +
                                "so it is not treated as the defect: $message",
                            e,
                        )
                    }
                    throw AssumptionViolatedException(
                        "KNOWN UPSTREAM DEFECT ${defect.id} (${defect.issue}; Media3 $version): ${defect.summary} — ${e.message}",
                    )
                }
                println("MEDIA3-CONTRACT UNEXPECTED-PASS id=${defect.id} test=$test media3=$version issue=${defect.issue}")
            }
        }
    }
}
