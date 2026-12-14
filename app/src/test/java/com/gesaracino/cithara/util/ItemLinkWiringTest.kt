package com.gesaracino.cithara.util

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.AssetLookup
import com.gesaracino.cithara.repository.AssetLookup.Status
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.SavedLinkLookup
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import java.io.File
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * Links to a song, a playlist and an album (REQ-006, REQ-007, REQ-008): [AssetLinkNavigator] cannot
 * run on the JVM, so this pins what it relies on. The repositories' `lookup*` give the navigator one
 * outcome that carries the saved item when the server cannot answer, and make no request offline.
 */
class ItemLinkWiringTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Server<T : Any>(private val answer: AssetLookup<T>) {
        var asked = 0
        fun ask(): BiConsumer<String, Consumer<AssetLookup<T>>> = BiConsumer { _, deliver ->
            asked++
            deliver.accept(answer)
        }
    }

    private fun <T : Any> lookup(offline: Boolean, server: Server<T>, saved: T?) = SavedLinkLookup(
        BooleanSupplier { offline },
        server.ask(),
        BiConsumer { _, deliver: Consumer<T?> -> deliver.accept(saved) },
    )

    private fun playlistRepository(lookup: SavedLinkLookup<Playlist>): PlaylistRepository {
        val database = mock(AppDatabase::class.java)
        return mockStatic(AppDatabase::class.java).use { db ->
            db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
            PlaylistRepository(lookup)
        }
    }

    // ---- song

    @Test
    fun anOfflineLinkToASavedSongOpensItsMenuAndAsksNothing() {
        val server = Server<Child>(AssetLookup.found(Child("server")))
        val live = SongRepository(lookup(true, server, Child("s1"))).lookupSong("s1")

        assertEquals(Status.FOUND, live.value!!.status)
        assertTrue(AssetLinkOutcome.navigates(live.value!!.status))
        assertEquals("s1", live.value!!.value!!.id)
        assertEquals(0, server.asked)
    }

    @Test
    fun aSongTheServerCannotAnswerForOpensFromTheSavedCopy() {
        val live = SongRepository(lookup(false, Server<Child>(AssetLookup.unreachable()), Child("s1"))).lookupSong("s1")

        assertEquals(Status.FOUND, live.value!!.status)
    }

    @Test
    fun aSongTheServerSaysIsGoneIsNotOpenedFromTheSavedCopy() {
        val live = SongRepository(lookup(false, Server<Child>(AssetLookup.notFound()), Child("s1"))).lookupSong("s1")

        assertEquals(Status.NOT_FOUND, live.value!!.status)
        assertEquals(R.string.asset_link_error_song, AssetLinkOutcome.message(AssetLinkUtil.TYPE_SONG, Status.NOT_FOUND))
    }

    @Test
    fun anOfflineSongThatIsNotSavedCouldNotBeOpened() {
        val live = SongRepository(lookup(true, Server<Child>(AssetLookup.unreachable()), null)).lookupSong("s1")

        assertEquals(Status.UNREACHABLE, live.value!!.status)
        assertEquals(R.string.asset_link_error_unreachable, AssetLinkOutcome.message(AssetLinkUtil.TYPE_SONG, Status.UNREACHABLE))
    }

    // ---- playlist

    @Test
    fun anOfflineLinkToASavedPlaylistOpensItsPageAndAsksNothing() {
        val server = Server<Playlist>(AssetLookup.found(Playlist("p-server")))
        val live = playlistRepository(lookup(true, server, Playlist("p1"))).lookupPlaylist("p1")

        assertEquals(Status.FOUND, live.value!!.status)
        assertTrue(AssetLinkOutcome.navigates(live.value!!.status))
        assertEquals("p1", live.value!!.value!!.id)
        assertEquals(0, server.asked)
    }

    @Test
    fun aPlaylistTheServerCannotAnswerForOpensFromTheSavedCopy() {
        val live = playlistRepository(lookup(false, Server<Playlist>(AssetLookup.unreachable()), Playlist("p1"))).lookupPlaylist("p1")

        assertEquals(Status.FOUND, live.value!!.status)
    }

    @Test
    fun aPlaylistTheServerSaysIsGoneIsNotOpenedFromTheSavedCopy() {
        val live = playlistRepository(lookup(false, Server<Playlist>(AssetLookup.notFound()), Playlist("p1"))).lookupPlaylist("p1")

        assertEquals(Status.NOT_FOUND, live.value!!.status)
        assertEquals(R.string.asset_link_error_playlist, AssetLinkOutcome.message(AssetLinkUtil.TYPE_PLAYLIST, Status.NOT_FOUND))
    }

    @Test
    fun aPendingLocalPlaylistIsStillHandledBeforeTheLookupRule() {
        // The "local-playlist:" branch is kept as it was: it is not routed through the lookup.
        val source = source("repository/PlaylistRepository.java")
        val method = source.substring(source.indexOf("lookupPlaylist(String id)"))
        assertTrue(method.indexOf("local-playlist:") in 0 until method.indexOf("linkLookup.lookup("))
    }

    // ---- album

    @Test
    fun anOfflineLinkToASavedAlbumOpensItAndAsksNothing() {
        val server = Server<AlbumID3>(AssetLookup.found(AlbumID3(id = "server", name = "Server")))
        val live = AlbumRepository(lookup(true, server, AlbumID3(id = "al1", name = "Saved"))).lookupAlbum("al1")

        assertEquals(Status.FOUND, live.value!!.status)
        assertEquals("al1", live.value!!.value!!.id)
        assertEquals(0, server.asked)
    }

    @Test
    fun anOnlineAlbumTheServerSaysIsGoneKeepsItsMessageAndAnUnreachableOneFallsBackToTheSavedAlbum() {
        val saved = AlbumID3(id = "al1", name = "Saved")

        val gone = AlbumRepository(lookup(false, Server<AlbumID3>(AssetLookup.notFound()), saved)).lookupAlbum("al1")
        assertEquals(Status.NOT_FOUND, gone.value!!.status)
        assertEquals(R.string.asset_link_error_album, AssetLinkOutcome.message(AssetLinkUtil.TYPE_ALBUM, Status.NOT_FOUND))

        val unreachable = AlbumRepository(lookup(false, Server<AlbumID3>(AssetLookup.unreachable()), saved)).lookupAlbum("al1")
        assertEquals(Status.FOUND, unreachable.value!!.status)
    }

    // ---- the source: the real wiring

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String): String = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    @Test
    fun theRepositoriesBuildTheirRuleWithTheOfflineStateAndTheSavedReads() {
        for (file in listOf("repository/SongRepository.java", "repository/PlaylistRepository.java", "repository/AlbumRepository.java")) {
            val s = source(file)
            assertTrue("$file builds a SavedLinkLookup", s.contains("new SavedLinkLookup<>("))
            assertTrue("$file gates on OfflineNotice::isOffline", s.contains("OfflineNotice::isOffline"))
        }
        assertTrue(source("repository/SongRepository.java").contains("SavedSongReader.forApp().cachedSongAsync(id, deliver)"))
        assertTrue(source("repository/PlaylistRepository.java").contains("cachedPlaylistsSync()"))
    }

    @Test
    fun theNavigatorStillUsesTheThreeLookups() {
        val navigator = source("util/AssetLinkNavigator.java")

        assertTrue(navigator.contains("songRepository.lookupSong(id)"))
        assertTrue(navigator.contains("albumRepository.lookupAlbum(id)"))
        assertTrue(navigator.contains("playlistRepository.lookupPlaylist(id)"))
    }
}
