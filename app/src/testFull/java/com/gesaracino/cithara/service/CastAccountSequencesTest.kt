package com.gesaracino.cithara.service

import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.Preferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull

/**
 * Further sequences around a change of account while Cast holds a queue (see [CastAccountIsolationTest]). A simulation,
 * as there: no Cast device, and a service made again is a service recreation in the same process.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class CastAccountSequencesTest : CastAccountHarness() {
    private val other = Account.OTHER_SERVER

    // ---- helpers

    /** The songs as the app builds them: the request also names the address and the song id. */
    private fun appSong(item: MediaItem) = item.buildUpon().setRequestMetadata(
        MediaItem.RequestMetadata.Builder().setMediaUri(item.localConfiguration!!.uri)
            .setExtras(android.os.Bundle().apply { putString("id", item.mediaId) }).build(),
    ).build()

    private fun child(id: String) = Child(id).apply { type = "music"; duration = 900; title = id }

    /** The items the app last added to the receiver's queue with [type] requests since [forget]. */
    private fun added(): List<JSONObject> = sent.filter { it.getString("type") == "QUEUE_INSERT" }.flatMap { request ->
        val items = request.getJSONArray("items")
        (0 until items.length()).map { items.getJSONObject(it) }
    }

    private fun queueOf(vararg items: JSONObject) = JSONArray().apply { items.forEach { put(it) } }

    private fun JSONArray.item(i: Int) = getJSONObject(i)

    /** The account changes while the session is lost, the phone's queue is emptied, and the account has its own state. */
    private fun switchWhileLost(account: Account) {
        session().pause(); idle()
        settle()
        use(account)
        session().clearMediaItems(); idle()
        seedOwnState()
        forget(); queueSavesSent.clear()
    }

    /** The first account's queue is cast, lost, and comes back to [account] with nothing on the phone. */
    private fun returnedTo(account: Account): Link {
        firstSession().lose()
        switchWhileLost(account)
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        return two
    }

    /** The receiver says it added the item it numbers [id], before [before]. */
    private fun Link.inserted(id: Int, before: Int? = null) = say(JSONObject().put("type", "QUEUE_CHANGE")
        .put("changeType", "INSERT").put("itemIds", JSONArray().put(id)).put("insertBefore", before ?: 0)
        .put("sequenceNumber", 2))

    /** Plays song [index] of [items] for a while, pauses it at [seconds], and lets the saves happen. */
    private fun Link.plays(items: JSONArray, index: Int, seconds: Int, ids: List<Int> = List(items.length()) { it + 1 }) {
        status(items, 1, index, seconds, 1, ids = ids)
        pass(40)
        status(items, 1, index, seconds, 1, ids = ids, state = "PAUSED")
        pass(60)
    }

    // ---- songs the new account adds to the returned queue, and its own queue

    @Test
    fun aSongTheNewAccountAddsToTheReturnedQueue_isRecorded_andTheOthersAreNot() {
        val two = returnedTo(other)
        sent.clear()
        session().addMediaItem(n); idle()
        val queue = queueOf(firstItems.item(0), firstItems.item(1), firstItems.item(2), added().single())
        val a = storedOf("srv")
        two.status(queue, 1, 3, 0, 1)
        two.inserted(4)
        two.plays(queue, 3, 300)
        assertEquals(300_000L, position("other", "N"))
        assertEquals(BookmarkPositionOutbox.KIND, bookmarkKind("other", "N"))
        two.plays(queue, 1, 100)
        assertEquals("the returned song keeps the account's own position", 700_000L, position("other", "L"))
        assertEquals(0L, queueRow("other", "M").lastPlay)
        assertEquals(a, storedOf("srv"))
        assertEquals(emptyList<String>(), effects.filter { !it.endsWith(":N") })
    }

    @Test
    fun aSongOfTheOtherAccountEnteredAfterAnOwnOne_writesNothingForIt() {
        val two = returnedTo(other)
        sent.clear()
        session().addMediaItem(2, n); idle() // "play next", after L
        val queue = queueOf(firstItems.item(0), firstItems.item(1), added().single(), firstItems.item(2))
        val ids = listOf(1, 2, 4, 3)
        val a = storedOf("srv")
        two.status(queue, 1, 2, 0, 1, ids = ids)
        two.inserted(4, before = 3)
        two.plays(queue, 2, 300, ids)
        two.status(queue, 1, 3, 0, 1, ids = ids) // the receiver goes on to M, of the other account
        pass(5)
        two.status(queue, 1, 3, 200, 1, ids = ids, state = "PAUSED")
        pass(60)
        assertEquals(listOf("N"), playsReported("other", atLeast = 1))
        assertEquals("last played of M", 0L, queueRow("other", "M").lastPlay)
        assertNull(position("other", "M"))
        assertEquals(a, storedOf("srv"))
        assertEquals(emptyList<String>(), effects.filter { it.endsWith(":M") })
    }

    @Test
    fun anOwnNextSongEntered_isWritten() {
        val two = returnedTo(other)
        session().setMediaItems(listOf(l, n), 0, 1_000); idle()
        val items = loadedItems()
        two.shows(items, 10, 0, 100, 9, "LOAD")
        pass(5)
        assertEquals(0L, queueRow("other", "N").lastPlay)
        two.status(items, 10, 1, 0, 9)
        settle()
        assertTrue(queueRow("other", "N").lastPlay > 0)
    }

    @Test
    fun theNewAccountsQueueRepeatingSongsOfTheReturnedOne_isRecordedOncePerListening() {
        val two = returnedTo(other)
        val a = storedOf("srv")
        session().setMediaItems(listOf(l, m), 0, 100_000); idle()
        val items = loadedItems()
        two.shows(items, 10, 0, 100, 9, "LOAD")
        pass(40)
        two.status(items, 10, 1, 0, 9)
        pass(5)
        two.status(items, 10, 1, 300, 9, state = "PAUSED")
        pass(60)
        assertEquals(listOf("L"), playsReported("other", atLeast = 1))
        assertEquals(listOf("L", "L"), historyPlaysOf("other")) // the seeded one and this listening
        assertEquals(300_000L, position("other", "M"))
        assertEquals(a, storedOf("srv"))
    }

    // ---- signed out

    private fun castReturnsSignedOut(): Pair<Link, String> {
        firstSession().lose()
        session().pause(); idle()
        settle()
        val a = storedOf("srv")
        signOut()
        session().clearMediaItems(); idle()
        forget(); queueSavesSent.clear()
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        pass(40)
        two.plays(firstItems, 1, 520)
        assertEquals(a, storedOf("srv"))
        return two to a
    }

    @Test
    fun castReturnsWhileSignedOut_thenAnotherAccountSignsIn_nothingIsRecorded() {
        val (two, _) = castReturnsSignedOut()
        use(other)
        seedOwnState()
        forget(); queueSavesSent.clear()
        val before = everything()
        two.plays(firstItems, 1, 600)
        two.plays(firstItems, 2, 300)
        assertUnchanged(before)
    }

    @Test
    fun castReturnsWhileSignedOut_thenTheSameAccountSignsInAgain_itIsRecorded() {
        val (two, _) = castReturnsSignedOut()
        use(Account.SAME)
        two.plays(firstItems, 1, 600)
        assertEquals(600_000L, position("srv", "L"))
        assertEquals(BookmarkPositionOutbox.KIND, bookmarkKind("srv", "L"))
    }

    @Test
    fun signedOutWhileCasting_theReceiverGoesOnForAnotherAccount_nothingIsRecorded() {
        val one = firstSession()
        signOut()
        session().clearMediaItems(); idle() // the receiver never applies it
        use(other)
        seedOwnState()
        forget(); queueSavesSent.clear()
        val before = everything()
        one.plays(firstItems, 1, 600)
        one.plays(firstItems, 2, 300)
        assertUnchanged(before)
    }

    @Test
    fun signedOutWhileCasting_theSessionLostFirst_thePhoneRecordsNothingForAnotherAccount() {
        val one = firstSession()
        signOut()
        session().clearMediaItems(); idle() // the receiver never applies it
        one.lose()
        assertEquals("L", phone.currentMediaItem?.mediaId)
        use(other)
        seedOwnState()
        forget(); queueSavesSent.clear()
        val before = everything()
        phonePausesAt(600_000)
        session().seekToNextMediaItem(); idle()
        phonePausesAt(300_000)
        pass(60)
        assertUnchanged(before, "on the phone")
        val two = resume()
        val items = loadedItems()
        two.shows(items, 10, phone.currentMediaItemIndex, 300, 9, "LOAD")
        pass(40)
        two.status(items, 10, 2, 320, 9, state = "PAUSED")
        pass(60)
        assertUnchanged(before, "on Cast")
    }

    @Test
    fun signedOutWhileCasting_theRemovalApplied_theNewAccountsOwnQueueIsRecorded() {
        val one = firstSession()
        signOut()
        session().clearMediaItems(); idle()
        one.say(JSONObject().put("type", "MEDIA_STATUS").put("requestId", 0).put("status", JSONArray()))
        use(other)
        seedOwnState()
        forget()
        session().setMediaItems(listOf(l, n), 0, 1_000); idle()
        one.shows(loadedItems(), 4, 0, 100, 2, "LOAD")
        pass(5)
        one.lose()
        session().pause(); session().clearMediaItems(); idle()
        val two = resume()
        two.shows(loadedItems(), 4, 0, 400, 2, "GET_STATUS")
        pass(40)
        two.status(loadedItems(), 4, 0, 500, 2, state = "PAUSED")
        pass(60)
        assertEquals(500_000L, position("other", "L"))
    }

    // ---- the account changes under a live Cast session: no hand-over between the two, and a song id they share

    private val secondEntry = Account.SECOND_ENTRY_OF_THE_SERVER

    /**
     * The shared song as [account] builds it: its stream address names the account, as the app's own addresses do. With
     * the very same address the two items would be equal, and the Cast player would keep showing the first one.
     */
    private fun sharedL(account: Account) =
        l.buildUpon().setUri("${account.address}/L.mp3?u=${account.user}").build()

    /** The first account's queue is cast; the app signs out, the receiver never applies it, and [account] signs in. */
    private fun switchedWhileCasting(account: Account): Link {
        val one = firstSession()
        signOut()
        session().clearMediaItems(); idle()
        use(account)
        seedOwnState()
        forget(); queueSavesSent.clear()
        return one
    }

    /** The receiver goes on with the first account's queue: its L, then the next song. */
    private fun Link.goesOnWithTheFirstQueue() {
        plays(firstItems, 1, 600)
        plays(firstItems, 2, 300)
    }

    private fun aSharedSongIsAdded(account: Account) {
        val one = switchedWhileCasting(account)
        session().addMediaItem(sharedL(account)); idle()
        forgetRecords()
        val before = everything()
        one.goesOnWithTheFirstQueue()
        assertEquals(700_000L, position("other", "L"))
        assertUnchanged(before)
    }

    @Test
    fun aSharedSongAddedUnderALiveSession_theFirstQueueIsNotRecorded_anotherServer() = aSharedSongIsAdded(other)

    @Test
    fun aSharedSongAddedUnderALiveSession_theFirstQueueIsNotRecorded_anotherUserOfTheServer() =
        aSharedSongIsAdded(secondEntry)

    private fun aQueueWithASharedSongIsSet(account: Account) {
        val one = switchedWhileCasting(account)
        session().setMediaItems(listOf(sharedL(account), n), 0, 1_000); idle()
        val mine = loadedItems()
        forgetRecords()
        val before = everything()
        one.plays(firstItems, 1, 600) // the receiver still shows the first queue
        assertEquals(700_000L, position("other", "L"))
        assertUnchanged(before)
        one.shows(mine, 10, 0, 100, 9, "LOAD")
        pass(5)
        one.status(mine, 10, 0, 500, 9, state = "PAUSED")
        pass(60)
        assertEquals("the account's own queue", 500_000L, position("other", "L"))
    }

    @Test
    fun aQueueWithASharedSongSetUnderALiveSession_onlyItIsRecorded_anotherServer() = aQueueWithASharedSongIsSet(other)

    @Test
    fun aQueueWithASharedSongSetUnderALiveSession_onlyItIsRecorded_anotherUserOfTheServer() =
        aQueueWithASharedSongIsSet(secondEntry)

    private fun theAddedSharedSongIsPlayed(account: Account) {
        val one = switchedWhileCasting(account)
        sent.clear()
        session().addMediaItem(sharedL(account)); idle()
        val queue = queueOf(firstItems.item(0), firstItems.item(1), firstItems.item(2), added().single())
        forgetRecords()
        one.status(queue, 1, 3, 0, 1)
        one.inserted(4)
        one.plays(queue, 3, 300)
        assertEquals(300_000L, position("other", "L"))
    }

    @Test
    fun theSharedSongTheNewAccountAdded_isRecordedForIt_anotherServer() = theAddedSharedSongIsPlayed(other)

    @Test
    fun theSharedSongTheNewAccountAdded_isRecordedForIt_anotherUserOfTheServer() = theAddedSharedSongIsPlayed(secondEntry)

    /** The name is renewed by the addition: nothing was handed over, so the returned songs are judged by account. */
    @Test
    fun aSongAddedToAReturnedQueueAfterSigningInAgain_leavesThatQueueRecorded() {
        val (two, _) = castReturnsSignedOut()
        use(Account.SAME)
        session().addMediaItem(n); idle()
        two.plays(firstItems, 1, 600)
        assertEquals(600_000L, position("srv", "L"))
    }

    // ---- an edit of the entry in use keeps what the app is playing

    @Test
    fun theAddressEditedWhileItsQueuePlaysOnCast_isStillRecorded() {
        val one = firstSession()
        use(Account.ADDRESS_EDITED_IN_PLACE)
        one.plays(firstItems, 1, 600)
        assertEquals(600_000L, position("srv", "L"))
    }

    @Test
    fun theAddressEdited_thenTheQueueGoesToThePhoneAndBack_isStillRecorded() {
        val one = firstSession()
        use(Account.ADDRESS_EDITED_IN_PLACE)
        one.end()
        phonePausesAt(600_000)
        assertEquals(600_000L, position("srv", "L"))
        sent.clear()
        val two = startSession()
        val items = loadedItems()
        two.shows(items, 4, 1, 600, 2, "LOAD")
        pass(5)
        two.status(items, 4, 1, 650, 2, state = "PAUSED")
        settle()
        assertEquals(650_000L, position("srv", "L"))
    }

    // ---- another sender, and a song twice

    private fun foreignAndReordered(account: Account) {
        val two = returnedTo(account)
        val plain = DefaultMediaItemConverter().toMediaQueueItem(n).toJson()
        val queue = queueOf(firstItems.item(2), firstItems.item(1), plain)
        val ids = listOf(3, 2, 4)
        forgetRecords()
        val before = everything()
        two.status(queue, 1, 1, 500, 1, ids = ids)
        two.queueIdsOf(3, 2, 4)
        two.plays(queue, 1, 600, ids)
        if (account.theSameOne) assertEquals(600_000L, position(account.id, "L")) else assertUnchanged(before, "L")
        val withL = everything()
        forgetRecords()
        two.plays(queue, 2, 300, ids)
        assertNull("the other sender's song", position(account.id, "N"))
        assertEquals(0L, queueRow(account.id, "N").lastPlay)
        assertEquals(emptyList<String>(), effects.filter { it.endsWith(":N") })
        if (!account.theSameOne) assertEquals(withL, everything())
    }

    @Test
    fun aReturnedQueueChangedByAnotherSender_sameAccount_onlyTheAppsSongsAreRecorded() = foreignAndReordered(Account.SAME)

    @Test
    fun aReturnedQueueChangedByAnotherSender_anotherAccount_nothingIsRecorded() = foreignAndReordered(other)

    private fun aSongTwice(account: Account) {
        val two = returnedTo(account)
        val queue = queueOf(firstItems.item(0), firstItems.item(1), firstItems.item(1), firstItems.item(2))
        forgetRecords()
        val before = everything()
        two.status(queue, 1, 1, 500, 1)
        two.queueIds(1, 4)
        two.plays(queue, 1, 600)
        two.status(queue, 1, 2, 0, 1) // the second copy
        pass(5)
        two.status(queue, 1, 3, 0, 1) // then M
        pass(5)
        settle()
        if (account.theSameOne) {
            assertEquals(listOf("L", "L"), playsReported(account.id, atLeast = 2))
            assertEquals(listOf("L", "L", "L"), historyPlaysOf(account.id)) // the seeded one and two listenings
        } else assertUnchanged(before)
    }

    @Test
    fun aReturnedQueueWithASongTwice_sameAccount_isRecordedForEachListening() = aSongTwice(Account.SAME)

    @Test
    fun aReturnedQueueWithASongTwice_anotherAccount_nothingIsRecorded() = aSongTwice(other)

    // ---- what the app does to a returned queue of another account

    private fun applyRemap(index: Int) {
        val item = cast.getMediaItemAt(index)
        val copy = "file:///sdcard/${item.mediaId}.mp3"
        val mapped = item.buildUpon().setTag(null).setUri(copy)
            .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(android.net.Uri.parse(copy)).build()).build()
        val proposal = RemapProposal(index, item.mediaId, item.requestMetadata.mediaUri?.toString(), copy, true)
        BaseMediaService::class.java.declaredMethods.single { it.name == "applyStoredRemap" }
            .apply { isAccessible = true }
            .invoke(service, cast, listOf(proposal), mapOf(index to mapped))
        idle()
    }

    /** The addresses of the upcoming songs change (a network change, new credentials), as the service makes them anew. */
    private fun readdressUpcoming() {
        LibraryWork.withItsThreads(LibraryWork.OWN_EXECUTOR) {
            service.updateMediaItems(cast) { old ->
                val uri = android.net.Uri.parse("https://example.invalid/readdressed/${old.mediaId}.mp3")
                old.buildUpon().setTag(null).setUri(uri)
                    .setRequestMetadata(old.requestMetadata.buildUpon().setMediaUri(uri).build()).build()
            }
        }
        idle()
    }

    @Test
    fun onAReturnedQueueOfAnotherAccount_aHeartANetworkChangeADownloadAndNewCredentials_recordNothing() {
        val two = returnedTo(Account.SECOND_ENTRY_OF_THE_SERVER)
        val before = everything()
        sent.clear()
        readdressUpcoming()
        applyRemap(2)
        Preferences.setPassword("renewed")
        App.getSubsonicClientInstance(true)
        LibraryWork.withItsThreads(LibraryWork.OWN_EXECUTOR) { QueueRemapSignals.credentialsChanged(); idle() }
        idle()
        assertEquals("another account's items are left as they are", emptyList<String>(),
            sent.map { it.getString("type") }.filter { it.startsWith("QUEUE_") && it != "QUEUE_GET_ITEM_IDS" && it != "QUEUE_GET_ITEMS" })
        val shown = session().getMediaItemAt(1)
        session().replaceMediaItem(1, shown.buildUpon()
            .setMediaMetadata(shown.mediaMetadata.buildUpon().setUserRating(HeartRating(true)).build()).build())
        idle()
        val queue = queueOf(firstItems.item(0), added().single(), firstItems.item(2))
        val ids = listOf(1, 4, 3)
        two.status(queue, 1, 1, 500, 1, ids = ids)
        two.inserted(4, before = 3)
        two.say(JSONObject().put("type", "QUEUE_CHANGE").put("changeType", "REMOVE").put("itemIds", JSONArray().put(2))
            .put("sequenceNumber", 3))
        two.plays(queue, 1, 600, ids)
        two.plays(queue, 2, 300, ids)
        assertEquals(before, everything())
        assertEquals("$effects $saves $completed", 0, effects.size + saves.size + completed.size)

        controllers.last().destroy()
        startApp()
        forget(); queueSavesSent.clear()
        val again = resume()
        again.status(queue, 1, 1, 620, 1, request("GET_STATUS").getInt("requestId"), ids = ids)
        again.queueIdsOf(1, 4, 3)
        again.plays(queue, 1, 650, ids)
        assertUnchanged(before, "after the service is made again")
    }

    @Test
    fun anotherAccountsSongBetweenTwoThatAreReaddressed_isSentAgainWithoutItsData() {
        val two = returnedTo(other)
        val ids = listOf(1, 2, 4, 3, 5)
        sent.clear()
        session().addMediaItem(2, n); idle()
        val four = queueOf(firstItems.item(0), firstItems.item(1), added().single(), firstItems.item(2))
        two.status(four, 1, 1, 500, 1, ids = ids.take(4))
        two.inserted(4, before = 3)
        sent.clear()
        session().addMediaItem(song("O", 900)); idle()
        val five = queueOf(four.item(0), four.item(1), four.item(2), four.item(3), added().single())
        two.status(five, 1, 1, 500, 1, ids = ids)
        two.inserted(5)
        assertEquals(listOf("A", "L", "N", "M", "O"), List(cast.mediaItemCount) { cast.getMediaItemAt(it).mediaId })
        sent.clear()
        readdressUpcoming()
        fun description(id: String) = added().single { it.getJSONObject("media").getString("contentId").endsWith("/$id") }
            .getJSONObject("media").getJSONObject("customData").optJSONObject("cithara")
        assertNotNull(description("N"))
        assertNotNull(description("O"))
        assertNull("the other account's song is given again with nothing to restore it from", description("M"))
    }

    // ---- what the service and the screens give the Cast player while casting

    /** The queue goes to another account and comes back to the first: nothing for the one, the song for the other. */
    private fun assertNIsRecordedForItsOwnAccountOnly(queue: JSONArray, index: Int) {
        sent.clear()
        session().pause(); idle()
        cast.pause(); idle()
        switchWhileLost(other)
        val two = resume()
        two.shows(queue, 1, index, 500, 1, "GET_STATUS")
        val before = everything()
        forget(); queueSavesSent.clear()
        two.plays(queue, index, 560)
        assertUnchanged(before, "another account")

        two.lose()
        session().clearMediaItems(); idle()
        use(Account.SAME)
        val three = resume()
        three.shows(queue, 1, index, 600, 1, "GET_STATUS")
        three.plays(queue, index, 620)
        assertEquals("the account it was added by", 620_000L, position("srv", "N"))
    }

    private fun addedWhileCasting(add: (Link) -> Unit) {
        val one = firstSession()
        sent.clear()
        add(one)
        idle()
        val added = added().single()
        val queue = queueOf(firstItems.item(0), firstItems.item(1), firstItems.item(2), added)
        one.lose()
        assertNIsRecordedForItsOwnAccountOnly(queue, 3)
    }

    @Test
    fun aSongTheServiceAppends_isRecordedForItsOwnAccountOnly() =
        addedWhileCasting { MediaManager.enqueue(service, listOf(child("N")), false) }

    @Test
    fun aSongTheServicePutsNext_isRecordedForItsOwnAccountOnly() =
        addedWhileCasting { MediaManager.enqueue(service, listOf(child("N")), true) }

    @Test
    fun aSongTheServiceInserts_isRecordedForItsOwnAccountOnly() =
        addedWhileCasting { MediaManager.insert(service, listOf(child("N")), 1) }

    @Test
    fun aSongAScreenAddsWhileCasting_isRecordedForItsOwnAccountOnly() = addedWhileCasting { session().addMediaItem(n) }

    @Test
    fun aSongAScreenPutsInPlaceOfOneWhileCasting_isRecordedForItsOwnAccountOnly() {
        val one = firstSession()
        sent.clear()
        session().replaceMediaItem(2, n); idle()
        val queue = queueOf(firstItems.item(0), firstItems.item(1), added().single())
        one.lose()
        assertNIsRecordedForItsOwnAccountOnly(queue, 2)
    }

    private fun songs(vararg ids: String) = androidx.lifecycle.MutableLiveData(ids.map { child(it) })

    @Test
    fun aSongOfTheInstantMixButton_isRecordedForItsOwnAccountOnly() {
        Mockito.mockConstruction(SongRepository::class.java) { repository, _ ->
            Mockito.`when`(repository.getInstantMixReporting(any(), any(), Mockito.anyInt(), any())).thenReturn(songs("N"))
        }.use {
            addedWhileCasting { service.onInstantMix((field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession)) }
        }
    }

    @Test
    fun aSongOfContinuousPlay_isRecordedForItsOwnAccountOnly() {
        runContinuousPlay = true
        Mockito.mockConstruction(SongRepository::class.java) { repository, _ ->
            Mockito.`when`(repository.getContinuousMix(anyOrNull(), anyOrNull(), Mockito.anyInt())).thenReturn(songs("N"))
        }.use {
            addedWhileCasting { MediaManager.continuousPlay(cast.currentMediaItem!!, service) }
        }
    }

    /** The saved queue is loaded into a Cast player that holds nothing. */
    @Test
    fun aSavedQueueTheServiceLoadsIntoCast_isRecordedForItsOwnAccountOnly() {
        io {
            LibraryGraph.database.queueDao().deleteAll("srv")
            LibraryGraph.database.queueDao().insertAll(listOf("N", "L", "M").mapIndexed { i, id ->
                Queue(id, i, 0, 0, null, "srv").apply { type = "music"; duration = 900 }
            })
        }
        val putBack = readTheServerOffTheMainThread()
        val one = startSession()
        sent.clear()
        service.restorePlayerFromQueue(cast)
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20)
        while (sent.none { it.getString("type") == "LOAD" } && System.nanoTime() < deadline) { Thread.sleep(10); idle() }
        val queue = loadedItems()
        putBack()
        one.shows(queue, 1, 0, 100, 1, "LOAD")
        one.lose()
        assertNIsRecordedForItsOwnAccountOnly(queue, 0)
    }

    /**
     * The queue is read on a thread of its own, where the active server is read from the preferences. The object that
     * does it outlives a test's application, so it is given this test's preferences; the result puts it back.
     */
    private fun readTheServerOffTheMainThread(): () -> Unit {
        Preferences.setServerId("srv")
        val lazy = ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }.get(null)!!
        val value = lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }
        val before = value.get(lazy)
        value.set(lazy, com.gesaracino.cithara.library.server.ServerIdObserver(App.getInstance().preferences))
        return { value.set(lazy, before); Preferences.setServerId(null) }
    }

    private fun aReaddressedSong(readdress: () -> Unit) {
        val one = firstSession()
        sent.clear()
        readdress()
        val remade = added().single { it.getJSONObject("media").getString("contentId").endsWith("/M") }
        val queue = queueOf(firstItems.item(0), firstItems.item(1), remade)
        one.lose()
        session().pause(); idle()
        cast.pause(); idle()
        switchWhileLost(other)
        val two = resume()
        two.shows(queue, 1, 2, 500, 1, "GET_STATUS")
        val before = everything()
        forget(); queueSavesSent.clear()
        two.plays(queue, 2, 560)
        assertUnchanged(before, "another account")
    }

    @Test
    fun aSongReaddressedWhileCasting_isStillJudgedForItsAccount() = aReaddressedSong { readdressUpcoming() }

    @Test
    fun aSongGivenItsStoredCopyWhileCasting_isStillJudgedForItsAccount() = aReaddressedSong { applyRemap(2) }

    // ---- what a screen reads, and gives back

    @Test
    fun aSessionWithNoSongOfAnotherAccount_showsThePlayersOwnQueue() {
        val one = firstSession()
        // Both read at once, each time: a player may hold a newer, equal timeline it has reported nothing about.
        (session() as CarErrorTextPlayer).refresh()
        assertSame(cast.currentTimeline, session().currentTimeline)
        assertSame(cast.getMediaItemAt(1), session().getMediaItemAt(1))
        one.lose()
        (session() as CarErrorTextPlayer).refresh()
        assertSame(phone.currentTimeline, session().currentTimeline)
        assertSame(phone.getMediaItemAt(1), session().getMediaItemAt(1))
    }

    @Test
    fun aSongOfAnotherAccount_isShownWithoutItsData_onCastAndBackOnThePhone() {
        session().setMediaItems(listOf(a, l, m).map(::appSong), 1, 1_000); session().play(); idle()
        val one = startSession()
        firstItems = loadedItems()
        one.shows(firstItems, 1, 1, 120, 1, "LOAD")
        one.lose()
        switchWhileLost(other)
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        val raw = cast.getMediaItemAt(1)
        assertNotNull(raw.mediaMetadata.extras)
        assertNotSame(cast.currentTimeline, session().currentTimeline)
        fun assertShownWithoutData() {
            val shown = session().getMediaItemAt(1)
            assertEquals("L", shown.mediaId)
            assertEquals("L", shown.mediaMetadata.title)
            assertNull(shown.mediaMetadata.extras)
            assertNull(shown.requestMetadata.extras)
            assertNull(session().mediaMetadata.extras)
            assertEquals("L", session().currentMediaItem?.mediaId)
        }
        assertShownWithoutData()
        // At the next song the Cast player's own "current metadata" is that item's, data included: not the session's.
        two.status(firstItems, 1, 2, 0, 1)
        assertNotNull(cast.mediaMetadata.extras)
        assertNull(session().mediaMetadata.extras)
        two.status(firstItems, 1, 1, 500, 1)
        two.lose()
        assertShownWithoutData()
        assertNull(phone.getMediaItemAt(1).mediaMetadata.extras)
        assertNull(phone.getMediaItemAt(1).requestMetadata.extras)
    }

    /** No Cast: the account is switched under the phone's queue, and a screen gives one of its items back. */
    @Test
    fun anItemAScreenGivesBack_staysOfTheAccountItWasGivenFor() {
        session().setMediaItems(listOf(a, l, m), 1, 1_000); session().play(); idle()
        settle()
        use(other)
        seedOwnState()
        forget(); queueSavesSent.clear()
        val before = everything()
        val item = session().getMediaItemAt(1)
        session().replaceMediaItem(1, item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setUserRating(HeartRating(true)).build()).build())
        idle()
        phonePausesAt(600_000)
        assertUnchanged(before)
    }

    // ---- "Undo"

    /** A controller of the app's screens: what it reads and gives back crosses the session. */
    private fun controller(): MediaController {
        val session = field(BaseMediaService::class.java, "mediaLibrarySession") as MediaSession
        val future = MediaController.Builder(ApplicationProvider.getApplicationContext(), session.token).buildAsync()
        repeat(300) { if (!future.isDone) { idle(); Thread.sleep(10) } }
        return future.get(1, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** As a screen does it: keep the queue, put a song in its place, and put it back. */
    private fun replaceAndUndo(screen: MediaController) {
        idle()
        val kept = QueueSnapshot.captureBeforeReplacing(screen, listOf(n))!!
        screen.setMediaItems(listOf(n), 0, 0); idle()
        MediaManager.restoreOnPlayer(screen, kept.items.map { MappingUtil.mapMediaItem(it) }, kept)
        idle()
    }

    private fun castOfAppSongs(): Link {
        session().setMediaItems(listOf(a, l, m).map(::appSong), 1, 1_000); session().play(); idle()
        val one = startSession()
        firstItems = loadedItems()
        one.shows(firstItems, 1, 1, 120, 1, "LOAD")
        return one
    }

    private fun returnedAppSongs(account: Account): Link {
        castOfAppSongs().lose()
        switchWhileLost(account)
        val two = resume()
        two.shows(firstItems, 1, 1, 500, 1, "GET_STATUS")
        return two
    }

    @Test
    fun undoOnCast_ofAnotherAccountsQueue_recordsNothing() {
        val two = returnedAppSongs(other)
        val before = storedOf("other")
        val a = storedOf("srv")
        replaceAndUndo(controller())
        val undone = loadedItems()
        two.shows(undone, 10, 1, 500, 9, "LOAD")
        forget(); queueSavesSent.clear()
        two.plays(undone, 1, 600, listOf(10, 11, 12))
        two.plays(undone, 2, 300, listOf(10, 11, 12))
        assertEquals("$effects $saves $completed", 0, effects.size + saves.size + completed.size)
        assertEquals(before.substringBefore("\nqueue "), storedOf("other").substringBefore("\nqueue "))
        assertEquals(a, storedOf("srv"))
    }

    @Test
    fun undoOnThePhone_afterAnotherAccountsQueueCameBack_recordsNothing() {
        returnedAppSongs(other).lose()
        val before = storedOf("other")
        val a = storedOf("srv")
        replaceAndUndo(controller())
        assertEquals("L", phone.currentMediaItem?.mediaId)
        forget(); queueSavesSent.clear()
        phonePausesAt(600_000)
        session().seekToNextMediaItem(); idle()
        phonePausesAt(300_000)
        pass(60)
        assertEquals("$saves $completed", 0, saves.size + completed.size)
        assertEquals(before.substringBefore("\nqueue "), storedOf("other").substringBefore("\nqueue "))
        assertEquals(a, storedOf("srv"))
    }

    /** The whole "Undo", which also writes the saved queue: the kept songs of another account are not written. */
    @Test
    fun undoOfAnotherAccountsReturnedQueue_leavesTheSavedQueueAndWhatWaits() {
        returnedAppSongs(other).lose()
        val before = storedOf("srv")
        val screen = controller()
        idle()
        val kept = QueueSnapshot.captureBeforeReplacing(screen, listOf(n))!!
        assertEquals("the kept songs come without their data", listOf<String?>(null, null, null),
            kept.items.map { it.mediaMetadata.extras?.getString("type") })
        val browser = org.mockito.Mockito.mock(androidx.media3.session.MediaBrowser::class.java,
            org.mockito.AdditionalAnswers.delegatesTo<androidx.media3.session.MediaBrowser>(screen))
        // "Undo" writes off the test thread, which reads the stored server in use; the harness replaces it here only.
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        val stored = observer.javaClass.declaredFields.first { android.content.SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as android.content.SharedPreferences
        stored.edit().putString("server_id", server).commit()
        try {
            MediaManager.restoreQueue(com.google.common.util.concurrent.Futures.immediateFuture(browser), kept)
            (MediaManager::class.java.getDeclaredField("backgroundExecutor").apply { isAccessible = true }.get(null) as java.util.concurrent.ExecutorService)
                .submit {}.get(20, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(before, storedOf("srv"))
        } finally {
            stored.edit().remove("server_id").commit()
        }
    }

    /**
     * The same, with the stored server in use left at the new account. The player takes back the songs, which come
     * without their data and record nothing; the new account's saved queue does not get them.
     */
    @Test
    fun undoOfAnotherAccountsReturnedQueue_leavesTheNewAccountsSavedQueue() {
        returnedAppSongs(other).lose()
        val screen = controller()
        idle()
        val kept = QueueSnapshot.captureBeforeReplacing(screen, listOf(n))!!
        // The new account's queue as a screen starts one: it saves it itself and gives it to the session.
        QueueRepository().replaceWith(listOf(MappingUtil.mapToChild(appSong(n))), 0, 0)
        screen.setMediaItems(listOf(appSong(n)), 0, 0); idle()
        settle()
        fun saved() = io { com.gesaracino.cithara.library.LibraryGraph.database.queueDao().getAllSimple("other") }.map { it.id }
        assertEquals(listOf("N"), saved())
        val browser = org.mockito.Mockito.mock(androidx.media3.session.MediaBrowser::class.java,
            org.mockito.AdditionalAnswers.delegatesTo<androidx.media3.session.MediaBrowser>(screen))

        MediaManager.restoreQueue(com.google.common.util.concurrent.Futures.immediateFuture(browser), kept)
        (MediaManager::class.java.getDeclaredField("backgroundExecutor").apply { isAccessible = true }.get(null) as java.util.concurrent.ExecutorService)
            .submit {}.get(20, java.util.concurrent.TimeUnit.SECONDS)
        idle()
        settle()

        assertEquals(listOf("N"), saved())
        assertEquals(listOf<String?>(null, null, null),
            (0 until screen.mediaItemCount).map { screen.getMediaItemAt(it).mediaMetadata.extras?.getString("type") })
    }

    @Test
    fun undoOnCast_ofTheAccountsOwnQueue_isRecorded() {
        val one = castOfAppSongs()
        sent.clear()
        replaceAndUndo(controller())
        val undone = loadedItems()
        one.shows(undone, 10, 1, 500, 9, "LOAD")
        one.plays(undone, 1, 600, listOf(10, 11, 12))
        assertEquals(600_000L, position("srv", "L"))
    }
}
