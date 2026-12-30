package com.gesaracino.cithara.specification

import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Properties

/**
 * The version check of the HTTP client (specification BS-008-005): the versions in use and the declared versions against
 * the record `app/src/test/resources/http-client/http-client-validation.properties`. Two states never mix: the versions
 * are those on record, or their revalidation is visibly pending, explicitly approved, for a limited time, and is then
 * never a pass. Versions on record other than the first ones need the evidence of their revalidation. There is no
 * waiver: the only way is to edit the record. The check gives no authorization to release.
 *
 * Limit: the check shows that evidence is named for these versions, not that it is true.
 */
sealed class HttpClientVersionOutcome {
    /**
     * The versions in use are those on record: the first ones (no change since the first record; not revalidated), or
     * later ones with the evidence of their revalidation.
     */
    object RecordedVersions : HttpClientVersionOutcome()

    /** The record names the new versions as pending, inside its date. To be reported as skipped, never as a pass. */
    data class RevalidationPending(val message: String) : HttpClientVersionOutcome()

    data class UndeclaredChange(val message: String) : HttpClientVersionOutcome()

    data class Overdue(val message: String) : HttpClientVersionOutcome()

    /** The record is incomplete, lacks the evidence of a revalidation, or its pending entry does not fit. */
    data class InvalidRecord(val message: String) : HttpClientVersionOutcome()
}

object HttpClientVersionRules {
    val LIBRARIES = listOf("okhttp", "retrofit", "media3-datasource-okhttp", "okio")

    /** The libraries whose version `gradle/libs.versions.toml` declares, with the key of the declaration. */
    val DECLARATIONS = mapOf("okhttp" to "okhttpLogging", "retrofit" to "retrofit", "media3-datasource-okhttp" to "media3")

    /**
     * The versions on which the behaviour of the HTTP client was first recorded, on 2026-12-29: a `reference.*` other
     * than these needs the evidence of the revalidation in the record.
     */
    val FIRST_REFERENCE = mapOf(
        "okhttp" to "5.0.0-alpha.14",
        "retrofit" to "2.11.0",
        "media3-datasource-okhttp" to "1.11.1",
        "okio" to "3.9.0",
    )

    const val MAXIMUM_PENDING_DAYS = 30L

    private const val RECORD = "app/src/test/resources/http-client/http-client-validation.properties"

    private const val TEST_AGAIN =
        "Test on the new version: stored answers and their headers; failure causes and time-outs; one request for one " +
            "change; redirects and headers for each server; streaming and downloads; certificates " +
            "(docs/testing/specifications/, rows marked \"test required first\")."

    /**
     * @param used the version of each of [LIBRARIES] on the classpath.
     * @param declared the version of each of [DECLARATIONS] in the version catalogue.
     * @param exists whether a file of the repository exists, by its path from the root of the repository.
     */
    fun check(
        used: Map<String, String>,
        declared: Map<String, String>,
        record: Properties,
        clock: Clock,
        exists: (String) -> Boolean,
        firstReference: Map<String, String> = FIRST_REFERENCE,
    ): HttpClientVersionOutcome {
        fun value(key: String) = record.getProperty(key).orEmpty().trim()

        fun date(key: String): LocalDate? =
            try {
                LocalDate.parse(value(key))
            } catch (e: DateTimeParseException) {
                null
            }

        val incomplete = LIBRARIES.map { "reference.$it" }.filter { value(it).isEmpty() }.map { "$it is missing" } +
            listOfNotNull("recorded.on is not an ISO date".takeIf { date("recorded.on") == null })

        val changes = LIBRARIES.flatMap { library ->
            val reference = value("reference.$library")
            listOfNotNull(
                used[library].takeIf { it != reference }?.let { "$library: recorded $reference, in use $it" },
                declared[library]?.takeIf { it != reference }
                    ?.let { "$library: recorded $reference, declared in gradle/libs.versions.toml $it" },
            )
        }
        val changed = changes.joinToString("; ")

        fun invalid(problems: List<String>) = HttpClientVersionOutcome.InvalidRecord(
            "BS-008-005: the record of the HTTP client is incomplete or stale ($RECORD): ${problems.joinToString("; ")}. " +
                (if (changes.isEmpty()) "" else "Changed: $changed. ") + TEST_AGAIN,
        )

        if (incomplete.isNotEmpty()) return invalid(incomplete)

        val today = LocalDate.now(clock)
        val raised = LIBRARIES.filter { value("reference.$it") != firstReference[it] }
        if (raised.isNotEmpty()) {
            val evidence = value("revalidation.evidence")
            val on = date("revalidation.on")
            val recordedOn = date("recorded.on")
            val missing = listOfNotNull(
                "revalidation.evidence is missing".takeIf { evidence.isEmpty() },
                versionsNotCovered(value("revalidation.versions"), LIBRARIES.map { "$it=${value("reference.$it")}" }),
                "revalidation.evidence names a file that does not exist: $evidence"
                    .takeIf { looksLikeFile(evidence) && !exists(evidence.substringBefore('#')) },
                when {
                    on == null -> "revalidation.on is not an ISO date"
                    on.isAfter(today) -> "revalidation.on is in the future"
                    on.isBefore(recordedOn) -> "revalidation.on is before recorded.on"
                    else -> null
                },
            )
            if (missing.isNotEmpty()) {
                val versions = raised.map { "reference.$it is ${value("reference.$it")}, first recorded ${firstReference[it]}" }
                return invalid(listOf("the revalidation of the new versions has no evidence") + versions + missing)
            }
        }

        if (record.stringPropertyNames().none { it.startsWith("pending.") }) {
            if (changes.isEmpty()) return HttpClientVersionOutcome.RecordedVersions
            return HttpClientVersionOutcome.UndeclaredChange(
                "BS-008-005: the HTTP client changed and the record does not say so. $changed. $TEST_AGAIN " +
                    "Then update reference.* and recorded.on in $RECORD, with revalidation.evidence and " +
                    "revalidation.on. For an update that cannot wait, name the versions under pending.* as that file " +
                    "describes.",
            )
        }

        if (changes.isEmpty()) {
            return invalid(listOf("pending.* is left although the versions in use are those of reference.*: remove it"))
        }
        val fields = LIBRARIES.map { "pending.$it" } +
            listOf("pending.reason", "pending.owner", "pending.approved", "pending.since", "pending.until")
        val problems = fields.filter { value(it).isEmpty() }.map { "$it is missing" }.toMutableList()
        for (library in LIBRARIES) {
            val pending = value("pending.$library")
            if (pending.isEmpty()) continue
            if (pending != used[library]) problems += "pending.$library is $pending, in use ${used[library]}"
            val declaration = declared[library]
            if (declaration != null && declaration != value("reference.$library") && declaration != pending) {
                problems += "pending.$library is $pending, declared $declaration"
            }
        }
        val since = date("pending.since")
        val until = date("pending.until")
        if (since == null && value("pending.since").isNotEmpty()) problems += "pending.since is not an ISO date"
        if (until == null && value("pending.until").isNotEmpty()) problems += "pending.until is not an ISO date"
        if (since != null && since.isAfter(today)) problems += "pending.since is in the future"
        if (since != null && until != null && until.isAfter(since.plusDays(MAXIMUM_PENDING_DAYS))) {
            problems += "pending.until is more than $MAXIMUM_PENDING_DAYS days after pending.since"
        }
        if (problems.isNotEmpty() || until == null) return invalid(problems)

        val open = "$changed; owner ${value("pending.owner")}; approved by ${value("pending.approved")}; until $until; " +
            "reason: ${value("pending.reason")}. This is no authorization to release. Open: $TEST_AGAIN"
        return if (today.isAfter(until)) {
            HttpClientVersionOutcome.Overdue("BS-008-005: the revalidation of the HTTP client is overdue. $open")
        } else {
            HttpClientVersionOutcome.RevalidationPending("REVALIDATION PENDING BS-008-005: $open")
        }
    }

    /** The problem if `revalidation.versions` does not name exactly [reference], so that old evidence carries no new one. */
    private fun versionsNotCovered(named: String, reference: List<String>): String? {
        val covered = named.split(',').map { entry -> entry.split('=').joinToString("=") { it.trim() } }
        return "revalidation.versions does not name the versions of reference.*: ${reference.joinToString(", ")}"
            .takeIf { covered.sorted() != reference.sorted() }
    }

    /** A relative path with a folder and an extension, so not a number of a run, a link or a sentence. */
    private fun looksLikeFile(evidence: String): Boolean {
        val path = evidence.substringBefore('#')
        return !path.startsWith("/") && "://" !in path && path.none { it.isWhitespace() } &&
            '/' in path && Regex("""\.[A-Za-z0-9]+$""").containsMatchIn(path)
    }
}
