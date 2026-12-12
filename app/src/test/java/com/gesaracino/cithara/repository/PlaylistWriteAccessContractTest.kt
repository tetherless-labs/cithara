package com.gesaracino.cithara.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * PLAYLIST-004 (F-18, OS-PLAYLIST-001), contract: the recorded `getPlaylists` and `getPlaylist`
 * answers of the servers, read by the real client, then into [PlaylistWriteAccess] with the profile
 * the server's own answer would give.
 *
 * In the recorded files `{{u}}` is the exact login name of the user account that read the answer
 * (so the signed-in user here is that placeholder, as the file spells it) and `{{secret}}` is the
 * other account, the admin; Ampache's system playlists have the owner `System`.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class PlaylistWriteAccessContractTest {
    private val mock = MockWebServer()
    private val dispatcher = FixtureDispatcher()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.dispatcher = dispatcher
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private val user = "{{u}}"
    private val admin = "{{secret}}"

    private val navidrome = ServerProfile(type = "navidrome", openSubsonic = true, refreshedAt = 1L)
    private val gonic = ServerProfile(type = "gonic", openSubsonic = true, refreshedAt = 1L)
    private val lms = ServerProfile(type = "lms", openSubsonic = true, refreshedAt = 1L)
    private val ampache = ServerProfile(type = "ampache", openSubsonic = true, refreshedAt = 1L)
    private val nextcloud = ServerProfile(type = "nextcloud music", openSubsonic = true, refreshedAt = 1L)

    private val registered = mutableSetOf<String>()

    /** Registers the recorded answer once and makes it the one the mock serves for its operation. */
    private fun serve(server: String, version: String, operation: String, scenario: String) {
        if (registered.add("$server/$operation/$scenario")) dispatcher.add(server, version, operation, scenario)
        dispatcher.select(operation, scenario)
    }

    /** The playlists of the recorded `getPlaylists` answer, through the real client. */
    private fun listed(server: String, version: String, scenario: String): List<Playlist> {
        serve(server, version, "getPlaylists", scenario)
        val response = subsonic.client(lowSecurity = false).playlistClient.getPlaylists().execute()
        assertTrue("the mock answered HTTP ${response.code()}", response.isSuccessful)
        val playlists = response.body()!!.subsonicResponse!!.playlists!!.playlists
        assertNotNull("$server $scenario lists playlists", playlists)
        return playlists!!
    }

    /** The playlist of the recorded `getPlaylist` answer, through the real client. */
    private fun opened(server: String, version: String, scenario: String, id: String): Playlist {
        serve(server, version, "getPlaylist", scenario)
        val response = subsonic.client(lowSecurity = false).playlistClient.getPlaylist(id).execute()
        assertTrue("the mock answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse!!.playlist!!
    }

    private fun can(playlist: Playlist, profile: ServerProfile, signedIn: String = user) =
        PlaylistWriteAccess.canChange(playlist, signedIn, PlaylistWriteAccess.readonlyIsMeaningless(profile))

    private fun named(playlists: List<Playlist>, name: String) =
        playlists.single { it.name == name }

    // ---- Navidrome

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun navidromeSmartAndFileSyncedPlaylistsOfTheAdminAreNotChangeable() {
        val playlists = listed("navidrome", "0.64.2", "smart")

        val smart = named(playlists, "Recent Releases")
        val synced = named(playlists, "Twice Told")
        assertEquals(true, smart.readonly)
        assertEquals(true, synced.readonly)
        assertEquals(admin, smart.owner)
        assertFalse("the user", can(smart, navidrome))
        assertFalse("the user", can(synced, navidrome))
        assertFalse("the admin, for whom readonly decides", can(smart, navidrome, signedIn = admin))
        assertFalse("the admin, for whom readonly decides", can(synced, navidrome, signedIn = admin))
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun navidromeOpeningTheSmartPlaylistGivesTheSameAnswer() {
        val smart = opened("navidrome", "0.64.2", "quirk-smart-playlist", "7nxSdu7BxT9vTWkn4RT3bz")

        assertEquals(true, smart.readonly)
        assertFalse(can(smart, navidrome))
        assertFalse(can(smart, navidrome, signedIn = admin))
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun navidromeOwnPlaylistKeepsItsActions() {
        val playlists = listed("navidrome", "0.64.2", "ok")

        assertTrue(playlists.isNotEmpty())
        for (playlist in playlists) {
            assertEquals(false, playlist.readonly)
            assertTrue(playlist.name, can(playlist, navidrome))
        }
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun navidromeAnotherUsersPublicPlaylistIsNotChangeableThoughItsReadonlyIsFalse() {
        val playlists = listed("navidrome", "0.64.2", "other-user-view")

        val foreign = playlists.filter { it.owner == admin && it.readonly == false }
        assertTrue("the admin's public playlist with readonly false is in the list", foreign.isNotEmpty())
        for (playlist in foreign) assertFalse(playlist.name, can(playlist, navidrome))
        // The same list holds the admin's smart playlists, readonly true.
        for (playlist in playlists.filter { it.readonly == true }) assertFalse(playlist.name, can(playlist, navidrome))
    }

    // ---- Ampache

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun ampacheOwnPlaylistsMarkedReadonlyKeepTheirActions() {
        val playlists = listed("ampache", "8.4.0", "own-readonly")

        val own = playlists.filter { it.owner == user }
        assertTrue("the user's own playlist is listed", own.isNotEmpty())
        for (playlist in own) {
            assertEquals("Ampache marks the owner's own playlist readonly", true, playlist.readonly)
            assertTrue(playlist.name, can(playlist, ampache))
            // What the rule is for: read as on another server the same row would have no actions.
            assertFalse(playlist.name, can(playlist, navidrome))
        }
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun ampachePublicAndPrivateOwnPlaylistsAreBothChangeable() {
        for (scenario in listOf("quirk-readonly-public", "quirk-readonly-private")) {
            val own = listed("ampache", "8.4.0", scenario).filter { it.owner == user }
            assertTrue("$scenario: an own playlist is listed", own.isNotEmpty())
            for (playlist in own) {
                assertEquals(scenario, true, playlist.readonly)
                assertTrue("$scenario ${playlist.name}", can(playlist, ampache))
            }
        }
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun ampacheSystemSmartPlaylistsAreNotChangeableThoughTheirReadonlyIsFalse() {
        val system = listed("ampache", "8.4.0", "smart").filter { it.owner == "System" }

        assertTrue(system.isNotEmpty())
        for (playlist in system) {
            assertEquals(playlist.name, false, playlist.readonly)
            assertFalse(playlist.name, can(playlist, ampache))
        }
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun ampacheAnotherUsersPublicPlaylistIsNotChangeable() {
        val playlist = opened("ampache", "8.4.0", "after-other-user", "pl-33")

        assertEquals(admin, playlist.owner)
        assertEquals(true, playlist.readonly)
        assertFalse(can(playlist, ampache))
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun ampacheOpeningAnOwnPlaylistKeepsItsActions() {
        val playlist = opened("ampache", "8.4.0", "road-trip", "pl-18")

        assertEquals(user, playlist.owner)
        assertEquals(true, playlist.readonly)
        assertTrue(can(playlist, ampache))
    }

    // ---- Gonic, LMS, Nextcloud Music

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun gonicAnotherUsersPlaylistIsNotChangeableAndOwnOnesAre() {
        val foreign = listed("gonic", "0.23.0", "other-user-view")
        assertTrue(foreign.isNotEmpty())
        for (playlist in foreign) {
            assertEquals("Gonic sends no readonly", null, playlist.readonly)
            assertEquals(admin, playlist.owner)
            assertFalse(playlist.name, can(playlist, gonic))
        }

        val own = listed("gonic", "0.23.0", "own-readonly")
        assertTrue(own.isNotEmpty())
        for (playlist in own) {
            assertEquals(null, playlist.readonly)
            assertTrue(playlist.name, can(playlist, gonic))
        }
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun lmsAnotherUsersPlaylistIsNotChangeableThoughItsReadonlyIsFalse() {
        val foreign = listed("lms", "3.82.0", "other-user-view").filter { it.owner == admin }

        assertTrue(foreign.isNotEmpty())
        for (playlist in foreign) {
            assertEquals(false, playlist.readonly)
            assertFalse(playlist.name, can(playlist, lms))
        }
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun lmsOwnPlaylistKeepsItsActions() {
        val own = listed("lms", "3.82.0", "own-readonly")

        assertTrue(own.isNotEmpty())
        for (playlist in own) assertTrue(playlist.name, can(playlist, lms))
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun nextcloudMusicOwnPlaylistKeepsItsActions() {
        val own = listed("nextcloud-music", "3.3.1", "own-readonly")

        assertTrue(own.isNotEmpty())
        for (playlist in own) {
            assertEquals(null, playlist.readonly)
            assertEquals(user, playlist.owner)
            assertTrue(playlist.name, can(playlist, nextcloud))
        }
    }
}
