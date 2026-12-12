package com.gesaracino.cithara.repository

import com.gesaracino.cithara.repository.AssetLookup.Status
import com.gesaracino.cithara.subsonic.models.ArtistID3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.BiConsumer
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * The one rule of every link to an artist (AOS-15), pure JVM: offline the server is not asked,
 * online it is and "gone" is kept, no usable answer falls back to the saved artist, then to a
 * minimal artist (id and name), and only then to "could not open".
 */
class ArtistLinkLookupTest {
    /** The collaborators, scripted; every request and every read is counted. */
    private class Rig(
        var offline: Boolean = false,
        /** What the server says; null means it never answers (not asked in a test that must not ask). */
        var serverSays: AssetLookup<ArtistID3>? = null,
        var saved: ArtistID3? = null,
        var savedThrows: Boolean = false,
    ) {
        var requests = 0
        var requestedIds = mutableListOf<String>()
        var reads = 0
        val delivered = mutableListOf<AssetLookup<ArtistID3>>()

        val lookup = ArtistLinkLookup(
            BooleanSupplier { offline },
            BiConsumer { id, deliver ->
                requests++
                requestedIds += id
                deliver.accept(serverSays ?: error("the server must not be asked"))
            },
            BiConsumer { _, deliver: Consumer<ArtistID3?> ->
                reads++
                if (savedThrows) throw IllegalStateException("library not ready")
                deliver.accept(saved)
            },
        )

        fun open(id: String? = "ar1", name: String? = "Known name"): AssetLookup<ArtistID3> {
            lookup.lookup(id, name) { delivered += it }
            return delivered.single()
        }
    }

    private val savedArtist = ArtistID3(id = "ar1", name = "Saved name", coverArtId = "cov", albumCount = 4)
    private val serverArtist = ArtistID3(id = "ar1", name = "Server name", albumCount = 5)

    // ------------------------------------------------------------------------------- offline

    @Test
    fun offlineWithASavedArtistOpensItAndDoesNotAskTheServer() {
        val rig = Rig(offline = true, saved = savedArtist)

        val result = rig.open()

        assertEquals(Status.FOUND, result.status)
        assertSame(savedArtist, result.value)
        assertEquals("no request", 0, rig.requests)
    }

    @Test
    fun offlineWithoutASavedArtistOpensAMinimalOneWhenTheNameIsKnown() {
        val rig = Rig(offline = true, saved = null)

        val result = rig.open(id = "ar1", name = "Known name")

        assertEquals(Status.FOUND, result.status)
        assertEquals("ar1", result.value!!.id)
        assertEquals("Known name", result.value!!.name)
        assertEquals(0, result.value!!.albumCount)
        assertNull(result.value!!.coverArtId)
        assertEquals("no request", 0, rig.requests)
    }

    @Test
    fun offlineWithNeitherASavedArtistNorANameCannotOpenIt() {
        for (name in listOf(null, "", "   ")) {
            val rig = Rig(offline = true, saved = null)

            val result = rig.open(name = name)

            assertEquals(Status.UNREACHABLE, result.status)
            assertNull(result.value)
            assertEquals(0, rig.requests)
        }
    }

    // ------------------------------------------------------------------------------- online

    @Test
    fun onlineWithTheServerAnsweringOpensTheServersArtistAndReadsNothingSaved() {
        val rig = Rig(serverSays = AssetLookup.found(serverArtist), saved = savedArtist)

        val result = rig.open()

        assertEquals(Status.FOUND, result.status)
        assertSame(serverArtist, result.value)
        assertEquals(listOf("ar1"), rig.requestedIds)
        assertEquals("the saved artist is not read", 0, rig.reads)
    }

    @Test
    fun onlineWhenTheServerSaysTheArtistIsGoneSaysSoAndDoesNotOpenTheSavedOne() {
        val rig = Rig(serverSays = AssetLookup.notFound(), saved = savedArtist)

        val result = rig.open()

        assertEquals(Status.NOT_FOUND, result.status)
        assertNull(result.value)
        assertEquals("a stale copy never contradicts the server", 0, rig.reads)
    }

    @Test
    fun onlineWhenTheServerCannotBeReachedOpensTheSavedArtist() {
        val rig = Rig(serverSays = AssetLookup.unreachable(), saved = savedArtist)

        val result = rig.open()

        assertEquals(Status.FOUND, result.status)
        assertSame(savedArtist, result.value)
        assertEquals(1, rig.requests)
    }

    @Test
    fun onlineWhenTheServerCannotBeReachedAndNothingIsSavedOpensAMinimalArtist() {
        val rig = Rig(serverSays = AssetLookup.unreachable(), saved = null)

        val result = rig.open(id = "ar1", name = "Known name")

        assertEquals(Status.FOUND, result.status)
        assertEquals("ar1", result.value!!.id)
        assertEquals("Known name", result.value!!.name)
    }

    @Test
    fun onlineWhenTheServerCannotBeReachedAndNothingIsKnownSaysItCouldNotOpen() {
        val rig = Rig(serverSays = AssetLookup.unreachable(), saved = null)

        val result = rig.open(name = null)

        assertEquals(Status.UNREACHABLE, result.status)
        assertNull(result.value)
    }

    // ------------------------------------------------------------------------------- the edges

    @Test
    fun aLinkWithoutAnIdAsksNothingAndCannotOpen() {
        for (id in listOf(null, "", "  ")) {
            val rig = Rig(saved = savedArtist, serverSays = AssetLookup.found(serverArtist))

            val result = rig.open(id = id)

            assertEquals(Status.UNREACHABLE, result.status)
            assertEquals(0, rig.requests)
            assertEquals(0, rig.reads)
        }
    }

    @Test
    fun aSavedReadThatFailsCountsAsNothingSaved() {
        val offline = Rig(offline = true, savedThrows = true)
        assertEquals("Known name", offline.open().value!!.name)
        assertEquals(1, offline.delivered.size)

        val noName = Rig(offline = true, savedThrows = true)
        assertEquals(Status.UNREACHABLE, noName.open(name = null).status)
    }

    @Test
    fun exactlyOneOutcomeIsDelivered() {
        val rig = Rig(serverSays = AssetLookup.unreachable(), saved = savedArtist)

        rig.open()

        assertTrue(rig.delivered.size == 1)
    }
}
