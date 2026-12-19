package com.gesaracino.cithara.e2e.support

import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servers.ServerExpectation
import com.gesaracino.cithara.servers.ServerExpectations
import com.gesaracino.cithara.servers.TokenSignIn
import com.gesaracino.cithara.ui.server.ServerAddress
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.AssumptionViolatedException
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/*
 * Support for the end-to-end tests of the real app on a device or emulator (E2E-001, the spike,
 * and E2E-002, this file). The tests are opt-in, like the performance tests, and need a running
 * test server of tools/api-compat.
 *
 * What is here:
 * - [E2eArguments]: the instrumentation arguments of a run, and [E2eConfig], the account they give;
 * - [E2eRule]: the rule every end-to-end class declares. It skips the class with a reason when the
 *   run is not an end-to-end run, grants the permissions, and applies [OpenFinding];
 * - [E2eSkip], [E2eSkipCategory], [E2eLedger]: a skip needs a category and a reason, and every skip
 *   and every open-finding case is recorded, the same semantics as the JVM side's `SkipLedger`
 *   (`app/src/test/.../servertest/support`, INTEG-002);
 * - [Provisioner] (Provisioner.kt) signs the app in without the sign-in screen, and [StateReset]
 *   (StateReset.kt) puts the app back to a clean state between tests.
 *
 * A class looks like this:
 *
 * ```
 * @RunWith(AndroidJUnit4::class)
 * class SomethingE2eTest {
 *     @get:Rule val e2e = E2eRule()
 *     private val provisioner = Provisioner()
 *
 *     @After fun tearDown() { provisioner.restore() }
 *
 *     @Test fun doesSomething() {
 *         e2e.config.assumeOperationSupported("getPodcasts")   // skip with a category and a reason
 *         provisioner.signIn(e2e.config)
 *         ...
 *     }
 *
 *     @OpenFinding("F-07")                                       // runs; a failure is expected
 *     @Test fun coversAnOpenFinding() { ... }
 * }
 * ```
 *
 * The credentials of the test account reach the test only as instrumentation arguments, read at run
 * time; nothing here is stored, logged or put in an assertion message. Every message in this
 * package carries names, numbers and event names, never an address, a media item or a request
 * line: a media item and a stream address carry the account's token.
 */

/** The log tag of the end-to-end tests. Read it with `adb logcat -s E2e` (never a raw logcat). */
internal const val E2E_TAG = "E2e"

/** The log tag of the skip ledger rows. */
internal const val E2E_LEDGER_TAG = "E2eLedger"

/** The account the run signs in with. [toString] is redacted so a stray log line cannot leak it. */
class E2eConfig(
    /** The expectations of the server this run is for (operations, extensions, accounts). */
    val server: ServerExpectation,
    /** The address as the app saves it, with the host machine's own name replaced by the emulator's name for it. */
    val serverUrl: String,
    val user: String,
    val secret: String,
    /** The role of the account in the secrets file (`--role` of `run-e2e.sh`; USER when the run names none). Not a secret. */
    val role: AccountRole,
    /** True for Legacy sign-in (the password goes as it is, hex-encoded), false for token and salt. */
    val lowSecurity: Boolean,
) {
    init {
        E2eSecrets.register(secret)
        E2eSecrets.register(user)
    }

    /** Skips the calling case (category `unsupported`) when the server has no handler for [operation]. */
    fun assumeOperationSupported(operation: String) {
        if (!server.supportsOperation(operation)) {
            E2eRule.skip(E2eSkipCategory.UNSUPPORTED, "${server.displayName} does not implement $operation")
        }
    }

    /** Skips the calling case (category `capability not declared`) when the server does not declare [extension]. */
    fun assumeExtension(extension: String) {
        if (!server.declaresExtension(extension)) {
            E2eRule.skip(E2eSkipCategory.CAPABILITY_NOT_DECLARED, "${server.displayName} does not declare the extension $extension")
        }
    }

    override fun toString(): String = "E2eConfig(redacted)"
}

/**
 * The instrumentation arguments of an end-to-end run:
 *
 * ```
 * -Pandroid.testInstrumentationRunnerArguments.serverIt=navidrome        (which server, ServerExpectations)
 * -Pandroid.testInstrumentationRunnerArguments.e2eServerUrl=<address>    (CLIENT_BASE_URL: what a user types; localhost becomes 10.0.2.2)
 * -Pandroid.testInstrumentationRunnerArguments.e2eUser=<user name>
 * -Pandroid.testInstrumentationRunnerArguments.e2eSecret=<password or key> (what Cithara's password field takes)
 * -Pandroid.testInstrumentationRunnerArguments.e2eAuth=token|legacy       (optional)
 * -Pandroid.testInstrumentationRunnerArguments.e2eRole=ADMIN|USER|SPECIAL|LIMITED (optional; the role of the account)
 * ```
 *
 * `e2eRole` is the `--role` of `run-e2e.sh` (the script's default, USER, when absent): the device receives only the
 * account's credentials, so the role itself is passed for the cases whose outcome depends on what the account may do
 * (`ServerExpectation.mayWriteRadio`). It is not a secret. A value that is not one of the roles fails the run (a typo
 * must not skip, nor silently run as another role).
 *
 * `e2eAuth` defaults to what the server needs: `legacy` for Nextcloud Music (it refuses token
 * sign-in with error 41), `token` for the others. The value in `tools/api-compat/.secrets/<server>.env`
 * (`<ROLE>_AUTH`) is what the run script passes.
 *
 * `tools/api-compat/.secrets/<server>.env` holds the values (`CLIENT_BASE_URL`, and `<ROLE>_USER`,
 * `<ROLE>_SECRET`, `<ROLE>_AUTH` for the roles in [AccountRole]). For Nextcloud Music
 * `CLIENT_BASE_URL` ends in `/index.php/apps/music/subsonic`, and the app adds `/rest` to it.
 */
internal object E2eArguments {
    const val SERVER = ServerExpectations.INSTRUMENTATION_ARGUMENT
    const val SERVER_URL = "e2eServerUrl"
    const val USER = "e2eUser"
    const val SECRET = "e2eSecret"
    const val AUTH = "e2eAuth"
    const val ROLE = "e2eRole"

    /** The address an emulator uses for the host machine. */
    const val EMULATOR_HOST = "10.0.2.2"

    private val HOST_MACHINE_NAMES = setOf("localhost", "127.0.0.1", "::1")

    /**
     * The server this run is for, or null when the run is not an end-to-end run (no `serverIt`).
     * A name that is not one of the five servers fails the run: a typo must not skip.
     */
    fun selectedServer(args: Bundle = InstrumentationRegistry.getArguments()): ServerExpectation? =
        args.getString(SERVER)?.trim()?.takeIf { it.isNotEmpty() }?.let(ServerExpectations::forServer)

    /**
     * The config of this run. The calling case is skipped (an [E2eSkip], category `needs
     * configuration`) when the run has no `serverIt` or lacks an argument; the reason names the
     * arguments, never their values. A malformed value fails.
     */
    fun requireConfig(args: Bundle = InstrumentationRegistry.getArguments()): E2eConfig {
        val server = selectedServer(args)
            ?: E2eRule.skip(
                E2eSkipCategory.NEEDS_CONFIGURATION,
                "end-to-end tests are opt-in: pass -Pandroid.testInstrumentationRunnerArguments.serverIt=<server> " +
                    "(one of ${ServerExpectations.names.joinToString()})",
            )
        val missing = listOf(SERVER_URL, USER, SECRET).filter { args.getString(it).isNullOrBlank() }
        if (missing.isNotEmpty()) {
            E2eRule.skip(
                E2eSkipCategory.NEEDS_CONFIGURATION,
                "end-to-end tests need the instrumentation arguments ${missing.joinToString()} (see E2eArguments in E2eSupport.kt)",
            )
        }
        val auth = args.getString(AUTH)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: if (server.tokenSignIn == TokenSignIn.REFUSED) "legacy" else "token"
        require(auth == "token" || auth == "legacy") { "$AUTH must be token or legacy" }
        val role = args.getString(ROLE)?.trim()?.takeIf { it.isNotEmpty() }?.let { value ->
            AccountRole.entries.firstOrNull { it.name == value.uppercase() }
                ?: throw IllegalArgumentException("$ROLE must be one of ${AccountRole.entries.joinToString()}")
        } ?: AccountRole.USER
        return E2eConfig(
            server = server,
            serverUrl = deviceAddress(args.getString(SERVER_URL)!!),
            user = args.getString(USER)!!,
            secret = args.getString(SECRET)!!,
            role = role,
            lowSecurity = auth == "legacy",
        )
    }

    /** [typed] as the app saves it, with the host machine's own name replaced by the emulator's name for it. */
    fun deviceAddress(typed: String): String {
        val normalized = ServerAddress.normalize(typed)
        val url = normalized.toHttpUrlOrNull() ?: throw IllegalArgumentException("$SERVER_URL is not an http or https address")
        val host = if (url.host in HOST_MACHINE_NAMES) EMULATOR_HOST else url.host
        return url.newBuilder().host(host).build().toString().trimEnd('/')
    }
}

/** The strings that must never reach the ledger, the device log or a status line: the run's user and secret. */
internal object E2eSecrets {
    private const val MINIMUM_LENGTH = 4
    private val secrets = LinkedHashSet<String>()

    fun register(secret: String) {
        if (secret.length >= MINIMUM_LENGTH) synchronized(secrets) { secrets += secret }
    }

    fun scrub(text: String): String {
        val known = synchronized(secrets) { secrets.toList() }
        return known.fold(text) { acc, secret -> acc.replace(secret, "<redacted>") }
    }
}

/** Why a case did not run to a normal pass. The labels are the ledger's category column, exactly as on the JVM side. */
enum class E2eSkipCategory(val label: String) {
    /** The server does not implement the operation (matrix row UNSUPPORTED). */
    UNSUPPORTED("unsupported"),

    /** The server does not declare the OpenSubsonic extension or capability the case needs. */
    CAPABILITY_NOT_DECLARED("capability not declared"),

    /** The run lacks something: the opt-in argument, the account, an arguments file. */
    NEEDS_CONFIGURATION("needs configuration"),

    /** The case makes no sense on this server. */
    NOT_APPLICABLE("not applicable"),

    /** The case covers an open finding: written by the rule for [OpenFinding], or by a skip. */
    OPEN_FINDING("open finding"),
}

/** The skip a case asks for: an assumption failure that carries its category and reason. */
class E2eSkip(val category: E2eSkipCategory, val reason: String) :
    AssumptionViolatedException("${category.label}: $reason")

/**
 * Marks an end-to-end case that covers an open finding of the API assessment (`F-07`, `F-23`, ...).
 * The instrumented twin of the JVM side's `OpenFinding`; the semantics are the same.
 *
 * The case still runs, so the day the fix lands it is noticed. [E2eRule] decides the outcome:
 * - the case fails: the failure is swallowed, the case passes, and the ledger gets a row of category
 *   `open finding` with the reason `expected failure (F-xx)`. The failure message is not kept: it
 *   can hold a value from the server;
 * - the case passes: the finding is fixed. The ledger gets `finding fixed: remove the annotation
 *   (F-xx)`, and the run stays green;
 * - the case is skipped through [E2eRule.skip]: the skip is recorded with its own category.
 *
 * Put it on a test method, or on a class when every case of the class covers the same finding.
 * Only the release tasks REL-001 and REL-002 remove the annotations.
 *
 * @property value the finding id (`F-`/`FU-` and two or three digits, or an offline UX id such as `PLB-11`); anything else fails the case
 */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class OpenFinding(val value: String)

/** Reads [OpenFinding] from a test description. */
internal object OpenFindings {
    // E2E-010: a follow-up the orchestrator tracks (FU-62, ...) is as good an id as an assessment finding (F-07).
    // COR-61: the offline UX assessment's ids (PLB-11, ...) are finding ids too.
    private val ID = Regex("(F|FU)-\\d{2,3}|(CON|SCR|OTH|PLB|SYN|RUN)-\\d{2}")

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
            throw AssertionError("@OpenFinding needs a finding id such as F-07 or PLB-11, not '${annotation.value}'")
        }
        return annotation.value
    }
}

/**
 * The skip ledger of an end-to-end run: one row per skipped or open-finding case, in the order the
 * cases ran. Rows are `test<TAB>server<TAB>category<TAB>reason`, the JVM ledger's columns.
 *
 * A device cannot write the host's `build` folder, and the app is uninstalled when a connected run
 * ends, so a row is **sent out** instead of kept in a file: logged under [E2E_LEDGER_TAG] (the run
 * script reads that tag out of the per-test logcat files, and deletes them) and sent as an
 * instrumentation status (`am instrument` prints `e2e_ledger`). [rows] holds them for the run's own
 * checks. Every field passes [E2eSecrets.scrub], and tabs and line breaks become spaces.
 *
 * @param echo false in the support's own self-test, which records into its own ledger
 */
class E2eLedger(private val echo: Boolean = true) {
    data class Row(val test: String, val server: String, val category: E2eSkipCategory, val reason: String) {
        fun line(): String = listOf(test, server, category.label, reason).joinToString("\t") { clean(it) }
    }

    private val recorded = ArrayList<Row>()

    /** The rows recorded so far. */
    val rows: List<Row> get() = synchronized(recorded) { recorded.toList() }

    fun record(test: String, server: String, category: E2eSkipCategory, reason: String) {
        val row = Row(test, server, category, reason)
        synchronized(recorded) { recorded += row }
        if (!echo) return
        val line = row.line()
        Log.i(E2E_LEDGER_TAG, line)
        runCatching {
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0,
                Bundle().apply {
                    putString("e2e_ledger", line)
                    putString("stream", "\n$E2E_LEDGER_TAG $line")
                },
            )
        }
    }

    companion object {
        /** First line of a ledger, as on the JVM side. */
        const val HEADER = "test\tserver\tcategory\treason"

        /** Start of the reason of a passing [OpenFinding] case. */
        const val FINDING_FIXED = "finding fixed: remove the annotation"

        /** The ledger of this run. */
        val shared = E2eLedger()

        private fun clean(field: String): String =
            E2eSecrets.scrub(field).replace(Regex("[\\t\\r\\n]+"), " ").trim()
    }
}

/**
 * JUnit 4 rule of every end-to-end class (the twin of the JVM side's `SkipLedger`, plus what a device
 * needs):
 *
 * - **Opt-in.** Without `serverIt` (or without the arguments of [E2eArguments]) every case is
 *   skipped, with the reason "end-to-end tests are opt-in: ..." in the ledger and in JUnit's
 *   assumption message. The rule runs before the class's `@Before` methods, so nothing of the
 *   test runs, and a plain `connectedFullDebugAndroidTest` stays green without a server.
 * - **A skip needs a reason.** The only skip that is recorded is [skip] (also through
 *   [E2eConfig.assumeOperationSupported]), with a category and a non-blank reason. Any other
 *   assumption failure (`Assume.assumeTrue`) is turned into an `AssertionError` that says the case
 *   was skipped without a recorded reason, so the case, and the run, fail.
 * - **Open findings** ([OpenFinding]): the case runs. A failure is recorded as `open finding` /
 *   `expected failure (F-xx)` and does not fail the run. A pass is recorded as `open finding` /
 *   `finding fixed: remove the annotation (F-xx)` and does not fail the run either.
 * - **Permissions.** `ACCESS_LOCAL_NETWORK` (Android 17 and later; 10.0.2.2 counts as local) and
 *   `POST_NOTIFICATIONS` (Android 13 and later) are granted to the app before the case.
 *
 * Nothing prints the message of a failure that is swallowed: it may hold a value from the server.
 *
 * The parameters are for the support's own self-test; the defaults are the run's.
 */
class E2eRule(
    private val arguments: () -> Bundle = { InstrumentationRegistry.getArguments() },
    private val ledger: E2eLedger = E2eLedger.shared,
    private val grant: () -> Unit = { grantPermissions(InstrumentationRegistry.getInstrumentation()) },
) : TestRule {
    private var current: E2eConfig? = null

    /** The config of this run; available inside the case (a case that runs is opted in). */
    val config: E2eConfig
        get() = current ?: throw IllegalStateException("E2eRule.config is read outside a running case")

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val test = testName(description)
            val finding = OpenFindings.of(description)
            val server = runCatching { E2eArguments.selectedServer(arguments())?.name }.getOrNull() ?: "none"

            fun record(category: E2eSkipCategory, reason: String) = ledger.record(test, server, category, reason)

            try {
                current = E2eArguments.requireConfig(arguments())
                tuneUiAutomatorForOldAndroid()
                grant()
                base.evaluate()
            } catch (skip: E2eSkip) {
                record(skip.category, skip.reason)
                throw skip
            } catch (_: AssumptionViolatedException) {
                throw AssertionError(
                    "$test was skipped without a recorded reason: skip with E2eRule.skip(category, reason) " +
                        "(or E2eConfig.assume...), not with Assume",
                )
            } catch (failure: Throwable) {
                if (finding == null) throw failure
                record(E2eSkipCategory.OPEN_FINDING, "expected failure ($finding)")
                return
            } finally {
                current = null
            }
            if (finding != null) {
                record(E2eSkipCategory.OPEN_FINDING, "${E2eLedger.FINDING_FIXED} ($finding)")
                Log.i(E2E_TAG, "$test: ${E2eLedger.FINDING_FIXED} ($finding)")
            }
        }
    }

    companion object {
        /**
         * Skips the case, recording [category] and [reason]. A blank reason is a failure, not a skip.
         * JUnit reports the case as skipped (an assumption failure) and the rule lists it in the ledger.
         */
        @JvmStatic
        fun skip(category: E2eSkipCategory, reason: String): Nothing {
            if (reason.isBlank()) throw AssertionError("A skip needs a reason (category: ${category.label})")
            throw E2eSkip(category, reason)
        }

        /** `SpikeE2eTest.method`: the class without the package, and the method. */
        internal fun testName(description: Description): String =
            "${description.className.substringAfterLast('.')}.${description.methodName}"
    }
}

/**
 * Grants the app the two runtime permissions the end-to-end tests need: `ACCESS_LOCAL_NETWORK`
 * (Android 17 and later; 10.0.2.2 counts as local, `ServerAddress.kt`) and `POST_NOTIFICATIONS`
 * (Android 13 and later). On an Android version where one does not exist, or is not a runtime
 * permission, it is left out and a line says so.
 */
internal fun grantPermissions(instrumentation: Instrumentation) {
    val packageName = instrumentation.targetContext.packageName
    // UiAutomation.grantRuntimePermission exists from API 28 (a NoSuchMethodError below), and a runtime
    // permission only from API 23: on an older version there is nothing to grant.
    val permissions = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_SDK) permissions += "android.permission.ACCESS_LOCAL_NETWORK"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permissions += "android.permission.POST_NOTIFICATIONS"
    if (permissions.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        Log.i(E2E_TAG, "no runtime permission to grant on sdk ${Build.VERSION.SDK_INT}")
        return
    }
    val automation = instrumentation.uiAutomation
    for (permission in permissions) {
        try {
            automation.grantRuntimePermission(packageName, permission)
        } catch (e: Throwable) {
            // Last resort (an Error such as NoSuchMethodError is not an Exception): log and carry on.
            Log.i(E2E_TAG, "permission $permission not granted on sdk ${Build.VERSION.SDK_INT}: ${e.javaClass.name}")
        }
    }
}

/** Android 17 (API 37), where `ACCESS_LOCAL_NETWORK` was introduced. */
private const val LOCAL_NETWORK_SDK = 37

/**
 * How long one UI Automator query waits for the screen to be idle before it reads it, on Android 10 and earlier (ms).
 *
 * Every query (`hasObject`, `findObject`, a `Until` poll) first waits for a 1 s window without accessibility events, up to
 * [Configurator]'s limit, 10 s by default. Once the player plays on API 24 the screen never has such a window (the mini
 * player's progress and state keep sending events), so every query cost the full 10 s: a poll of the player's state took
 * 10 s, a short album ended while the test waited for its first title, and 17 of the 34 cases of E2E012 failed for it.
 */
private const val OLD_ANDROID_IDLE_WAIT_MS = 1_000L

/** Shortens UI Automator's wait for an idle screen where it never comes (see [OLD_ANDROID_IDLE_WAIT_MS]); API 30 and later keep the default. */
internal fun tuneUiAutomatorForOldAndroid() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
    Configurator.getInstance().waitForIdleTimeout = OLD_ANDROID_IDLE_WAIT_MS
}

/** One measurement line: logged under [E2E_TAG] and sent as an instrumentation status (`am instrument` prints it). */
internal fun reportE2e(name: String, line: String) {
    val text = E2eSecrets.scrub(line)
    Log.i(E2E_TAG, "$name $text")
    InstrumentationRegistry.getInstrumentation().sendStatus(
        0,
        Bundle().apply {
            putString("e2e_$name", text)
            putString("stream", "\n$E2E_TAG $name $text")
        },
    )
}
