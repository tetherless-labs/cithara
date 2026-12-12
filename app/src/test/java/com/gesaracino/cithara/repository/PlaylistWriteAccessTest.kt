package com.gesaracino.cithara.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PLAYLIST-004 (F-18, OS-PLAYLIST-001): the one decision "can the signed-in user change this playlist?".
 *
 * The cases are the rows of what the five servers send, as the recorded fixtures show (the same
 * answers go through the real client in `PlaylistWriteAccessContractTest`):
 *
 * | server | own playlist | smart or file-synced | another user's public playlist |
 * |---|---|---|---|
 * | Navidrome | readonly false | readonly true, owner admin | readonly false, owner other |
 * | Gonic | no readonly | none exist | no readonly, owner other |
 * | LMS | readonly false | none exist | readonly false, owner other |
 * | Ampache | readonly TRUE | readonly false, owner System | readonly true, owner other |
 * | Nextcloud Music | no readonly | none exist | not listed |
 */
@RunWith(AndroidJUnit4::class)
class PlaylistWriteAccessTest {
    private val me = "alice"
    private val other = "bob"

    private fun can(readonly: Boolean?, owner: String?, user: String? = me, readonlyMeaningless: Boolean = false) =
        PlaylistWriteAccess.canChange(readonly, owner, user, readonlyMeaningless)

    // ---- the table, server by server

    @Test
    fun navidromeOwnPlaylistIsChangeable() {
        assertTrue(can(readonly = false, owner = me))
    }

    @Test
    fun navidromeSmartAndFileSyncedPlaylistsAreNotChangeableByAnyone() {
        // Owner is the admin who created them: for the user the owner differs, for the admin readonly is true.
        assertFalse("seen from the user", can(readonly = true, owner = "admin"))
        assertFalse("seen from the admin", can(readonly = true, owner = "admin", user = "admin"))
    }

    @Test
    fun navidromeAnotherUsersPublicPlaylistIsNotChangeableThoughItsReadonlyIsFalse() {
        assertFalse(can(readonly = false, owner = other))
    }

    @Test
    fun gonicOwnPlaylistWithoutReadonlyIsChangeable() {
        assertTrue(can(readonly = null, owner = me))
    }

    @Test
    fun gonicAnotherUsersPlaylistIsNotChangeableThoughItsWritesAnswerOk() {
        assertFalse(can(readonly = null, owner = other))
    }

    @Test
    fun lmsOwnIsChangeableAndAnotherUsersIsNot() {
        assertTrue(can(readonly = false, owner = me))
        assertFalse(can(readonly = false, owner = other))
    }

    @Test
    fun nextcloudMusicListsOnlyOwnPlaylistsWithoutReadonly() {
        assertTrue(can(readonly = null, owner = me))
    }

    // ---- Ampache: readonly says nothing

    @Test
    fun ampacheOwnPlaylistIsChangeableThoughItIsMarkedReadonly() {
        assertTrue(can(readonly = true, owner = me, readonlyMeaningless = true))
        assertTrue(can(readonly = false, owner = me, readonlyMeaningless = true))
    }

    @Test
    fun ampacheSystemPlaylistsAndOtherUsersPlaylistsAreNotChangeable() {
        assertFalse("system smart playlist, readonly false", can(readonly = false, owner = "System", readonlyMeaningless = true))
        assertFalse("another user's public playlist, readonly true", can(readonly = true, owner = other, readonlyMeaningless = true))
        assertFalse("another user's, readonly false", can(readonly = false, owner = other, readonlyMeaningless = true))
    }

    @Test
    fun withoutTheAmpacheRuleAReadonlyOwnPlaylistIsNotChangeable() {
        // What the rule is for: on another server `readonly` true on one's own playlist means a smart one.
        assertFalse(can(readonly = true, owner = me, readonlyMeaningless = false))
    }

    @Test
    fun ampacheWithoutAnOwnerIgnoresReadonlyToo() {
        // Ampache sends an owner on every playlist; a row without one is not blocked by a flag that means nothing there.
        assertTrue(can(readonly = true, owner = null, readonlyMeaningless = true))
    }

    // ---- the owner

    @Test
    fun theOwnerIsComparedIgnoringCaseAndSurroundingSpaces() {
        assertTrue(can(readonly = false, owner = "Alice"))
        assertTrue(can(readonly = false, owner = "ALICE"))
        assertTrue(can(readonly = false, owner = "  alice "))
        assertTrue(can(readonly = false, owner = "alice", user = " Alice  "))
        assertFalse(can(readonly = false, owner = "alice2"))
        assertFalse(can(readonly = false, owner = "alic"))
    }

    @Test
    fun anUnknownOwnerFallsBackToReadonly() {
        assertTrue(can(readonly = null, owner = null))
        assertTrue(can(readonly = false, owner = null))
        assertTrue(can(readonly = false, owner = ""))
        assertTrue(can(readonly = false, owner = "   "))
        assertFalse(can(readonly = true, owner = null))
        assertFalse(can(readonly = true, owner = ""))
    }

    @Test
    fun anUnknownSignedInUserCannotShowAForeignOwner() {
        // Nothing to compare with: the playlist is treated as before this task, by its readonly alone.
        assertTrue(can(readonly = false, owner = other, user = null))
        assertTrue(can(readonly = null, owner = other, user = ""))
        assertFalse(can(readonly = true, owner = other, user = null))
    }

    @Test
    fun anUnknownReadonlyIsNotReadonly() {
        assertTrue(can(readonly = null, owner = me))
        assertTrue(can(readonly = null, owner = null))
    }

    @Test
    fun readonlyTrueOnAnOwnPlaylistWithoutTheRuleIsNotChangeable() {
        assertFalse(can(readonly = true, owner = me))
    }

    // ---- from a playlist object

    private fun playlist(owner: String?, readonly: Boolean?) =
        Playlist(id = "p-1", name = "Road trip").also { it.owner = owner; it.readonly = readonly }

    @Test
    fun aPlaylistObjectIsDecidedByItsOwnerAndReadonly() {
        assertTrue(PlaylistWriteAccess.canChange(playlist(me, false), me, false))
        assertFalse(PlaylistWriteAccess.canChange(playlist(other, false), me, false))
        assertFalse(PlaylistWriteAccess.canChange(playlist(me, true), me, false))
        assertTrue(PlaylistWriteAccess.canChange(playlist(me, true), me, true))
    }

    @Test
    fun noPlaylistIsNotChangeable() {
        assertFalse(PlaylistWriteAccess.canChange(null))
        assertNull(PlaylistWriteAccess.changeable(null))
    }

    // ---- the signed-in user and the server's profile

    private val savedUser = Preferences.getUser()

    @Before
    fun signIn() {
        Preferences.setUser(me)
    }

    @After
    fun restoreUser() {
        Preferences.setUser(savedUser)
    }

    @Test
    fun theSignedInUserComesFromThePreferences() {
        assertTrue(PlaylistWriteAccess.canChange(playlist("Alice", false)))
        assertFalse(PlaylistWriteAccess.canChange(playlist(other, false)))
        assertFalse(PlaylistWriteAccess.canChange(playlist(me, true)))

        Preferences.setUser(other)
        assertFalse(PlaylistWriteAccess.canChange(playlist(me, false)))
        assertTrue(PlaylistWriteAccess.canChange(playlist(other, false)))
    }

    @Test
    fun theChooserListKeepsTheChangeableOnesInTheirOrder() {
        val own = playlist(me, false)
        val smart = playlist("admin", true)
        val foreign = playlist(other, false)
        val unknown = playlist(null, null)
        val readonlyOwn = playlist(me, true)

        val list = PlaylistWriteAccess.changeable(listOf(smart, own, foreign, unknown, readonlyOwn))

        assertEquals(listOf(own, unknown), list)
        assertEquals(emptyList<Playlist>(), PlaylistWriteAccess.changeable(emptyList()))
    }

    @Test
    fun theRuleIsActiveOnlyForAmpacheOnceItIsConfirmed() {
        val rule = ServerPolicies.byId(ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY)!!
        assertTrue("LIB-004 confirmed it", rule.confirmed)

        assertTrue(PlaylistWriteAccess.readonlyIsMeaningless(ServerProfile(type = "ampache", openSubsonic = true, refreshedAt = 1L)))
        assertTrue(PlaylistWriteAccess.readonlyIsMeaningless(ServerProfile(type = "Ampache", openSubsonic = true, refreshedAt = 1L)))
        for (type in listOf("navidrome", "gonic", "lms", "nextcloud music", "something else", null)) {
            assertFalse("type '$type'", PlaylistWriteAccess.readonlyIsMeaningless(ServerProfile(type = type, openSubsonic = true, refreshedAt = 1L)))
        }
        assertFalse(PlaylistWriteAccess.readonlyIsMeaningless(ServerProfile.EMPTY))
    }

    @Test
    fun theProfileIsReadForTheServerIdGiven() {
        val store = ServerProfileStore(FakeSharedPreferences())
        store.put("amp", ServerProfile(type = "ampache", openSubsonic = true, refreshedAt = 1L))
        store.put("nd", ServerProfile(type = "navidrome", openSubsonic = true, refreshedAt = 1L))

        assertTrue(PlaylistWriteAccess.readonlyIsMeaningless(store, "amp"))
        assertFalse(PlaylistWriteAccess.readonlyIsMeaningless(store, "nd"))
        assertFalse("nothing stored for this server", PlaylistWriteAccess.readonlyIsMeaningless(store, "unknown"))
        assertFalse("no active server", PlaylistWriteAccess.readonlyIsMeaningless(store, null))
        assertFalse(PlaylistWriteAccess.readonlyIsMeaningless(store, ""))
    }
}
