package com.gesaracino.cithara.ui.queue

import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.*
import org.junit.Test

class QueuePresentationTest {
    @Test fun metadataRefreshPreservesOptimisticOrderRemovalAndRepeatedIds() {
        val first = Child("a", title = "old first")
        val second = Child("a", title = "old second")
        val fresh = listOf(Child("a", title = "new first"), Child("b", title = "new b"), Child("a", title = "new second"))
        val result = mergeQueueMetadata(listOf(Child("b"), first, second), fresh)
        assertEquals(listOf("b", "a", "a"), result.map { it.id })
        assertEquals(listOf("new b", "new first", "new second"), result.map { it.title })
        assertEquals(listOf("a"), mergeQueueMetadata(listOf(first), fresh).map { it.id })
    }

    @Test fun podcastDoesNotUseLocalSongProjection() {
        assertTrue(isQueueMusic(Child("id")))
        assertFalse(isQueueMusic(Child("id", type = Constants.MEDIA_TYPE_PODCAST)))
        assertFalse(isQueueMusic(Child("id", type = "podcastepisode")))
    }
}
