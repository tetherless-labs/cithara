@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.library.AlbumListForm
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * The album lists read straight from the server (no saved copy): the reporting `getAlbums` of
 * Home and the album list page, and the two `byYear` requests behind the decades. An `ok` answer
 * without a usable list is a failure there too; an explicit empty list is "no albums". The real
 * client against a mock server; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class AlbumDirectReadFormTest(private val form: AlbumListForm) : SavedListTest() {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val outcomes = CopyOnWriteArrayList<Boolean>()
    private val reported = CountDownLatch(1)
    private val sink = Consumer<Boolean> { outcomes += it; reported.countDown() }

    @Before
    fun signIn() {
        subsonic.signIn()
    }

    @Test
    fun aReportingListTellsAnAnswerWithoutAListFromAnEmptyOne() {
        server.on("getAlbumList2") { okAnswer(form.payload) }

        val albums = AlbumRepository().getAlbums("newest", 500, null, null, sink)
        awaitOutcome()

        assertEquals("$form: failed", listOf(!form.emptyList), outcomes.toList())
        if (form.emptyList) assertEquals("$form", 0, albums.value!!.size)
        else assertNull("$form: nothing posted", albums.value)
    }

    @Test
    fun theDecadesFailWhenTheOldestAlbumIsNotAnswered() {
        server.on("getAlbumList2") { okAnswer(form.payload) }

        val decades = decades()

        assertEquals("$form: failed", listOf(!form.emptyList), outcomes.toList())
        assertNull("$form", decades)
    }

    @Test
    fun theDecadesFailWhenTheNewestAlbumIsNotAnswered() {
        server.on("getAlbumList2") {
            if (it.parameter("fromYear") == "1900") okAnswer(""","albumList2":{"album":[{"id":"old","name":"Old","year":1974}]}""")
            else okAnswer(form.payload)
        }

        val decades = decades()

        assertEquals("$form: failed", listOf(!form.emptyList), outcomes.toList())
        assertNull("$form", decades)
        assertEquals("$form: both years asked", 2, server.requests.size)
    }

    /** The decades of a catalogue with no year saved, once the outcome is in. */
    private fun decades(): List<Int>? {
        val live = AlbumRepository({ MutableLiveData(YearRange(null, null)) }, {}).getDecades(sink)
        live.observeForever { }
        awaitOutcome()
        return live.value
    }

    private fun awaitOutcome() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (reported.await(10, TimeUnit.MILLISECONDS)) break
            check(System.nanoTime() < deadline) { "no outcome" }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = AlbumListForm.values().map { arrayOf<Any>(it) }
    }
}
