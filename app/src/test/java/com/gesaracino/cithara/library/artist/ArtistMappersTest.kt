package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.ArtistID3
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class ArtistMappersTest {
    private fun artist(starred: Date? = Date(1_700_000_000_123L)) = ArtistID3(
        id = "ar1",
        name = "Test Artist",
        coverArtId = "cover-1",
        albumCount = 7,
        starred = starred,
    )

    @Test
    fun toEntityMapsEveryColumn() {
        val entity = artist().toEntity("srv", now = 99L)

        assertEquals("srv", entity.serverId)
        assertEquals("ar1", entity.id)
        assertEquals("Test Artist", entity.name)
        assertEquals("cover-1", entity.coverArtId)
        assertEquals(7, entity.albumCount)
        assertEquals(99L, entity.updatedAt)
    }

    @Test
    fun starredIsStoredAsEpochMillis() {
        assertEquals(1_700_000_000_123L, artist().toEntity("srv", 1L).starred)
        assertEquals(0L, artist(starred = Date(0)).toEntity("srv", 1L).starred)
    }

    @Test
    fun nullStarredStaysNullBothWays() {
        val entity = artist(starred = null).toEntity("srv", 1L)

        assertNull(entity.starred)
        assertNull(entity.toArtistID3().starred)
    }

    @Test
    fun roundTripRestoresTheArtist() {
        val original = artist()

        val back = original.toEntity("srv", 5L).toArtistID3()

        assertEquals(original.id, back.id)
        assertEquals(original.name, back.name)
        assertEquals(original.coverArtId, back.coverArtId)
        assertEquals(original.albumCount, back.albumCount)
        assertEquals(original.starred, back.starred)
    }

    @Test
    fun nullableFieldsRoundTrip() {
        val back = ArtistID3(id = "ar2").toEntity("srv", 1L).toArtistID3()

        assertEquals("ar2", back.id)
        assertNull(back.name)
        assertNull(back.coverArtId)
        assertEquals(0, back.albumCount)
    }

    @Test
    fun missingIdIsRejected() {
        try {
            ArtistID3(name = "No id").toEntity("srv", 1L)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
