@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@file:OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.ui.fragment

import androidx.lifecycle.ViewModelProvider
import androidx.media3.session.LibraryResult
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.viewmodel.AlbumCatalogueViewModel
import com.gesaracino.cithara.viewmodel.PullMessage
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A read of the car that fails says nothing on the phone, which shows a screen of its own. */
@RunWith(AndroidJUnit4::class)
class CarReadWhilePhoneShowsAScreenTest : RealScreenTest() {

    private fun aFailedReadOfTheCar(fail: () -> MockResponse) {
        start()
        activity.navController.navigate(R.id.albumCatalogueFragment)
        quiet()
        val view = all(activity.supportFragmentManager).filterIsInstance<AlbumCatalogueFragment>().single().requireView()
        val swipe = view.findViewById<SwipeRefreshLayout>(R.id.album_catalogue_swipe_refresh)
        val list = view.findViewById<RecyclerView>(R.id.album_catalogue_recycler_view)
        val pull = ViewModelProvider(activity)[AlbumCatalogueViewModel::class.java].pull
        server.otherwise = { if (it == "ping") null else fail() }
        server.forget()
        val said = mutableListOf<PullMessage>()
        pull.state.observeForever { state -> state.message?.let(said::add) }

        // A random list is never saved for the car: it can only come from the server.
        val read = AutomotiveRepository().getAlbums("car-", "random", 20)
        server.await("the car's read ends") {
            after(16)
            read.isDone
        }
        quiet()

        // With no answer the read ends with the exception, with an error answer with an error result.
        val failed = runCatching { read.get().resultCode != LibraryResult.RESULT_SUCCESS }.getOrDefault(true)
        assertTrue("the read failed", failed)
        assertTrue("the car asked", "getAlbumList2:random" in server.requests())
        assertEquals("no bar on the phone", emptyList<String>(), bars())
        assertEquals("no message was made", emptyList<PullMessage>(), said)
        assertNull("none waits", pull.state.value!!.message)
        assertFalse("no spinner", swipe.isRefreshing)
        assertTrue("the content stays", list.isShown && (list.adapter?.itemCount ?: 0) > 0)
    }

    @Test
    fun aCarReadThatGetsAnErrorIsNotSaidOnThePhone() = aFailedReadOfTheCar {
        MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""")
            .build()
    }

    @Test
    fun aCarReadThatGetsNoAnswerIsNotSaidOnThePhone() = aFailedReadOfTheCar { server.dropped() }
}
