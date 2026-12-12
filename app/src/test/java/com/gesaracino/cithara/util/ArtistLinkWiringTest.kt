package com.gesaracino.cithara.util

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.repository.ArtistLinkLookup
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.AssetLookup
import com.gesaracino.cithara.repository.AssetLookup.Status
import com.gesaracino.cithara.subsonic.models.ArtistID3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * AOS-15, the player's artist link: [AssetLinkNavigator] cannot run on the JVM (it needs the
 * activity), so this pins what it relies on. [ArtistRepository.lookupArtist] gives the navigator's
 * `lookup` one outcome that carries the saved artist when the server cannot answer, and the
 * navigator and the screens that build artist links pass the name they know. The rules that drop a
 * late answer are [AssetLinkOutcome.shouldDeliver] (`AssetLinkOutcomeTest`), which the navigator's
 * `lookup` still applies before anything opens.
 */
class ArtistLinkWiringTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val saved = ArtistID3(id = "ar1", name = "Saved name")

    private fun repository(offline: Boolean, server: AssetLookup<ArtistID3>, savedArtist: ArtistID3?): ArtistRepository =
        ArtistRepository(
            ArtistLinkLookup(
                BooleanSupplier { offline },
                BiConsumer { _, deliver -> deliver.accept(server) },
                BiConsumer { _, deliver: Consumer<ArtistID3?> -> deliver.accept(savedArtist) },
            ),
        )

    @Test
    fun theNavigatorsLookupGivesTheSavedArtistWhenTheServerCannotAnswer() {
        val live = repository(offline = false, server = AssetLookup.unreachable(), savedArtist = saved).lookupArtist("ar1", "Playing artist")

        val lookup = live.value!!
        assertEquals(Status.FOUND, lookup.status)
        assertTrue(AssetLinkOutcome.navigates(lookup.status))
        assertEquals("Saved name", lookup.value!!.name)
    }

    @Test
    fun theNavigatorsLookupUsesTheNameOfThePlayersLineWhenNothingIsSaved() {
        val live = repository(offline = true, server = AssetLookup.unreachable(), savedArtist = null).lookupArtist("ar1", "Playing artist")

        assertEquals("Playing artist", live.value!!.value!!.name)
    }

    @Test
    fun theNavigatorsLookupStillSaysTheArtistIsGoneAndAnUnknownNameStillSaysCouldNotOpen() {
        val gone = repository(offline = false, server = AssetLookup.notFound(), savedArtist = saved).lookupArtist("ar1", "Playing artist")
        assertEquals(Status.NOT_FOUND, gone.value!!.status)

        val unknown = repository(offline = true, server = AssetLookup.unreachable(), savedArtist = null).lookupArtist("ar1")
        assertEquals(Status.UNREACHABLE, unknown.value!!.status)
    }

    // ---- the source: where the name is passed on

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String): String = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    @Test
    fun theNavigatorPassesTheLinksNameToTheArtistLookup() {
        val navigator = source("util/AssetLinkNavigator.java")

        assertTrue(navigator.contains("openArtist(assetLink.id, assetLink.name)"))
        assertTrue(navigator.contains("artistRepository.lookupArtist(id, name)"))
        assertFalse("the one-argument lookup would drop the name", navigator.contains("lookupArtist(id)"))
    }

    @Test
    fun thePlayersArtistLineAndTheTrackInfoBuildTheirArtistLinkWithTheArtistsName() {
        assertTrue(
            source("ui/fragment/PlayerControllerFragment.java")
                .contains("buildAssetLink(AssetLinkUtil.TYPE_ARTIST, artistId, artist)"),
        )
        val info = source("ui/dialog/TrackInfoDialog.java")
        val start = info.indexOf("artistLink = AssetLinkUtil.buildAssetLink(")
        assertTrue(start >= 0)
        assertTrue(info.substring(start, info.indexOf(';', start)).contains("mediaMetadata.artist"))
    }

    @Test
    fun noScreenAsksTheServerAloneForTheArtistItOpens() {
        // The album page and both menus go through lookupArtist; getArtistInfo and getArtist stay silent offline.
        assertFalse(source("viewmodel/AlbumPageViewModel.java").contains("artistRepository.getArtistInfo("))
        assertFalse(source("viewmodel/SongBottomSheetViewModel.java").contains("artistRepository.getArtist("))
        assertFalse(source("viewmodel/AlbumBottomSheetViewModel.java").contains("artistRepository.getArtist("))
    }
}
