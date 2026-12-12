package com.gesaracino.cithara.subsonic.media

import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MEDIA-006 (F-12, SUB-MEDIA-001): the formats the settings offer per server type, and what a stored choice a server
 * cannot produce falls back to. The sets are the decision taken from MEDIA-005's measurements (the fixtures are read by
 * `ServerPolicyEvidenceTest`, which fails for a rule they do not show). Plain JUnit: the registry and the sets are data.
 */
class TranscodeFormatsTest {
    private fun profile(type: String?) = ServerProfile(type = type)

    private val everyFormat = listOf("raw", "opus", "aac", "mp3", "flac")

    /** The offer per server type, in the order of `arrays.xml`: what MEDIA-005 measured. */
    private val expectedOffer = mapOf(
        "navidrome" to listOf("raw", "opus", "aac", "mp3"),
        "gonic" to listOf("raw", "opus", "mp3"),
        "lms" to listOf("raw", "opus", "mp3"),
        "ampache" to listOf("raw", "mp3"),
        "nextcloud music" to listOf("raw", "opus", "aac", "mp3"),
    )

    @Test
    fun theFormatsOfTheSettingsAreTheFiveOfArraysXml() {
        assertEquals(everyFormat, TranscodeFormats.ALL)
    }

    @Test
    fun eachServerTypeIsOfferedTheFormatsItProduces() {
        for ((type, formats) in expectedOffer) {
            assertEquals("offer of $type", formats, TranscodeFormats.offered(profile(type)).toList())
        }
    }

    @Test
    fun theOfferKeepsTheOrderOfTheList() {
        for (type in expectedOffer.keys) {
            val offered = TranscodeFormats.offered(profile(type)).toList()
            assertEquals("order for $type", everyFormat.filter { it in offered }, offered)
            assertEquals("raw is the first entry for $type", "raw", offered.first())
        }
    }

    @Test
    fun rawIsOfferedWhateverTheServer() {
        for (type in listOf(null, "", "gonic", "lms", "ampache", "navidrome", "nextcloud music", "something else")) {
            assertTrue("raw for '$type'", "raw" in TranscodeFormats.offered(profile(type)))
        }
    }

    @Test
    fun anUnknownServerIsOfferedEveryFormat() {
        for (type in listOf(null, "", " ", "\t", "airsonic-advanced", "subsonic", "owncloud music", "nextcloud", "something else")) {
            assertEquals("offer of '$type'", everyFormat, TranscodeFormats.offered(profile(type)).toList())
        }
        assertEquals(everyFormat, TranscodeFormats.offered(ServerProfile.EMPTY).toList())
    }

    @Test
    fun theCaseOfTheTypeIsIgnored() {
        for ((type, formats) in expectedOffer) {
            for (variant in listOf(type.uppercase(), type.replaceFirstChar { it.uppercase() })) {
                assertEquals("offer of '$variant'", formats, TranscodeFormats.offered(profile(variant)).toList())
            }
        }
        // Not an exact match: no trimming, no partial match.
        assertEquals(everyFormat, TranscodeFormats.offered(profile(" lms")).toList())
        assertEquals(everyFormat, TranscodeFormats.offered(profile("lms ")).toList())
        assertEquals(everyFormat, TranscodeFormats.offered(profile("nextcloud")).toList())
    }

    @Test
    fun theOfferDoesNotDependOnAnythingElseInTheProfile() {
        val known = ServerProfile(type = "gonic", openSubsonic = true, serverVersion = "0.99", apiVersion = "1.16.1", refreshedAt = 5L)
        assertEquals(listOf("raw", "opus", "mp3"), TranscodeFormats.offered(known).toList())
    }

    // ---- the stored choice

    @Test
    fun everyStoredValueOnEveryServerGivesTheFormatToAskFor() {
        // For each server type: the formats it offers are asked for as stored, every other stored value is the original file.
        for ((type, offered) in expectedOffer) {
            for (stored in everyFormat) {
                val wanted = if (stored in offered) stored else "raw"
                assertEquals("'$stored' stored on $type", wanted, TranscodeFormats.effective(stored, profile(type)))
            }
        }
    }

    @Test
    fun theFallbackIsTheOriginalFile() {
        assertEquals("raw", TranscodeFormats.effective("flac", profile("lms")))
        assertEquals("raw", TranscodeFormats.effective("aac", profile("gonic")))
        assertEquals("raw", TranscodeFormats.effective("flac", profile("navidrome")))
        assertEquals("raw", TranscodeFormats.effective("opus", profile("ampache")))
        assertEquals("raw", TranscodeFormats.effective("flac", profile("nextcloud music")))
    }

    @Test
    fun aValueTheListNeverHadIsTheOriginalFileOnAServerWithARule() {
        for (stored in listOf("", " ", "ogg", "wav", "MP3 ", "m4a", "vorbis")) {
            assertEquals("'$stored' on navidrome", "raw", TranscodeFormats.effective(stored, profile("navidrome")))
        }
        assertEquals("nothing stored", "raw", TranscodeFormats.effective(null, profile("navidrome")))
    }

    @Test
    fun anUnknownServerGetsTheStoredChoiceAsItIs() {
        for (type in listOf(null, "", "airsonic-advanced", "something else")) {
            for (stored in everyFormat) {
                assertEquals("'$stored' stored on '$type'", stored, TranscodeFormats.effective(stored, profile(type)))
            }
            assertEquals("raw", TranscodeFormats.effective(null, profile(type)))
        }
        assertEquals("flac", TranscodeFormats.effective("flac", ServerProfile.EMPTY))
    }

    @Test
    fun theTypeCaseDoesNotChangeTheFallback() {
        assertEquals("raw", TranscodeFormats.effective("flac", profile("LMS")))
        assertEquals("mp3", TranscodeFormats.effective("mp3", profile("LMS")))
    }

    // ---- the rules and the sets

    @Test
    fun everyTranscodeFormatsRuleHasASetAndEverySetARule() {
        val formatRules = ServerPolicies.RULES.map { it.id }.filter { it.endsWith(".transcode-formats") }.toSet()
        assertEquals(setOf(
            ServerPolicies.NAVIDROME_TRANSCODE_FORMATS,
            ServerPolicies.GONIC_TRANSCODE_FORMATS,
            ServerPolicies.LMS_TRANSCODE_FORMATS,
            ServerPolicies.AMPACHE_TRANSCODE_FORMATS,
            ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS,
        ), formatRules)
        assertEquals("a rule without a set, or a set without a rule", formatRules, TranscodeFormats.ruleIds())
        for (id in formatRules) {
            val set = TranscodeFormats.setOfRule(id)
            assertNotNull("$id has a set", set)
            assertTrue("$id offers something besides raw", set!!.isNotEmpty())
            assertTrue("$id: a set holds transcoded formats only, raw is always offered", "raw" !in set)
            assertTrue("$id: a set holds formats of the list only", TranscodeFormats.ALL.containsAll(set))
        }
        assertEquals(null, TranscodeFormats.setOfRule("lms.account-password-refused"))
    }

    @Test
    fun everyServerTypeWithARuleHasExactlyOneFormatRule() {
        val types = ServerPolicies.RULES.filter { it.id.endsWith(".transcode-formats") }.map { it.serverType }
        assertEquals("a server type has two format rules: $types", types.size, types.toSet().size)
        assertEquals(setOf("navidrome", "gonic", "lms", "ampache", "nextcloud music"), types.toSet())
    }

    @Test
    fun theFormatRulesAreConfirmedByMeasurementOfTheFindingTheyAnswer() {
        for (id in TranscodeFormats.ruleIds()) {
            val rule = ServerPolicies.byId(id)!!
            assertEquals("$id finding", "F-12", rule.finding)
            assertTrue("$id is confirmed: an unconfirmed rule would offer every format", rule.confirmed)
            assertTrue("$id: its set takes effect for its type", ServerPolicies.isActive(rule, profile(rule.serverType)))
        }
    }

    @Test
    fun noFormatIsHiddenWhereTheServerProducesIt() {
        // The formats MEDIA-005 measured as produced, by server type (the container asked for arrives from the FLAC file,
        // with and without a limit): none may be left out of the offer.
        val produced = mapOf(
            "navidrome" to setOf("mp3", "opus", "aac"),
            "gonic" to setOf("mp3", "opus"),
            "lms" to setOf("mp3", "opus"),
            "ampache" to setOf("mp3"),
            "nextcloud music" to setOf("mp3", "opus", "aac"),
        )
        for ((type, formats) in produced) {
            assertTrue("$type: ${TranscodeFormats.offered(profile(type))} lacks $formats", TranscodeFormats.offered(profile(type)).containsAll(formats))
            assertFalse("$type offers flac", "flac" in TranscodeFormats.offered(profile(type)))
        }
    }
}
