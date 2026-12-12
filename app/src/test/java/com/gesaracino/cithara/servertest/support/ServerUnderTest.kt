package com.gesaracino.cithara.servertest.support

import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servers.ServerExpectation
import com.gesaracino.cithara.servers.ServerExpectations
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import java.io.File

/**
 * The server a real-server integration run talks to: its name, the base URL a client must use and
 * the test accounts. Built from what the Gradle gate passes (`-PserverIt=<server>`, see
 * `app/build.gradle`) and from the secrets file that `tools/api-compat/servers/<server>/init.sh`
 * writes.
 *
 * ```
 * private val sut = ServerUnderTest.current()
 * private val subsonic = sut.newClientRule()
 *
 * @get:Rule
 * val rules: RuleChain = RuleChain.outerRule(SkipLedger()).around(subsonic)
 *
 * @Test
 * fun pingWorks() {
 *     val client = subsonic.client(sut.server(sut.assumeAccount(AccountRole.USER)))
 *     ...
 * }
 * ```
 *
 * System properties read (set by the gate): `cithara.serverIt.server` (required),
 * `cithara.serverIt.baseUrl`, `cithara.serverIt.secretsFile`, `cithara.serverIt.record`.
 *
 * Secrets file, one `KEY='value'` per line, as `init.sh` writes it: `SERVER`, `SERVER_VERSION`,
 * `CLIENT_BASE_URL` and, for each account that exists on the server, `<ROLE>_USER`, `<ROLE>_SECRET`
 * and `<ROLE>_AUTH` (`token` or `legacy`), with ROLE one of [AccountRole]. An account that is not
 * in the file is an absent account ([account] gives null), not an error. A file that does not exist
 * is a server with no accounts: the cases then skip with the reason "needs configuration".
 * Blank lines and lines starting with `#` are ignored. Any other line that is not `KEY='value'`, a
 * duplicate key, an account with only some of its keys, an unknown `_AUTH` value or a `SERVER` that
 * differs from the gate's server fails with a message that names the line or the keys, never a value.
 *
 * The base URL a client must use is `CLIENT_BASE_URL` when the file has it (for Nextcloud Music it
 * ends in `/index.php/apps/music/subsonic`), otherwise the gate's `cithara.serverIt.baseUrl`.
 *
 * Secrets: an [Account] prints without its secret, the secrets are registered with
 * [Scrubber], which [SkipLedger] applies to everything it writes, and nothing here prints a value.
 * Never put a secret, a [Server] (its `toString` has the password) or a request line in an assertion
 * message.
 *
 * Active server: nothing here reads or writes `ActiveServer` or the preferences. Credentials travel in
 * an explicit [Server] ([server]) that the test hands to `SubsonicClientRule.client(server)`, which
 * builds the client like `App.getSubsonicClientInstance(Server)` and does not touch the active server.
 * So the stale binding of `ActiveServer` to the first Robolectric test (follow-up FU-19) cannot reach it.
 */
class ServerUnderTest private constructor(
    /** The gate's name of the server (`navidrome`, `gonic`, `lms`, `ampache`, `nextcloud`). */
    val name: String,
    /** The address a client uses; the client adds `/rest`. */
    val baseUrl: String,
    /** `SERVER_VERSION` of the secrets file, null when absent. */
    val version: String?,
    /** True when the run was started with `-PserverRecord=true`: tests may then write recordings. */
    val recording: Boolean,
    /** False when the secrets file does not exist. */
    val secretsFileFound: Boolean,
    private val accounts: Map<AccountRole, Account>,
) {
    /** What the matrix, the extension table and the dataset notes expect of this server. */
    val expectations: ServerExpectation get() = ServerExpectations.forServer(name)

    /** The roles present in the secrets file. */
    val roles: Set<AccountRole> get() = accounts.keys

    /** The account for [role], or null when the file has none. */
    fun account(role: AccountRole): Account? = accounts[role]

    /**
     * The account for [role], or the case is skipped through [SkipLedger.skip]:
     * `needs configuration` when `init.sh` should have created it (or the file is missing),
     * `not applicable` when the server has no such account by design.
     */
    fun assumeAccount(role: AccountRole): Account {
        accounts[role]?.let { return it }
        if (!secretsFileFound) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "no secrets file for $name: run tools/api-compat/servers/$name/init.sh")
        }
        if (expectations.hasAccount(role)) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the secrets file has no $role account: run init.sh again")
        }
        SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "$name has no $role account")
    }

    /** Skips as `unsupported` when the matrix says the server has no handler for [operation]. */
    fun assumeOperationSupported(operation: String) {
        if (!expectations.supportsOperation(operation)) {
            SkipLedger.skip(SkipCategory.UNSUPPORTED, "$name does not implement $operation (matrix)")
        }
    }

    /** Skips as `capability not declared` when the server does not declare the extension [extension]. */
    fun assumeExtensionDeclared(extension: String) {
        if (!expectations.declaresExtension(extension)) {
            SkipLedger.skip(SkipCategory.CAPABILITY_NOT_DECLARED, "$name does not declare the $extension extension")
        }
    }

    /**
     * The [Server] a client is built for, with the credentials of [account] and the sign-in method
     * its `_AUTH` key names. The id depends on the server and the role, so two accounts never share
     * one. Do not print it.
     */
    fun server(account: Account): Server = Server(
        serverId = "it-$name-${account.role.name.lowercase()}",
        serverName = "$name ${account.role.name.lowercase()}",
        username = account.user,
        password = account.secret,
        address = baseUrl,        timestamp = 0L,
        isLowSecurity = account.legacy,
        clientCert = null,
    )

    /**
     * A [SubsonicClientRule] aimed at [baseUrl], for the connectivity, cache, logging and static
     * client set-up and tear-down. Ask it for a client with `client(server(account))`.
     */
    fun newClientRule(): SubsonicClientRule = SubsonicClientRule.forUrl(baseUrl)

    /** One line for a log: no address of a real server, no account name, no secret. */
    fun describe(): String =
        "server=$name version=${version ?: "?"} roles=${roles.joinToString { it.name }} recording=$recording secretsFile=${if (secretsFileFound) "found" else "missing"}"

    override fun toString(): String = "ServerUnderTest(${describe()})"

    /** One test account. [secret] is what Cithara's password field takes; it never appears in [toString]. */
    class Account internal constructor(
        val role: AccountRole,
        val user: String,
        val secret: String,
        /** True for Legacy sign-in (`p`), false for the token (`t` and `s`). */
        val legacy: Boolean,
        /**
         * `<ROLE>_WEB_PASSWORD` of the secrets file: the password of the account itself (Nextcloud sets it for the web UI),
         * as opposed to [secret], the one Cithara's field takes. Null when the file has none. Never printed.
         */
        val webPassword: String? = null,
    ) {
        override fun toString(): String = "Account(role=$role, auth=${if (legacy) "legacy" else "token"}, secret=<redacted>)"
    }

    companion object {
        const val PROPERTY_SERVER = "cithara.serverIt.server"
        const val PROPERTY_BASE_URL = "cithara.serverIt.baseUrl"
        const val PROPERTY_SECRETS_FILE = "cithara.serverIt.secretsFile"
        const val PROPERTY_RECORD = "cithara.serverIt.record"

        private val KEY = Regex("[A-Z][A-Z0-9_]*")

        @Volatile
        private var cached: ServerUnderTest? = null

        /** The gate's server name; fails when the test was not started through `-PserverIt`. */
        fun gateServerName(): String =
            System.getProperty(PROPERTY_SERVER)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("$PROPERTY_SERVER is not set: run with ./gradlew testFullDebugUnitTest -PserverIt=<server>")

        /** The server of this run, built once from the system properties and the secrets file. */
        fun current(): ServerUnderTest =
            cached ?: synchronized(this) { cached ?: fromProperties().also { cached = it } }

        /** Builds it from the properties of [read] (default: the system properties), without caching. */
        fun fromProperties(read: (String) -> String? = System::getProperty): ServerUnderTest {
            val name = read(PROPERTY_SERVER)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalStateException("$PROPERTY_SERVER is not set: run with -PserverIt=<server>")
            val file = read(PROPERTY_SECRETS_FILE)?.trim()?.takeIf { it.isNotEmpty() }?.let(::File)
            val text = file?.takeIf { it.isFile }?.readText()
            return parse(
                gateName = name,
                gateBaseUrl = read(PROPERTY_BASE_URL),
                secretsText = text,
                recording = read(PROPERTY_RECORD)?.trim() == "true",
            )
        }

        /**
         * Builds it from the text of a secrets file (null when there is no file). See the class
         * description for the format and for what fails.
         */
        fun parse(gateName: String, gateBaseUrl: String?, secretsText: String?, recording: Boolean = false): ServerUnderTest {
            ServerExpectations.forServer(gateName) // an unknown server name fails here, with the known names
            val values = if (secretsText == null) emptyMap() else parseValues(secretsText)

            values["SERVER"]?.let {
                check(it == gateName) { "The secrets file is for a different server than the gate's '$gateName'" }
            }

            val accounts = LinkedHashMap<AccountRole, Account>()
            for (role in AccountRole.entries) {
                val user = values["${role}_USER"]
                val secret = values["${role}_SECRET"]
                val auth = values["${role}_AUTH"]
                if (user == null) {
                    check(secret == null && auth == null) { "The secrets file has ${role}_SECRET or ${role}_AUTH but no ${role}_USER" }
                    continue
                }
                check(!secret.isNullOrEmpty()) { "The secrets file has ${role}_USER but no value for ${role}_SECRET" }
                check(user.isNotEmpty()) { "The secrets file has an empty ${role}_USER" }
                val legacy = when (auth) {
                    null, "token" -> false
                    "legacy" -> true
                    else -> throw IllegalStateException("${role}_AUTH must be 'token' or 'legacy'")
                }
                val webPassword = values["${role}_WEB_PASSWORD"]?.takeIf { it.isNotEmpty() }
                Scrubber.register(secret)
                webPassword?.let(Scrubber::register)
                accounts[role] = Account(role, user, secret, legacy, webPassword)
            }

            val baseUrl = (values["CLIENT_BASE_URL"]?.takeIf { it.isNotBlank() } ?: gateBaseUrl?.trim()?.takeIf { it.isNotEmpty() })
                ?.trimEnd('/')
                ?: throw IllegalStateException("No base URL: the secrets file has no CLIENT_BASE_URL and $PROPERTY_BASE_URL is not set")
            check(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) { "The base URL must start with http:// or https://" }

            return ServerUnderTest(
                name = gateName,
                baseUrl = baseUrl,
                version = values["SERVER_VERSION"]?.takeIf { it.isNotBlank() },
                recording = recording,
                secretsFileFound = secretsText != null,
                accounts = accounts,
            )
        }

        /** `KEY='value'` lines into a map. A failure names the line number or the key, never a value. */
        private fun parseValues(text: String): Map<String, String> {
            val values = LinkedHashMap<String, String>()
            text.lineSequence().forEachIndexed { index, raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
                val number = index + 1
                val equals = line.indexOf('=')
                val key = if (equals > 0) line.substring(0, equals) else ""
                val quoted = if (equals > 0) line.substring(equals + 1) else ""
                val wellFormed = KEY.matches(key) &&
                    quoted.length >= 2 && quoted.first() == '\'' && quoted.last() == '\'' &&
                    quoted.substring(1, quoted.length - 1).indexOf('\'') < 0
                check(wellFormed) { "Line $number of the secrets file is not KEY='value'" }
                check(key !in values) { "Key $key is repeated in the secrets file (line $number)" }
                values[key] = quoted.substring(1, quoted.length - 1)
            }
            return values
        }
    }

    /**
     * Removes the secrets of every [ServerUnderTest] built in this JVM from a text. [SkipLedger]
     * applies it to every field it writes, as a second line of defence: no test is meant to put a
     * secret in a reason.
     */
    object Scrubber {
        private const val MINIMUM_LENGTH = 4
        private val secrets = LinkedHashSet<String>()

        internal fun register(secret: String) {
            if (secret.length >= MINIMUM_LENGTH) synchronized(secrets) { secrets += secret }
        }

        fun scrub(text: String): String {
            val known = synchronized(secrets) { secrets.toList() }
            return known.fold(text) { acc, secret -> acc.replace(secret, "<redacted>") }
        }
    }
}
