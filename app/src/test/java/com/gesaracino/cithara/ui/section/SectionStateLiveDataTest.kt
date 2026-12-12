package com.gesaracino.cithara.ui.section

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The glue between the data, the load outcome, the offline mode and [SectionAvailability]. */
class SectionStateLiveDataTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val data = MutableLiveData<List<String>?>(null)
    private val failed = MutableLiveData<Boolean?>(null)
    private val offline = MutableLiveData(false)
    private val state = SectionStateLiveData(data, failed, offline)

    private fun observe(): MutableList<SectionState> {
        val seen = mutableListOf<SectionState>()
        state.observeForever { seen += it }
        return seen
    }

    @Test
    fun notLoadedYetIsTheLoadingAppearanceWhichIsHidden() {
        val seen = observe()
        assertEquals(listOf(SectionState.LOADING), seen)
    }

    @Test
    fun anEmptySavedCopyBeforeTheAnswerStillLooksLikeLoading() {
        val seen = observe()
        data.value = emptyList()
        assertEquals(SectionState.LOADING, seen.last())
    }

    @Test
    fun noItemsYetForASectionThatCannotFailStillLooksLikeLoading() {
        val seen = observe()
        failed.value = false
        assertEquals(SectionState.LOADING, seen.last())
        data.value = emptyList()
        assertEquals(SectionState.EMPTY, seen.last())
    }

    @Test
    fun anEmptyAnswerOnlineSaysNoContent() {
        val seen = observe()
        data.value = emptyList()
        failed.value = false
        assertEquals(SectionState.EMPTY, seen.last())
    }

    @Test
    fun dataIsShown() {
        val seen = observe()
        failed.value = false
        data.value = listOf("x")
        assertEquals(SectionState.DATA, seen.last())
    }

    @Test
    fun aFailedRefreshOverDataOnlineAddsTheNotice() {
        val seen = observe()
        data.value = listOf("x")
        failed.value = false
        failed.value = true
        assertEquals(SectionState.DATA_WITH_NOTICE, seen.last())
    }

    @Test
    fun aFailedFirstLoadOnlineIsTheNoticeOnly() {
        val seen = observe()
        failed.value = true
        assertEquals(SectionState.NOTICE_ONLY, seen.last())
    }

    @Test
    fun offlineWithoutDataIsUnavailableEvenBeforeAnyLoadFinished() {
        val seen = observe()
        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())
    }

    @Test
    fun offlineWithDataShowsDataWithoutNoticeAfterAFailure() {
        val seen = observe()
        data.value = listOf("x")
        failed.value = true
        offline.value = true
        assertEquals(SectionState.DATA, seen.last())
    }

    @Test
    fun theSectionLeavesUnavailableWhenTheAppIsBackOnlineAndTheReloadSucceeds() {
        val seen = observe()
        offline.value = true
        failed.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())

        offline.value = false
        failed.value = null // what the view model does before it reloads
        assertEquals("reloading looks like loading", SectionState.LOADING, seen.last())

        data.value = listOf("x")
        failed.value = false
        assertEquals(SectionState.DATA, seen.last())
    }

    @Test
    fun anUnchangedStateIsNotEmittedAgain() {
        val seen = observe()
        data.value = listOf("x")
        data.value = listOf("x", "y")
        assertEquals(listOf(SectionState.LOADING, SectionState.DATA), seen)
    }

    // ---- a section read only from the phone (Your top songs)

    @Test
    fun aLocalSectionWithNoItemsSaysNoContent() {
        val items = MutableLiveData<List<String>?>(null)
        val local = SectionStateLiveData.local(items)
        val seen = mutableListOf<SectionState>()
        local.observeForever { seen += it }
        assertEquals("no items yet: loading", SectionState.LOADING, seen.last())

        items.value = emptyList()
        assertEquals(SectionState.EMPTY, seen.last())

        items.value = listOf("x")
        assertEquals(SectionState.DATA, seen.last())

        items.value = emptyList()
        assertEquals(SectionState.EMPTY, seen.last())
    }

    @Test
    fun aLocalSectionIsNeverTheOfflineMessage() {
        val items = MutableLiveData<List<String>?>(emptyList())
        val local = SectionStateLiveData.local(items)
        val seen = mutableListOf<SectionState>()
        local.observeForever { seen += it }

        // The same inputs on an ordinary section with the app offline are the offline message...
        offline.value = true
        data.value = emptyList()
        val ordinary = mutableListOf<SectionState>()
        state.observeForever { ordinary += it }
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, ordinary.last())

        // ...and a local one has no offline input at all.
        assertEquals(listOf(SectionState.EMPTY), seen)
    }

    @Test
    fun aSectionThatNeverFailsButMixesInServerDataFollowsTheOfflineRule() {
        // Continue listening: the phone's resume points merged with the server's bookmarks.
        val items = MutableLiveData<List<String>?>(emptyList())
        val offlineMode = MutableLiveData(true)
        val section = SectionStateLiveData(items, MutableLiveData(false), offlineMode)
        val seen = mutableListOf<SectionState>()
        section.observeForever { seen += it }

        assertEquals("empty offline: the offline text", SectionState.UNAVAILABLE_OFFLINE, seen.last())

        offlineMode.value = false
        assertEquals("empty online: No content", SectionState.EMPTY, seen.last())

        items.value = listOf("x")
        assertEquals(SectionState.DATA, seen.last())

        offlineMode.value = true
        assertEquals("data offline: data", SectionState.DATA, seen.last())
    }

    // ---- known empty (OUX-2.01)

    @Test
    fun anEmptyListKnownToBeEmptyIsNoContentOffline() {
        val items = MutableLiveData<List<String>?>(emptyList())
        val known = MutableLiveData(true)
        val offlineMode = MutableLiveData(true)
        val section = SectionStateLiveData(items, MutableLiveData(false), offlineMode, known)
        val seen = mutableListOf<SectionState>()
        section.observeForever { seen += it }

        assertEquals(SectionState.EMPTY, seen.last())

        known.value = false
        assertEquals("not known to be empty: the offline text", SectionState.UNAVAILABLE_OFFLINE, seen.last())

        known.value = true
        items.value = listOf("x")
        assertEquals("data wins", SectionState.DATA, seen.last())
    }

    @Test
    fun aListNeverLoadedIsStillTheOfflineTextWithAKnownEmptyInputThatIsFalseOrMissing() {
        val offlineMode = MutableLiveData(true)
        val withFalse = SectionStateLiveData(MutableLiveData<List<String>?>(null), MutableLiveData(null), offlineMode, MutableLiveData(false))
        val without = SectionStateLiveData(MutableLiveData<List<String>?>(null), MutableLiveData(null), offlineMode)
        val seen = mutableListOf<SectionState>()
        withFalse.observeForever { seen += it }
        without.observeForever { seen += it }

        assertEquals(listOf(SectionState.UNAVAILABLE_OFFLINE, SectionState.UNAVAILABLE_OFFLINE), seen)
    }

    private fun catalogueState(rows: List<String>, lastSuccessAt: Long?, loadFailed: Boolean = false) =
        com.gesaracino.cithara.library.catalogue.CatalogueState(
            "s", rows, false, true, loadFailed, if (loadFailed) "NETWORK" else null, lastSuccessAt)

    @Test
    fun aCatalogueThatOnceAnsweredWithNoRowsIsNoContentOffline() {
        val snapshot = MutableLiveData(catalogueState(emptyList(), lastSuccessAt = 1L))
        val seen = mutableListOf<SectionState>()
        SectionStateLiveData.catalogue(snapshot, MutableLiveData(true)).observeForever { seen += it }

        assertEquals(SectionState.EMPTY, seen.last())
    }

    @Test
    fun aCatalogueThatNeverAnsweredOrFailedLastIsTheOfflineTextOffline() {
        val snapshot = MutableLiveData(catalogueState(emptyList(), lastSuccessAt = null, loadFailed = true))
        val seen = mutableListOf<SectionState>()
        SectionStateLiveData.catalogue(snapshot, MutableLiveData(true)).observeForever { seen += it }
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())

        snapshot.value = catalogueState(emptyList(), lastSuccessAt = 1L, loadFailed = true)
        assertEquals("the last load failed: not known", SectionState.UNAVAILABLE_OFFLINE, seen.last())
    }
}
