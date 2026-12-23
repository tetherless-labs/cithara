package com.gesaracino.cithara.service

import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.cast.CastMediaItemConverter
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.util.Preferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any

/**
 * A suspended Cast session comes back and the receiver still answers with a queue from before: nothing about it is
 * recorded, and what the person plays afterwards is.
 *
 * The real Full [MediaService], Media3's real [CastPlayer] and Google's real `RemoteMediaClient` and `MediaQueue`.
 * Only the receiver's JSON answers are simulated, and they repeat what the app really sent (the items of its `LOAD`
 * and `QUEUE_INSERT` requests). No receiver and no device: when a real receiver answers with its earlier queue is
 * not verified. The client is built through two obfuscated classes of the Cast library; a new library version may
 * need them renamed here.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class CastResumedSessionTest : CastSessionHarness() {
    @Test
    fun theEarlierQueueAnsweredFirst_theFinishedSongStaysDeleted() = theEarlierQueueFirst(forSeconds = 0)

    @Test
    fun theEarlierQueueShownForAWhile_theFinishedSongStaysDeleted() = theEarlierQueueFirst(forSeconds = 20)

    @Test
    fun theEarlierQueueAnsweredFirst_theNewerPositionIsKept() {
        firstSession().lose()
        phoneGoesOn(finishL = false)
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(20)
        two.showsTheQueueJustSent()
        assertEquals("saves of L", emptyList<Long>(), savesOfL())
        assertEquals(600_000L, storedL())
        assertEquals(BookmarkPositionOutbox.KIND, bookmarkOfL())
    }

    @Test
    fun aQueueTheAppNeverSawApplied_recordsNothing() {
        val one = firstSession()
        cast.setMediaItems(listOf(m, l), 1, 500_000); idle() // applied by the receiver; the link breaks before it says so
        val neverSeen = loadedItems()
        one.lose()
        phoneGoesOn(finishL = true)
        val two = resume()
        two.shows(neverSeen, 4, 1, 500, 2, "GET_STATUS")
        assertEquals("L", cast.currentMediaItem?.mediaId)
        pass(20)
        assertEquals(emptyList<String>(), effects)
        two.showsTheQueueJustSent(firstId = 6)
        assertLStaysDeleted()
    }

    @Test
    fun lostAgainBeforeTheNewQueueShows_stillRecordsNothingOfTheEarlierQueue() {
        firstSession().lose()
        phoneGoesOn(finishL = true)
        resume().lose() // before the receiver answered anything
        phone.setMediaItems(listOf(a), 0, 1_000); phone.playWhenReady = true; idle() // the person goes on, on the phone
        forget()
        val three = resume()
        three.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        assertEquals("L", cast.currentMediaItem?.mediaId)
        pass(20)
        assertEquals(emptyList<String>(), effects)
        three.showsTheQueueJustSent()
        assertLStaysDeleted()
    }

    @Test
    fun theSameSongInTheNewQueue_isRecorded() {
        firstSession().lose()
        phoneGoesOn(finishL = false, next = listOf(a, l), at = 1)
        phone.seekTo(610_000); idle()
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(20)
        assertEquals("the earlier copy of L", emptyList<Long>(), savesOfL())
        two.shows(loadedItems(), 4, 1, 610, 2, "LOAD")
        pass(40)
        assertTrue("the new copy of L: ${savesOfL()}", savesOfL().isNotEmpty() && savesOfL().all { it >= 610_000 })
    }

    // ---- guards: what must still be recorded

    @Test
    fun theNewQueueAnsweredAtOnce_keepsTheFinishedSongDeleted() {
        firstSession().lose()
        phoneGoesOn(finishL = true)
        resume().showsTheQueueJustSent()
        pass(20)
        assertLStaysDeleted()
    }

    @Test
    fun theEarlierStatusWithTheNewQueueIds_keepsTheFinishedSongDeleted() {
        firstSession().lose()
        phoneGoesOn(finishL = true)
        val two = resume()
        two.status(firstItems, 1, 1, 500, 1, request("GET_STATUS").getInt("requestId"))
        two.showsTheQueueJustSent()
        pass(20)
        assertLStaysDeleted()
    }

    @Test
    fun aNewSessionWithTheSameSongsUnderTheSameIds_isFullyRecorded() {
        firstSession().lose()
        phoneGoesOn(finishL = false, next = listOf(l, m), at = 0)
        phone.seekTo(600_000); idle()
        val two = startSession() // the receiver was restarted: its ids start at 1 again
        two.shows(loadedItems(), 1, 0, 700, 1, "LOAD")
        pass(40)
        assertTrue("position of L: ${savesOfL()}", savesOfL().isNotEmpty() && savesOfL().all { it >= 700_000 })
        two.status(loadedItems(), 1, 1, 0, 1) // the receiver goes on to M
        assertTrue("$effects", effects.containsAll(listOf("play:L", "history:L", "lastPlayed:M")))
        assertEquals(listOf("L"), completed)
    }

    @Test
    fun anEmptyQueueHandedOver_recordsWhatTheReceiverPlays_alsoAfterItsReturnToThePhone() {
        firstSession().lose()
        phone.clearMediaItems(); idle()
        forget()
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(40)
        assertTrue("on Cast: ${savesOfL()}", savesOfL().any { it >= 500_000 })
        two.lose() // that queue comes to the phone, which records it too
        assertEquals("L", phone.currentMediaItem?.mediaId)
        saves.clear()
        phone.seekTo(650_000); idle()
        phoneReports().onIsPlayingChanged(false)
        assertEquals(listOf(650_000L), savesOfL())
    }

    @Test
    fun aQueueSentByAnEarlierRunOfTheApp_isRecorded_onCastAndBackOnThePhone() {
        firstSession()
        controllers.last().destroy() // the app is closed; the receiver plays on
        startApp()
        forget()
        val two = resume() // this run has handed nothing over
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(40)
        assertTrue("on Cast: ${savesOfL()}", savesOfL().any { it >= 500_000 })
        two.lose()
        assertEquals("L", phone.currentMediaItem?.mediaId)
        saves.clear()
        phone.seekTo(650_000); idle()
        phoneReports().onIsPlayingChanged(false)
        assertEquals(listOf(650_000L), savesOfL())
    }

    @Test
    fun aSongAddedWhileCastPlays_isRecorded() {
        val one = firstSession()
        saves.clear(); sent.clear()
        cast.addMediaItem(song("N", 900)); idle()
        val queue = JSONArray()
        for (i in 0 until firstItems.length()) queue.put(firstItems.getJSONObject(i))
        queue.put(request("QUEUE_INSERT").getJSONArray("items").getJSONObject(0))
        one.status(queue, 1, 3, 100, 1)
        one.say(JSONObject().put("type", "QUEUE_CHANGE").put("changeType", "INSERT")
            .put("itemIds", JSONArray().put(4)).put("sequenceNumber", 2))
        assertEquals("N", cast.currentMediaItem?.mediaId)
        pass(40)
        val ofN = saves.filter { it.first == "N" }.map { it.second }
        assertTrue("position of N: $ofN", ofN.isNotEmpty() && ofN.all { it >= 100_000 })
    }

    @Test
    fun theSessionEndsWhileTheEarlierQueueShows_whatThePhonePlaysOnIsStored() {
        firstSession().lose()
        phoneGoesOn(finishL = true)
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        two.end()
        assertEquals("L", phone.currentMediaItem?.mediaId)
        assertBookmarkOfLDeleted()
        keepRecords = true
        phonePausesAt(650_000)
        assertEquals(650_000L, stored("L"))
        assertEquals("a new listening to the finished song", BookmarkPositionOutbox.KIND, bookmarkOfL())
        phone.seekToNextMediaItem(); idle() // past the threshold
        assertPlayed("L", bare = setOf("L"))
        assertEquals(650_000L, stored("L"))
    }

    @Test
    fun aNewQueueWhileCasting_thatRepeatsSongs_isStored_alsoAfterTheReturnToThePhone() {
        val one = firstSession()
        keepRecords = true
        effects.clear(); sent.clear()
        cast.setMediaItems(listOf(l, m), 0, 100_000); idle()
        one.shows(loadedItems(), 4, 0, 100, 2, "LOAD")
        pass(40)
        assertBookmarkOfL(atLeast = 100_000)
        one.status(loadedItems(), 4, 1, 0, 2) // the receiver goes on to M
        assertBookmarkOfLDeleted()
        assertPlayed("L", bare = setOf("L"))
        one.status(loadedItems(), 4, 1, 300, 2)
        one.end()
        assertEquals("M", phone.currentMediaItem?.mediaId)
        phonePausesAt(500_000)
        assertEquals(500_000L, stored("M"))
        phone.seekToPreviousMediaItem(); idle()
        assertPlayed("L", "M", bare = setOf("L", "M"))
        assertEquals(500_000L, stored("M"))
    }

    @Test
    fun theSameSongTwiceInTheQueue_isStoredOnceForEachListening() {
        val one = firstSession()
        keepRecords = true
        effects.clear(); sent.clear()
        cast.setMediaItems(listOf(l, l, m), 0, 0); idle()
        one.shows(loadedItems(), 4, 0, 0, 2, "LOAD")
        pass(40)
        one.status(loadedItems(), 4, 1, 0, 2) // the second copy
        assertBookmarkOfLDeleted()
        assertPlayed("L", bare = setOf("L"))
        pass(40)
        assertBookmarkOfL(atLeast = 1)
        one.status(loadedItems(), 4, 2, 0, 2) // on to M
        assertBookmarkOfLDeleted()
        assertPlayed("L", "L", bare = setOf("L"))
    }

    @Test
    fun oneOfTwoCopiesRemovedWhileCasting_theOtherIsStillStored() {
        val one = firstSession()
        keepRecords = true
        effects.clear(); sent.clear()
        cast.setMediaItems(listOf(l, l, m), 0, 100_000); idle()
        one.shows(loadedItems(), 4, 0, 100, 2, "LOAD")
        val items = loadedItems()
        val left = JSONArray().put(items.getJSONObject(0)).put(items.getJSONObject(2))
        cast.removeMediaItem(1); idle()
        one.say(JSONObject().put("type", "QUEUE_CHANGE").put("changeType", "REMOVE")
            .put("itemIds", JSONArray().put(5)).put("sequenceNumber", 2))
        one.status(left, 4, 0, 200, 2, ids = listOf(4, 6))
        assertEquals(2, cast.mediaItemCount)
        pass(40)
        assertBookmarkOfL(atLeast = 200_000)
        one.status(left, 4, 1, 0, 2, ids = listOf(4, 6)) // on to M
        assertBookmarkOfLDeleted()
        assertPlayed("L", bare = setOf("L"))
    }

    @Test
    fun afterARestart_theQueueTheReceiverPlaysIsStored_andReadBackAfterAnother() {
        firstSession()
        restartApp() // the receiver plays on
        keepRecords = true
        effects.clear()
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(40)
        assertBookmarkOfL(atLeast = 500_000)
        two.status(firstItems, 1, 2, 0, 1) // the receiver goes on to M
        assertBookmarkOfLDeleted()
        assertPlayed("L", bare = setOf("L"))
        two.status(firstItems, 1, 2, 300, 1)
        two.end()
        assertEquals("M", phone.currentMediaItem?.mediaId)
        phonePausesAt(700_000)
        restartApp()
        assertEquals(700_000L, stored("M"))
        assertBookmarkOfLDeleted()
        assertPlayed("L", bare = setOf("L"))
    }

    @Test
    fun theSameQueueAfterASwitchToAnotherServer_storesNothingForEitherServer() {
        firstSession()
        controllers.last().destroy()
        drain()
        App.getInstance().preferences.edit().clear().commit()
        signIn("https://example.invalid", "user")
        io {
            LibraryGraph.database.clearAllTables()
            for (id in listOf(server, "other")) {
                LibraryGraph.database.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.invalid", 0, false, null))
            }
        }
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn("other")
        startApp()
        joinPlayAndReturn(firstItems)
        assertNothingIsStored(server, "other")
    }

    @Test
    fun aQueueOfAnotherInstallation_storesNothing() {
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn("server-on-the-other-phone")
        val converter = CastMediaItemConverter { HandOverName("the-other-phone") }
        val theirs = JSONArray()
        for (item in listOf(a, l, m)) theirs.put(converter.toMediaQueueItem(item).toJson())
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(server)
        joinPlayAndReturn(theirs)
        assertNothingIsStored(server)
    }

    @Test
    fun theEarlierQueueWithItsDataRestored_isStillRefused_andTheFinishedSongStaysFinished() {
        firstSession().lose()
        phoneGoesOn(finishL = true)
        keepRecords = true
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        assertEquals("music", cast.currentMediaItem?.mediaMetadata?.extras?.getString("type"))
        pass(40)
        two.status(firstItems, 1, 2, 0, 1) // the receiver goes on in that queue
        pass(40)
        assertEquals(emptyList<String>(), effects)
        assertEquals(emptyList<String>(), savedPlays())
        assertEquals(emptyList<String>(), historyRows())
        assertBookmarkOfLDeleted()
        assertEquals("the position the phone left L at", 600_000L, stored("L"))
        assertNull(stored("M"))
    }

    @Test
    fun aSessionThatEnds_leavesThePhoneAtTheCastPosition_stored() {
        val one = firstSession()
        one.status(firstItems, 1, 1, 300, 1)
        pass(1)
        one.end()
        assertEquals("L", phone.currentMediaItem?.mediaId)
        phoneReports().onIsPlayingChanged(false)
        drain()
        assertEquals(BookmarkPositionOutbox.KIND, bookmarkOfL())
        assertTrue("${stored("L")}", stored("L")!! in 300_000L..302_000L)
    }

    @Test
    fun anAbruptDisconnection_thenAReconnection_storeThePositionsOfEachSide() {
        firstSession().lose()
        assertEquals("L", phone.currentMediaItem?.mediaId)
        phoneReports().onIsPlayingChanged(false)
        drain()
        assertTrue("${stored("L")}", stored("L")!! in 120_000L..170_000L)
        phonePausesAt(400_000)
        assertEquals(400_000L, stored("L"))
        sent.clear()
        val two = resume()
        two.shows(loadedItems(), 4, 1, 400, 2, "LOAD")
        pass(40)
        assertBookmarkOfL(atLeast = 400_000)
    }

    @Test
    fun aSwitchToAnotherServer_leavesWhatIsStoredOfBoth() {
        withStoredState()
        assertNothingChanges { switchTo("other") }
    }

    @Test
    fun theSameServerEntryEditedToAnotherUser_leavesWhatIsStored() {
        withStoredState()
        assertNothingChanges { signIn("https://example.invalid", "another-user") }
    }

    @Test
    fun theSameServerEntryEditedToAnotherAddress_leavesWhatIsStored() {
        withStoredState()
        assertNothingChanges { signIn("https://elsewhere.invalid", "user") }
    }

    @Test
    fun aSecondEntryOfTheSameServerForAnotherUser_leavesWhatIsStored() {
        withStoredState()
        assertNothingChanges {
            switchTo("other")
            signIn("https://example.invalid", "another-user")
        }
    }

    @Test
    fun itemsWithAChangedType_leaveWhatIsStored() {
        withStoredState()
        assertNothingChanges({ altered { description(it).put("type", "podcast") } }) {}
    }

    @Test
    fun itemsWithAChangedDuration_leaveWhatIsStored() {
        withStoredState()
        assertNothingChanges({ altered { description(it).put("duration", 3600) } }) {}
    }

    @Test
    fun itemsPointedAtAnotherMediaId_leaveWhatIsStored() {
        withStoredState()
        // Each item under another song's id.
        val other = mapOf("A" to "L", "L" to "M", "M" to "A")
        assertNothingChanges({
            altered { media ->
                val (name, id) = media.getString("contentId").split("/")
                media.put("contentId", "$name/${other.getValue(id)}")
            }
        }, last = "A") {}
    }

    @Test
    fun itemsSentByAnEarlierVersion_leaveWhatIsStored() {
        withStoredState()
        assertNothingChanges({ olderItems(named = true) }) {}
        assertNothingChanges({ olderItems(named = false) }) {}
    }

    @Test
    fun itemsThatCannotBeVerified_stillPlayAndObeyTheControls() {
        firstSession()
        restartApp()
        val two = resume()
        two.shows(olderItems(named = true), 1, 1, 500, 1, "GET_STATUS")
        assertEquals("L", cast.currentMediaItem?.mediaId)
        assertTrue(cast.isPlaying)
        sent.clear()
        cast.seekTo(600_000); idle()
        cast.seekToNextMediaItem(); idle()
        cast.pause(); idle()
        assertEquals(listOf("SEEK", "QUEUE_UPDATE", "PAUSE"), sent.map { it.getString("type") }.filter { it != "GET_STATUS" })
    }

    @Test
    fun anotherSendersItemInTheQueue_changesNothingOfTheSongWithItsMediaId() {
        val one = withStoredState()
        val plain = DefaultMediaItemConverter().toMediaQueueItem(song("M", 900)).toJson()
        val queue = JSONArray(firstItems.toString()).put(plain)
        one.status(queue, 1, 3, 100, 1) // the other sender adds its item and jumps to it
        one.say(JSONObject().put("type", "QUEUE_CHANGE").put("changeType", "INSERT")
            .put("itemIds", JSONArray().put(4)).put("sequenceNumber", 2))
        assertEquals("M", cast.currentMediaItem?.mediaId)
        assertNull(cast.currentMediaItem?.mediaMetadata?.extras)
        forget()
        val before = everythingStored(rows = listOf("L", "M"))
        pass(40)
        one.status(queue, 1, 3, 880, 1)
        pass(1)
        one.status(queue, 1, 0, 0, 1) // it ends, and the receiver goes on to A
        pass(1)
        assertEquals("A", cast.currentMediaItem?.mediaId)
        assertEquals(before, everythingStored(rows = listOf("L", "M")))
        assertEquals(emptyList<String>(), completed)
        assertEquals(emptyList<String>(), effects.filter { it.endsWith(":M") })
    }

    @Test
    fun theQueueReorderedByAnotherSender_isStillStored() {
        firstSession()
        restartApp()
        val two = resume()
        val reordered = JSONArray().put(firstItems.getJSONObject(2)).put(firstItems.getJSONObject(1))
        two.status(reordered, 1, 1, 500, 1, request("GET_STATUS").getInt("requestId"), ids = listOf(3, 2))
        two.queueIdsOf(3, 2)
        assertEquals("L", cast.currentMediaItem?.mediaId)
        pass(40)
        assertBookmarkOfL(atLeast = 500_000)
    }

    @Test
    fun aSongAlreadyStored_keepsItsArtistAndAlbumWhenPlayedFromAReturnedItem() {
        withStoredState()
        restartApp()
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        assertNull(cast.currentMediaItem!!.mediaMetadata.extras!!.getString("albumId"))
        pass(40)
        assertBookmarkOfL(atLeast = 500_000)
        val point = Preferences.resumePointForBookmark(server, "L", "L")!!
        assertEquals(listOf("Artist L", "Album L", "album-L", "cover-L"), listOf(point.artist, point.album, point.albumId, point.coverArtId))
        two.status(firstItems, 1, 2, 0, 1) // the receiver goes on to M
        assertEquals(listOf(row("L")), historyRows())
        assertEquals(listOf("L", "L"), historyPlays())
    }

    @Test
    fun theQueueIsSavedToTheServerOnlyForAVerifiedItem() {
        App.getInstance().preferences.edit().putBoolean("queue_syncing", true).commit()
        firstSession()
        restartApp()
        Mockito.mockConstruction(QueueRepository::class.java).use { repositories ->
            fun saved() = repositories.constructed().flatMap { Mockito.mockingDetails(it).invocations }
                .count { it.method.name == "savePlayQueueToServer" }
            val two = resume()
            two.shows(olderItems(named = true), 1, 1, 500, 1, "GET_STATUS")
            pass(60)
            assertEquals(0, saved())
            two.end()
            controllers.last().destroy()
            startApp()
            val three = resume()
            three.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
            pass(60)
            assertTrue("the same queue, verified", saved() > 0)
        }
    }

    @Test
    fun afterARestart_aLostAndResumedSession_keepsStoring() {
        firstSession()
        restartApp()
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(40)
        two.lose() // the returned items come to the phone
        phonePausesAt(600_000)
        assertEquals(600_000L, stored("L"))
        sent.clear()
        val three = resume()
        three.shows(loadedItems(), 4, 1, 600, 2, "LOAD")
        pass(40)
        assertBookmarkOfL(atLeast = 600_001)
    }
}
