package com.gesaracino.cithara.subsonic.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ARCH-006 (AA-01, AA-06; F-06, F-11, F-12, F-15, F-16, F-18, F-19). Server-specific behaviour lives in
 * one registry, keyed by the server `type` of the profile; every rule says where it comes from and
 * no rule acts until it is confirmed on a running server. LIB-004 confirmed nine rules
 * on 2026-11-26 and 2026-11-27 and MEDIA-006 five more (the formats each server produces, from MEDIA-005's
 * measurements, 2026-11-27); the rule about the visibility of playlist writes reads LIB-004's recordings of 2026-11-26. The
 * recorded evidence of each is pinned by `ServerPolicyEvidenceTest`.
 * Plain JUnit: the registry is pure data.
 */
class ServerPoliciesTest {
    private fun profile(type: String?) = ServerProfile(type = type)

    private fun rule(id: String) = ServerPolicies.byId(id)!!

    /** A rule of a made-up server type, to test the logic without depending on the shipped rules. */
    private fun sample(confirmed: Boolean = false) = ServerPolicyRule(
        id = "sample.rule",
        serverType = "Sample Server",
        auditedVersion = "1.0",
        reason = "test",
        source = "test",
        finding = "F-00",
        confirmed = confirmed,
        confirmedVersions = if (confirmed) listOf("1.0") else emptyList(),
        lastConfirmedDate = if (confirmed) "2026-01-01" else null,
        lastConfirmedServerVersion = if (confirmed) "1.0" else null,
    )

    // ---- Lookup by type

    @Test
    fun anUnknownOrEmptyTypeGivesNoRule() {
        for (type in listOf(null, "", " ", "\t", "airsonic-advanced", "subsonic", "owncloud music", "something else")) {
            val p = profile(type)
            assertEquals("rules for '$type'", emptyList<ServerPolicyRule>(), ServerPolicies.rulesFor(p))
            assertEquals("active rules for '$type'", emptyList<ServerPolicyRule>(), ServerPolicies.activeRules(p))
            assertEquals(
                "active rules for '$type' even with the opt-in",
                emptyList<ServerPolicyRule>(),
                ServerPolicies.activeRules(p, allowUnconfirmed = true),
            )
            for (rule in ServerPolicies.RULES) {
                assertFalse("${rule.id} for '$type'", ServerPolicies.isActive(rule, p, allowUnconfirmed = true))
            }
        }
    }

    @Test
    fun theEmptyProfileOfAnUnknownServerHasNoRule() {
        assertEquals(emptyList<ServerPolicyRule>(), ServerPolicies.rulesFor(ServerProfile.EMPTY))
        assertEquals(emptyList<ServerPolicyRule>(), ServerPolicies.activeRules(ServerProfile.EMPTY, allowUnconfirmed = true))
    }

    @Test
    fun aRuleWithABlankTypeWouldStillNeverMatchABlankServerType() {
        val blank = sample().copy(serverType = "")
        assertFalse(ServerPolicies.matchesType(blank, ""))
        assertFalse(ServerPolicies.matchesType(blank, null))
        assertFalse(ServerPolicies.matchesType(blank, "  "))
    }

    @Test
    fun typeMatchingIsExactAndIgnoresCase() {
        val lms = rule(ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS)
        for (type in listOf("lms", "LMS", "Lms", "lMs")) {
            assertTrue("'$type' matches", ServerPolicies.matchesType(lms, type))
        }
        for (type in listOf("lms ", " lms", "lm", "lmss", "lms-server", "l m s", "l")) {
            assertFalse("'$type' does not match", ServerPolicies.matchesType(lms, type))
        }

        val nextcloud = rule(ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED)
        assertTrue(ServerPolicies.matchesType(nextcloud, "nextcloud music"))
        assertTrue(ServerPolicies.matchesType(nextcloud, "Nextcloud Music"))
        assertFalse("not a prefix match", ServerPolicies.matchesType(nextcloud, "nextcloud"))
        assertFalse("not a substring match", ServerPolicies.matchesType(nextcloud, "nextcloud music 3"))
        assertFalse("one space, not two", ServerPolicies.matchesType(nextcloud, "nextcloud  music"))
    }

    @Test
    fun theRulesOfAServerAreFoundByItsProfileType() {
        assertEquals(
            listOf(
                ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS,
                ServerPolicies.LMS_ACCOUNT_PASSWORD_REFUSED,
                ServerPolicies.LMS_TRANSCODE_FORMATS,
            ),
            ServerPolicies.rulesFor(profile("LMS")).map { it.id },
        )
        assertEquals(
            listOf(
                ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
                ServerPolicies.AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING,
                ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL,
                ServerPolicies.AMPACHE_ACCOUNT_PASSWORD_REFUSED,
                ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY,
                ServerPolicies.AMPACHE_TRANSCODE_FORMATS,
                ServerPolicies.AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY,
            ),
            ServerPolicies.rulesFor(profile("Ampache")).map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID, ServerPolicies.NAVIDROME_TRANSCODE_FORMATS),
            ServerPolicies.rulesFor(profile("navidrome")).map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED, ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS),
            ServerPolicies.rulesFor(profile("nextcloud music")).map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.GONIC_TRANSCODE_FORMATS, ServerPolicies.GONIC_EMPTY_PODCAST_LISTS_AS_NULL),
            ServerPolicies.rulesFor(profile("Gonic")).map { it.id },
        )
    }

    /** BS-000-713: how each server treats the visibility with a write, by the answer's type and the stored one. */
    @Test
    fun theWritePolicyOfAPlaylistFollowsTheTypeInTheAnswerAndElseTheStoredAmpache() {
        fun policy(answer: String?, stored: String?) = ServerPolicies.playlistWritePolicy(answer, profile(stored))
        for (stored in listOf(null, "ampache", "navidrome", "nextcloud music", "other")) {
            for (type in listOf("navidrome", "gonic", "lms", "Navidrome")) assertEquals(PlaylistWritePolicy.KEEPS, policy(type, stored))
            assertEquals(PlaylistWritePolicy.KEEPS_AND_IGNORES, policy("nextcloud music", stored))
            assertEquals(PlaylistWritePolicy.SETS, policy("ampache", stored))
            assertEquals(PlaylistWritePolicy.UNKNOWN, policy("other", stored))
            val silent = if (stored == "ampache") PlaylistWritePolicy.SETS_UNPROVEN else PlaylistWritePolicy.UNKNOWN
            assertEquals("no type in the answer, $stored stored", silent, policy(null, stored))
            assertEquals(silent, policy("", stored))
        }
        assertEquals(PlaylistWritePolicy.KEEPS, ServerPolicies.playlistWritePolicyOfStoredType(profile("lms")))
        assertEquals(PlaylistWritePolicy.SETS, ServerPolicies.playlistWritePolicyOfStoredType(profile("Ampache")))
        assertEquals(PlaylistWritePolicy.UNKNOWN, ServerPolicies.playlistWritePolicyOfStoredType(profile(null)))
    }

    @Test
    fun aMissingPublicFlagMeansPrivateOnlyWhereTheServerLeavesItOutForAPrivatePlaylist() {
        for (type in listOf("navidrome", "gonic", "Gonic")) assertEquals(false, ServerPolicies.playlistVisibility(type, null))
        for (type in listOf("lms", "ampache", "nextcloud music", "other", null)) assertNull(ServerPolicies.playlistVisibility(type, null))
        for (type in listOf("navidrome", "ampache", null)) for (flag in listOf(true, false)) {
            assertEquals(flag, ServerPolicies.playlistVisibility(type, flag))
        }
        assertEquals(false, ServerPolicies.savedPlaylistVisibility(profile("navidrome"), null))
        assertNull(ServerPolicies.savedPlaylistVisibility(profile("ampache"), null))
    }

    @Test
    fun aRuleOfOneServerIsNeverActiveForAnother() {
        val lmsRule = rule(ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS)
        for (type in listOf("ampache", "navidrome", "nextcloud music", "gonic")) {
            assertFalse(ServerPolicies.isActive(lmsRule, profile(type), allowUnconfirmed = true))
        }
        assertFalse(ServerPolicies.isActive(sample(confirmed = true), profile("lms")))
    }

    // ---- Documentation of each rule (AA-06)

    @Test
    fun everyRuleListsASourceAndAFinding() {
        assertTrue(ServerPolicies.RULES.isNotEmpty())
        for (rule in ServerPolicies.RULES) {
            assertTrue("${rule.id} has a source", rule.source.isNotBlank())
            assertTrue(
                "${rule.id} cites an evidence note: ${rule.source}",
                Regex("""docs/api/evidence/server-[a-z-]+\.md section \S+""").containsMatchIn(rule.source),
            )
            assertTrue("${rule.id} cites a line: ${rule.source}", Regex("""lines? \d+""").containsMatchIn(rule.source))
            assertTrue("${rule.id} cites the server source: ${rule.source}", Regex("""\w\.\w+:\d+""").containsMatchIn(rule.source))
            assertTrue("${rule.id} has a finding id: '${rule.finding}'", Regex("""F-\d{2}""").matches(rule.finding))
            assertTrue("${rule.id} has a reason", rule.reason.isNotBlank())
            assertTrue("${rule.id} has an audited version", rule.auditedVersion.isNotBlank())
            assertTrue("${rule.id} has a server type", rule.serverType.isNotBlank())
        }
    }

    @Test
    fun theRulesCoverTheFindingsOfTheTask() {
        assertEquals(
            setOf("F-06", "F-11", "F-12", "F-15", "F-16", "F-17", "F-18", "F-19"),
            ServerPolicies.RULES.map { it.finding }.toSet(),
        )
        // MEDIA-006: one format rule per server type, answering F-12.
        assertEquals(
            listOf(
                ServerPolicies.NAVIDROME_TRANSCODE_FORMATS,
                ServerPolicies.GONIC_TRANSCODE_FORMATS,
                ServerPolicies.LMS_TRANSCODE_FORMATS,
                ServerPolicies.AMPACHE_TRANSCODE_FORMATS,
                ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS,
            ),
            ServerPolicies.RULES.filter { it.finding == "F-12" }.map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.LMS_ACCOUNT_PASSWORD_REFUSED, ServerPolicies.AMPACHE_ACCOUNT_PASSWORD_REFUSED, ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED),
            ServerPolicies.RULES.filter { it.finding == "F-06" }.map { it.id },
        )
    }

    @Test
    fun idsAreUniqueAndStable() {
        val ids = ServerPolicies.RULES.map { it.id }
        assertEquals("duplicate ids in $ids", ids.size, ids.toSet().size)
        for (id in ids) {
            assertTrue("'$id' is lower-case words and dots", Regex("""[a-z]+(-[a-z]+)*\.[a-z]+(-[a-z]+)*""").matches(id))
            assertNotNull(ServerPolicies.byId(id))
        }
        // The ids the consumers (LIB-005, PLAYLIST-004, PLAYLIST-005, SYNC-002, MEDIA-006, MEDIA-008, AUTH-006) use.
        assertEquals(
            listOf(
                "lms.random-songs-ignores-genre-years",
                "ampache.zero-valued-parameters-dropped",
                "ampache.create-playlist-refills-existing",
                "ampache.radio-station-needs-homepage-url",
                "navidrome.cover-art-accepts-bare-artist-id",
                "lms.account-password-refused",
                "ampache.account-password-refused",
                "nextcloud-music.account-password-refused",
                "ampache.own-playlists-marked-readonly",
                "navidrome.transcode-formats",
                "gonic.transcode-formats",
                "lms.transcode-formats",
                "ampache.transcode-formats",
                "nextcloud-music.transcode-formats",
                "gonic.empty-podcast-lists-as-null",
                "ampache.playlist-writes-set-visibility",
            ),
            ids,
        )
        assertNull(ServerPolicies.byId("lms.no-such-rule"))
    }

    @Test
    fun theServerTypesAreTheOnesTheServersSend() {
        assertEquals(
            setOf("lms", "ampache", "navidrome", "nextcloud music", "gonic"),
            ServerPolicies.RULES.map { it.serverType }.toSet(),
        )
        assertEquals(ServerPolicies.RULES.map { it.serverType.lowercase() }, ServerPolicies.RULES.map { it.serverType })
    }

    // ---- Confirmed flag

    /**
     * What live evidence confirmed (LIB-004's `quirk-*` fixtures, MEDIA-005's `stream/measure-*` ones): rule id to the date
     * of the last observation and the server version.
     */
    private val confirmedByLiveEvidence = mapOf(
        ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS to ("2026-11-26" to "3.82.0"),
        ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED to ("2026-11-26" to "8.4.0"),
        ServerPolicies.AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING to ("2026-11-26" to "8.4.0"),
        ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL to ("2026-11-27" to "8.4.0"),
        ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID to ("2026-11-27" to "0.64.2"),
        ServerPolicies.LMS_ACCOUNT_PASSWORD_REFUSED to ("2026-11-26" to "3.82.0"),
        ServerPolicies.AMPACHE_ACCOUNT_PASSWORD_REFUSED to ("2026-11-26" to "8.4.0"),
        ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY to ("2026-11-26" to "8.4.0"),
        ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED to ("2026-11-27" to "3.3.1"),
        // MEDIA-006, from MEDIA-005's stream measurements.
        ServerPolicies.NAVIDROME_TRANSCODE_FORMATS to ("2026-11-27" to "0.64.2"),
        ServerPolicies.GONIC_TRANSCODE_FORMATS to ("2026-11-27" to "0.23.0"),
        ServerPolicies.LMS_TRANSCODE_FORMATS to ("2026-11-27" to "3.82.0"),
        ServerPolicies.AMPACHE_TRANSCODE_FORMATS to ("2026-11-27" to "8.4.0"),
        ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS to ("2026-11-27" to "3.3.1"),
        ServerPolicies.GONIC_EMPTY_PODCAST_LISTS_AS_NULL to ("2026-12-29" to "0.23.0"),
        ServerPolicies.AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY to ("2026-11-26" to "8.4.0"),
    )

    @Test
    fun liveEvidenceConfirmedEveryRuleKnownToday() {
        assertEquals("every shipped rule is confirmed", ServerPolicies.RULES.map { it.id }.toSet(), confirmedByLiveEvidence.keys)
        assertEquals(
            "the rules that are confirmed",
            confirmedByLiveEvidence.keys,
            ServerPolicies.RULES.filter { it.confirmed }.map { it.id }.toSet(),
        )
        for ((id, observed) in confirmedByLiveEvidence) {
            val rule = rule(id)
            assertTrue("$id confirmed", rule.confirmed)
            assertEquals("$id date", observed.first, rule.lastConfirmedDate)
            assertEquals("$id server version", observed.second, rule.lastConfirmedServerVersion)
            assertEquals("$id versions", listOf(observed.second), rule.confirmedVersions)
            assertEquals("$id was audited on the version it was confirmed on", rule.auditedVersion, observed.second)
        }
    }

    @Test
    fun theReasonOfARuleSaysWhatWasObservedWhereItDiffersFromTheSource() {
        // F-19: the finding proposed an empty homepageUrl; the server fails that too, and accepts a single space.
        val radio = rule(ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL).reason
        assertTrue(radio, radio.contains("empty homepageUrl fails the same way"))
        assertTrue(radio, radio.contains("single space is accepted"))
        assertFalse("no longer 'inferred from the source, not run'", radio.contains("inferred from the source, not run"))
        // FU-58: readonly is true for the owner's playlists and for other users' ones: it cannot be the signal.
        val readonly = rule(ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY).reason
        assertTrue(readonly, readonly.contains("owner"))
        assertTrue(readonly, readonly.contains("readonly says nothing"))
    }

    @Test
    fun aConfirmedRuleRecordsTheDateAndTheServerVersionOfItsLastConfirmation() {
        // The invariant kept whenever a flag is set from live evidence; checked here on every rule, so it holds the day one is confirmed.
        for (rule in ServerPolicies.RULES) {
            if (rule.confirmed) {
                assertTrue("${rule.id} confirmed versions", rule.confirmedVersions.isNotEmpty())
                assertNotNull("${rule.id} date", rule.lastConfirmedDate)
                assertNotNull("${rule.id} server version", rule.lastConfirmedServerVersion)
                assertTrue("${rule.id} last version is a confirmed one", rule.lastConfirmedServerVersion in rule.confirmedVersions)
            } else {
                assertTrue(rule.confirmedVersions.isEmpty())
                assertNull(rule.lastConfirmedDate)
                assertNull(rule.lastConfirmedServerVersion)
            }
        }
    }

    @Test
    fun anUnconfirmedRuleIsInactiveByDefault() {
        // Every shipped rule is confirmed today (live evidence), so the logic is covered on a made-up rule, and on any shipped rule
        // that is not confirmed the day one is added.
        for (rule in ServerPolicies.RULES.filterNot { it.confirmed }) {
            val p = profile(rule.serverType)
            assertFalse("${rule.id} by default", ServerPolicies.isActive(rule, p))
            assertFalse("${rule.id} by id", ServerPolicies.isActive(rule.id, p))
        }
        assertFalse(ServerPolicies.isActive(sample(confirmed = false), profile("sample server")))
        assertEquals(emptyList<ServerPolicyRule>(), ServerPolicies.activeRules(profile("sample server")))
    }

    @Test
    fun aConfirmedShippedRuleIsActiveForItsServerTypeOnly() {
        assertEquals(
            listOf(ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS, ServerPolicies.LMS_ACCOUNT_PASSWORD_REFUSED, ServerPolicies.LMS_TRANSCODE_FORMATS),
            ServerPolicies.activeRules(profile("lms")).map { it.id },
        )
        assertEquals(
            listOf(
                ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
                ServerPolicies.AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING,
                ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL,
                ServerPolicies.AMPACHE_ACCOUNT_PASSWORD_REFUSED,
                ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY,
                ServerPolicies.AMPACHE_TRANSCODE_FORMATS,
                ServerPolicies.AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY,
            ),
            ServerPolicies.activeRules(profile("Ampache")).map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID, ServerPolicies.NAVIDROME_TRANSCODE_FORMATS),
            ServerPolicies.activeRules(profile("navidrome")).map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED, ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS),
            ServerPolicies.activeRules(profile("Nextcloud Music")).map { it.id },
        )
        assertEquals(
            listOf(ServerPolicies.GONIC_TRANSCODE_FORMATS, ServerPolicies.GONIC_EMPTY_PODCAST_LISTS_AS_NULL),
            ServerPolicies.activeRules(profile("gonic")).map { it.id },
        )
        assertEquals(emptyList<ServerPolicyRule>(), ServerPolicies.activeRules(profile("airsonic-advanced")))
        assertEquals(emptyList<ServerPolicyRule>(), ServerPolicies.activeRules(profile(null)))
        assertTrue(ServerPolicies.isActive(ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY, profile("AMPACHE")))
        assertFalse(ServerPolicies.isActive(ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY, profile("navidrome")))
    }

    @Test
    fun onlyGonicSendsAnEmptyPodcastListAsNull() {
        assertTrue(ServerPolicies.sendsEmptyPodcastListsAsNull("gonic"))
        assertTrue(ServerPolicies.sendsEmptyPodcastListsAsNull("Gonic"))
        for (type in listOf(null, "", " gonic", "navidrome", "lms", "ampache", "nextcloud music", "airsonic-advanced")) {
            assertFalse("$type", ServerPolicies.sendsEmptyPodcastListsAsNull(type))
        }
    }

    @Test
    fun anUnconfirmedRuleIsActiveOnlyWithTheConsumersOptIn() {
        for (rule in ServerPolicies.RULES.filterNot { it.confirmed }) {
            val p = profile(rule.serverType.uppercase())
            assertTrue("${rule.id} with opt-in", ServerPolicies.isActive(rule, p, allowUnconfirmed = true))
            assertTrue("${rule.id} by id with opt-in", ServerPolicies.isActive(rule.id, p, allowUnconfirmed = true))
            assertFalse("${rule.id} with explicit opt-out", ServerPolicies.isActive(rule, p, allowUnconfirmed = false))
        }
        val unconfirmed = sample(confirmed = false)
        assertTrue(ServerPolicies.isActive(unconfirmed, profile("SAMPLE SERVER"), allowUnconfirmed = true))
        assertFalse(ServerPolicies.isActive(unconfirmed, profile("SAMPLE SERVER"), allowUnconfirmed = false))
        assertFalse(ServerPolicies.isActive(unconfirmed, profile("lms"), allowUnconfirmed = true))
    }

    @Test
    fun aConfirmedRuleIsActiveWithoutTheOptInButOnlyForItsType() {
        val confirmed = sample(confirmed = true)
        assertTrue(ServerPolicies.isActive(confirmed, profile("sample server")))
        assertTrue(ServerPolicies.isActive(confirmed, profile("SAMPLE SERVER").copy(serverVersion = "99.0")))
        assertFalse(ServerPolicies.isActive(confirmed, profile(null)))
        assertFalse(ServerPolicies.isActive(confirmed, profile("")))
        assertFalse(ServerPolicies.isActive(confirmed, profile("other")))
        assertFalse(ServerPolicies.isActive(sample(confirmed = false), profile("sample server")))
        assertTrue(ServerPolicies.isActive(sample(confirmed = false), profile("sample server"), allowUnconfirmed = true))
    }

    @Test
    fun anUnknownRuleIdIsNeverActive() {
        assertFalse(ServerPolicies.isActive("no.such-rule", profile("lms"), allowUnconfirmed = true))
    }

    // ---- Source audit (AA-01)

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val srcDir = File(root, "src")

    /** Production sources of every flavour (not the test source sets: `test*`, `sharedTest`, `androidTest*`). */
    private fun productionSources(): List<File> =
        srcDir.listFiles { f -> f.isDirectory && !f.name.startsWith("test") && !f.name.endsWith("Test") && !f.name.startsWith("androidTest") }
            .orEmpty()
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }

    private fun File.rel(): String = relativeTo(srcDir).invariantSeparatorsPath

    private val registry = "main/java/com/gesaracino/cithara/subsonic/profile/ServerPolicies.kt"

    /** Files that may read the profile's `type`: the registry, and the profile and its store, which only carry the value. */
    private val mayReadProfileType = setOf(
        registry,
        "main/java/com/gesaracino/cithara/subsonic/profile/ServerProfile.kt",
        "main/java/com/gesaracino/cithara/subsonic/profile/ServerProfileStore.kt",
    )

    /** A quoted server type the registry knows ("lms", "Nextcloud Music", ...), apart from a plain label `server = "..."`. */
    private fun serverTypeLiterals(text: String): List<String> {
        val types = (ServerPolicies.RULES.map { it.serverType } + listOf("gonic", "owncloud music", "airsonic-advanced")).distinct()
        val pattern = Regex("\"(" + types.joinToString("|") { Regex.escape(it) } + ")\"", RegexOption.IGNORE_CASE)
        return text.lines()
            .filterNot { Regex("""^\s*server\s*=\s*"[^"]*",?\s*$""").matches(it) }
            .flatMap { line -> pattern.findAll(line).map { it.value }.toList() }
    }

    /** A read of a server profile's type: `profile.type`, `profile?.type`, `getProfile().type`, `profile.getType()`. */
    private fun profileTypeReads(text: String): List<String> =
        Regex("""\w*[pP]rofile\w*(\(\))?\??\.(type\b|getType\(\))""").findAll(text).map { it.value }.toList()

    @Test
    fun theSourceAuditSeesTheSourcesAndRecognisesWhatItLooksFor() {
        val files = productionSources().map { it.rel() }
        assertTrue("sources found: ${files.size}", files.size > 100)
        assertTrue(registry in files)

        assertEquals(listOf("\"lms\""), serverTypeLiterals("if (type == \"lms\") x()"))
        assertEquals(listOf("\"Nextcloud Music\""), serverTypeLiterals("x.equals(\"Nextcloud Music\")"))
        assertEquals(emptyList<String>(), serverTypeLiterals("    server = \"Navidrome\","))
        assertEquals(listOf("profile.type"), profileTypeReads("val t = profile.type"))
        assertEquals(listOf("profile?.type"), profileTypeReads("profile?.type == x"))
        assertEquals(listOf("getProfile().type"), profileTypeReads("getProfile().type"))
        assertEquals(listOf("serverProfile.getType()"), profileTypeReads("serverProfile.getType()"))
        assertEquals(emptyList<String>(), profileTypeReads("val x = ServerProfile(type = t)"))
    }

    @Test
    fun noCodeOutsideTheRegistryComparesTheServerTypeString() {
        val offenders = productionSources()
            .filter { it.rel() != registry }
            .flatMap { file -> serverTypeLiterals(file.readText()).map { "${file.rel()}: $it" } }

        assertEquals("a server type string is compared outside ServerPolicies (AA-01): $offenders", emptyList<String>(), offenders)
    }

    @Test
    fun noCodeOutsideTheProfileReadsTheTypeOfAProfile() {
        val offenders = productionSources()
            .filter { it.rel() !in mayReadProfileType }
            .flatMap { file -> profileTypeReads(file.readText()).map { "${file.rel()}: $it" } }

        assertEquals("the type of a profile is read outside the registry (AA-01): $offenders", emptyList<String>(), offenders)
    }

    @Test
    fun nobodyActsOnAnUnconfirmedRuleToday() {
        val users = productionSources()
            .filter { it.rel() != registry }
            .filter { "allowUnconfirmed" in it.readText() }
            .map { it.rel() }

        assertEquals(
            "a consumer opted in to unconfirmed rules; that is a decision: list it here with its reason",
            emptyList<String>(),
            users,
        )
    }
}
