package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingSubmission
import com.gesaracino.cithara.library.rating.RatingTarget
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.function.Consumer

@RunWith(AndroidJUnit4::class)
class RatingViewModelFailureTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private data class Sent(val type: RatingItemType, val id: String, val stars: Int, val result: Consumer<Boolean>)
    private val sent = mutableListOf<Sent>()
    private val target = RatingTarget("server-a", 1)
    private lateinit var model: RatingViewModel

    @Before fun create() {
        OfflineNotice.offlineSource = { false }
        val submitter = object : RatingSubmission {
            override fun submit(type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>) {
                sent += Sent(type, id, rating, result)
            }
            override fun captureTarget() = target
        }
        model = RatingViewModel(ApplicationProvider.getApplicationContext<Application>(), submitter)
    }

    @After fun resetOffline() {
        OfflineNotice.offlineSource = { com.gesaracino.cithara.core.network.NetworkGraph.offlineMode.current() }
    }

    @Test fun songReportsOnlyAfterDurableSave() {
        model.rate(target, RatingItemType.SONG, "s", 0, null)
        assertEquals(RatingItemType.SONG, sent.single().type)
        assertEquals(0, sent.single().stars)
        assertEquals(0, model.takeFailureMessage())
        // Online the stars are the confirmation: a saved rating says nothing (OUX-2.09).
        sent.single().result.accept(true)
        assertEquals(0, model.takeFailureMessage())
    }

    @Test fun aRatingSavedOfflineSaysItIsKeptOnThePhone() {
        OfflineNotice.offlineSource = { true }
        model.rate(target, RatingItemType.SONG, "s", 4, null)
        sent.single().result.accept(true)
        assertEquals(R.string.rating_offline_saved, model.takeFailureMessage())
    }

    @Test fun failedPersistenceReportsWithoutClaimingTheRating() {
        model.rate(target, RatingItemType.SONG, "s", 5, null)
        sent.single().result.accept(false)
        assertEquals(R.string.rating_save_failure, model.takeFailureMessage())
        assertEquals(0, model.takeFailureMessage())
    }

    @Test fun albumAndArtistUseDistinctTypes() {
        model.rate(target, RatingItemType.ALBUM, "a", 4, null)
        model.rate(target, RatingItemType.ARTIST, "r", 2, null)
        assertEquals(listOf(RatingItemType.ALBUM, RatingItemType.ARTIST), sent.map { it.type })
        assertEquals(listOf("a", "r"), sent.map { it.id })
    }
}
