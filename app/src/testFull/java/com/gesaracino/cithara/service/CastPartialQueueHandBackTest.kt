package com.gesaracino.cithara.service

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A Cast session ends while the receiver has described only a part of its queue: the entries the phone cannot play
 * are left out, and no other song starts by itself. The saved queue is empty here, so nothing replaces what is left.
 *
 * A simulation ([CastSessionHarness]): no Cast device, and which entries a real receiver describes is not known.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class CastPartialQueueHandBackTest : CastPartialQueueHarness() {
    private fun assertPhone(songs: List<String>, at: Int, positionMs: Long, playing: Boolean) {
        assertEquals("songs", songs, ids(phone))
        assertEquals("index", at, phone.currentMediaItemIndex)
        // A receiver that plays goes on for a moment before the session ends.
        assertTrue("position ${phone.currentPosition}", phone.currentPosition in positionMs..positionMs + if (positionMs == 0L) 0 else 2_000)
        assertEquals("playWhenReady", playing, phone.playWhenReady)
        assertTrue("every entry can play", (0 until phone.mediaItemCount).all { phone.getMediaItemAt(it).localConfiguration != null })
    }

    @Test
    fun fiveSongsAfterARestart_theSongAndThePositionStay() {
        val items = sentItems(listOf(a, l, m, b, c), 2)
        savedQueue()
        rejoins(items, 2, 120).also { pass(1) }.end()
        assertPhone(listOf("L", "M", "B"), at = 1, positionMs = 120_000, playing = true)
    }

    @Test
    fun fourSongsWithTheFirstOnePlaying() {
        val items = sentItems(listOf(a, l, m, b), 0)
        savedQueue()
        rejoins(items, 0, 30).also { pass(1) }.end()
        assertPhone(listOf("A", "L"), at = 0, positionMs = 30_000, playing = true)
    }

    @Test
    fun aRepeatedSong() {
        val items = sentItems(listOf(a, l, a, m, l), 2)
        savedQueue()
        rejoins(items, 2, 45).also { pass(1) }.end()
        assertPhone(listOf("L", "A", "M"), at = 1, positionMs = 45_000, playing = true)
    }

    @Test
    fun aQueueOfAnotherPhone_playsWhatIsKnown_andRecordsNothing() {
        val items = unverified(sentItems(listOf(b, c, b, c, b), 2))
        savedQueue()
        val two = rejoins(items, 2, 10)
        pass(1)
        seedOwnState()
        forget()
        val before = everything()
        two.end()
        assertPhone(listOf("C", "B", "C"), at = 1, positionMs = 10_000, playing = true)
        pass(60)
        assertUnchanged(before)
    }

    @Test
    fun onlyThePlaybackServiceIsMadeAgain() {
        phone.setMediaItems(listOf(a, l, m, b, c), 2, 5_000); idle()
        val one = startSession()
        val items = JSONArray(loadedItems().toString())
        savedQueue()
        newServiceOnTheSameSession(one)
        one.status(JSONArray().put(items.getJSONObject(1)).put(items.getJSONObject(2)).put(items.getJSONObject(3)),
            0, 1, 65, 1, 0, ids = listOf(2, 3, 4))
        one.queueIds(1, 5)
        assertEquals("the new service plays through Cast", "M", cast.currentMediaItem?.mediaId)
        pass(1)
        one.end()
        assertPhone(listOf("L", "M", "B"), at = 1, positionMs = 65_000, playing = true)
    }

    @Test
    fun theSessionIsLostAbruptly() {
        val items = sentItems(listOf(a, l, m, b, c), 2)
        savedQueue()
        rejoins(items, 2, 120).lose()
        assertEquals(listOf("L", "M", "B"), ids(phone))
        assertEquals("M", phone.currentMediaItem?.mediaId)
    }

    @Test
    fun theIdsOfTheQueueArriveBeforeItsDescription() {
        val items = sentItems(listOf(a, l, m, b, c), 2)
        savedQueue()
        newProcess()
        val two = resume()
        two.describes(items, 2, 120, idsFirst = true)
        two.end()
        assertEquals("M", phone.currentMediaItem?.mediaId)
        assertTrue("every entry can play", (0 until phone.mediaItemCount).all { phone.getMediaItemAt(it).localConfiguration != null })
    }

    // ---- the current entry unknown: not produced through the real CastPlayer, which always knows the current one

    @Test
    fun theCurrentSongIsUnknown_thePhoneStandsAtTheNearestKnownOne_paused_andRecordsNothing() {
        savedQueue()
        newProcess()
        seedOwnState()
        forget()
        val before = everything()
        service.setPlayer(Receiver(listOf(a, l, null, null, b), current = 2), phone); idle()
        assertPhone(listOf("A", "L", "B"), at = 1, positionMs = 0, playing = false)
        pass(60)
        assertUnchanged(before)
    }

    @Test
    fun atTheSameDistance_theFollowingEntryIsTaken() {
        service.setPlayer(Receiver(listOf(a, null, b), current = 1), phone); idle()
        assertPhone(listOf("A", "B"), at = 1, positionMs = 0, playing = false)
    }

    @Test
    fun noEntryIsKnown_thePhoneStaysEmpty() {
        savedQueue()
        newProcess()
        seedOwnState()
        forget()
        val before = everything()
        service.setPlayer(Receiver(listOf(null, null, null), current = 1), phone); idle()
        pass(60)
        assertEquals(0, phone.mediaItemCount)
        assertFalse(phone.playWhenReady)
        assertUnchanged(before)
    }

    // ---- a queue that can play in full is handed over as it is

    @Test
    fun aCompleteQueueIsHandedToAnotherPlayerAsItIs() {
        for (playing in listOf(true, false)) {
            phone.setMediaItems(listOf(a, l, m), 1, 27_942); phone.playWhenReady = playing; idle()
            val other = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
            service.setPlayer(phone, other); idle()
            assertEquals(listOf("A", "L", "M"), ids(other))
            assertEquals(1, other.currentMediaItemIndex)
            assertEquals(27_942L, other.currentPosition)
            assertEquals(playing, other.playWhenReady)
            service.setPlayer(other, phone); idle()
            assertPhone(listOf("A", "L", "M"), at = 1, positionMs = 27_942, playing = playing)
            other.release()
        }
    }

    @Test
    fun aCompleteQueueIsCastAsItIs() {
        phone.setMediaItems(listOf(a, l, m), 1, 27_942); phone.playWhenReady = true; idle()
        startSession()
        val load = request("LOAD")
        assertEquals(listOf("A", "L", "M"), (0 until loadedItems().length())
            .map { loadedItems().getJSONObject(it).getJSONObject("media").getString("contentId").substringAfter('/') })
        assertEquals(1, load.getJSONObject("queueData").getInt("startIndex"))
        assertEquals(27.942, load.optDouble("currentTime", load.getJSONObject("queueData").optDouble("startTime")), 0.001)
        assertTrue(load.getBoolean("autoplay"))
    }
}
