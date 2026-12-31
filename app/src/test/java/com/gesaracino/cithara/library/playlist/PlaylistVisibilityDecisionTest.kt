package com.gesaracino.cithara.library.playlist

import com.gesaracino.cithara.library.playlist.VisibilityDecision.Ask
import com.gesaracino.cithara.library.playlist.VisibilityDecision.NothingToWrite
import com.gesaracino.cithara.library.playlist.VisibilityDecision.Send
import com.gesaracino.cithara.library.playlist.VisibilityDecision.StepFirst
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy.KEEPS
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy.KEEPS_AND_IGNORES
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy.SETS
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy.SETS_UNPROVEN
import com.gesaracino.cithara.subsonic.profile.PlaylistWritePolicy.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The table of the one decision for every playlist write (BS-000-713, -405, -740). F is the visibility just read, W the
 * one the edit names, B the one the phone knew. A write is an update, or the replacement of the whole song list.
 */
class PlaylistVisibilityDecisionTest {
    private val all = PlaylistWritePolicy.entries
    private val values = listOf(true, false, null)
    private val keeping = listOf(KEEPS, KEEPS_AND_IGNORES)

    private fun decide(policy: PlaylistWritePolicy, fresh: Boolean?, named: Boolean? = null, known: Boolean? = null,
        consent: PlaylistConsent? = null, replacement: Boolean = false, content: Boolean = true) =
        decidePlaylistWrite(replacement, content, policy, fresh, named, known, consent)

    private fun expect(expected: VisibilityDecision, actual: VisibilityDecision, at: () -> String) =
        assertEquals(at(), expected, actual)

    /** A choice; by default the visibility was never stated exactly where none is expected. */
    private fun consent(chosen: Boolean, expected: Boolean?, own: Boolean = false, neverStated: Boolean = expected == null) =
        PlaylistConsent("c", chosen, expected, own, neverStated = neverStated)

    @Test fun aPlainEditWhereTheVisibilityStaysIsSentWithoutIt() {
        for (policy in keeping) for (fresh in values) for (known in values) for (replacement in listOf(true, false)) {
            expect(Send(null), decide(policy, fresh, known = known, replacement = replacement)) { "$policy F=$fresh replacement=$replacement" }
        }
    }

    @Test fun anUpdateOnAServerThatSetsTheVisibilityGoesOutOnlyWhenAmpacheNamedSaysPrivate() {
        for (fresh in values) {
            expect(if (fresh == false) Send(null) else Ask, decide(SETS, fresh)) { "SETS F=$fresh" }
            expect(Ask, decide(SETS_UNPROVEN, fresh)) { "SETS_UNPROVEN F=$fresh" }
        }
    }

    @Test fun aReplacementThatNamesNothingWaitsUnlessTheVisibilityStays() {
        for (policy in listOf(SETS, SETS_UNPROVEN, UNKNOWN)) for (fresh in values) for (named in values) {
            expect(Ask, decide(policy, fresh, named = named, known = fresh, replacement = true)) { "$policy F=$fresh W=$named" }
        }
    }

    @Test fun anUpdateOnAServerThatIsNotEstablishedGoesOutUnaskedOnlyWhereItDoesNotSayPublic() {
        for (fresh in values) for (known in values) {
            expect(if (fresh == true) Ask else Send(null), decide(UNKNOWN, fresh, known = known)) { "F=$fresh B=$known" }
        }
    }

    @Test fun anEditThatNamesWhatTheServerHasNeedsNoVisibilityWrite() {
        for (policy in all) for (value in listOf(true, false)) for (known in values) {
            expect(NothingToWrite, decide(policy, value, value, known, content = false)) { "$policy F=W=$value nothing else" }
            expect(Send(value.takeUnless { policy.keeps }), decide(policy, value, value, known)) { "$policy F=W=$value with songs" }
        }
    }

    @Test fun aChangeNobodyElseMadeAnythingOfIsSent() {
        for (policy in all) for (named in listOf(true, false)) {
            expect(Send(named), decide(policy, !named, named, known = !named)) { "$policy W=$named B=F" }
        }
    }

    @Test fun aChangeOverAVisibilityThePhoneDidNotKnowWaitsExceptWhereTheFieldIsIgnored() {
        for (policy in all) for (named in listOf(true, false)) for (fresh in values) for (known in values) {
            if (fresh == named || (known != null && known == fresh)) continue
            val expected = if (policy == KEEPS_AND_IGNORES) Send(named) else Ask
            expect(expected, decide(policy, fresh, named, known)) { "$policy F=$fresh W=$named B=$known" }
        }
    }

    @Test fun whereTheVisibilityStaysAChoiceHasNoPartInAnEditThatNamesNone() {
        for (fresh in values) for (chosen in listOf(true, false)) for (expected in values) for (replacement in listOf(true, false)) {
            expect(Send(null), decide(KEEPS, fresh, consent = consent(chosen, expected), replacement = replacement)) {
                "F=$fresh V=$chosen E=$expected"
            }
        }
        // Nextcloud Music ignores the field, so a choice has no part in any edit.
        for (fresh in values) for (named in values) for (chosen in listOf(true, false)) for (expected in values) {
            val with = decide(KEEPS_AND_IGNORES, fresh, named, consent = consent(chosen, expected))
            expect(decide(KEEPS_AND_IGNORES, fresh, named), with) { "F=$fresh W=$named V=$chosen E=$expected" }
        }
    }

    /** The rows of the choice that are compared: every edit on SETS and UNKNOWN, the ones with W on KEEPS. */
    private val compared = listOf(SETS to null, SETS_UNPROVEN to null, UNKNOWN to null, SETS to true, UNKNOWN to false,
        KEEPS to true, KEEPS to false)

    @Test fun anotherValueThanTheExpectedOneAsksAgain() {
        for ((policy, named) in compared) for (fresh in values) for (expected in values) for (own in listOf(true, false))
            for (never in listOf(true, false)) for (chosen in listOf(true, false)) for (replacement in listOf(true, false)) {
                if (if (fresh == null) never else fresh == expected) continue
                val choice = consent(chosen, expected, own, never)
                expect(Ask, decide(policy, fresh, named, consent = choice, replacement = replacement)) {
                    "$policy W=$named F=$fresh E=$expected own=$own neverStated=$never"
                }
            }
    }

    @Test fun anUpdateUnderAChoiceNamesItAndIsLeftOutWhereTheServerHasItAlready() {
        for ((policy, named) in compared) for (fresh in values) for (chosen in listOf(true, false)) {
            val choice = consent(chosen, fresh)
            expect(Send(chosen.takeUnless { policy.keeps && fresh == chosen }), decide(policy, fresh, named, consent = choice)) {
                "$policy W=$named F=E=$fresh V=$chosen"
            }
            val alone = if (fresh == chosen) NothingToWrite else Send(chosen)
            expect(alone, decide(policy, fresh, named, consent = choice, content = false)) { "$policy F=$fresh V=$chosen alone" }
        }
    }

    @Test fun aReplacementUnderTheChoicePublicIsWrittenOnlyOnAPublicPlaylist() {
        for (policy in listOf(SETS, SETS_UNPROVEN, UNKNOWN)) {
            expect(Send(null), decide(policy, true, consent = consent(true, true), replacement = true)) { "$policy public" }
            expect(Send(null), decide(policy, null, consent = consent(true, true, own = true, neverStated = true), replacement = true)) {
                "$policy own, never stated"
            }
            expect(StepFirst, decide(policy, false, consent = consent(true, false), replacement = true)) { "$policy private" }
            expect(StepFirst, decide(policy, null, consent = consent(true, null), replacement = true)) { "$policy unknown" }
            // It may not be written under "private": the type, or the kind of edit, was not known at the question.
            for (fresh in values) expect(Ask, decide(policy, fresh, consent = consent(false, fresh), replacement = true)) {
                "$policy V=private F=$fresh"
            }
        }
        for (chosen in listOf(true, false)) {
            expect(Send(null), decide(KEEPS, false, chosen, consent = consent(chosen, false), replacement = true)) { "KEEPS $chosen" }
        }
    }

    @Test fun nothingToAddAndNothingNamedWritesNothing() {
        for (policy in all) for (fresh in values) {
            expect(NothingToWrite, decide(policy, fresh, content = false)) { "$policy F=$fresh" }
        }
    }

    @Test fun whetherAnEditWillProbablyWaitFollowsFromTheStoredTypeAndTheKnownVisibility() {
        for (known in values) for (switch in listOf(true, false)) for (replacement in listOf(true, false)) {
            for (policy in keeping) assertEquals(false, playlistEditWillProbablyWait(replacement, switch, policy, known))
            for (policy in listOf(SETS, SETS_UNPROVEN)) assertEquals("$policy replacement=$replacement switch=$switch B=$known",
                replacement || (!switch && known != false), playlistEditWillProbablyWait(replacement, switch, policy, known))
            assertEquals("UNKNOWN replacement=$replacement switch=$switch B=$known",
                replacement || (!switch && known == true), playlistEditWillProbablyWait(replacement, switch, UNKNOWN, known))
        }
    }
}
