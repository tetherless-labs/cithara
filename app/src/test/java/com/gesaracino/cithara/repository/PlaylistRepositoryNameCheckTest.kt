package com.gesaracino.cithara.repository

import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistSongDao
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueGateway
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * PLAYLIST-005 (F-18): [PlaylistRepository.findPlaylistTheServerWouldReuse], the check made before a
 * playlist is created. The rule is switched by the repository's seam; the cached list, the signed-in
 * user and the server are mocks.
 *
 * What the decision itself does for each kind of playlist (private, another user's, other names, case
 * and accents) is in [PlaylistServerRulesTest]; here: the fresh catalogue lookup and its saved-list fallback.
 */
class PlaylistRepositoryNameCheckTest {

    private fun playlist(id: String, name: String, owner: String = "alice", public: Boolean = true) =
        Playlist(id).also {
            it.name = name
            it.owner = owner
            it.isUniversal = public
            it.serverId = SERVER
        }

    private class Fixture(cached: List<Playlist>, val fresh: List<Playlist>?) {
        val playlistDao: PlaylistDao = mock(PlaylistDao::class.java).also { whenever(it.getAllSync(SERVER)).thenReturn(cached) }
        val database: AppDatabase = mock(AppDatabase::class.java).also {
            whenever(it.playlistDao()).thenReturn(playlistDao)
            whenever(it.playlistSongDao()).thenReturn(mock(PlaylistSongDao::class.java))
            whenever(it.pinnedPlaylistDao()).thenReturn(mock(PinnedPlaylistDao::class.java))
            whenever(it.syncedPlaylistDao()).thenReturn(mock(SyncedPlaylistDao::class.java))
        }
        val gateway: PlaylistCatalogueGateway = mock(PlaylistCatalogueGateway::class.java)
    }

    /** Runs the check with the rule [active] and waits for the playlist it answers (null for none). */
    private fun check(fixture: Fixture, name: String, active: Boolean): Playlist? {
        whenever(fixture.gateway.freshReadBlocking(SERVER)).thenReturn(fixture.fresh)
        clearInvocations(fixture.gateway)
        val done = CountDownLatch(1)
        val answer = AtomicReference<Playlist?>()
        mockStatic(AppDatabase::class.java).use { db ->
                db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(fixture.database)
                mockStatic(Preferences::class.java).use { prefs ->
                    prefs.`when`<String?> { Preferences.getServerId() }.thenReturn(SERVER)
                    prefs.`when`<String?> { Preferences.getUser() }.thenReturn("alice")
                    val repository = object : PlaylistRepository() {
                        override fun catalogueGateway() = fixture.gateway
                        override fun executeCacheWrite(work: Runnable) = work.run()
                        override fun createRefillsExistingPlaylist() = active
                    }
                    repository.findPlaylistTheServerWouldReuse(name) { found ->
                        answer.set(found)
                        done.countDown()
                    }
                    assertTrue("timed out waiting for the check", done.await(10, TimeUnit.SECONDS))
                }
        }
        return answer.get()
    }

    @Test
    fun whereTheServerDoesNotReuseAPlaylistNothingIsReadAndNoQuestionIsAsked() {
        val fixture = Fixture(listOf(playlist("p1", "Road trip")), null)

        assertNull(check(fixture, "Road trip", active = false))

        verify(fixture.playlistDao, never()).getAllSync(any())
        verify(fixture.gateway, never()).freshReadBlocking(any())
    }

    @Test
    fun anOwnPublicPlaylistOfThatNameInTheCachedListIsTheFallbackWhenTheFreshReadFails() {
        val mine = playlist("p1", "Road trip")
        val fixture = Fixture(listOf(playlist("p0", "Other"), mine), null)

        assertSame(mine, check(fixture, "ROAD TRIP", active = true))

        verify(fixture.gateway).freshReadBlocking(SERVER)
    }

    @Test
    fun aPrivateOrAnotherUsersPlaylistOfThatNameInTheCachedListIsNoQuestion() {
        val fixture = Fixture(
            listOf(playlist("p1", "Road trip", public = false), playlist("p2", "Road trip", owner = "bob")),
            null,
        )

        assertNull(check(fixture, "Road trip", active = true))
    }

    @Test
    fun aFreshServerAnswerTakesPrecedenceOverSavedRows() {
        val saved = playlist("p1", "Road trip")
        val fresh = playlist("p2", "Road trip")
        val fixture = Fixture(listOf(saved), listOf(fresh))

        assertSame(fresh, check(fixture, "Road trip", active = true))
    }

    @Test
    fun anEmptyCachedListMeansTheListIsNotLoadedSoItIsLoadedFirst() {
        val mine = playlist("p1", "Road trip")
        val fixture = Fixture(emptyList(), listOf(playlist("p0", "Other"), mine))

        assertSame(mine, check(fixture, "Road trip", active = true))

        verify(fixture.gateway).freshReadBlocking(SERVER)
        verify(fixture.playlistDao, never()).insertAllFor(any(), any())
    }

    @Test
    fun aListThatCannotBeLoadedIsNoQuestionSoCreatingNeverWaitsOnIt() {
        assertNull(check(Fixture(emptyList(), null), "Road trip", active = true))
    }

    @Test
    fun aLoadedListWithoutThatNameIsNoQuestion() {
        val fixture = Fixture(emptyList(), listOf(playlist("p0", "Other")))

        assertEquals(null, check(fixture, "Road trip", active = true))
    }

    private companion object {
        const val SERVER = "s1"
    }
}
