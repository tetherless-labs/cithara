package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PLAYLIST-005 (F-18): the decision "does a new playlist of this name clash with one the server
 * reuses?" ([PlaylistServerRules.existing]) and the name comparison it uses. The comparison follows
 * Ampache 8.4.0, which ignores case and accents (measured live by `PLAYLIST005Suite`, fixtures
 * `createPlaylist/quirk-same-name-other-case` and `quirk-same-name-other-accent`).
 */
class PlaylistServerRulesTest {

    private fun playlist(id: String, name: String?, owner: String? = "alice", public: Boolean? = true) =
        Playlist(id).also {
            it.name = name
            it.owner = owner
            it.isUniversal = public
        }

    private val own = playlist("pl-1", "Road trip")

    @Test
    fun anOwnPublicPlaylistOfTheSameNameClashes() {
        assertSame(own, PlaylistServerRules.existing("Road trip", listOf(playlist("pl-0", "Other"), own), "alice", true))
    }

    @Test
    fun theRuleBeingInactiveMeansNoQuestion() {
        assertNull(PlaylistServerRules.existing("Road trip", listOf(own), "alice", false))
    }

    @Test
    fun aPrivatePlaylistOfThatNameIsNotReusedByTheServerSoNoQuestion() {
        assertNull(PlaylistServerRules.existing("Road trip", listOf(playlist("pl-2", "Road trip", public = false)), "alice", true))
    }

    @Test
    fun anotherUsersPublicPlaylistOfThatNameIsNotReusedSoNoQuestion() {
        assertNull(PlaylistServerRules.existing("Road trip", listOf(playlist("pl-3", "Road trip", owner = "bob")), "alice", true))
    }

    @Test
    fun theOwnerIsComparedTrimmedAndIgnoringCase() {
        val mine = playlist("pl-4", "Road trip", owner = " Alice ")
        assertSame(mine, PlaylistServerRules.existing("Road trip", listOf(mine), "alice", true))
    }

    @Test
    fun aDifferentNameIsNoClash() {
        assertNull(PlaylistServerRules.existing("Road trips", listOf(own), "alice", true))
        assertNull(PlaylistServerRules.existing("Road", listOf(own), "alice", true))
    }

    @Test
    fun aBlankNameAndNoListAreNoClash() {
        assertNull(PlaylistServerRules.existing("  ", listOf(own), "alice", true))
        assertNull(PlaylistServerRules.existing(null, listOf(own), "alice", true))
        assertNull(PlaylistServerRules.existing("Road trip", null, "alice", true))
        assertNull(PlaylistServerRules.existing("Road trip", emptyList(), "alice", true))
    }

    @Test
    fun anUnknownOwnerOrVisibilityCountsAsClashingBecauseAMissedClashEmptiesAPlaylist() {
        val noOwner = playlist("pl-5", "Road trip", owner = null)
        val noVisibility = playlist("pl-6", "Road trip", public = null)
        assertSame(noOwner, PlaylistServerRules.existing("Road trip", listOf(noOwner), "alice", true))
        assertSame(noVisibility, PlaylistServerRules.existing("Road trip", listOf(noVisibility), "alice", true))
        assertSame("a user that is not known", own, PlaylistServerRules.existing("Road trip", listOf(own), null, true))
    }

    @Test
    fun theFirstOfSeveralClashingPlaylistsInListOrderIsTheOne() {
        val second = playlist("pl-7", "road trip")
        assertSame(own, PlaylistServerRules.existing("ROAD TRIP", listOf(own, second), "alice", true))
    }

    // ---- the comparison

    @Test
    fun theComparisonIgnoresCase() {
        assertTrue(PlaylistServerRules.sameName("Road trip", "road TRIP"))
        assertTrue(PlaylistServerRules.sameName("ÉTÉ", "été"))
    }

    @Test
    fun theComparisonIgnoresAccents() {
        assertTrue(PlaylistServerRules.sameName("Café Mix", "Cafe Mix"))
        assertTrue(PlaylistServerRules.sameName("Café Mix", "CAFE MIX"))
        // A decomposed e plus an accent is the same name as the single character.
        assertTrue(PlaylistServerRules.sameName("Café", "Café"))
    }

    @Test
    fun theComparisonIgnoresTheSpacesAroundTheName() {
        assertTrue(PlaylistServerRules.sameName("  Road trip ", "Road trip"))
    }

    @Test
    fun theComparisonKeepsWhatMakesNamesDifferent() {
        assertFalse(PlaylistServerRules.sameName("Road trip", "Road  trip"))
        assertFalse(PlaylistServerRules.sameName("Road trip", "Road-trip"))
        assertFalse(PlaylistServerRules.sameName("Road trip", null))
        assertFalse(PlaylistServerRules.sameName(null, null))
        assertEquals("road trip", PlaylistServerRules.normalised(" Road TRIP "))
    }
}
