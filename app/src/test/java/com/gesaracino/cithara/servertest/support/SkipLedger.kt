package com.gesaracino.cithara.servertest.support

import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.StandardOpenOption

/** Why a case did not run to a normal pass. The labels are the ledger's category column, exactly. */
enum class SkipCategory(val label: String) {
    /** The server does not implement the operation (matrix row UNSUPPORTED). */
    UNSUPPORTED("unsupported"),

    /** The server does not declare the OpenSubsonic extension or capability the case needs. */
    CAPABILITY_NOT_DECLARED("capability not declared"),

    /** The environment lacks something: no secrets file, an account that `init.sh` should have made. */
    NEEDS_CONFIGURATION("needs configuration"),

    /** The case makes no sense on this server (an account the server cannot have). */
    NOT_APPLICABLE("not applicable"),

    /** The case covers an open finding: written by the rule for `@OpenFinding`, or by a skip. */
    OPEN_FINDING("open finding"),
}

/** The skip a case asks for: an assumption failure that carries its category and reason. */
class LedgerSkip internal constructor(val category: SkipCategory, val reason: String) :
    AssumptionViolatedException("${category.label}: $reason")

/**
 * JUnit 4 rule of every integration class: no case is skipped without a reason, and every skipped
 * and open-finding case is listed.
 *
 * ```
 * @get:Rule
 * val ledger = SkipLedger()          // with SubsonicClientRule: RuleChain.outerRule(SkipLedger()).around(subsonic)
 *
 * @Test
 * fun podcastsList() {
 *     sut.assumeOperationSupported("getPodcasts")                  // or SkipLedger.skip(category, reason)
 *     ...
 * }
 *
 * @OpenFinding("F-07")
 * @Test
 * fun longPlaylistIsSentByPost() { ... }
 * ```
 *
 * Put it outermost: the swallowing of an expected failure then happens after the inner rules have
 * torn down.
 *
 * **Ledger**: a TSV file, `app/build/test-results/server-integration/<server>/skip-ledger.tsv`,
 * in the folder of the gate's JUnit XML reports (the Gradle task's working folder is `app/`; the
 * system property `cithara.serverIt.ledgerFile` moves it). The first line is the header
 * `test<TAB>server<TAB>category<TAB>reason`; then one line per skipped or open-finding case, in
 * the order the cases ran. The file is recreated by the first case of a JVM that uses a rule (the
 * marker is a JVM system property, so it holds across Robolectric sandboxes and plain-JUnit
 * classes, which load their own copy of this code), so a
 * run with no skip still leaves a header-only file and a file from an older run never remains
 * (a header-only file means "nothing skipped"). Tabs and line breaks in a field become spaces, and
 * every field passes [ServerUnderTest.Scrubber].
 *
 * **A skip needs a reason.** The only skip that is recorded is [skip] (also through
 * `ServerUnderTest.assume...`), which needs a category and a non-blank reason. Any other assumption
 * failure (`Assume.assumeTrue(...)`, an `AssumptionViolatedException`) is turned by the rule into an
 * `AssertionError` that says the case was skipped without a recorded reason, so the case, and the
 * run, fail. Not covered: a case with `@Ignore` never reaches a rule, and an assumption failure in
 * `@BeforeClass` or in a `@ClassRule` is outside any case.
 *
 * **Open findings** (see [OpenFinding]): the case runs. A failure is recorded as `open finding` /
 * `expected failure (F-xx)` and does not fail the run. A pass is recorded as `open finding` /
 * `finding fixed: remove the annotation (F-xx)` and printed, and it does **not** fail the run:
 * the contract (section 5.5) has the finding fixed by a task and the annotation removed only by REL-001
 * and REL-002, and the fixing task must not edit suite files, so a fix landing must not turn the
 * integration run red. The ledger is where it is reported.
 *
 * Nothing prints a message of a failure that is swallowed: it may hold a value from the server.
 *
 * @param server the name written in the server column and used for the file's folder
 * @param file where the ledger is written, read when a case starts
 */
class SkipLedger(
    private val server: () -> String = ServerUnderTest::gateServerName,
    private val file: () -> File = { defaultFile(server()) },
) : TestRule {

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val test = testName(description)
            val finding = OpenFindings.of(description)
            val ledger = file()
            val serverName = server()
            LedgerFiles.begin(ledger)

            fun record(category: SkipCategory, reason: String) = LedgerFiles.append(ledger, test, serverName, category, reason)

            try {
                base.evaluate()
            } catch (skip: LedgerSkip) {
                record(skip.category, skip.reason)
                throw skip
            } catch (_: AssumptionViolatedException) {
                throw AssertionError(
                    "$test was skipped without a recorded reason: skip with SkipLedger.skip(category, reason) " +
                        "(or ServerUnderTest.assume...), not with Assume",
                )
            } catch (failure: Throwable) {
                if (finding == null) throw failure
                record(SkipCategory.OPEN_FINDING, "$EXPECTED_FAILURE ($finding): ${failureSignature(failure)}")
                return
            }
            if (finding != null) {
                record(SkipCategory.OPEN_FINDING, "$FINDING_FIXED ($finding)")
                println("$test: $FINDING_FIXED ($finding)")
            }
        }
    }

    companion object {
        /** First line of the ledger. */
        const val HEADER = "test\tserver\tcategory\treason"

        /** Start of the reason of a passing `@OpenFinding` case. */
        const val FINDING_FIXED = "finding fixed: remove the annotation"

        /** Start of the reason of a failing `@OpenFinding` case; `run-integration.sh` and `expected_results.py` match on it. */
        const val EXPECTED_FAILURE = "expected failure"

        /** Longest signature kept (the type, the first line of the message). */
        const val SIGNATURE_LIMIT = 160

        private val URL = Regex("(?i)\\b[a-z][a-z0-9+.-]*://\\S*")
        private val QUERY = Regex("[?&][\\w.%\\[\\]-]+=\\S*")

        /**
         * Why an `@OpenFinding` case failed, for the ledger: `<ExceptionSimpleName>: <first line of the message>`.
         * Known secrets are scrubbed, anything that looks like a URL or a query string is replaced
         * (defence in depth: a message may quote a request), and the result is cut at [SIGNATURE_LIMIT].
         * The expected-results list pins a prefix of it, so that a case that fails for another reason
         * (for example one that never reaches the server) is noticed.
         */
        internal fun failureSignature(failure: Throwable): String {
            val type = failure.javaClass.simpleName.ifEmpty { failure.javaClass.name }
            val firstLine = (failure.message ?: "").lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
            val text = if (firstLine.isEmpty()) type else "$type: $firstLine"
            val clean = ServerUnderTest.Scrubber.scrub(text)
                .replace(URL, "<url>")
                .replace(QUERY, "<query>")
                .replace(Regex("[\\t\\r\\n]+"), " ")
            return clean.take(SIGNATURE_LIMIT).trimEnd()
        }

        /** Property that moves the ledger file (not set by the gate). */
        const val PROPERTY_LEDGER_FILE = "cithara.serverIt.ledgerFile"

        /**
         * Skips the case, recording [category] and [reason]. A blank reason is a failure, not a skip.
         * The case is reported as skipped by JUnit and listed in the ledger by the rule.
         */
        @JvmStatic
        fun skip(category: SkipCategory, reason: String): Nothing {
            if (reason.isBlank()) throw AssertionError("A skip needs a reason (category: ${category.label})")
            throw LedgerSkip(category, reason)
        }

        /** Where the ledger of [server] goes: next to the gate's reports, unless the property says otherwise. */
        fun defaultFile(server: String): File {
            System.getProperty(PROPERTY_LEDGER_FILE)?.takeIf { it.isNotBlank() }?.let { return File(it) }
            return File(System.getProperty("user.dir"), "build/test-results/server-integration/$server/skip-ledger.tsv")
        }

        /** `support.SupportSelfTest.method`: the class without the integration package, and the method. */
        internal fun testName(description: Description): String =
            "${description.className.removePrefix("com.gesaracino.cithara.servertest.")}.${description.methodName}"
    }
}

/**
 * The writing: the first use of a file in a JVM recreates it, later uses append.
 *
 * Nothing here may live in a field of this class: Robolectric loads test classes in sandbox
 * classloaders (one per SDK or configuration) and plain JUnit classes load them through the app
 * classloader, so several copies of this object can exist in one JVM. Both the "already recreated"
 * marker and the lock are therefore JVM-wide: the marker is a system property keyed by the file's
 * absolute path ([markerKey]), and the lock is the interned string of that key (a `String` is never
 * sandboxed, so every copy synchronizes on the same object). The file-channel lock in [append] is
 * for another JVM (parallel test forks) and cannot serve in-JVM: a second channel on the same file
 * in the same JVM throws OverlappingFileLockException instead of waiting.
 */
internal object LedgerFiles {
    private const val MARKER_PREFIX = "cithara.serverIt.ledgerStarted:"

    /** The system property that says this JVM already recreated [file]. */
    fun markerKey(file: File): String = MARKER_PREFIX + file.absoluteFile.path

    private fun lockFor(file: File): Any = markerKey(file).intern()

    fun begin(file: File) {
        synchronized(lockFor(file)) {
            if (System.getProperty(markerKey(file)) != null) return
            file.absoluteFile.parentFile?.mkdirs()
            file.writeText(SkipLedger.HEADER + "\n", StandardCharsets.UTF_8)
            System.setProperty(markerKey(file), "true")
        }
    }

    fun append(file: File, test: String, server: String, category: SkipCategory, reason: String) {
        val line = listOf(test, server, category.label, reason).joinToString("\t") { clean(it) } + "\n"
        synchronized(lockFor(file)) {
            FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.APPEND).use { channel ->
                channel.lock().use { channel.write(StandardCharsets.UTF_8.encode(line)) }
            }
        }
    }

    private fun clean(field: String): String =
        ServerUnderTest.Scrubber.scrub(field).replace(Regex("[\\t\\r\\n]+"), " ").trim()
}
