package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.testutil.noSavedArtistExtras
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * What About shows for a biography with text in it. The page shows the biography as readable text
 * (Android's HTML reader), so this runs under Robolectric; the other states are in
 * [ArtistPageRefreshTest].
 */
@RunWith(AndroidJUnit4::class)
class ArtistPageBiographyStateTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val info = MutableLiveData<ArtistInfo2>(null)
    private val offline = MutableLiveData(false)
    private var outcome: Consumer<Boolean>? = null

    private val artists = mock(ArtistRepository::class.java).also { repo ->
        whenever(repo.getArtistFullInfo(any(), anyOrNull())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            outcome = invocation.arguments[1] as Consumer<Boolean>?
            info
        }
    }

    private val viewModel = ArtistPageViewModel(
        ApplicationProvider.getApplicationContext<Application>(), mock(AlbumRepository::class.java), artists,
        mock(FavoriteRepository::class.java), { mock(ArtistLibraryRepository::class.java) }, { noSavedArtistExtras() }, offline, 0L, pullEnvironment(),
    ).also { it.setArtist(ArtistID3(id = "r1", name = "Artist r1")) }

    private val seen = mutableListOf<SectionState>().also { list ->
        viewModel.biographyState.observeForever { list += it }
    }

    private fun answerWith(text: String?): SectionState {
        info.value = ArtistInfo2().apply { biography = text }
        outcome?.accept(false)
        return seen.last()
    }

    @Test
    fun aBiographyWithTextIsData() {
        assertEquals(SectionState.DATA, answerWith("A band from <b>Oslo</b>."))
    }

    @Test
    fun aBiographyThatIsEmptyOnceReadableIsNoContent() {
        // The page shows the text of the HTML, which here is empty: it would be an empty About.
        assertEquals(SectionState.EMPTY, answerWith("<p>  </p><br>"))
    }

    @Test
    fun aBlankBiographyIsNoContent() {
        assertEquals(SectionState.EMPTY, answerWith("   "))
    }

    @Test
    fun noBiographyIsNoContent() {
        assertEquals(SectionState.EMPTY, answerWith(null))
    }

    @Test
    fun aBiographyWithTextThatCouldNotBeRefreshedOnlineKeepsItWithCouldntUpdate() {
        answerWith("A band from Oslo.")

        viewModel.pull.refresh(null)
        outcome?.accept(true) // the pull's call failed: nothing is posted

        assertEquals(SectionState.DATA_WITH_NOTICE, seen.last())
    }

    @Test
    fun theFirstLoadIsLoadingAndOfflineWithoutAnAnswerIsOffline() {
        assertEquals(SectionState.LOADING, seen.last())

        offline.value = true

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.last())
    }
}
