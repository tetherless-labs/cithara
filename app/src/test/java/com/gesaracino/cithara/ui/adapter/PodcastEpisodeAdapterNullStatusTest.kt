package com.gesaracino.cithara.ui.adapter

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions

/**
 * LIB-003 (F-17, SUB-POD-001): a podcast episode the server returns without `status` is shown as one
 * that is not downloaded (it can be asked for), never an exception.
 */
@RunWith(AndroidJUnit4::class)
class PodcastEpisodeAdapterNullStatusTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
    private val click: ClickCallback = mock()

    private fun adapterWithOneEpisodeWithoutStatus(): PodcastEpisodeAdapter {
        val adapter = PodcastEpisodeAdapter(click)
        adapter.setItems(listOf(PodcastEpisode(id = "e1", title = "Episode")))
        adapter.sort(Constants.PODCAST_FILTER_BY_ALL)
        assertEquals(1, adapter.itemCount)
        return adapter
    }

    @Test
    fun anEpisodeWithoutStatusIsBoundAsNotDownloadedAndDoesNotThrow() {
        val adapter = adapterWithOneEpisodeWithoutStatus()
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)

        adapter.onBindViewHolder(holder, 0)

        assertFalse(holder.item.podcastPlayButton.isEnabled)
        assertEquals(View.GONE, holder.item.podcastMoreButton.visibility)
        assertEquals(View.VISIBLE, holder.item.podcastDownloadRequestButton.visibility)
    }

    @Test
    fun theTapsOnAnEpisodeWithoutStatusDoNotThrowAndOnlyTheDownloadRequestActs() {
        val adapter = adapterWithOneEpisodeWithoutStatus()
        // The taps read the position the RecyclerView gives the holder, so the list is laid out for real.
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            this.adapter = adapter
            measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
            layout(0, 0, 1000, 1000)
        }
        val holder = list.findViewHolderForAdapterPosition(0) as PodcastEpisodeAdapter.ViewHolder

        holder.item.podcastPlayButton.performClick()
        holder.item.podcastMoreButton.performClick()
        verifyNoInteractions(click)

        holder.item.podcastDownloadRequestButton.performClick()
        verify(click).onPodcastEpisodeAltClick(org.mockito.kotlin.any())
    }
}
