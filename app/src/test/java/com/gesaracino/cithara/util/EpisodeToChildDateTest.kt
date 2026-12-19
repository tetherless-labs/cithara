package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

/** An episode download is dated by the episode's publish date, so the car lists the newest first. */
class EpisodeToChildDateTest {
    private val published = Date(1_700_000_000_000)
    private val created = Date(1_600_000_000_000)

    private fun dateOf(publishDate: Date?, created: Date?) =
        MappingUtil.episodeToChild(PodcastEpisode(streamId = "s", publishDate = publishDate, created = created))!!.created

    @Test
    fun thePublishDateIsTheDownloadDate() = assertEquals(published, dateOf(published, null))

    @Test
    fun thePublishDateWinsOverTheCreatedDate() = assertEquals(published, dateOf(published, created))

    @Test
    fun theCreatedDateIsUsedWhenThereIsNoPublishDate() = assertEquals(created, dateOf(null, created))

    @Test
    fun noDateAtAllIsNoDate() = assertNull(dateOf(null, null))
}
