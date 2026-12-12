package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumDetail
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistLinkLookup
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.AssetLookup
import com.gesaracino.cithara.repository.AssetLookup.Status
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.FakeAlbumExtrasDao
import com.gesaracino.cithara.testutil.albumExtrasStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * AOS-15: the artist link of the album page and of "Go to artist" in a song's and an album's menu
 * opens the page when the server cannot answer. Each view model asks the real [ArtistRepository]
 * built on the real rule ([ArtistLinkLookup]) with a scripted server, a scripted saved artist and a
 * scripted offline state, and hands the tap the id and the name it knows.
 */
class ArtistLinksOfflineTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val saved = ArtistID3(id = "ar1", name = "Saved name", coverArtId = "cov", albumCount = 4)

    private var offline = false
    private var server: AssetLookup<ArtistID3> = AssetLookup.unreachable()
    private var savedArtist: ArtistID3? = null
    private var requests = 0

    private val artists = ArtistRepository(
        ArtistLinkLookup(
            BooleanSupplier { offline },
            BiConsumer { _, deliver ->
                requests++
                deliver.accept(server)
            },
            BiConsumer { _, deliver: Consumer<ArtistID3?> -> deliver.accept(savedArtist) },
        ),
    )

    private val application = mock(Application::class.java)

    // ---- the three entry points, each returning what the tap observes

    private val owner: LifecycleOwner by lazy {
        object : LifecycleOwner {
            val registry = LifecycleRegistry(this).also { it.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
            override val lifecycle: Lifecycle get() = registry
        }
    }

    private fun albumPage(artistId: String? = "ar1", artistName: String? = "Album artist"): LiveData<AssetLookup<ArtistID3>> {
        val library = mock(AlbumLibraryRepository::class.java)
        whenever(library.albumDetailLiveData(any())).thenAnswer { MutableLiveData<AlbumDetail>() }
        val viewModel = AlbumPageViewModel(
            application, mock(AlbumRepository::class.java), artists, mock(FavoriteRepository::class.java), { library },
            { albumExtrasStore(FakeAlbumExtrasDao()) }, MutableLiveData(false), 0L,
        )
        viewModel.setAlbum(owner, AlbumID3(id = "al1", name = "Album", artistId = artistId, artist = artistName))
        return viewModel.artist
    }

    private fun songMenu(artistId: String? = "ar1", artistName: String? = "Song artist"): LiveData<AssetLookup<ArtistID3>> {
        val viewModel = SongBottomSheetViewModel(application, artists)
        viewModel.setSong(Child(id = "s1", title = "Song", artistId = artistId, artist = artistName))
        return viewModel.artist
    }

    private fun albumMenu(artistId: String? = "ar1", artistName: String? = "Album artist"): LiveData<AssetLookup<ArtistID3>> {
        val viewModel = AlbumBottomSheetViewModel(application, artists)
        viewModel.album = AlbumID3(id = "al1", name = "Album", artistId = artistId, artist = artistName)
        return viewModel.artist
    }

    private val entryPoints: Map<String, (String?, String?) -> LiveData<AssetLookup<ArtistID3>>> = mapOf(
        "album page" to { id, name -> albumPage(id, name) },
        "song menu" to { id, name -> songMenu(id, name) },
        "album menu" to { id, name -> albumMenu(id, name) },
    )

    private fun forEachEntryPoint(check: (name: String, open: (String?, String?) -> AssetLookup<ArtistID3>) -> Unit) {
        for ((name, entry) in entryPoints) {
            check(name) { id, artistName -> entry(id, artistName).value ?: error("$name gave no answer") }
        }
    }

    // ---- the tap

    @Test
    fun offlineWithASavedArtistOpensItWithoutAskingTheServer() {
        offline = true
        savedArtist = saved

        forEachEntryPoint { name, open ->
            val result = open("ar1", "Known name")

            assertEquals(name, Status.FOUND, result.status)
            assertSame(name, saved, result.value)
        }
        assertEquals("no request", 0, requests)
    }

    @Test
    fun offlineWithNothingSavedOpensAMinimalArtistFromTheIdAndNameItKnows() {
        offline = true
        savedArtist = null

        forEachEntryPoint { name, open ->
            val result = open("ar1", "Known name")

            assertEquals(name, Status.FOUND, result.status)
            assertEquals(name, "ar1", result.value!!.id)
            assertEquals(name, "Known name", result.value!!.name)
        }
        assertEquals(0, requests)
    }

    @Test
    fun theServerNotAnsweringOpensTheSavedArtist() {
        offline = false
        server = AssetLookup.unreachable()
        savedArtist = saved

        forEachEntryPoint { name, open ->
            val result = open("ar1", "Known name")

            assertEquals(name, Status.FOUND, result.status)
            assertSame(name, saved, result.value)
        }
    }

    @Test
    fun theServerSayingTheArtistIsGoneDoesNotOpenTheSavedOne() {
        server = AssetLookup.notFound()
        savedArtist = saved

        forEachEntryPoint { name, open ->
            val result = open("ar1", "Known name")

            assertEquals(name, Status.NOT_FOUND, result.status)
            assertNull(name, result.value)
        }
    }

    @Test
    fun theServerAnsweringOpensItsArtistAsBefore() {
        val fromServer = ArtistID3(id = "ar1", name = "Server name", albumCount = 9)
        server = AssetLookup.found(fromServer)
        savedArtist = saved

        forEachEntryPoint { name, open ->
            assertSame(name, fromServer, open("ar1", "Known name").value)
        }
    }

    @Test
    fun withoutASavedArtistOrANameThereIsNoWayToOpenThePage() {
        offline = true
        savedArtist = null

        forEachEntryPoint { name, open ->
            assertEquals(name, Status.UNREACHABLE, open("ar1", null).status)
        }
    }

    @Test
    fun withoutAnArtistIdThereIsNoWayToOpenThePageAndNothingIsAsked() {
        savedArtist = saved

        forEachEntryPoint { name, open ->
            assertEquals(name, Status.UNREACHABLE, open(null, "Known name").status)
        }
        assertEquals(0, requests)
    }
}
