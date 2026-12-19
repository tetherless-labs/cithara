package com.gesaracino.cithara.subsonic.profile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hook that says a server's own documentation lacks an operation. Rules are made in the test. */
class DocumentedUnsupportedOperationsTest {
    private fun rule(operations: Set<String>, confirmed: Boolean = false, type: String = "Sample Server",
        from: String? = null, until: String? = null) = ServerPolicyRule(
        id = "sample.documented",
        serverType = type,
        auditedVersion = "1.0",
        reason = "The documentation lists the operation as not implemented.",
        source = "https://docs.invalid/api#not-implemented",
        finding = "F-00",
        confirmed = confirmed,
        documentedUnsupportedOperations = operations,
        documentedFromVersion = from,
        documentedUntilVersion = until,
    )

    private val sample = ServerProfile(type = "sample server", serverVersion = "1.0.0")

    @Test
    fun noShippedRuleDocumentsAMissingOperation() {
        assertTrue(ServerPolicies.RULES.all { it.documentedUnsupportedOperations.isEmpty() })
        assertFalse(ServerPolicies.documentsUnsupported(ServerProfile(type = "navidrome"), "getInternetRadioStations"))
        assertFalse(ServerPolicies.documentsUnsupported(sample, "getInternetRadioStations"))
    }

    @Test
    fun aListedOperationOfTheMatchingTypeIsDocumented() {
        val rules = listOf(rule(setOf("getInternetRadioStations")))
        assertTrue(ServerPolicies.documentsUnsupported(sample, "getInternetRadioStations", rules))
        assertFalse(ServerPolicies.documentsUnsupported(sample, "getPodcasts", rules))
    }

    @Test
    fun anotherTypeABlankTypeOrNoTypeIsNotDocumented() {
        val rules = listOf(rule(setOf("op")))
        assertFalse(ServerPolicies.documentsUnsupported(ServerProfile(type = "other"), "op", rules))
        assertFalse(ServerPolicies.documentsUnsupported(ServerProfile(type = " "), "op", rules))
        assertFalse(ServerPolicies.documentsUnsupported(ServerProfile(type = null), "op", rules))
    }

    @Test
    fun aRuleThatListsNothingDocumentsNothing() {
        assertFalse(ServerPolicies.documentsUnsupported(sample, "op", listOf(rule(emptySet(), confirmed = true))))
    }

    @Test
    fun aDeclarationCountsOnlyInsideTheDocumentedVersions() {
        val rules = listOf(rule(setOf("op"), from = "0.50.0", until = "0.59.9"))
        fun at(version: String?) = ServerPolicies.documentsUnsupported(ServerProfile(type = "sample server", serverVersion = version), "op", rules)
        assertTrue(at("0.50.0")); assertTrue(at("0.55.2")); assertTrue(at("0.59.9"))
        assertFalse("below", at("0.49.9"))
        assertFalse("above", at("0.60.0"))
        assertFalse("compared per component, not as text", at("0.9.0"))
    }

    @Test
    fun anOpenEndedRangeCoversEveryVersionAboveItsLowerLimit() {
        val rules = listOf(rule(setOf("op"), from = "0.50.0"))
        assertTrue(ServerPolicies.documentsUnsupported(ServerProfile(type = "sample server", serverVersion = "9.0.0"), "op", rules))
        assertFalse(ServerPolicies.documentsUnsupported(ServerProfile(type = "sample server", serverVersion = "0.49.0"), "op", rules))
    }

    @Test
    fun anUnknownServerVersionIsNotCovered() {
        for (rules in listOf(listOf(rule(setOf("op"), from = "0.50.0", until = "0.59.9")), listOf(rule(setOf("op"))))) {
            for (version in listOf(null, "", " ", "unknown")) {
                assertFalse("'$version'", ServerPolicies.documentsUnsupported(ServerProfile(type = "sample server", serverVersion = version), "op", rules))
            }
        }
    }
}
