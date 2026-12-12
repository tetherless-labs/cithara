package com.gesaracino.cithara.service

import androidx.media3.common.MediaItem
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The saved queue the service restores at launch and a headset or car button resumes (finding A6). */
@RunWith(AndroidJUnit4::class)
class SavedQueueSourceTest {

    private fun child(id: String) = Child(id)

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).build()

    private fun source(
        stored: List<Child>? = listOf(child("a"), child("b"), child("c")),
        lastPlayed: () -> Queue? = { null },
        position: Long = 0L,
        mapped: (List<Child>) -> List<MediaItem> = { list -> list.map { item(it.id) } },
    ) = SavedQueueSource(
        isSignedIn = { true },
        storedQueue = { stored },
        lastPlayed = lastPlayed,
        mapItems = mapped,
        resumePosition = { position },
    )

    @Test
    fun theQueueStartsAtTheSongPlayedLastAtItsResumePoint() {
        val loaded = source(lastPlayed = { Queue("b") }, position = 42_000L).load()!!

        assertEquals(listOf("a", "b", "c"), loaded.mediaItems.map { it.mediaId })
        assertEquals(1, loaded.startIndex)
        assertEquals(42_000L, loaded.startPositionMs)
    }

    @Test
    fun withoutALastPlayedSongTheQueueStartsAtTheFirst() {
        val loaded = source(lastPlayed = { null }, position = 42_000L).load()!!

        assertEquals(0, loaded.startIndex)
        assertEquals(0L, loaded.startPositionMs)
    }

    @Test
    fun aLastPlayedSongThatIsNotInTheQueueStartsAtTheFirstFromTheStart() {
        val loaded = source(lastPlayed = { Queue("gone") }, position = 42_000L).load()!!

        assertEquals(0, loaded.startIndex)
        assertEquals(0L, loaded.startPositionMs)
    }

    @Test
    fun theIndexIsAPositionInTheMappedItemsNotInTheSavedRows() {
        // "a" cannot be mapped: "c" is the second item although it is the third row.
        val loaded = source(
            lastPlayed = { Queue("c") },
            position = 5_000L,
            mapped = { list -> list.filter { it.id != "a" }.map { item(it.id) } },
        ).load()!!

        assertEquals(listOf("b", "c"), loaded.mediaItems.map { it.mediaId })
        assertEquals(1, loaded.startIndex)
        assertEquals(5_000L, loaded.startPositionMs)
    }

    @Test
    fun aFailureReadingTheLastPlayedSongStillGivesTheQueue() {
        val loaded = source(lastPlayed = { throw IllegalStateException("database") }).load()!!

        assertEquals(3, loaded.mediaItems.size)
        assertEquals(0, loaded.startIndex)
    }

    @Test
    fun nothingSavedGivesNothing() {
        assertNull(source(stored = emptyList()).load())
        assertNull(source(stored = null).load())
    }

    @Test
    fun aQueueWithNothingThatMapsGivesNothing() {
        assertNull(source(mapped = { emptyList() }).load())
    }
}
