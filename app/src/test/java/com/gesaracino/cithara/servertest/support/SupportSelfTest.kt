package com.gesaracino.cithara.servertest.support

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servers.ServerExpectations
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.AssumptionViolatedException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import java.io.File

/**
 * INTEG-002: the support code of the integration suites ([ServerUnderTest], [SkipLedger],
 * [OpenFinding], and `ServerExpectations` from `sharedTest`).
 *
 * This class is in the gated package, so it runs only with `-PserverIt=<server>`. Most cases need no
 * server: they drive the rule with a synthetic `Statement` and a ledger file of their own, and parse
 * secrets text written here (fake values only). The last group uses the real server under test, its
 * real secrets file, the real client and the real ledger of the run.
 *
 * No case prints or asserts a message that holds a secret value, and none puts a request line in a
 * message.
 */
@RunWith(AndroidJUnit4::class)
class SupportSelfTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val sut by lazy { ServerUnderTest.current() }

    private val subsonic: SubsonicClientRule = SubsonicClientRule({ sut.baseUrl })

    // The real rule of the run: the cases of the last group are written to the real ledger.
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SkipLedger()).around(subsonic)

    // ---- Test helpers ----------------------------------------------------------------------

    private class Annotated {
        @OpenFinding("F-90")
        fun finding() = Unit

        @OpenFinding("F-9")
        fun malformed() = Unit

        fun plain() = Unit
    }

    @OpenFinding("F-91")
    private class AnnotatedClass {
        fun any() = Unit

        @OpenFinding("F-92")
        fun override() = Unit
    }

    private fun describe(type: Class<*>, method: String): Description =
        Description.createTestDescription(
            type, // the Class overload keeps the class itself, as the runner's descriptions do
            method,
            *type.getDeclaredMethod(method).annotations,
        )

    private fun ledgerFile() = File(temp.root, "ledger/skip-ledger.tsv")

    private fun rule(file: File = ledgerFile()) = SkipLedger(server = { "selftest" }, file = { file })

    /** Evaluates [body] under [rule] for [description]; the failure it ends with, or null. */
    private fun run(
        rule: SkipLedger,
        description: Description = describe(Annotated::class.java, "plain"),
        body: () -> Unit,
    ): Throwable? = try {
        rule.apply(
            object : Statement() {
                override fun evaluate() = body()
            },
            description,
        ).evaluate()
        null
    } catch (t: Throwable) {
        t
    }

    private fun rows(file: File = ledgerFile()): List<List<String>> =
        file.readLines().drop(1).map { it.split("\t") }

    private fun secretsText(vararg lines: String) = lines.joinToString("\n") + "\n"

    // Fake values, never a real credential.
    private val fakeSecret = "zq-test-secret-41"
    private val fakeOther = "ww-other-secret-73"

    // ---- ServerUnderTest: the secrets file --------------------------------------------------

    @Test
    fun secretsFileIsParsedIntoAccountRoles() {
        val server = ServerUnderTest.parse(
            gateName = "navidrome",
            gateBaseUrl = "http://127.0.0.1:4601",
            secretsText = secretsText(
                "# written by init.sh",
                "SERVER='navidrome'",
                "SERVER_VERSION='0.64.2 (abc)'",
                "CLIENT_BASE_URL='http://127.0.0.1:4601/'",
                "",
                "ADMIN_USER='cithara-admin'",
                "ADMIN_SECRET='$fakeSecret'",
                "ADMIN_AUTH='token'",
                "USER_USER='cithara-user'",
                "USER_SECRET='$fakeOther'",
                "USER_AUTH='token'",
                "SPECIAL_USER='cithara-special'",
                "SPECIAL_SECRET='a&b#c+d%41 è'",
                "SPECIAL_AUTH='legacy'",
            ),
        )

        assertEquals("navidrome", server.name)
        assertEquals("0.64.2 (abc)", server.version)
        assertEquals(setOf(AccountRole.ADMIN, AccountRole.USER, AccountRole.SPECIAL), server.roles)
        assertNull("LIMITED is not in the file", server.account(AccountRole.LIMITED))
        val user = server.account(AccountRole.USER)!!
        assertEquals("cithara-user", user.user)
        assertEquals(fakeOther, user.secret)
        assertFalse(user.legacy)
        assertTrue(server.account(AccountRole.SPECIAL)!!.legacy)
        assertEquals("a&b#c+d%41 è", server.account(AccountRole.SPECIAL)!!.secret)
        assertTrue(server.secretsFileFound)
        assertFalse(server.recording)
    }

    @Test
    fun theOptionalWebPasswordIsReadPerRoleAndNeverPrinted() {
        val webPassword = "web-pass-fake-58"
        val server = ServerUnderTest.parse(
            gateName = "nextcloud",
            gateBaseUrl = "http://127.0.0.1:4605",
            secretsText = secretsText(
                "SERVER='nextcloud'",
                "ADMIN_USER='cithara-admin'",
                "ADMIN_SECRET='$fakeSecret'",
                "USER_USER='cithara-user'",
                "USER_SECRET='$fakeOther'",
                "USER_WEB_PASSWORD='$webPassword'",
            ),
        )

        val user = server.account(AccountRole.USER)!!
        assertEquals(webPassword, user.webPassword)
        assertNull("no key, no web password", server.account(AccountRole.ADMIN)!!.webPassword)
        assertFalse("toString shows no web password", user.toString().contains(webPassword))
        assertFalse(server.toString().contains(webPassword))
        assertEquals("the scrubber removes it from a text", "x <redacted> y", ServerUnderTest.Scrubber.scrub("x $webPassword y"))
        // The recorder masks it too (as another secret, so it cannot reach a fixture).
        assertTrue(LiveRoute.secretsOf(server).others.contains(webPassword))
    }

    @Test
    fun anAbsentRoleIsAnAbsentAccountNotAnError() {
        val noAccounts = ServerUnderTest.parse("gonic", "http://127.0.0.1:4602", secretsText("SERVER='gonic'"))
        assertTrue(noAccounts.roles.isEmpty())
        assertNull(noAccounts.account(AccountRole.ADMIN))

        val noFile = ServerUnderTest.parse("gonic", "http://127.0.0.1:4602", null, recording = true)
        assertFalse(noFile.secretsFileFound)
        assertTrue(noFile.roles.isEmpty())
        assertTrue(noFile.recording)
    }

    @Test
    fun theBaseUrlIsClientBaseUrlOtherwiseTheGateUrl() {
        val nextcloud = ServerUnderTest.parse(
            "nextcloud",
            "http://127.0.0.1:4605",
            secretsText("CLIENT_BASE_URL='http://127.0.0.1:4605/index.php/apps/music/subsonic'"),
        )
        assertEquals("http://127.0.0.1:4605/index.php/apps/music/subsonic", nextcloud.baseUrl)

        val gate = ServerUnderTest.parse("lms", "http://127.0.0.1:4603/", secretsText("SERVER='lms'"))
        assertEquals("http://127.0.0.1:4603", gate.baseUrl)

        try {
            ServerUnderTest.parse("lms", null, secretsText("SERVER='lms'"))
            fail("a server with no base URL must not be built")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("base URL"))
        }
    }

    @Test
    fun noSecretValueIsPrinted() {
        val server = ServerUnderTest.parse(
            "navidrome",
            "http://127.0.0.1:4601",
            secretsText("USER_USER='cithara-user'", "USER_SECRET='$fakeSecret'", "USER_AUTH='legacy'"),
        )
        val account = server.account(AccountRole.USER)!!

        for (text in listOf(account.toString(), server.toString(), server.describe())) {
            assertFalse("a text holds the secret", text.contains(fakeSecret))
        }
        assertTrue(account.toString().contains("<redacted>"))
        assertEquals("before <redacted> after", ServerUnderTest.Scrubber.scrub("before $fakeSecret after"))
    }

    @Test
    fun badSecretsFilesFailWithoutEchoingAnyValue() {
        val bad = mapOf(
            "a line without quotes" to secretsText("USER_USER='u'", "USER_SECRET=$fakeSecret"),
            "a quote inside a value" to secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'x'"),
            "a lower-case key" to secretsText("user_secret='$fakeSecret'"),
            "a repeated key" to secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'", "USER_SECRET='$fakeOther'"),
            "an account without its user" to secretsText("USER_SECRET='$fakeSecret'"),
            "an account without its secret" to secretsText("USER_USER='u'", "USER_AUTH='token'"),
            "an unknown auth" to secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'", "USER_AUTH='$fakeOther'"),
            "another server's file" to secretsText("SERVER='$fakeOther'", "USER_USER='u'", "USER_SECRET='$fakeSecret'"),
        )
        for ((what, text) in bad) {
            try {
                ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", text)
                fail("$what must be rejected")
            } catch (expected: IllegalStateException) {
                val message = expected.message.orEmpty()
                assertFalse("$what: the message holds a value", message.contains(fakeSecret) || message.contains(fakeOther))
            }
        }
    }

    @Test
    fun anUnknownServerNameFailsWithTheKnownNames() {
        try {
            ServerUnderTest.parse("airsonic", "http://127.0.0.1:4600", null)
            fail("airsonic is not a server under test")
        } catch (expected: IllegalArgumentException) {
            assertTrue(ServerExpectations.names.all { expected.message!!.contains(it) })
        }
    }

    @Test
    fun theLedgerFileIsNextToTheGatesReportsUnlessMoved() {
        val path = SkipLedger.defaultFile("navidrome").invariantSeparatorsPath
        if (System.getProperty(SkipLedger.PROPERTY_LEDGER_FILE).isNullOrBlank()) {
            assertTrue(path.endsWith("build/test-results/server-integration/navidrome/skip-ledger.tsv"))
        } else {
            assertEquals(File(System.getProperty(SkipLedger.PROPERTY_LEDGER_FILE)).invariantSeparatorsPath, path)
        }
    }

    // ---- ServerUnderTest: skips with a category ---------------------------------------------

    private fun skipOf(failure: Throwable?): LedgerSkip {
        assertTrue("expected a LedgerSkip, got $failure", failure is LedgerSkip)
        return failure as LedgerSkip
    }

    @Test
    fun anAbsentAccountSkipsWithTheCategoryThatFitsTheServer() {
        val navidrome = ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'"))
        assertEquals("a present account is returned", AccountRole.USER, navidrome.assumeAccount(AccountRole.USER).role)

        // Navidrome has no LIMITED account by design.
        assertEquals(SkipCategory.NOT_APPLICABLE, skipOf(run(rule()) { navidrome.assumeAccount(AccountRole.LIMITED) }).category)

        // Gonic has one: absent from the file means init.sh was not run.
        val gonic = ServerUnderTest.parse("gonic", "http://127.0.0.1:4602", secretsText("SERVER='gonic'"))
        assertEquals(SkipCategory.NEEDS_CONFIGURATION, skipOf(run(rule()) { gonic.assumeAccount(AccountRole.LIMITED) }).category)

        val noFile = ServerUnderTest.parse("gonic", "http://127.0.0.1:4602", null)
        assertEquals(SkipCategory.NEEDS_CONFIGURATION, skipOf(run(rule()) { noFile.assumeAccount(AccountRole.USER) }).category)
    }

    @Test
    fun anUnsupportedOperationOrAnUndeclaredExtensionSkipsWithItsCategory() {
        val navidrome = ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", null)
        val gonic = ServerUnderTest.parse("gonic", "http://127.0.0.1:4602", null)

        assertEquals(SkipCategory.UNSUPPORTED, skipOf(run(rule()) { navidrome.assumeOperationSupported("getPodcasts") }).category)
        assertEquals(SkipCategory.UNSUPPORTED, skipOf(run(rule()) { navidrome.assumeOperationSupported("getPodcasts.view") }).category)
        assertNull("gonic implements getPodcasts", run(rule()) { gonic.assumeOperationSupported("getPodcasts") })

        assertEquals(SkipCategory.CAPABILITY_NOT_DECLARED, skipOf(run(rule()) { navidrome.assumeExtensionDeclared("sonicSimilarity") }).category)
        assertNull("navidrome declares songLyrics", run(rule()) { navidrome.assumeExtensionDeclared("songLyrics") })
    }

    // ---- SkipLedger -------------------------------------------------------------------------

    @Test
    fun theLedgerHasTheHeaderAndOneRowPerSkipInEveryCategory() {
        val file = ledgerFile()
        val ledger = rule(file)
        for (category in SkipCategory.entries) {
            val failure = run(ledger, describe(Annotated::class.java, "plain")) { SkipLedger.skip(category, "because of ${category.name}") }
            assertEquals("the skip is still a skip for JUnit", category, skipOf(failure).category)
        }

        val lines = file.readLines()
        assertEquals("test\tserver\tcategory\treason", lines.first())
        assertEquals(
            listOf("unsupported", "capability not declared", "needs configuration", "not applicable", "open finding"),
            rows(file).map { it[2] },
        )
        for (row in rows(file)) {
            assertEquals("four columns", 4, row.size)
            assertEquals("support.SupportSelfTest\$Annotated.plain", row[0])
            assertEquals("selftest", row[1])
        }
        assertEquals("because of UNSUPPORTED", rows(file).first()[3])
    }

    @Test
    fun theFirstCaseRecreatesTheLedgerSoNoOldRowRemains() {
        val file = ledgerFile()
        file.parentFile.mkdirs()
        file.writeText("an old row from another run\n")

        assertNull(run(rule(file)) {})

        assertEquals("a run without a skip leaves the header alone", listOf(SkipLedger.HEADER), file.readLines())
    }

    /**
     * Robolectric sandboxes and plain-JUnit classes each load their own copy of `LedgerFiles`, so the
     * "already recreated" marker must not be a field of the class. A second copy through a fresh
     * classloader is impractical here (the code depends on the app's classes), so the marker is
     * tested directly: its only state is a JVM system property, so any copy of the code sees what
     * another copy did. The test plays the other copy by setting and reading that property itself.
     */
    @Test
    fun theRecreationMarkerLivesInTheJvmSoAnotherCopyOfTheCodeKeepsTheRows() {
        val file = ledgerFile()
        val key = LedgerFiles.markerKey(file)
        try {
            assertNull("no marker before the first use", System.getProperty(key))
            run(rule(file)) { SkipLedger.skip(SkipCategory.UNSUPPORTED, "row of the first copy") }
            assertNotNull("the marker is a JVM system property, not a class field", System.getProperty(key))

            // Another copy of the code (another sandbox, or a plain-JUnit class) begins on the same file.
            LedgerFiles.begin(file)
            run(rule(file)) { SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "row of the second copy") }
            assertEquals(listOf("row of the first copy", "row of the second copy"), rows(file).map { it[3] })

            // The other way round: another copy already recreated this file, so this one must not.
            val other = File(temp.root, "other/skip-ledger.tsv")
            other.parentFile.mkdirs()
            other.writeText(SkipLedger.HEADER + "\nt\ts\tunsupported\trow of another copy\n")
            System.setProperty(LedgerFiles.markerKey(other), "true")
            try {
                assertNull(run(rule(other)) {})
                assertEquals(listOf("row of another copy"), rows(other).map { it[3] })
            } finally {
                System.clearProperty(LedgerFiles.markerKey(other))
            }
        } finally {
            System.clearProperty(key)
        }
    }

    @Test
    fun twoWritersOfOneFileDoNotClobberEachOthersRows() {
        val file = ledgerFile()
        val key = LedgerFiles.markerKey(file)
        try {
            val perWriter = 40
            val writers = (1..2).map { writer ->
                Thread {
                    val ledger = rule(file)
                    repeat(perWriter) { index ->
                        run(ledger) { SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "writer $writer row $index") }
                    }
                }
            }
            writers.forEach { it.start() }
            writers.forEach { it.join() }

            val lines = file.readLines()
            assertEquals("one header and every row", 1 + 2 * perWriter, lines.size)
            assertEquals(1, lines.count { it == SkipLedger.HEADER })
            assertTrue("every row has four columns", lines.drop(1).all { it.split("\t").size == 4 })
            for (writer in 1..2) {
                assertEquals(perWriter, rows(file).count { it[3].startsWith("writer $writer ") })
            }
        } finally {
            System.clearProperty(key)
        }
    }

    @Test
    fun aSkipWithoutARecordedReasonFailsTheRun() {
        val file = ledgerFile()
        val ledger = rule(file)
        val reasonless = mapOf<String, () -> Unit>(
            "Assume.assumeTrue" to { Assume.assumeTrue(false) },
            "Assume.assumeTrue with a message" to { Assume.assumeTrue("not today", false) },
            "an AssumptionViolatedException" to { throw AssumptionViolatedException("no") },
        )
        for ((what, body) in reasonless) {
            val failure = run(ledger, body = body)
            assertTrue("$what must fail the case, got $failure", failure is AssertionError)
            assertFalse("$what must not stay a skip", failure is AssumptionViolatedException)
            assertTrue(failure!!.message!!.contains("without a recorded reason"))
        }

        val blank = run(ledger) { SkipLedger.skip(SkipCategory.UNSUPPORTED, "   ") }
        assertTrue("a blank reason fails: $blank", blank is AssertionError && blank !is AssumptionViolatedException)

        assertTrue("a failed skip is not listed as a skip", rows(file).isEmpty())
    }

    @Test
    fun aFieldCannotBreakTheRowOrCarryASecret() {
        ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'"))
        val file = ledgerFile()

        run(rule(file)) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "two\tcolumns\nand two lines with $fakeSecret in them")
        }

        val written = file.readLines()
        assertEquals("header and one row", 2, written.size)
        assertEquals(4, written[1].split("\t").size)
        assertFalse("the ledger holds a secret", file.readText().contains(fakeSecret))
        assertTrue(written[1].endsWith("two columns and two lines with <redacted> in them"))
    }

    // ---- @OpenFinding -----------------------------------------------------------------------

    @Test
    fun aFailingOpenFindingCaseIsRecordedAsExpectedAndDoesNotFail() {
        ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'"))
        val file = ledgerFile()

        val failure = run(rule(file), describe(Annotated::class.java, "finding")) {
            throw AssertionError("the server answered something with $fakeSecret in it")
        }

        assertNull("an expected failure must not fail the run", failure)
        assertEquals(
            listOf(listOf("support.SupportSelfTest\$Annotated.finding", "selftest", "open finding", "expected failure (F-90): AssertionError: the server answered something with <redacted> in it")),
            rows(file),
        )
        assertFalse("the ledger holds a secret", file.readText().contains(fakeSecret))
    }

    @Test
    fun theSignatureOfAnExpectedFailureHoldsNoUrlQueryOrSecondLineAndIsBounded() {
        ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", secretsText("USER_USER='u'", "USER_SECRET='$fakeSecret'"))
        val file = ledgerFile()
        val ledger = rule(file)
        val description = describe(Annotated::class.java, "finding")

        assertNull(run(ledger, description) { throw java.io.IOException("GET http://127.0.0.1:4601/rest/ping.view?u=bob&t=abc failed\nsecond line") })
        assertNull(run(ledger, description) { throw IllegalStateException("bad /rest/x?p=$fakeSecret&s=1 now") })
        assertNull(run(ledger, description) { throw IllegalStateException("x".repeat(400)) })
        assertNull(run(ledger, description) { throw IllegalStateException() })

        val reasons = rows(file).map { it[3] }
        assertEquals("expected failure (F-90): IOException: GET <url> failed", reasons[0])
        assertEquals("expected failure (F-90): IllegalStateException: bad /rest/x<query> now", reasons[1])
        assertEquals("expected failure (F-90): IllegalStateException: " + "x".repeat(160 - "IllegalStateException: ".length), reasons[2])
        assertEquals("expected failure (F-90): IllegalStateException", reasons[3])
        assertFalse(file.readText().contains(fakeSecret) || file.readText().contains("second line") || file.readText().contains("t=abc"))
        assertEquals("header and four rows", 5, file.readLines().size)
    }

    @Test
    fun anyKindOfFailureCountsAsExpected() {
        val file = ledgerFile()
        val ledger = rule(file)
        val description = describe(Annotated::class.java, "finding")

        assertNull(run(ledger, description) { throw IllegalStateException("not an assertion") })
        assertNull(run(ledger, description) { throw java.io.IOException("connection refused") })

        assertEquals(2, rows(file).count { it[3].startsWith("expected failure (F-90): ") })
        assertEquals(listOf("IllegalStateException: not an assertion", "IOException: connection refused"), rows(file).map { it[3].substringAfter("): ") })
    }

    @Test
    fun aPassingOpenFindingCaseIsReportedAsFixedAndDoesNotFail() {
        val file = ledgerFile()

        val failure = run(rule(file), describe(Annotated::class.java, "finding")) {}

        assertNull("a fixed finding is reported, not failed: the annotation is removed by the release tasks", failure)
        assertEquals(
            listOf(listOf("support.SupportSelfTest\$Annotated.finding", "selftest", "open finding", "finding fixed: remove the annotation (F-90)")),
            rows(file),
        )
    }

    @Test
    fun aFailureWithoutTheAnnotationStillFails() {
        val file = ledgerFile()

        val failure = run(rule(file), describe(Annotated::class.java, "plain")) { throw AssertionError("a real failure") }

        assertTrue(failure is AssertionError && failure.message == "a real failure")
        assertTrue("nothing to list", rows(file).isEmpty())
    }

    @Test
    fun theClassAnnotationAppliesAndTheMethodAnnotationWins() {
        val file = ledgerFile()
        val ledger = rule(file)

        assertNull(run(ledger, describe(AnnotatedClass::class.java, "any")) { throw AssertionError("x") })
        assertNull(run(ledger, describe(AnnotatedClass::class.java, "override")) { throw AssertionError("x") })

        assertEquals(listOf("expected failure (F-91): AssertionError: x", "expected failure (F-92): AssertionError: x"), rows(file).map { it[3] })
    }

    @Test
    fun aMalformedFindingIdFailsTheCaseInsteadOfHidingIt() {
        val file = ledgerFile()

        val failure = run(rule(file), describe(Annotated::class.java, "malformed")) {}

        assertTrue("got $failure", failure is AssertionError && failure.message!!.contains("finding id"))
    }

    @Test
    fun aSkipInsideAnOpenFindingCaseIsRecordedAsThatSkip() {
        val file = ledgerFile()

        val failure = run(rule(file), describe(Annotated::class.java, "finding")) {
            SkipLedger.skip(SkipCategory.UNSUPPORTED, "the server has no such operation")
        }

        assertEquals(SkipCategory.UNSUPPORTED, skipOf(failure).category)
        assertEquals(listOf("unsupported"), rows(file).map { it[2] })
    }

    // ---- The server under test, for real ----------------------------------------------------

    @Test
    fun theSecretsFileOfTheServerUnderTestIsParsed() {
        if (!sut.secretsFileFound) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "no secrets file for ${sut.name}: run tools/api-compat/servers/${sut.name}/init.sh")
        }

        assertEquals(System.getProperty(ServerUnderTest.PROPERTY_SERVER), sut.name)
        assertTrue("the server has a USER account", AccountRole.USER in sut.roles)
        val expected = ServerExpectations.forServer(sut.name).accounts
        assertTrue("an account in the file that the expectations do not know: ${sut.roles - expected}", expected.containsAll(sut.roles))
        assertTrue(sut.baseUrl.startsWith("http"))
        for (role in sut.roles) {
            val account = sut.account(role)!!
            assertTrue("$role has no user", account.user.isNotEmpty())
            assertTrue("$role has no secret", account.secret.isNotEmpty())
            assertFalse("describe() holds a secret", sut.describe().contains(account.secret))
        }
        println(sut.describe())
    }

    @Test
    fun pingWorksWithTheUserAccountThroughTheRealClient() {
        val account = sut.assumeAccount(AccountRole.USER)

        val response = subsonic.client(sut.server(account)).systemClient.ping().execute()

        assertTrue("ping answered HTTP ${response.code()}", response.isSuccessful)
        val body = response.body()!!.subsonicResponse
        assertEquals("ping status", ResponseStatus.OK, body.status)
        assertNotNull("ping gave no server version", body.version)
    }

    @Test
    fun theLedgerOfTheRunIsInTheFolderOfTheGatesReports() {
        val file = SkipLedger.defaultFile(sut.name)

        assertTrue("no ledger at the expected place", file.isFile)
        assertEquals(SkipLedger.HEADER, file.readLines().first())
        if (System.getProperty(SkipLedger.PROPERTY_LEDGER_FILE).isNullOrBlank()) {
            assertTrue(file.invariantSeparatorsPath.endsWith("test-results/server-integration/${sut.name}/skip-ledger.tsv"))
        }
    }

    @Test
    fun anAccountTheServerDoesNotHaveSkipsWithAReason() {
        val limited = sut.assumeAccount(AccountRole.LIMITED)

        assertEquals(AccountRole.LIMITED, limited.role)
    }

    @Test
    fun anOperationTheMatrixCallsUnsupportedSkipsWithAReason() {
        sut.assumeOperationSupported("getPodcasts")

        assertTrue(ServerExpectations.forServer(sut.name).supportsOperation("getPodcasts"))
    }

    @Test
    fun anExtensionTheServerDoesNotDeclareSkipsWithAReason() {
        sut.assumeExtensionDeclared("sonicSimilarity")

        assertTrue(ServerExpectations.forServer(sut.name).declaresExtension("sonicSimilarity"))
    }
}
