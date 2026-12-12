package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PLAYLIST-004 (F-18): the "add to playlist" chooser offers only the playlists the signed-in user may
 * change. A read-only playlist (smart, file-synced, or Ampache's system ones) and another user's
 * playlist are left out, however the server marks them, and the list follows the source as it changes.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistChooserReadOnlyTest {
    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val savedUser = Preferences.getUser()

    @Before
    fun signIn() {
        Preferences.setUser("alice")
    }

    @After
    fun restoreUser() {
        Preferences.setUser(savedUser)
    }

    private fun playlist(id: String, owner: String?, readonly: Boolean?) =
        Playlist(id = id, name = id).also {
            it.owner = owner
            it.readonly = readonly
        }

    private fun offered(source: List<Playlist>?): List<String>? {
        val live = MutableLiveData<List<Playlist>>()
        val chooser = PlaylistChooserViewModel.onlyChangeable(live)
        var seen: List<String>? = null
        var delivered = false
        chooser.observeForever { list ->
            delivered = true
            seen = list?.map { it.id }
        }
        live.value = source
        assertEquals(true, delivered)
        return seen
    }

    @Test
    fun ownPlaylistsAreOffered() {
        assertEquals(listOf("mine", "Mine too"), offered(listOf(playlist("mine", "alice", false), playlist("Mine too", "ALICE", null))))
    }

    @Test
    fun aReadOnlyPlaylistIsLeftOut() {
        assertEquals(listOf("mine"), offered(listOf(playlist("smart", "alice", true), playlist("mine", "alice", false))))
    }

    @Test
    fun theAdminsSmartAndFileSyncedPlaylistsAreLeftOut() {
        assertEquals(
            listOf("mine"),
            offered(listOf(playlist("Recent Releases", "admin", true), playlist("Twice Told", "admin", true), playlist("mine", "alice", false))),
        )
    }

    @Test
    fun anotherUsersPlaylistIsLeftOutWhateverItsReadonlyIs() {
        assertEquals(
            listOf("mine"),
            offered(
                listOf(
                    playlist("theirs, readonly false", "bob", false),
                    playlist("theirs, no readonly", "bob", null),
                    playlist("theirs, readonly true", "bob", true),
                    playlist("mine", "alice", false),
                ),
            ),
        )
    }

    @Test
    fun aPlaylistWithoutOwnerOrReadonlyIsOfferedAsBefore() {
        assertEquals(listOf("old row"), offered(listOf(playlist("old row", null, null))))
    }

    @Test
    fun withNothingChangeableTheListIsEmpty() {
        assertEquals(emptyList<String>(), offered(listOf(playlist("smart", "admin", true), playlist("theirs", "bob", false))))
    }

    @Test
    fun theOrderOfTheSourceIsKept() {
        assertEquals(
            listOf("c", "a", "b"),
            offered(listOf(playlist("c", "alice", false), playlist("x", "bob", false), playlist("a", "alice", false), playlist("b", "alice", null))),
        )
    }
}
