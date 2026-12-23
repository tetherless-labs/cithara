package com.gesaracino.cithara.library.favorites

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.userstate.RatingConfirmationVersion
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date

/** The write of a playback `getSong` answer: the rating is kept even when the favourite gate says no. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaybackSongSaveTest {
    private lateinit var db: AppDatabase

    @Before fun open() { db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun close() { db.close() }

    private fun song(rating: Int?, starredAt: Long? = null) =
        Child(id = "s1", title = "T", albumId = "al1", userRating = rating, starred = starredAt?.let(::Date))

    private suspend fun save(song: Child, readVersion: Long = RatingConfirmationVersion.current("srv"), mayApply: Boolean = true) =
        db.withTransaction { savePlaybackSong(db, "srv", "s1", song, readVersion) { mayApply } }

    @Test fun aNewSongIsSavedWithItsRating() = runBlocking {
        assertTrue(save(song(4)))
        assertEquals(4, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
        assertEquals("T", db.librarySongDao().getSong("srv", "s1")!!.title)
    }

    @Test fun theRatingIsRecordedWhenTheRowExistsAndStarredIsUpdated() = runBlocking {
        save(song(2))
        assertTrue(save(song(5, starredAt = 7_000L)))
        assertEquals(5, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
        assertEquals(7_000L, db.librarySongDao().getSong("srv", "s1")!!.starred)
    }

    @Test fun theRatingIsRecordedEvenWhenTheFavouriteGateBlocksTheStarredWrite() = runBlocking {
        save(song(null))
        assertFalse(save(song(3, starredAt = 9_000L), mayApply = false))
        assertEquals(3, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
        assertNull(db.librarySongDao().getSong("srv", "s1")!!.starred)
    }

    @Test fun anAnswerOlderThanAnAcknowledgementDoesNotOverwriteIt() = runBlocking {
        val readVersion = RatingConfirmationVersion.current("srv") // the read began here
        db.userItemStateDao().confirm("srv", "SONG", "s1", 5, now = 500)
        save(song(1), readVersion = readVersion)
        assertEquals(5, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
    }

    // The Rate dialog's refresh: only the rating is recorded.

    private suspend fun saveRating(song: Child, readVersion: Long = RatingConfirmationVersion.current("srv")) =
        db.withTransaction { saveSongRating(db, "srv", "s1", song, readVersion) }

    @Test fun theRatingRefreshRecordsTheRatingAndNothingElse() = runBlocking {
        saveRating(song(4, starredAt = 7_000L))
        assertEquals(4, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
        assertNull(db.librarySongDao().getSong("srv", "s1"))
    }

    @Test fun theRatingRefreshLeavesTheSavedStarredValueAlone() = runBlocking {
        save(song(2, starredAt = 5_000L))
        saveRating(song(5, starredAt = 9_000L))
        assertEquals(5, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
        assertEquals(5_000L, db.librarySongDao().getSong("srv", "s1")!!.starred)
    }

    @Test fun theRatingRefreshDoesNotOverwriteARatingAcknowledgedAfterItWasRequested() = runBlocking {
        val readVersion = RatingConfirmationVersion.current("srv")
        db.userItemStateDao().confirm("srv", "SONG", "s1", 5, now = 500)
        saveRating(song(1), readVersion = readVersion)
        assertEquals(5, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
        saveRating(song(2)) // a read begun after the confirmation
        assertEquals(2, db.userItemStateDao().get("srv", "SONG", "s1")!!.rating)
    }

    // Freshness of the answer: classified Ok, from the network, not from the HTTP cache.

    private fun answer(id: String = "s1", cached: Boolean = false, network: Boolean = true): retrofit2.Response<com.gesaracino.cithara.subsonic.base.ApiResponse> {
        val body = com.gesaracino.cithara.subsonic.base.ApiResponse().apply {
            subsonicResponse = com.gesaracino.cithara.subsonic.models.SubsonicResponse().apply {
                status = com.gesaracino.cithara.subsonic.models.ResponseStatus.OK
                this.song = Child(id = id, title = "T", userRating = 3)
            }
        }
        val request = okhttp3.Request.Builder().url("http://localhost/rest/getSong").build()
        fun raw() = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
            .body(okhttp3.ResponseBody.create(null, ByteArray(0)))
        val built = raw().apply {
            if (cached) cacheResponse(raw().build())
            if (network) networkResponse(raw().build())
        }.build()
        return retrofit2.Response.success(body, built)
    }

    @Test fun aFreshNetworkAnswerIsUsed() {
        assertEquals("s1", freshSongAnswer(answer(), "s1")!!.id)
    }

    @Test fun aCachedAnswerIsIgnored() {
        assertNull(freshSongAnswer(answer(cached = true), "s1"))
        assertNull(freshSongAnswer(answer(network = false), "s1"))
    }

    @Test fun anAnswerForAnotherSongIsIgnored() {
        assertNull(freshSongAnswer(answer(id = "other"), "s1"))
    }
}
