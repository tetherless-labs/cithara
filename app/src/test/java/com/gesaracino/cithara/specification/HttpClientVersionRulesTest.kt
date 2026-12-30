package com.gesaracino.cithara.specification

import com.gesaracino.cithara.specification.HttpClientVersionOutcome.InvalidRecord
import com.gesaracino.cithara.specification.HttpClientVersionOutcome.Overdue
import com.gesaracino.cithara.specification.HttpClientVersionOutcome.RecordedVersions
import com.gesaracino.cithara.specification.HttpClientVersionOutcome.RevalidationPending
import com.gesaracino.cithara.specification.HttpClientVersionOutcome.UndeclaredChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Properties

/** Every state of [HttpClientVersionRules], with invented versions and a fixed clock. */
class HttpClientVersionRulesTest {
    private val recorded = mapOf("okhttp" to "1.0", "retrofit" to "2.0", "media3-datasource-okhttp" to "3.0", "okio" to "4.0")
    private val declarations = recorded - "okio"
    private val upgraded = recorded + ("okhttp" to "1.1")

    private fun record(vararg changes: Pair<String, String?>): Properties =
        Properties().apply {
            recorded.forEach { (library, version) -> setProperty("reference.$library", version) }
            setProperty("recorded.on", "2026-01-01")
            changes.forEach { (key, value) -> if (value == null) remove(key) else setProperty(key, value) }
        }

    private fun pending(
        vararg changes: Pair<String, String?>,
        versions: Map<String, String> = upgraded,
    ): Properties =
        record(
            *versions.map { (library, version) -> "pending.$library" to version }.toTypedArray(),
            "pending.reason" to "a security update",
            "pending.owner" to "the maintainer",
            "pending.approved" to "the maintainer, 2026-03-01",
            "pending.since" to "2026-03-01",
            "pending.until" to "2026-03-10",
            *changes,
        )

    private fun check(
        record: Properties,
        used: Map<String, String> = recorded,
        declared: Map<String, String> = declarations,
        today: String = "2026-03-05",
    ) = HttpClientVersionRules.check(
        used,
        declared,
        record,
        clockOf(today),
        exists = { it == EVIDENCE },
        firstReference = recorded,
    )

    private fun clockOf(today: String): Clock =
        Clock.fixed(LocalDate.parse(today).atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC)

    /** A record whose reference was raised to [upgraded], with the given revalidation fields. */
    private fun raised(
        evidence: String? = EVIDENCE,
        on: String? = "2026-02-20",
        versions: String? = covering(upgraded),
    ): Properties =
        record(
            "reference.okhttp" to "1.1",
            "revalidation.versions" to versions,
            "recorded.on" to "2026-02-15",
            "revalidation.evidence" to evidence,
            "revalidation.on" to on,
        )

    private fun covering(versions: Map<String, String>) =
        versions.entries.joinToString(", ") { (library, version) -> "$library=$version" }

    private fun checkRaised(record: Properties) =
        check(record, used = upgraded, declared = declarations + ("okhttp" to "1.1"))

    private fun noEvidence(record: Properties, vararg parts: String) =
        invalid(checkRaised(record), "the revalidation of the new versions has no evidence", *parts)

    private fun assertContains(message: String, vararg parts: String) =
        parts.forEach { assertTrue("'$it' in: $message", message.contains(it)) }

    private inline fun <reified T : HttpClientVersionOutcome> expect(outcome: HttpClientVersionOutcome): T {
        assertTrue("${T::class.simpleName}, was $outcome", outcome is T)
        return outcome as T
    }

    private fun invalid(outcome: HttpClientVersionOutcome, vararg parts: String) =
        assertContains(expect<InvalidRecord>(outcome).message, *parts)

    @Test
    fun theRecordedVersions_pass() {
        assertEquals(RecordedVersions, check(record()))
    }

    @Test
    fun aTransitiveChange_withTheCatalogueUnchanged_isUndeclared_andNamesWhatToTestAgain() {
        for (library in recorded.keys) {
            val message = expect<UndeclaredChange>(check(record(), used = recorded + (library to "9.9"))).message
            assertContains(message, "BS-008-005", "$library: recorded ${recorded[library]}, in use 9.9")
            assertContains(
                message,
                "stored answers", "time-outs", "one request for one change", "redirects", "downloads", "certificates",
                "docs/testing/specifications/",
            )
        }
    }

    @Test
    fun aDirectChange_isUndeclared_andNamesBothVersions_alsoBeforeItIsResolved() {
        val resolved = check(record(), used = upgraded, declared = declarations + ("okhttp" to "1.1"))
        assertContains(
            expect<UndeclaredChange>(resolved).message,
            "okhttp: recorded 1.0, in use 1.1",
            "okhttp: recorded 1.0, declared in gradle/libs.versions.toml 1.1",
        )
        val declaredOnly = check(record(), declared = declarations + ("retrofit" to "2.1"))
        assertContains(expect<UndeclaredChange>(declaredOnly).message, "retrofit: recorded 2.0, declared")
    }

    @Test
    fun aPendingRecordInsideItsDate_isPending_withVersionsOwnerDateAndWhatIsOpen() {
        val message = expect<RevalidationPending>(check(pending(), used = upgraded)).message
        assertTrue(message, message.startsWith("REVALIDATION PENDING BS-008-005: "))
        assertContains(
            message,
            "okhttp: recorded 1.0, in use 1.1", "owner the maintainer", "until 2026-03-10", "a security update",
            "approved by the maintainer, 2026-03-01", "no authorization to release", "certificates",
        )
    }

    @Test
    fun aPendingRecordOfADirectChange_isPending() {
        expect<RevalidationPending>(check(pending(), used = upgraded, declared = declarations + ("okhttp" to "1.1")))
    }

    @Test
    fun aPendingRecord_onItsLastDay_isPending_andTheDayAfter_isOverdue() {
        expect<RevalidationPending>(check(pending(), used = upgraded, today = "2026-03-10"))
        val overdue = expect<Overdue>(check(pending(), used = upgraded, today = "2026-03-11"))
        assertContains(overdue.message, "overdue", "okhttp: recorded 1.0, in use 1.1", "until 2026-03-10")
    }

    @Test
    fun aPendingRecordForOtherVersions_fails() {
        val used = recorded + ("okhttp" to "1.2")
        invalid(check(pending(), used = used), "pending.okhttp is 1.1, in use 1.2")
        invalid(
            check(pending(), used = upgraded + ("okio" to "4.1")),
            "pending.okio is 4.0, in use 4.1",
        )
        invalid(
            check(pending(), used = upgraded, declared = declarations + ("retrofit" to "2.1")),
            "pending.retrofit is 2.0, declared 2.1",
        )
    }

    @Test
    fun aPendingRecordWithAFieldMissing_fails() {
        val fields = recorded.keys.map { "pending.$it" } +
            listOf("pending.reason", "pending.owner", "pending.approved", "pending.since", "pending.until")
        for (field in fields) {
            invalid(check(pending(field to null), used = upgraded), "$field is missing")
        }
        invalid(check(pending("pending.owner" to "  "), used = upgraded), "pending.owner is missing")
    }

    @Test
    fun aPendingRecordThatNobodyApproved_isNotPending() {
        for (approval in listOf(null, " ")) {
            invalid(check(pending("pending.approved" to approval), used = upgraded), "pending.approved is missing")
        }
    }

    @Test
    fun aPendingRecordLeftWithTheRecordedVersionsInUse_fails() {
        invalid(check(pending(versions = recorded)), "pending.* is left")
        invalid(check(record("pending.owner" to "someone")), "pending.* is left")
    }

    @Test
    fun aPendingDate_atMostThirtyDaysAfterItsStart() {
        expect<RevalidationPending>(check(pending("pending.until" to "2026-03-31"), used = upgraded))
        invalid(check(pending("pending.until" to "2026-04-01"), used = upgraded), "more than 30 days")
        invalid(check(pending("pending.since" to "2026-03-06"), used = upgraded), "pending.since is in the future")
    }

    @Test
    fun aDateThatIsNoDate_fails() {
        invalid(check(pending("pending.until" to "soon"), used = upgraded), "pending.until is not an ISO date")
        invalid(check(pending("pending.since" to "1 March"), used = upgraded), "pending.since is not an ISO date")
        invalid(check(record("recorded.on" to "")), "recorded.on is not an ISO date")
    }

    @Test
    fun aRaisedReference_withoutEvidence_fails() {
        noEvidence(
            raised(evidence = null, on = null),
            "reference.okhttp is 1.1, first recorded 1.0",
            "revalidation.evidence is missing",
            "revalidation.on is not an ISO date",
        )
        noEvidence(raised(evidence = null), "revalidation.evidence is missing")
        noEvidence(raised(on = null), "revalidation.on is not an ISO date")
    }

    @Test
    fun aRaisedReference_withBlankEvidence_fails() {
        noEvidence(raised(evidence = "  "), "revalidation.evidence is missing")
        noEvidence(raised(on = "  "), "revalidation.on is not an ISO date")
    }

    @Test
    fun aRaisedReference_whoseEvidenceFileDoesNotExist_fails() {
        noEvidence(raised(evidence = "docs/testing/absent.md"), "does not exist: docs/testing/absent.md")
    }

    @Test
    fun aRaisedReference_withEvidence_passes() {
        assertEquals(RecordedVersions, checkRaised(raised()))
        assertEquals(RecordedVersions, checkRaised(raised(evidence = "$EVIDENCE#results", on = "2026-02-15")))
        // Not a relative path to a file, so nothing to look up
        assertEquals(RecordedVersions, checkRaised(raised(evidence = "CI run 123 of this repository")))
    }

    @Test
    fun theEvidenceOfOlderVersions_doesNotCarryTheNewOnes() {
        val expected = "revalidation.versions does not name the versions of reference.*: okhttp=1.1, retrofit=2.0"
        noEvidence(raised(versions = covering(recorded)), expected)
        noEvidence(raised(versions = null), expected)
        noEvidence(raised(versions = covering(upgraded - "okio")), expected)
        noEvidence(raised(versions = covering(upgraded) + ", other=1.0"), expected)
    }

    @Test
    fun theEvidenceOfTheVersionsOnRecord_passes_inAnyOrder() {
        assertEquals(
            RecordedVersions,
            checkRaised(raised(versions = "okio = 4.0,retrofit=2.0, media3-datasource-okhttp=3.0, okhttp=1.1")),
        )
    }

    @Test
    fun theDateOfARevalidation_isNeitherInTheFutureNorBeforeTheRecord() {
        noEvidence(raised(on = "2026-03-06"), "revalidation.on is in the future")
        noEvidence(raised(on = "2026-02-14"), "revalidation.on is before recorded.on")
    }

    @Test
    fun aRaisedReference_needsEvidence_alsoWhileAnotherChangeIsPending() {
        val record = pending("reference.okhttp" to "1.1", versions = upgraded + ("okio" to "4.1"))
        invalid(check(record, used = upgraded + ("okio" to "4.1")), "has no evidence")
    }

    @Test
    fun theFirstReference_needsNoEvidence() {
        val first = HttpClientVersionRules.FIRST_REFERENCE
        val record = Properties().apply {
            first.forEach { (library, version) -> setProperty("reference.$library", version) }
            setProperty("recorded.on", "2026-12-29")
        }
        assertEquals(
            RecordedVersions,
            HttpClientVersionRules.check(first, first - "okio", record, clockOf("2026-12-29"), exists = { false }),
        )
    }

    @Test
    fun aRecordWithoutAReferenceVersion_fails() {
        invalid(check(record("reference.okio" to null)), "reference.okio is missing")
    }

    private companion object {
        const val EVIDENCE = "docs/testing/http-client-revalidation.md"
    }
}
