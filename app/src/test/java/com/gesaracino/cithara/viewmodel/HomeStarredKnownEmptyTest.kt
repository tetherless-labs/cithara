package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.map
import com.gesaracino.cithara.library.album.AlbumListState
import com.gesaracino.cithara.library.starred.StarredState
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.ui.section.KnownEmpty
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionStateLiveData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Home's starred sections, Made for you, Best of and the album lists build their state the way
 * `HomeViewModel` does (`items`, `failed`, and `KnownEmpty.of(state)`): a settled, empty, not failed
 * state is known empty, so offline it says "No content" and not "nothing is saved" (RT-34).
 */
class HomeStarredKnownEmptyTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val sample = MutableLiveData<StarredState<String>>()
    private val offline = MutableLiveData(true)
    private val seen = mutableListOf<SectionState>()

    /** The wiring of `HomeViewModel.StarredSection`. */
    private fun section(source: LiveData<StarredState<String>>): SectionStateLiveData {
        val items: LiveData<List<String>?> = source.map { if (it.settled) it.items else null }
        val failed: LiveData<Boolean?> = source.map { if (it.settled) it.loadFailed else null }
        return SectionStateLiveData(items, failed, offline, source.map { KnownEmpty.of(it) })
            .also { it.observeForever { state -> seen += state } }
    }

    @Test
    fun aSettledEmptyStarredStateOfflineIsNoContent() {
        section(sample)
        sample.value = StarredState(emptyList(), loadFailed = false, settled = true)

        assertEquals(SectionState.EMPTY, seen.last())
    }

    @Test
    fun aStarredStateThatIsNotSettledOfflineIsTheOfflineText() {
        section(sample)
        sample.value = StarredState(emptyList(), loadFailed = false, settled = false)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())
    }

    @Test
    fun aFailedEmptyStarredStateOfflineIsTheOfflineText() {
        section(sample)
        sample.value = StarredState(emptyList(), loadFailed = true, settled = true)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())
    }

    @Test
    fun theOfflineTextBeforeAnyStateIsDelivered() {
        section(sample)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())
    }

    @Test
    fun starredItemsOfflineAreDataWhateverTheFlag() {
        section(sample)
        sample.value = StarredState(listOf("x"), loadFailed = false, settled = true)

        assertEquals(SectionState.DATA, seen.last())
    }

    @Test
    fun theSectionFollowsTheStateWhenAnItemIsStarredAndUnstarred() {
        section(sample)
        sample.value = StarredState(emptyList(), loadFailed = false, settled = true)
        assertEquals(SectionState.EMPTY, seen.last())

        sample.value = StarredState(listOf("x"), loadFailed = false, settled = true)
        assertEquals(SectionState.DATA, seen.last())

        sample.value = StarredState(emptyList(), loadFailed = false, settled = true)
        assertEquals(SectionState.EMPTY, seen.last())
    }

    @Test
    fun anEmptyAlbumListThatWasAnsweredIsKnownEmptyAndOneThatFailedIsNot() {
        assertTrue(KnownEmpty.of(AlbumListState(emptyList(), loadFailed = false, settled = true)))
        assertFalse(KnownEmpty.of(AlbumListState(emptyList(), loadFailed = true, settled = true)))
        assertFalse(KnownEmpty.of(AlbumListState(emptyList(), loadFailed = false, settled = false)))
        assertFalse(KnownEmpty.of(AlbumListState(listOf(AlbumID3()), loadFailed = false, settled = true)))
    }
}
