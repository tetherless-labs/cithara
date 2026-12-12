package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.Consumer

/** A clock the test moves by hand: the tasks wait until [fire]. */
class FakeDelayer : Delayer {
    private val tasks = mutableListOf<Pair<Long, Runnable>>()
    val waits: List<Long> get() = tasks.map { it.first }

    override fun after(millis: Long, task: Runnable) {
        tasks += millis to task
    }

    fun fire() {
        val due = tasks.toList()
        tasks.clear()
        due.forEach { it.second.run() }
    }
}

/** What a Continue listening tap does (OUX-3.03 criterion 2): progress first, then play or say what is happening. */
class ResumeStartTest {
    private val events = mutableListOf<String>()
    private val clock = FakeDelayer()

    // The one in-flight album request: the test answers it when it wants.
    private var onTracks: Consumer<List<Child>>? = null
    private var onGone: Runnable? = null
    private var onFailed: Runnable? = null
    private var onSaved: Consumer<List<Child>>? = null
    private var albumRequests = 0

    // The player's queue generation, and whether the app knows the server is away at the 2 s point.
    private var generation = 0L
    private var offlineAtTwoSeconds = false
    private var resumeSongId = "s2"
    private var savedRequested = false
    private var saved: List<Child>? = null

    /** What the phone can play: the playable saved tracks, the song alone, or nothing. */
    private var phoneTracks: List<Child>? = null
    private var phoneSong = false

    private fun start() = ResumeStart(
        delayer = clock,
        showProgress = { events += "progress" },
        loadAlbum = { t: Consumer<List<Child>>, g: Runnable, s: Consumer<List<Child>>, f: Runnable ->
            albumRequests++
            onTracks = t
            onGone = g
            onSaved = s
            onFailed = f
        },
        loadSavedAlbum = { t: Consumer<List<Child>>, none: Runnable ->
            savedRequested = true
            val s = saved
            if (s == null) none.run() else t.accept(s)
        },
        loadPlayable = { t: Consumer<List<Child>>, song: Runnable, none: Runnable ->
            val p = phoneTracks
            when {
                p != null -> t.accept(p)
                phoneSong -> song.run()
                else -> none.run()
            }
        },
        playAlbum = { events += "album:${it.joinToString(",") { c -> c.id }}" },
        playSong = { events += "song" },
        playSongIfSaved = { events += "song-if-saved" },
        showWaiting = { events += "waiting" },
        resumeSongId = resumeSongId,
        claimTap = { ++generation },
        currentGeneration = { generation },
        isOffline = { offlineAtTwoSeconds },
    )

    /** What MediaManager does when something else starts or the current item changes. */
    private fun anotherStart() {
        generation++
    }

    private fun song(n: Int) = Child(id = "s$n")

    @Test
    fun theProgressShowsBeforeAnythingElseHappens() {
        start().start(hasAlbum = true, offline = false)

        assertEquals(listOf("progress"), events)
        assertEquals(1, albumRequests)
    }

    @Test
    fun theRequestIsNotCutShortAndTheWaitIsTwoSeconds() {
        start().start(hasAlbum = true, offline = false)

        assertEquals(listOf(ResumeStart.SERVER_WAIT_MILLIS), clock.waits)
        assertTrue(ResumeStart.SERVER_WAIT_MILLIS in 1..2_000)
    }

    @Test
    fun anAnswerWithinTwoSecondsStartsTheAlbumAndTheTimerDoesNothing() {
        start().start(hasAlbum = true, offline = false)
        onTracks!!.accept(listOf(song(1), song(2)))
        phoneTracks = listOf(song(1))
        clock.fire()

        assertEquals(listOf("progress", "album:s1,s2"), events)
    }

    @Test
    fun anEmptyOrGoneAlbumPlaysTheSongAlone() {
        start().start(hasAlbum = true, offline = false)
        onTracks!!.accept(emptyList())
        start().start(hasAlbum = true, offline = false)
        onGone!!.run()

        assertEquals(listOf("progress", "song", "progress", "song"), events)
    }

    @Test
    fun aFailureWithNothingSavedPlaysTheSongIfThePhoneHasItElseTheOfflineMessage() {
        start().start(hasAlbum = true, offline = false)
        onFailed!!.run()

        assertEquals(listOf("progress", "song-if-saved"), events)
    }

    @Test
    fun atTwoSecondsThePlayableSavedTracksStartAndTheLateAnswerIsIgnored() {
        start().start(hasAlbum = true, offline = false)
        phoneTracks = listOf(song(2), song(3))
        clock.fire()
        onTracks!!.accept(listOf(song(1), song(2), song(3)))
        onFailed!!.run()

        assertEquals(listOf("progress", "album:s2,s3"), events)
        assertEquals("never a second request", 1, albumRequests)
    }

    @Test
    fun atTwoSecondsTheSongAloneStartsWhenOnlyItPlaysFromThePhone() {
        start().start(hasAlbum = true, offline = false)
        phoneSong = true
        clock.fire()
        onTracks!!.accept(listOf(song(1), song(2)))

        assertEquals(listOf("progress", "song"), events)
    }

    @Test
    fun atTwoSecondsWithNothingPlayableTheTapSaysItWaitsThenTheLateAnswerPlays() {
        start().start(hasAlbum = true, offline = false)
        clock.fire()
        assertEquals(listOf("progress", "waiting"), events)

        onTracks!!.accept(listOf(song(1), song(2)))

        assertEquals(listOf("progress", "waiting", "album:s1,s2"), events)
        assertEquals(1, albumRequests)
    }

    @Test
    fun afterTheWaitingMessageAFailureShowsTheOfflineMessageOrPlaysTheSong() {
        start().start(hasAlbum = true, offline = false)
        clock.fire()
        onFailed!!.run()

        assertEquals(listOf("progress", "waiting", "song-if-saved"), events)
    }

    @Test
    fun aLateAnswerAfterAnotherStartDoesNothing() {
        start().start(hasAlbum = true, offline = false)
        clock.fire()
        anotherStart() // the user played something else while the tap waited
        onTracks!!.accept(listOf(song(1), song(2)))

        assertEquals(listOf("progress", "waiting"), events)
    }

    @Test
    fun aLateFailureAfterAnotherStartDoesNothing() {
        start().start(hasAlbum = true, offline = false)
        clock.fire()
        anotherStart()
        onSaved!!.accept(listOf(song(1)))
        onFailed!!.run()

        assertEquals(listOf("progress", "waiting"), events)
    }

    @Test
    fun theTimerAfterAnotherStartPlaysNothingAndSaysNothing() {
        start().start(hasAlbum = true, offline = false)
        phoneTracks = listOf(song(2))
        anotherStart()
        clock.fire()
        onTracks!!.accept(listOf(song(2)))

        assertEquals(listOf("progress"), events)
    }

    @Test
    fun aSecondTapOnTheSameOrAnotherCardMakesTheFirstOneStale() {
        val first = start()
        first.start(hasAlbum = true, offline = false)
        val firstAnswer = onTracks!!
        start().start(hasAlbum = true, offline = false) // a new tap claims a new generation
        firstAnswer.accept(listOf(song(1), song(2)))
        assertEquals(listOf("progress", "progress"), events)

        onTracks!!.accept(listOf(song(3)))
        assertEquals(listOf("progress", "progress", "album:s3"), events)
    }

    @Test
    fun aLateFailureWithASavedListButNothingOnThePhoneShowsTheTextAndStartsNothing() {
        start().start(hasAlbum = true, offline = false)
        clock.fire() // nothing on the phone: "waiting"
        onSaved!!.accept(listOf(song(1), song(2), song(3)))

        assertEquals(listOf("progress", "waiting", "song-if-saved"), events)
    }

    @Test
    fun aLateFailureStartsWhatPlaysFromThePhone() {
        start().start(hasAlbum = true, offline = false)
        clock.fire()
        phoneTracks = listOf(song(3))
        onSaved!!.accept(listOf(song(1), song(2), song(3)))

        assertEquals(listOf("progress", "waiting", "album:s3"), events)
    }

    @Test
    fun aFailureBeforeTheTwoSecondPointStartsTheSavedListAsItAlwaysDid() {
        start().start(hasAlbum = true, offline = false)
        onSaved!!.accept(listOf(song(1), song(2)))

        assertEquals(listOf("progress", "album:s1,s2"), events)
    }

    @Test
    fun withTheResumeSongAbsentAndTheAppOnlineTwoSecondsKeepsWaitingAndTheAnswerPlaysTheSong() {
        start().start(hasAlbum = true, offline = false)
        phoneTracks = listOf(song(1), song(3)) // other tracks of the album, not the resume song s2
        clock.fire()
        assertEquals(listOf("progress", "waiting"), events)

        onTracks!!.accept(listOf(song(1), song(2), song(3)))

        assertEquals(listOf("progress", "waiting", "album:s1,s2,s3"), events)
    }

    @Test
    fun withTheResumeSongAbsentAndTheAppOfflineTheTwoSecondPointStartsThePhonesTracks() {
        offlineAtTwoSeconds = true
        start().start(hasAlbum = true, offline = false)
        phoneTracks = listOf(song(1), song(3))
        clock.fire()
        onTracks!!.accept(listOf(song(1), song(2), song(3)))

        assertEquals(listOf("progress", "album:s1,s3"), events)
    }

    @Test
    fun withTheResumeSongOnThePhoneTwoSecondsPlaysItWhateverTheStatus() {
        start().start(hasAlbum = true, offline = false)
        phoneTracks = listOf(song(1), song(2))
        clock.fire()

        assertEquals(listOf("progress", "album:s1,s2"), events)
    }

    @Test
    fun offlineNeverAsksTheServerAndStartsTheSavedAlbum() {
        saved = listOf(song(1), song(2), song(3))
        start().start(hasAlbum = true, offline = true)

        assertEquals(listOf("progress", "album:s1,s2,s3"), events)
        assertTrue(albumRequests == 0 && savedRequested && clock.waits.isEmpty())
    }

    @Test
    fun offlineWithNothingSavedPlaysTheSongIfTheCardHasItElseSaysSo() {
        start().start(hasAlbum = true, offline = true)
        start().start(hasAlbum = false, offline = true)

        assertEquals(listOf("progress", "song-if-saved", "progress", "song-if-saved"), events)
        assertEquals(0, albumRequests)
    }

    @Test
    fun aSongWithNoAlbumPlaysAloneOnline() {
        start().start(hasAlbum = false, offline = false)

        assertEquals(listOf("progress", "song"), events)
        assertTrue(albumRequests == 0 && !savedRequested)
    }
}
