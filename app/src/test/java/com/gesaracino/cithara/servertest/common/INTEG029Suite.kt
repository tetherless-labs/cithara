@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.repository.SavedQueueRows
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.favorites.FavoriteSender
import com.gesaracino.cithara.library.favorites.FavoriteWriteSender
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.PendingChange
import com.gesaracino.cithara.library.outbox.PendingChangeKind
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotReader
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.library.shares.ShareMetadataOutbox
import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.library.shares.ShareEditReason
import com.gesaracino.cithara.library.shares.ShareRevocationBridge
import com.gesaracino.cithara.library.shares.ShareValue
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OutboxLifecycleHarness
import com.gesaracino.cithara.servertest.support.RadioOutboxHarness
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.util.Preferences
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * INTEG-029: every operation type of the outbox, delivered by the PRODUCTION outbox on the real
 * servers. INTEG-025 and INTEG-026 show what each operation does raw; INTEG-027 shows the radio outbox under failure; this
 * suite closes the gap that the other kinds had no run through the real servers: the other kinds are exercised through their production handler, the
 * production `OutboxStore` and `OutboxProcessor`, the production write client and the app's in-process trigger, and the
 * server's state is then read back by an independent raw client of the same account (never the app's cache).
 *
 * Every case is gated on the operation's support (`ServerUnderTest.assumeOperationSupported`, the matrix) and on the
 * account that may do it (`assumeAccount`); every skip goes through the ledger with its category and reason. Nothing is
 * skipped silently. Faults are injected in the route (`LiveRoute`), never in the app; the backoff is crossed by advancing the
 * harness's clock, never by waiting. No case prints a credential, a request line or an address.
 *
 * Lifecycle (save locally, delivered, server state read back independently, the kind's row acknowledged), one case per kind:
 * - bookmark position, bookmark deletion (`BookmarkPositionOutbox`, `BookmarkDeletionOutbox`);
 * - share edit and share revoke (`ShareMetadataOutbox`, `ShareRevocation`; only where shares exist: Navidrome and Ampache);
 * - podcast channel add and removal, podcast episode removal (`PodcastOutbox`; ADMIN account; not Navidrome (no podcasts),
 *   not the episode removal on Nextcloud Music (matrix), not Ampache (it refuses a feed on a private address: the same
 *   documented limitation INTEG-026 skips on, `needs configuration`));
 * - play report (`PlayReportOutbox`), play-queue snapshot (`QueueSnapshotOutbox`);
 * - likes (`FavoriteIntentWriter`, `FavoriteOutboxProcessor`: star and unstar);
 * - playlist create, rename with tracks added and removed, delete (`PlaylistMetadataOutbox`);
 * - rating: INTEG-027's `aRatingSavedWhileTheDeliveryOfAnotherIsHeldReturnsAtOnceOnAnyServer` already is its lifecycle case.
 *
 * Evidence cases (the maintainer's list):
 * - `aRatingReplacedDuringItsDeliveryEndsAsTheLatestIntentWithOneRequestPerRevision`: replacement during an in-flight delivery;
 * - `aVisibilityChangeThenAPageLoadThenARenameEndsWithTheLastIntentOnTheServer` on the servers that keep
 *   `public`; `aRefusedVisibilityChangeIsNeverSentAgainAndTheLocalVisibilityIsRestored`: the refusal is made deterministic with
 *   the documented answer to a change of a playlist the server no longer has (Subsonic error 70), not with a permission;
 * - `changesSavedWhileTheServerIsUnreachableAreDeliveredOnceAfterTheRouteIsRestored`: recovery after reconnection;
 * - `aPodcastAddWhoseAnswerWasLostIsNeverSentAgain...` and `aPlaylistCreateWhoseAnswerWasLostIsNeverSentAgain...`: duplicate
 *   prevention for the non-idempotent kinds, with the route applying the write and handing the client a 500 (classified
 *   `uncertain`, which the outbox never resends blindly). A 502 to 504 WITHOUT a Subsonic envelope is `retry` for a write
 *   that may be repeated and `uncertain` for a new playlist and a play report
 *   (`aPlaylistCreateAnsweredWith502AfterItWasAppliedIsNeverSentAgain` and its companions); a podcast add is `uncertain`
 *   after 502 and 504.
 * - The permission refusal of a radio write (USER on Navidrome, Gonic and Ampache) is INTEG-027's first case and the device's
 *   E2E016 with `--role USER`; no other kind has a documented per-role permission in `ServerExpectations`, so none is invented.
 *
 * Questions and their answers (`...AnsweredLeaves...`): something is changed by another client (the raw client of the
 * same account) and on the phone, the app asks, the answer is given through the call the app's screen makes, and the
 * server is compared with what the phone shows; nothing may wait afterwards. Queue, songs of a playlist, name of a
 * playlist, share, radio station; each answer the app offers for it, on state set up again.
 *
 * Every object a case creates carries `it-i029-<random>` (or the playlist kit's tag), is looked up by it and is removed in
 * `finally`, so no case needs state another run could leave.
 */
@RunWith(AndroidJUnit4::class)
class INTEG029Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val kit = PlaylistKit(sut, live)

    @After
    fun removeWhatTheCasesCreated() {
        kit.cleanUp()
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private fun user(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    private fun admin(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.ADMIN)

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "i029-$name", expected = expected)
    }

    private fun measure(text: String) = println("INTEG-029 measure: ${sut.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    private fun unique(): String = "it-i029-" + UUID.randomUUID().toString().replace("-", "").take(10)

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        val envelope = response.body()!!.subsonicResponse
        assertEquals("status (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        return envelope
    }

    /** What the route has seen of the case's writes: requests are taken into this list, never lost between two counts. */
    private val seen = ArrayList<mockwebserver3.RecordedRequest>()

    private fun drain() {
        live.takeRequests()
        seen.clear()
    }

    private fun requestsOf(operation: String): Int {
        seen += live.takeRequests()
        return seen.count { it.requestUrl?.pathSegments?.lastOrNull() == operation }
    }

    private fun songsOfAlbum(client: Subsonic, name: String): List<Child> {
        scenario("getAlbumList2", "album-lookup", "the albums of the dataset by name")
        val albums = ok(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
            .filter { it.name == name }
        if (albums.isEmpty()) skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$name' is not on ${sut.name}: load the dataset (tools/api-compat)")
        return albums.flatMap {
            scenario("getAlbum", "songs-lookup", "the songs of a dataset album")
            ok(client.browsingClient.getAlbum(it.id!!)).album?.songs.orEmpty()
        }.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 }))
    }

    /** Songs of the dataset album INTEG-025 uses for its star, rating, play and bookmark cases (six songs on every server). */
    private fun harbourSongs(client: Subsonic): List<String> =
        songsOfAlbum(client, HARBOUR).map { it.id }.also {
            if (it.size < 6) skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$HARBOUR' has ${it.size} songs on ${sut.name}: load the dataset (tools/api-compat)")
        }

    private fun ratingOf(client: Subsonic, songId: String): Int {
        scenario("getSong", "rating-read", "the song with its userRating")
        return ok(client.browsingClient.getSong(songId)).song?.userRating ?: 0
    }

    // ---- bookmarks -------------------------------------------------------------------------------------------------

    private fun bookmarkOf(client: Subsonic, songId: String): Bookmark? {
        scenario("getBookmarks", "bookmark-read", "the bookmarks of the account")
        return ok(client.bookmarksClient.getBookmarks()).bookmarks?.bookmarks.orEmpty().filter { it.entry?.id == songId }
            .also { assertTrue("${it.size} bookmarks for one song", it.size <= 1) }.firstOrNull()
    }

    /** The bookmark of [songId] is back to [previous]: put again at its position, or deleted when there was none. */
    private fun restoreBookmark(client: Subsonic, songId: String, previous: Bookmark?) = runCatching {
        if (previous != null) client.bookmarksClient.createBookmark(songId, previous.position).execute()
        else if (bookmarkOf(client, songId) != null) client.bookmarksClient.deleteBookmark(songId).execute()
    }

    private fun resumePoint(h: OutboxLifecycleHarness, songId: String, position: Long, token: String) = Preferences.ResumePoint(
        id = songId, position = position, title = null, album = null, artist = null, albumId = null, coverArtId = null,
        type = "song", timestamp = System.currentTimeMillis(), durationMs = 0L, serverId = h.serverId, pending = true,
        uploadToken = token, bookmarkId = songId, libraryFingerprint = ServerIdentity.fingerprint(h.server),
    )

    /** The handlers of the bookmark kinds, over the harness; [acknowledged] collects the tokens of delivered positions. */
    private class Bookmarks(h: OutboxLifecycleHarness, point: Preferences.ResumePoint?, val acknowledged: MutableList<String?>, val invalidated: MutableList<String>) {
        val deletion = BookmarkDeletionOutbox(
            db = h.db, store = h.store, changes = h.changes, writer = h.writer::send,
            clearCompleted = { _, _, _, _ -> true }, readBookmarks = { null }, invalidateReads = { invalidated += it },
        )
        val position = BookmarkPositionOutbox(
            db = h.db, changes = h.changes, deletion = deletion, writer = h.writer::send, schedule = {},
            recover = { _, _ -> listOfNotNull(point) }, acknowledge = { _, p -> acknowledged += p.uploadToken },
        )
    }

    /**
     * A position saved on the phone (the point the player keeps, made durable in the outbox by `migrate`) is sent by the
     * production processor: one `createBookmark`, the server's bookmark of the song holds the position (within the second
     * every server keeps, as INTEG-025 asserts), the position row is gone and the saved point is acknowledged.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-002", "SUB-ID-001")
    fun aBookmarkPositionSavedOnThePhoneIsDeliveredAndTheServerHoldsIt() {
        sut.assumeOperationSupported("createBookmark")
        val client = live.client(user())
        val songId = harbourSongs(client)[3]
        val previous = bookmarkOf(client, songId)
        val position = 61_000L
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val bookmarks = Bookmarks(h, resumePoint(h, songId, position, "token-${unique()}"), mutableListOf(), mutableListOf())
                scenario("createBookmark", "outbox-position", "one createBookmark with the saved position, from the outbox")
                drain()
                assertTrue("the position was not made durable", runBlocking { bookmarks.position.migrate(h.serverId, h.epoch()) })
                assertEquals("rows after the save: ${h.describe(BookmarkPositionOutbox.KIND)}", 1, h.rows(BookmarkPositionOutbox.KIND).size)
                assertEquals("state after the save", OutboxProcessor.PENDING, h.rows(BookmarkPositionOutbox.KIND).single().state)
                h.deliver(h.processor(bookmarks.position, bookmarks.deletion))
                assertEquals("createBookmark requests", 1, requestsOf("createBookmark"))
                val stored = bookmarkOf(client, songId)
                assertNotNull("the server holds no bookmark of the song", stored)
                assertTrue("the position on the server is ${stored!!.position} for $position", stored.position in (position - 1_000)..position)
                assertEquals("rows left: ${h.describe(BookmarkPositionOutbox.KIND)}", 0, h.rows(BookmarkPositionOutbox.KIND).size)
                assertEquals("the saved point was acknowledged once", 1, bookmarks.acknowledged.size)
            } finally {
                live.clearFaults()
                restoreBookmark(client, songId, previous)
            }
        }
    }

    /**
     * A finished item's bookmark deletion (the durable tombstone) is sent as one `deleteBookmark`; the server no longer holds
     * the bookmark, the row is gone, and the older bookmark reads are invalidated when it is acknowledged.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-002", "SUB-ID-001")
    fun aBookmarkDeletionSavedOnThePhoneIsDeliveredAndTheServerNoLongerHoldsIt() {
        sut.assumeOperationSupported("deleteBookmark")
        val client = live.client(user())
        val songId = harbourSongs(client)[3]
        val previous = bookmarkOf(client, songId)
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                scenario("createBookmark", "deletion-setup", "a bookmark of the case on the server, made raw")
                ok(client.bookmarksClient.createBookmark(songId, 30_000L))
                assertNotNull("the setup bookmark is not on the server", bookmarkOf(client, songId))
                val bookmarks = Bookmarks(h, null, mutableListOf(), mutableListOf())
                drain()
                assertTrue("the deletion was not saved", runBlocking { bookmarks.deletion.complete(h.serverId, h.epoch(), songId, songId, "token-${unique()}") })
                assertEquals("rows after the save: ${h.describe(BookmarkDeletionOutbox.KIND)}", 1, h.rows(BookmarkDeletionOutbox.KIND).size)
                h.deliver(h.processor(bookmarks.deletion, bookmarks.position))
                assertEquals("deleteBookmark requests", 1, requestsOf("deleteBookmark"))
                assertEquals("the bookmark is still on the server", null, bookmarkOf(client, songId))
                assertEquals("rows left: ${h.describe(BookmarkDeletionOutbox.KIND)}", 0, h.rows(BookmarkDeletionOutbox.KIND).size)
                assertEquals("older reads invalidated once, for this server", listOf(h.serverId), bookmarks.invalidated)
            } finally {
                live.clearFaults()
                restoreBookmark(client, songId, previous)
            }
        }
    }

    // ---- shares ----------------------------------------------------------------------------------------------------

    private fun sharesOf(client: Subsonic): List<Share> {
        scenario("getShares", "share-read", "the shares of the account")
        return ok(client.sharingClient.getShares()).shares?.shares.orEmpty()
    }

    /**
     * Shares [itemId] raw as the account of the USER role, hands the share to [block] and always deletes it. A server with
     * sharing switched off (Ampache's `share` preference, Navidrome's `EnableSharing`) refuses: the case is then skipped as
     * `needs configuration`, as INTEG-026's share cases are.
     */
    private fun <T> withShare(client: Subsonic, itemId: String, description: String, block: (Share) -> T): T {
        sut.assumeOperationSupported("createShare")
        var shareId: String? = null
        try {
            scenario("createShare", "share-setup", "a share of a song of the case, made raw")
            val response = client.sharingClient.createShare(itemId, description, null).execute()
            val envelope = response.body()?.subsonicResponse
            if (!response.isSuccessful || envelope?.status != ResponseStatus.OK) {
                skip(SkipCategory.NEEDS_CONFIGURATION, "${sut.expectations.displayName} refuses createShare (HTTP ${response.code()}): sharing is switched off on this install")
            }
            val share = envelope!!.shares?.shares?.firstOrNull()
            shareId = share?.id
            assertNotNull("createShare answered ok without the created share", share)
            return block(share!!)
        } finally {
            try {
                for (leftover in sharesOf(client).filter { it.id == shareId || it.description?.startsWith(description) == true }) {
                    client.sharingClient.deleteShare(leftover.id!!).execute()
                }
            } catch (e: Exception) {
                measure("cleanup of the share failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * The description and the expiry of a share, edited on the phone, are sent as one `updateShare` by the production
     * outbox; the server's list shows both (the expiry within a day of the date asked, as INTEG-026 reads it), and the
     * `share-edit` row is gone (the confirmed marker the share list overlays with is left, by design).
     */
    @Test
    @SpecRequirement("SUB-SHARE-001")
    fun aShareEditIsDeliveredAndTheServerListsTheNewDescriptionAndExpiry() {
        sut.assumeOperationSupported("updateShare")
        val client = live.client(user())
        val songId = harbourSongs(client)[2]
        val description = unique()
        val updated = "$description-b"
        val expires = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            add(Calendar.DAY_OF_MONTH, 30)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        withShare(client, songId, description) { share ->
            OutboxLifecycleHarness.open(live, user()).use { h ->
                val edit = ShareMetadataOutbox(dao = h.db.outboxDao(), store = h.store, remote = h.factory, changes = h.changes, writer = h.writer)
                drain()
                assertTrue("the edit was not saved", runBlocking { edit.enqueue(h.serverId, h.epoch(), share.id!!, updated, expires) })
                assertEquals("rows after the save: ${h.describe(ShareRevocation.EDIT_KIND)}", 1, h.rows(ShareRevocation.EDIT_KIND).size)
                h.deliver(h.processor(edit))
                assertEquals("updateShare requests", 1, requestsOf("updateShare"))
                val listed = sharesOf(client).firstOrNull { it.id == share.id }
                assertNotNull("the share is not in the list after the edit", listed)
                assertEquals("description on the server", updated, listed!!.description)
                assertNotNull("expires is not sent after an edit that set it", listed.expires)
                assertTrue("expires is ${Math.abs(listed.expires!!.time - expires) / 3_600_000} hours from the date asked", Math.abs(listed.expires!!.time - expires) < TimeUnit.DAYS.toMillis(1))
                assertEquals("rows left: ${h.describe(ShareRevocation.EDIT_KIND)}", 0, h.rows(ShareRevocation.EDIT_KIND).size)
            }
        }
    }

    /** A share revoked on the phone is deleted by one `deleteShare`; the server's list no longer has it; the `share-revoke` row is gone. */
    @Test
    @SpecRequirement("SUB-SHARE-001")
    fun aShareRevocationIsDeliveredAndTheServerNoLongerListsTheShare() {
        sut.assumeOperationSupported("deleteShare")
        val client = live.client(user())
        val songId = harbourSongs(client)[2]
        withShare(client, songId, unique()) { share ->
            OutboxLifecycleHarness.open(live, user()).use { h ->
                val revocation = ShareRevocation(dao = h.db.outboxDao(), store = h.store, changes = h.changes, remote = h.factory, writeClient = h.writer)
                drain()
                assertTrue("the revocation was not saved", runBlocking { revocation.enqueue(h.serverId, h.epoch(), share.id!!) })
                assertEquals("rows after the save: ${h.describe(ShareRevocation.KIND)}", 1, h.rows(ShareRevocation.KIND).size)
                h.deliver(h.processor(revocation))
                assertEquals("deleteShare requests", 1, requestsOf("deleteShare"))
                assertFalse("the share is still listed", sharesOf(client).any { it.id == share.id })
                assertEquals("rows left: ${h.describe(ShareRevocation.KIND)}", 0, h.rows(ShareRevocation.KIND).size)
            }
        }
    }

    // ---- podcasts --------------------------------------------------------------------------------------------------

    private fun channelsOf(client: Subsonic, includeEpisodes: Boolean = false, id: String? = null): List<PodcastChannel> {
        scenario("getPodcasts", "podcast-read", "the channels of the server, with their episodes when asked")
        return ok(client.podcastClient.getPodcasts(includeEpisodes, id)).podcasts?.channels.orEmpty()
    }

    /** Ampache refuses a feed on a private address (UrlValidator, no setting): the local feed can never be added there. */
    private fun requireFeedCanBeAdded() {
        if (sut.name == "ampache") {
            skip(SkipCategory.NEEDS_CONFIGURATION, "Ampache refuses podcast feeds on private addresses (UrlValidator, error 0, no setting): the local feed cannot be added; INTEG-026 skips its podcast cases the same way")
        }
    }

    /** The channel a feed made: the one with the feed's own address, or (LMS shows the web site's) the one new channel with the feed's title. */
    private fun channelOfFeed(client: Subsonic, feed: String, before: Set<String>): PodcastChannel? {
        val now = channelsOf(client)
        return now.firstOrNull { it.url == feed } ?: now.filter { it.id !in before && it.title == FEED_TITLE }.singleOrNull()
    }

    private fun channelsOfFeed(client: Subsonic, feed: String, before: Set<String>): List<PodcastChannel> =
        channelsOf(client).filter { it.url == feed || (it.id !in before && it.title == FEED_TITLE) }

    private fun removeChannelsOfFeed(client: Subsonic, feed: String, before: Set<String>) {
        try {
            for (leftover in channelsOfFeed(client, feed, before)) client.podcastClient.deletePodcastChannel(leftover.id!!).execute()
        } catch (e: Exception) {
            measure("cleanup of the podcast channel failed: ${e.javaClass.simpleName}")
        }
    }

    private fun poll(h: OutboxLifecycleHarness, what: String, seconds: Long, condition: () -> Boolean) = h.await(what, seconds, condition)

    /** The raw create of a channel of the local feed, as the administrator, for the cases that start from a channel on the server. */
    private fun createChannelRaw(client: Subsonic, feed: String) {
        scenario("createPodcastChannel", "podcast-setup", "a channel of the local feed, made raw")
        val response = client.podcastClient.createPodcastChannel(feed).execute()
        val envelope = response.body()?.subsonicResponse
        if (!response.isSuccessful || envelope?.status != ResponseStatus.OK) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "${sut.expectations.displayName} refuses a channel from the administrator (HTTP ${response.code()}, error ${envelope?.error?.code}): init.sh sets up no podcast catalogue or permission")
        }
    }

    /**
     * A channel added on the phone is created by one `createPodcastChannel` of the production outbox (the administrator's
     * account: podcast management is an administrator's right, INTEG-026), the server lists the channel, and the
     * `podcast-action` row is gone; the removal of that channel is then one `deletePodcastChannel`, after which the server no
     * longer lists it.
     */
    @Test
    @SpecRequirement("SUB-POD-001")
    fun aPodcastChannelIsAddedAndThenRemovedThroughTheOutboxAndTheServerHoldsEachStep() {
        sut.assumeOperationSupported("createPodcastChannel")
        sut.assumeOperationSupported("deletePodcastChannel")
        requireFeedCanBeAdded()
        val client = live.client(admin())
        val feed = "$FEED_URL?run=${unique()}"
        val before = channelsOf(client).mapNotNull { it.id }.toSet()
        OutboxLifecycleHarness.open(live, admin()).use { h ->
            try {
                val outbox = PodcastOutbox(dao = h.db.outboxDao(), store = h.store, remote = h.factory, writer = h.writer)
                val processor = h.processor(outbox)
                drain()
                assertTrue("the add was not saved", runBlocking { outbox.add(h.serverId, h.epoch(), feed) })
                assertEquals("rows after the save: ${h.describe(PodcastOutbox.KIND)}", 1, h.rows(PodcastOutbox.KIND).size)
                h.deliver(processor)
                assertEquals("createPodcastChannel requests", 1, requestsOf("createPodcastChannel"))
                var channel: PodcastChannel? = null
                poll(h, "the channel in the server's list", 60) { channelOfFeed(client, feed, before).also { channel = it } != null }
                assertEquals("rows left after the add: ${h.describe(PodcastOutbox.KIND)}", 0, h.rows(PodcastOutbox.KIND).size)

                assertTrue("the removal was not saved", runBlocking { outbox.removeChannel(h.serverId, h.epoch(), channel!!.id!!) })
                h.deliver(processor)
                assertEquals("deletePodcastChannel requests", 1, requestsOf("deletePodcastChannel"))
                poll(h, "the channel to be gone from the server's list", 30) { channelsOfFeed(client, feed, before).isEmpty() }
                assertEquals("rows left after the removal: ${h.describe(PodcastOutbox.KIND)}", 0, h.rows(PodcastOutbox.KIND).size)
            } finally {
                live.clearFaults()
                removeChannelsOfFeed(client, feed, before)
            }
        }
    }

    /**
     * An episode removed on the phone is deleted by one `deletePodcastEpisode`; the channel's episode list on the server no
     * longer has it (or lists it as `deleted`) and still has the others; the row is gone. Not on Nextcloud Music (the matrix has no
     * `deletePodcastEpisode` there: `unsupported`).
     */
    @Test
    @SpecRequirement("SUB-POD-001")
    fun aPodcastEpisodeRemovalIsDeliveredAndTheServerNoLongerListsTheEpisode() {
        sut.assumeOperationSupported("createPodcastChannel")
        sut.assumeOperationSupported("deletePodcastEpisode")
        requireFeedCanBeAdded()
        val client = live.client(admin())
        val feed = "$FEED_URL?run=${unique()}"
        val before = channelsOf(client).mapNotNull { it.id }.toSet()
        OutboxLifecycleHarness.open(live, admin()).use { h ->
            try {
                createChannelRaw(client, feed)
                var channel: PodcastChannel? = null
                poll(h, "the channel in the server's list", 60) { channelOfFeed(client, feed, before).also { channel = it } != null }
                val channelId = channel!!.id!!
                fun episodes() = channelsOf(client, includeEpisodes = true, id = channelId).let { page ->
                    (page.firstOrNull { it.id == channelId } ?: page.firstOrNull())?.episodes.orEmpty()
                }
                poll(h, "the episodes of the feed", 90) { episodes().size >= FEED_EPISODES.size }
                val target = episodes().first { it.title == FEED_EPISODES.first() }.id!!
                val outbox = PodcastOutbox(dao = h.db.outboxDao(), store = h.store, remote = h.factory, writer = h.writer)
                drain()
                assertTrue("the removal was not saved", runBlocking { outbox.removeEpisode(h.serverId, h.epoch(), channelId, target) })
                h.deliver(h.processor(outbox))
                assertEquals("deletePodcastEpisode requests", 1, requestsOf("deletePodcastEpisode"))
                // Gonic and LMS keep a deleted episode in the list with the status `deleted` (INTEG-026 reads it so): that is removed.
                fun removed() = episodes().none { it.id == target && !it.status.equals("deleted", ignoreCase = true) }
                poll(h, "the episode to be gone from the channel (or listed as deleted)", 30) { removed() }
                assertTrue("the other episodes are gone too", episodes().count { !it.status.equals("deleted", ignoreCase = true) } >= FEED_EPISODES.size - 1)
                assertEquals("rows left: ${h.describe(PodcastOutbox.KIND)}", 0, h.rows(PodcastOutbox.KIND).size)
            } finally {
                live.clearFaults()
                removeChannelsOfFeed(client, feed, before)
            }
        }
    }

    /**
     * Duplicate prevention for a non-idempotent kind. The route forwards the add (the server applies it) and hands the client a
     * 500 without an envelope: the answer is `uncertain` and the outbox never resends a create blindly. After a second pass
     * (which may reconcile it from a fresh channel list, or leave it `uncertain` where the list cannot prove it: LMS shows
     * the web site's address, not the feed's) the route has seen exactly one `createPodcastChannel` and the server holds
     * exactly one channel of the feed.
     */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-ERR-001")
    fun aPodcastAddWhoseAnswerWasLostIsNeverSentAgainAndTheServerHoldsOneChannel() {
        sut.assumeOperationSupported("createPodcastChannel")
        sut.assumeOperationSupported("deletePodcastChannel")
        requireFeedCanBeAdded()
        val client = live.client(admin())
        val feed = "$FEED_URL?run=${unique()}"
        val before = channelsOf(client).mapNotNull { it.id }.toSet()
        OutboxLifecycleHarness.open(live, admin()).use { h ->
            try {
                val outbox = PodcastOutbox(dao = h.db.outboxDao(), store = h.store, remote = h.factory, writer = h.writer)
                val processor = h.processor(outbox)
                drain()
                live.replaceAnswers(setOf("createPodcastChannel"), times = 1, status = 500)
                assertTrue("the add was not saved", runBlocking { outbox.add(h.serverId, h.epoch(), feed) })
                h.deliver(processor)
                assertEquals("answers replaced", 1, live.replacedAnswers)
                val afterLoss = h.rows(PodcastOutbox.KIND).singleOrNull()
                assertNotNull("the add left no row after a lost answer: it was taken as delivered", afterLoss)
                assertEquals("state after a lost answer", OutboxProcessor.UNCERTAIN, afterLoss!!.state)
                poll(h, "the channel in the server's list", 60) { channelOfFeed(client, feed, before) != null }

                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver(processor)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver(processor)
                assertEquals("createPodcastChannel requests over the three passes", 1, requestsOf("createPodcastChannel"))
                assertEquals("channels of the feed on the server", 1, channelsOfFeed(client, feed, before).size)
                val after = h.rows(PodcastOutbox.KIND).singleOrNull()
                measure("a podcast add whose answer was lost: ${after?.state ?: "reconciled, row acknowledged"}")
                assertTrue("state after the reconciling passes: ${after?.state}", after == null || after.state == OutboxProcessor.UNCERTAIN)
            } finally {
                live.clearFaults()
                removeChannelsOfFeed(client, feed, before)
            }
        }
    }

    /**
     * A gateway timeout after the add was applied: the route forwards the add (the server applies it) and hands the client a
     * 504 without a Subsonic body. The add is `uncertain`, never sent again, and the fresh channel list settles it: where the
     * list shows the feed's own address exactly once (and an address for every channel) the row is confirmed and gone; where
     * it cannot prove the add (LMS shows the web site's address, not the feed's) the row stays `uncertain`. Either way the
     * route saw one request and the server holds one channel of the feed.
     */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-ERR-001")
    fun aPodcastAddAnsweredWith504AfterItWasAppliedIsNeverSentAgainAndTheServerHoldsOneChannel() = addAnsweredWithAGatewayError(504)

    /** The same with a 502 (a reverse proxy that lost the upstream's answer): the same outcome as [aPodcastAddAnsweredWith504AfterItWasAppliedIsNeverSentAgainAndTheServerHoldsOneChannel]. */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-ERR-001")
    fun aPodcastAddAnsweredWith502AfterItWasAppliedIsNeverSentAgainAndTheServerHoldsOneChannel() = addAnsweredWithAGatewayError(502)

    private fun addAnsweredWithAGatewayError(status: Int) {
        sut.assumeOperationSupported("createPodcastChannel")
        sut.assumeOperationSupported("deletePodcastChannel")
        requireFeedCanBeAdded()
        val client = live.client(admin())
        val feed = "$FEED_URL?run=${unique()}"
        val before = channelsOf(client).mapNotNull { it.id }.toSet()
        OutboxLifecycleHarness.open(live, admin()).use { h ->
            try {
                val outbox = PodcastOutbox(dao = h.db.outboxDao(), store = h.store, remote = h.factory, writer = h.writer)
                val processor = h.processor(outbox)
                drain()
                live.replaceAnswers(setOf("createPodcastChannel"), times = 1, status = status)
                assertTrue("the add was not saved", runBlocking { outbox.add(h.serverId, h.epoch(), feed) })
                h.deliver(processor)
                assertEquals("answers replaced", 1, live.replacedAnswers)
                val afterGateway = h.rows(PodcastOutbox.KIND).singleOrNull()
                assertNotNull("the add left no row after a $status: it was taken as delivered", afterGateway)
                assertEquals("state after a $status", OutboxProcessor.UNCERTAIN, afterGateway!!.state)
                poll(h, "the channel in the server's list", 60) { channelOfFeed(client, feed, before) != null }

                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver(processor)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver(processor)
                assertEquals("createPodcastChannel requests over the passes", 1, requestsOf("createPodcastChannel"))
                assertEquals("channels of the feed on the server", 1, channelsOfFeed(client, feed, before).size)
                val listed = channelsOf(client)
                val provable = listed.none { it.url.isNullOrBlank() } && listed.count { it.url == feed } == 1
                val after = h.rows(PodcastOutbox.KIND).singleOrNull()
                measure("a podcast add answered with $status after it was applied: ${after?.state ?: "confirmed by the fresh list, row acknowledged"}; the list proves it: $provable")
                if (provable) {
                    assertNull("the fresh list shows the feed once: the add is confirmed, the row gone (state ${after?.state})", after)
                } else {
                    assertNotNull("the list cannot prove the add: the row stays", after)
                    assertEquals("state when the list cannot prove the add", OutboxProcessor.UNCERTAIN, after!!.state)
                }
            } finally {
                live.clearFaults()
                removeChannelsOfFeed(client, feed, before)
            }
        }
    }

    // ---- plays and the play queue ----------------------------------------------------------------------------------

    /** Ampache stores `current` of a queue save only some time after the previous save, and ignores a scrobble just after one (INTEG-025). */
    private fun settleAfterQueueSaveOnAmpache() {
        if (sut.name == "ampache") Thread.sleep(AMPACHE_GAP_MS)
    }

    private fun playCountOf(client: Subsonic, songId: String): Long {
        scenario("getSong", "play-count", "the song with its playCount")
        return ok(client.browsingClient.getSong(songId)).song?.playCount ?: 0L
    }

    /**
     * A completed play is sent by the production outbox as one `scrobble` with `submission=true` and the time it was listened
     * to: the song's play count on the server rises by one, the row is gone. The song is the first of a small album that
     * INTEG-025 does not play (Ampache ignores a play of the song the client played last); another song is played just
     * before it ([playBefore]), at a time in the case's own slot ([playTimeInSlot]).
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun aPlayReportIsDeliveredOnceAndTheServerCountsIt() {
        sut.assumeOperationSupported("scrobble")
        val client = live.client(user())
        val songId = songsOfAlbum(client, PLAY_ALBUM).first().id
        val other = harbourSongs(client)[0]
        settleAfterQueueSaveOnAmpache()
        OutboxLifecycleHarness.open(live, user()).use { h ->
            val outbox = PlayReportOutbox(db = h.db, store = h.store, changes = h.changes, writer = h.writer::send, enabled = { true }, schedule = {})
            val playedAt = playTimeInSlot(5)
            playBefore(h, other, playedAt)
            val before = playCountOf(client, songId)
            drain()
            assertTrue("the play was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), songId, playedAt) })
            assertEquals("rows after the save: ${h.describe(PlayReportOutbox.KIND)}", 1, h.rows(PlayReportOutbox.KIND).size)
            h.deliver(h.processor(outbox))
            assertEquals("scrobble requests", 1, requestsOf("scrobble"))
            assertEquals("play count on the server", before + 1, playCountOf(client, songId))
            assertEquals("rows left: ${h.describe(PlayReportOutbox.KIND)}", 0, h.rows(PlayReportOutbox.KIND).size)
        }
    }

    /**
     * A gateway error after the server counted the play: the route forwards the report and hands the client a 502, 503 or
     * 504 without a Subsonic body. The report is never sent again, neither by a later pass nor by a new outbox over the
     * same saved rows, and the play count read from the server has risen by one.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ERR-001")
    fun aPlayReportAnsweredWith502AfterItWasAppliedIsCountedOnce() = playAnsweredWithAGatewayError(502, song = 1, slot = 1)

    /** As [aPlayReportAnsweredWith502AfterItWasAppliedIsCountedOnce]. */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ERR-001")
    fun aPlayReportAnsweredWith503AfterItWasAppliedIsCountedOnce() = playAnsweredWithAGatewayError(503, song = 2, slot = 2)

    /** As [aPlayReportAnsweredWith502AfterItWasAppliedIsCountedOnce]. */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ERR-001")
    fun aPlayReportAnsweredWith504AfterItWasAppliedIsCountedOnce() = playAnsweredWithAGatewayError(504, song = 3, slot = 3)

    private fun playReportOutbox(h: OutboxLifecycleHarness) =
        PlayReportOutbox(db = h.db, store = h.store, changes = h.changes, writer = h.writer::send, enabled = { true }, schedule = {})

    private fun savePlay(h: OutboxLifecycleHarness, songId: String, playedAt: Long) =
        assertTrue("the play was not saved", runBlocking { playReportOutbox(h).enqueue(h.serverId, h.epoch(), songId, playedAt) })

    /**
     * The time a play case reports the song as listened to: a random second in the case's own slot of 30 days in the past.
     * Ampache counts a play only when the account's last play up to that time is of another song and some seconds older.
     * A time close to another play, of another case or of an earlier run on the same server, would make the result depend
     * on what ran before and how fast.
     */
    private fun playTimeInSlot(slot: Int): Long =
        (System.currentTimeMillis() / 1000 - slot * SLOT_SECONDS + Random.nextLong(SLOT_SECONDS - SECONDS_PER_DAY)) * 1000

    /** Another song, played a minute before [playedAt], so that the account's last play until then is not the case's song. */
    private fun playBefore(h: OutboxLifecycleHarness, songId: String, playedAt: Long) {
        savePlay(h, songId, playedAt - 60_000)
        h.deliver(h.processor(playReportOutbox(h)))
        assertEquals("rows left by the earlier play: ${h.describe(PlayReportOutbox.KIND)}", 0, h.rows(PlayReportOutbox.KIND).size)
    }

    private fun playAnsweredWithAGatewayError(status: Int, song: Int, slot: Int) {
        sut.assumeOperationSupported("scrobble")
        val client = live.client(user())
        val songs = harbourSongs(client)
        settleAfterQueueSaveOnAmpache()
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val playedAt = playTimeInSlot(slot)
                playBefore(h, songs[0], playedAt)
                val before = playCountOf(client, songs[song])
                drain()
                live.replaceAnswers(setOf("scrobble"), times = 1, status = status)
                savePlay(h, songs[song], playedAt)
                h.deliver(h.processor(playReportOutbox(h)))
                assertEquals("answers replaced", 1, live.replacedAnswers)
                val row = h.rows(PlayReportOutbox.KIND).singleOrNull()
                assertNotNull("the report left no row after a $status: it was taken as delivered", row)
                assertEquals("state after a $status", OutboxProcessor.UNCERTAIN, row!!.state)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver(h.processor(playReportOutbox(h)))
                h.clock.advance(3_600_000L)
                h.deliver(h.processor(playReportOutbox(h)))
                assertEquals("scrobble requests over the passes", 1, requestsOf("scrobble"))
                assertEquals("play count on the server", before + 1, playCountOf(client, songs[song]))
                assertEquals("the row changed on a later pass", row, h.rows(PlayReportOutbox.KIND).singleOrNull())
            } finally {
                live.clearFaults()
            }
        }
    }

    /**
     * A server that is down behind a proxy, which answers 502 to everything: passes send no report and keep the play.
     * When the server is back the play is reported once and counted once.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ERR-001")
    fun aPlayWaitsWhileTheServerIsDownBehindAProxyAndIsCountedOnceWhenItIsBack() {
        sut.assumeOperationSupported("scrobble")
        val client = live.client(user())
        val songs = harbourSongs(client)
        settleAfterQueueSaveOnAmpache()
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val playedAt = playTimeInSlot(4)
                playBefore(h, songs[0], playedAt)
                val before = playCountOf(client, songs[4])
                drain()
                live.answerWith(setOf("ping", "scrobble"), 502, "text/html", "<html>bad gateway</html>")
                savePlay(h, songs[4], playedAt)
                repeat(3) {
                    h.deliver(h.processor(playReportOutbox(h)))
                    h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                }
                assertEquals("checks during the outage", 3, requestsOf("ping"))
                assertEquals("scrobble requests during the outage", 0, requestsOf("scrobble"))
                assertEquals("state during the outage", OutboxProcessor.RETRY, h.rows(PlayReportOutbox.KIND).single().state)
                live.clearFaults()
                h.deliver(h.processor(playReportOutbox(h)))
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver(h.processor(playReportOutbox(h)))
                assertEquals("rows left: ${h.describe(PlayReportOutbox.KIND)}", 0, h.rows(PlayReportOutbox.KIND).size)
                assertEquals("scrobble requests after the server is back", 1, requestsOf("scrobble"))
                assertEquals("play count on the server", before + 1, playCountOf(client, songs[4]))
            } finally {
                live.clearFaults()
            }
        }
    }

    /**
     * A queue snapshot saved on the phone is compared with the server's queue, written by one `savePlayQueue`, read back
     * and verified by the production outbox; the row is acknowledged and the server holds the saved queue. LMS keeps neither the
     * entry order nor the position and names another entry as `current` (matrix Q-04; INTEG-025's `orderKept`): the
     * outbox's read-back cannot match there and the row ends `conflict` (the person's "Keep this device's queue / Use the
     * server's" choice), never a silent success. That documented limitation is what is asserted on LMS: one save, the
     * server holds the saved songs, the row is `conflict`.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-ID-001")
    fun aQueueSnapshotIsDeliveredAndTheServerHoldsTheSavedQueue() {
        sut.assumeOperationSupported("savePlayQueue")
        val client = live.client(user())
        val songs = songsOfAlbum(client, QUEUE_ALBUM).map { it.id }
        assertTrue("the album $QUEUE_ALBUM has ${songs.size} songs on ${sut.name}", songs.size >= 4)
        val saved = songs.take(3)
        val desired = QueueSnapshot(saved, current = saved[1], position = 12_000L)
        scenario("getPlayQueue", "queue-before", "the saved queue before the case")
        val previous = ok(client.bookmarksClient.getPlayQueue()).playQueue
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                settleAfterQueueSaveOnAmpache()
                val outbox = QueueSnapshotOutbox(h.db, h.changes, QueueSnapshotReader(h.factory), h.writer, {}, { true })
                drain()
                assertTrue("the snapshot was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), desired) })
                h.deliver(h.processor(outbox))
                assertEquals("savePlayQueue requests", 1, requestsOf("savePlayQueue"))
                scenario("getPlayQueue", "queue-after", "the queue the outbox saved")
                val back = ok(client.bookmarksClient.getPlayQueue()).playQueue
                assertNotNull("getPlayQueue gave no queue after the delivery", back)
                val backIds = back!!.entries.orEmpty().map { it.id }
                assertEquals("the saved songs on the server", saved.toSet(), backIds.toSet())
                val row = h.rows(QueueSnapshotOutbox.KIND).singleOrNull()
                if (sut.name == "lms") {
                    assertNotNull("LMS cannot read the order back, yet the row was acknowledged", row)
                    assertEquals("state of the row on a server that keeps neither order nor position", "conflict", row!!.state)
                } else {
                    assertEquals("the order on the server", saved, backIds)
                    assertEquals("current on the server", saved[1], back.current)
                    assertTrue("position on the server is ${back.position}", (back.position ?: -1L) in 11_000L..12_000L)
                    assertEquals("rows left: ${h.describe(QueueSnapshotOutbox.KIND)}", 0, h.rows(QueueSnapshotOutbox.KIND).size)
                }
            } finally {
                live.clearFaults()
                runCatching {
                    settleAfterQueueSaveOnAmpache()
                    val ids = previous?.entries.orEmpty().map { it.id }
                    client.bookmarksClient.savePlayQueue(ids, previous?.current?.takeIf { ids.isNotEmpty() }, previous?.position ?: 0L).execute()
                }
            }
        }
    }

    /**
     * The queue edited after it reached the server, as the phone edits it while paused: the rows and the outbox entry are
     * written together and the server then holds the edited queue. On LMS the first save already ends in the question
     * (see above), which the edit leaves open: nothing more is written.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun anEditOfAQueueAlreadyOnTheServerReachesIt() = withSavedQueue { client, h, outbox, songs ->
        deliver(h, outbox, listOf(songs[0], songs[1], songs[2]), current = 1, edit = false)
        deliver(h, outbox, listOf(songs[0], songs[1], songs[2], songs[3]), current = 1)
        val back = serverQueue(client, "queue-after-edit")
        val row = h.rows(QueueSnapshotOutbox.KIND).singleOrNull()
        if (sut.name == "lms") {
            assertEquals("state of the row", "conflict", row?.state)
            assertEquals("the songs of the first save", songs.take(3).toSet(), back.entries.orEmpty().map { it.id }.toSet())
        } else {
            assertEquals("the edited queue on the server", songs.take(4), back.entries.orEmpty().map { it.id })
            assertEquals("current on the server", songs[1], back.current)
            assertEquals("rows left: ${h.describe(QueueSnapshotOutbox.KIND)}", null, row)
        }
    }

    /** A song that is in the queue twice stays twice, in its places; LMS keeps one of the two and ends in the question. */
    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-ID-001")
    fun aSongTwiceInTheQueueIsKeptTwiceByTheServer() = withSavedQueue { client, h, outbox, songs ->
        val queue = listOf(songs[0], songs[1], songs[0], songs[2])
        deliver(h, outbox, queue, current = 1, edit = false)
        val back = serverQueue(client, "queue-with-a-repeat")
        val row = h.rows(QueueSnapshotOutbox.KIND).singleOrNull()
        if (sut.name == "lms") {
            assertEquals("state of the row", "conflict", row?.state)
            assertEquals("each song once", queue.toSet(), back.entries.orEmpty().map { it.id }.toSet())
        } else {
            assertEquals("order and number on the server", queue, back.entries.orEmpty().map { it.id })
            assertEquals("current on the server", songs[1], back.current)
            assertEquals("rows left: ${h.describe(QueueSnapshotOutbox.KIND)}", null, row)
        }
    }

    /** A queue changed by another client is not overwritten by an edit made on the phone: the person is asked. */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aQueueChangedByAnotherClientIsNotOverwrittenByAnEdit() = withSavedQueue { client, h, outbox, songs ->
        deliver(h, outbox, listOf(songs[0], songs[1], songs[2]), current = 1, edit = false)
        settleAfterQueueSaveOnAmpache()
        scenario("savePlayQueue", "queue-other-client", "another client saves its queue")
        client.bookmarksClient.savePlayQueue(listOf(songs[3], songs[2]), songs[3], 0L).execute()
        val other = serverQueue(client, "queue-of-the-other-client").entries.orEmpty().map { it.id }
        deliver(h, outbox, listOf(songs[0], songs[1]), current = 0)
        assertEquals("state of the row", "conflict", h.rows(QueueSnapshotOutbox.KIND).singleOrNull()?.state)
        assertEquals("the server keeps the other client's queue", other,
            serverQueue(client, "queue-after-the-refused-edit").entries.orEmpty().map { it.id })
    }

    /**
     * A queue left at position 0, as after "Next" while paused. A server may leave that position out of its answer:
     * the save is confirmed all the same and the next one goes through. LMS ends in the question at its first save.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aQueueAtPositionZeroIsConfirmedAndTheNextSaveGoesThrough() = withSavedQueue { client, h, outbox, songs ->
        val queue = songs.take(3)
        deliver(h, outbox, queue, current = 1, edit = false)
        deliver(h, outbox, queue, current = 2, position = 0)
        val atStart = serverQueue(client, "queue-at-position-zero")
        val row = h.rows(QueueSnapshotOutbox.KIND).singleOrNull()
        if (sut.name == "lms") {
            assertEquals("state of the row", "conflict", row?.state)
            assertEquals("the songs of the first save", queue.toSet(), atStart.entries.orEmpty().map { it.id }.toSet())
        } else {
            assertEquals("rows left: ${h.describe(QueueSnapshotOutbox.KIND)}", null, row)
            assertEquals("current on the server", queue[2], atStart.current)
            assertEquals("position on the server", 0L, atStart.position ?: 0L)
            deliver(h, outbox, queue, current = 0)
            assertEquals("current after the next save", queue[0], serverQueue(client, "queue-after-position-zero").current)
            assertEquals("rows left: ${h.describe(QueueSnapshotOutbox.KIND)}", null, h.rows(QueueSnapshotOutbox.KIND).singleOrNull())
        }
    }

    private fun serverQueue(client: Subsonic, name: String): PlayQueue {
        scenario("getPlayQueue", name, "the saved queue of the account")
        return ok(client.bookmarksClient.getPlayQueue()).playQueue ?: error("getPlayQueue gave no queue")
    }

    /**
     * The phone's saved queue becomes [ids] in one write with its entry, then the outbox runs. [edit] is false for the
     * first save, the one playback makes: an edit writes no entry before it.
     */
    private fun deliver(h: OutboxLifecycleHarness, outbox: QueueSnapshotOutbox, ids: List<String>, current: Int,
        edit: Boolean = true, position: Long = 12_000) {
        settleAfterQueueSaveOnAmpache()
        val rows = ids.mapIndexed { i, id -> Queue(id, i, if (i == current) 1 else 0, if (i == current) position else 0, null, h.serverId) }
        drain()
        runBlocking {
            outbox.save(h.serverId, h.epoch(), edit) {
                h.db.queueDao().replaceQueue(h.serverId, rows)
                SavedQueueRows.snapshot(rows)
            }
        }
        h.deliver(h.processor(outbox))
    }

    /** Runs [case] with the queue outbox and four songs, and puts the account's earlier queue back. */
    private fun withSavedQueue(case: (Subsonic, OutboxLifecycleHarness, QueueSnapshotOutbox, List<String>) -> Unit) {
        sut.assumeOperationSupported("savePlayQueue")
        val client = live.client(user())
        val songs = songsOfAlbum(client, QUEUE_ALBUM).map { it.id }
        assertTrue("the album $QUEUE_ALBUM has ${songs.size} songs on ${sut.name}", songs.size >= 4)
        scenario("getPlayQueue", "queue-before", "the saved queue before the case")
        val previous = ok(client.bookmarksClient.getPlayQueue()).playQueue
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                case(client, h, QueueSnapshotOutbox(h.db, h.changes, QueueSnapshotReader(h.factory), h.writer, {}, { true }), songs)
            } finally {
                live.clearFaults()
                runCatching {
                    settleAfterQueueSaveOnAmpache()
                    val ids = previous?.entries.orEmpty().map { it.id }
                    client.bookmarksClient.savePlayQueue(ids, previous?.current?.takeIf { ids.isNotEmpty() }, previous?.position ?: 0L).execute()
                }
            }
        }
    }

    // ---- questions and their answers -------------------------------------------------------------------------------

    /** The list of waiting changes, as the app's screen reads it. */
    private fun waiting(db: AppDatabase, serverId: String): List<PendingChange> = runBlocking { UnsentChangesList({ db }).list(serverId) }

    private fun asked(db: AppDatabase, serverId: String) = waiting(db, serverId).map { it.kind to it.state }

    /**
     * The queue was changed by another client, then on the phone: the person is asked. "Keep this device" ends with the
     * phone's queue on the server, sent once. "Keep server copy" leaves what plays on the phone as it is, by design
     * (BS-000-411), so "equal" means there: the queue that the app now holds as the server's is the one a new read of the
     * server gives, the answer sends no `savePlayQueue`, the phone's saved queue is untouched and nothing waits. LMS
     * keeps neither order nor position: its first save already ends in the question, only "Keep server copy" is answered
     * there and the queues are compared as sets of songs.
     *
     * Observed are the saved rows of the phone, the requests of the app and the server's answer. No player runs here: that
     * the music goes on is not shown.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aQueueQuestionAnsweredLeavesTheServerAsAnsweredAndNothingWaiting() {
        val inOrder = sut.name != "lms"
        for (keepDevice in if (inOrder) listOf(true, false) else listOf(false)) withSavedQueue { client, h, outbox, songs ->
            val answer = if (keepDevice) "keep this device" else "keep server copy"
            fun phoneRows() = h.db.queueDao().getAllSimple(h.serverId).map { Triple(it.id, it.lastPlay, it.playingChanged) }
            deliver(h, outbox, songs.take(3), current = 1, edit = false)
            if (inOrder) {
                assertEquals("$answer: rows left by the first save: ${h.describe(QueueSnapshotOutbox.KIND)}", 0, h.rows(QueueSnapshotOutbox.KIND).size)
                settleAfterQueueSaveOnAmpache()
                scenario("savePlayQueue", "answer-other-client", "another client saves its queue")
                ok(client.bookmarksClient.savePlayQueue(listOf(songs[3], songs[2]), songs[3], 5_000L))
                deliver(h, outbox, listOf(songs[0], songs[1]), current = 0)
            }
            assertEquals("$answer: the question", listOf(PendingChangeKind.QUEUE to PendingChangeState.CONFLICT), asked(h.db, h.serverId))
            val held = serverQueue(client, "queue-while-asked")
            val heldIds = held.entries.orEmpty().map { it.id }
            if (inOrder) assertEquals("$answer: the server keeps the other client's queue", listOf(songs[3], songs[2]), heldIds)
            val before = phoneRows()

            val row = h.rows(QueueSnapshotOutbox.KIND).single()
            drain()
            assertTrue("$answer: the answer was not carried out", runBlocking { outbox.resolve(h.serverId, h.epoch(), row.revision, keepDevice) })
            settleAfterQueueSaveOnAmpache()
            h.deliver(h.processor(outbox))
            assertEquals("$answer: savePlayQueue requests after the answer", if (keepDevice) 1 else 0, requestsOf("savePlayQueue"))

            val after = serverQueue(client, "queue-after-the-answer")
            val afterIds = after.entries.orEmpty().map { it.id }
            assertEquals("$answer: the phone's own queue", before, phoneRows())
            assertEquals("$answer: waiting", emptyList<PendingChange>(), waiting(h.db, h.serverId))
            assertEquals("$answer: rows left: ${h.describe(QueueSnapshotOutbox.KIND)}", 0, h.rows(QueueSnapshotOutbox.KIND).size)
            if (keepDevice) {
                val shown = SavedQueueRows.snapshot(h.db.queueDao().getAllSimple(h.serverId))!!
                assertEquals("$answer: songs on the server", shown.ids, afterIds)
                assertEquals("$answer: current on the server", shown.current, after.current)
                val position = shown.position!!
                assertTrue("$answer: position on the server is ${after.position} for $position", (after.position ?: 0L) in (position - 1_000)..position)
            } else {
                val held2 = runBlocking { h.db.outboxDao().get(h.serverId, QueueSnapshotOutbox.BASELINE) }
                assertNotNull("$answer: the app holds no queue of the server", held2)
                val baseline = Gson().fromJson(held2!!.payload, QueueSnapshot::class.java)
                if (inOrder) {
                    assertEquals("$answer: the server's queue changed", heldIds, afterIds)
                    assertEquals("$answer: the server's current changed", held.current, after.current)
                    assertEquals("$answer: the server's position changed", held.position ?: 0L, after.position ?: 0L)
                    assertEquals("$answer: songs the app holds for the server", afterIds, baseline.ids)
                    assertEquals("$answer: current the app holds for the server", after.current, baseline.current)
                    assertEquals("$answer: position the app holds for the server", after.position ?: 0L, baseline.position ?: 0L)
                } else {
                    assertEquals("$answer: the server's songs", songs.take(3).toSet(), afterIds.toSet())
                    assertEquals("$answer: songs the app holds for the server", afterIds.toSet(), baseline.ids.toSet())
                }
            }
        }
    }

    /** What the app knows of the server after its first `ping`: the type, on which the rules for one server rest. */
    private fun knowServer(h: OutboxLifecycleHarness) {
        val type = if (sut.name == "nextcloud") ServerPolicies.TYPE_NEXTCLOUD_MUSIC else sut.name
        ServerProfileStore().put(h.serverId, ServerProfile(type = type, refreshedAt = 1L))
    }

    /** The playlist page opens: the server's answer is saved, as the page saves it. */
    private fun loadPlaylistPage(h: OutboxLifecycleHarness, id: String) {
        val page = kit.read(id)
        PlaylistDetailStore(h.db).save(h.serverId, page, page.entries.orEmpty())
    }

    /** Runs [case] with a playlist created on the phone, delivered by the app and opened: phone and server are equal. */
    private fun withPlaylistOfThePhone(label: String, songs: List<String>, case: (OutboxLifecycleHarness, PlaylistMetadataOutbox, String) -> Unit) {
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                knowServer(h)
                val outbox = playlistOutbox(h)
                val localId = runBlocking { outbox.enqueueCreate(h.serverId, h.epoch(), kit.name(label), songs) }
                assertNotNull("set-up: the create was not saved", localId)
                runPlaylists(h, outbox)
                assertEquals("set-up: rows left: ${h.describe(PlaylistMetadataOutbox.CREATE)}", 0, h.rows(PlaylistMetadataOutbox.CREATE).size)
                val id = runBlocking { outbox.resolvedId(h.serverId, localId!!) }
                assertNotEquals("set-up: the temporary id was not mapped", localId, id)
                loadPlaylistPage(h, id)
                assertEquals("set-up: songs on the server", songs, kit.read(id).entries.orEmpty().map { it.id })
                case(h, outbox, id)
            } finally {
                live.clearFaults()
            }
        }
    }

    /** Another client changes the playlist and leaves its visibility as it is (Ampache makes it private without the flag). */
    private fun changeElsewhere(id: String, name: String? = null, add: String? = null) {
        val public = if (kit.listed().single { it.id == id }.isUniversal == true) true else null
        scenario("updatePlaylist", "answer-other-client", "another client changes the playlist")
        kit.ok(kit.writer().updatePlaylist(id, name, public, add?.let { arrayListOf(it) }, null))
    }

    /** The answer given on the playlist page: "Apply my edit" or "Use server version". */
    private fun answerPlaylist(h: OutboxLifecycleHarness, outbox: PlaylistMetadataOutbox, id: String, applyMine: Boolean) {
        val rows = runBlocking { h.db.outboxDao().forKey(h.serverId, PlaylistMetadataOutbox.key(id)) }
        val head = rows.first()
        val shown = rows.takeWhile {
            it.kind in setOf(PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.TRACKS, PlaylistMetadataOutbox.TRACKS_BLOCKED)
        }.map { "${it.operationId}:${it.revision}" }
        // Off the main thread: the answer of the read the call makes is handed over on the main looper.
        var done = false
        h.awaitPass(h.launchPass { done = outbox.resolve(h.serverId, h.epoch(), id, head.operationId, head.revision, applyMine, shown) })
        assertTrue("${if (applyMine) "apply mine" else "server version"}: the answer was not carried out (row state ${head.state})", done)
    }

    private fun assertNothingWaitsForThePlaylist(answer: String, h: OutboxLifecycleHarness, outbox: PlaylistMetadataOutbox) {
        assertEquals("$answer: waiting", emptyList<PendingChange>(), waiting(h.db, h.serverId))
        assertFalse("$answer: playlist rows are left", runBlocking { outbox.hasWork(h.serverId) })
        for (kind in listOf(PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.TRACKS, PlaylistMetadataOutbox.TRACKS_BLOCKED)) {
            assertEquals("$answer: rows left: ${h.describe(kind)}", 0, h.rows(kind).size)
        }
    }

    /**
     * Another client adds a song, then the phone's songs are put in another order: the person is asked. "Use server
     * version" ends with the server's three songs, "Apply my edit" with the phone's order and without the added song.
     * The server's type is known to the app, so its rules for that server apply: on Ampache a replacement is carried out
     * only for a public playlist, which is what a playlist created there is.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun aPlaylistSongsQuestionAnsweredLeavesPhoneAndServerEqualAndNothingWaiting() {
        sut.assumeOperationSupported("createPlaylist")
        sut.assumeOperationSupported("updatePlaylist")
        val songs = kit.songs(3)
        for (applyMine in listOf(false, true)) {
            val answer = if (applyMine) "apply mine" else "server version"
            withPlaylistOfThePhone("answer-songs $applyMine", songs.take(2)) { h, outbox, id ->
                changeElsewhere(id, add = songs[2])
                val observed = PlaylistDetailStore.readSnapshot(h.db, h.serverId, id)!!
                assertTrue("$answer: the reorder was not saved", runBlocking {
                    outbox.enqueueTracks(h.serverId, h.epoch(), id, "replace", observed, observed.reversed(), emptyList(), null)
                })
                runPlaylists(h, outbox)
                assertEquals("$answer: the question", listOf(PendingChangeKind.PLAYLIST to PendingChangeState.CONFLICT), asked(h.db, h.serverId))
                assertEquals("$answer: the server keeps the other client's songs", songs, kit.read(id).entries.orEmpty().map { it.id })

                answerPlaylist(h, outbox, id, applyMine)
                runPlaylists(h, outbox)

                val onServer = kit.read(id).entries.orEmpty().map { it.id }
                assertEquals("$answer: songs on the server", if (applyMine) listOf(songs[1], songs[0]) else songs, onServer)
                val shown = (PlaylistDetailStore.readProjection(h.db, h.serverId, id)
                    ?: PlaylistDetailStore.readSnapshot(h.db, h.serverId, id))!!.map { it.id }
                assertEquals("$answer: songs on the phone", onServer, shown)
                assertNothingWaitsForThePlaylist(answer, h, outbox)
            }
        }
    }

    /**
     * The phone's rename is in doubt (the route answers it with a 500 and the server never sees it) and another client
     * renames the playlist: the person is asked, the change shown as not confirmed. Both answers end with one name.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aPlaylistNameQuestionAnsweredLeavesPhoneAndServerEqualAndNothingWaiting() {
        sut.assumeOperationSupported("createPlaylist")
        sut.assumeOperationSupported("updatePlaylist")
        val songs = kit.songs(2)
        for (applyMine in listOf(false, true)) {
            val answer = if (applyMine) "apply mine" else "server version"
            val mine = kit.name("answer-name mine $applyMine")
            val theirs = kit.name("answer-name theirs $applyMine")
            withPlaylistOfThePhone("answer-name $applyMine", songs) { h, outbox, id ->
                val injected = live.injectedAnswers
                live.answerWith(setOf("updatePlaylist"), 500, "text/plain", "error page", times = 1)
                assertTrue("$answer: the rename was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), id, mine, null, null) })
                runPlaylists(h, outbox)
                assertEquals("$answer: answers given by the route", injected + 1, live.injectedAnswers)
                live.clearFaults()
                changeElsewhere(id, name = theirs)
                runPlaylists(h, outbox)
                assertEquals("$answer: the question", listOf(PendingChangeKind.PLAYLIST to PendingChangeState.UNCERTAIN), asked(h.db, h.serverId))
                assertEquals("$answer: the server keeps the other client's name", theirs, kit.listed().single { it.id == id }.name)

                answerPlaylist(h, outbox, id, applyMine)
                runPlaylists(h, outbox)

                val onServer = kit.listed().single { it.id == id }.name
                assertEquals("$answer: name on the server", if (applyMine) mine else theirs, onServer)
                assertEquals("$answer: name on the phone", onServer, h.db.playlistDao().getPlaylistName(h.serverId, id))
                assertNothingWaitsForThePlaylist(answer, h, outbox)
            }
        }
    }

    /**
     * What the share list shows of a share once its list has loaded: a confirmed value is brought up to the list
     * (`refreshConfirmed`, as the screen does on a load) and a waiting edit is shown over it.
     */
    private fun shownShare(h: OutboxLifecycleHarness, outbox: ShareMetadataOutbox, client: Subsonic, id: String): ShareValue {
        val shares = sharesOf(client)
        fun rows() = h.rows(ShareMetadataOutbox.CONFIRMED_KIND) + h.rows(ShareRevocation.EDIT_KIND)
        val confirmed = rows().filter { it.state in setOf("confirmed", "confirmed-partial", "absent") }
            .mapNotNull { row -> outbox.payload(row)?.let { it.id to row.revision } }
        if (confirmed.isNotEmpty()) runBlocking { outbox.refreshConfirmed(h.serverId, h.epoch(), confirmed, shares) }
        val edit = rows().mapNotNull { row -> outbox.payload(row)?.let { PendingShareEdit(it.id, it.description, it.expires, row.state) } }
            .associateBy { it.id }[id]
        return ShareRevocationBridge.listedValue(ShareRevocationBridge.project(shares.single { it.id == id }, edit))
    }

    /**
     * The phone's edit of a share is in doubt (answered with a 500 by the route, never seen by the server) and another
     * client changes the description: the edit waits for the person, shown as not accepted with the reason "conflict".
     * "Retry" applies the phone's edit, "Discard" keeps the server's.
     */
    @Test
    @SpecRequirement("SUB-SHARE-001", "SUB-ERR-001")
    fun aShareQuestionAnsweredLeavesPhoneAndServerEqualAndNothingWaiting() {
        sut.assumeOperationSupported("updateShare")
        val client = live.client(user())
        val songId = harbourSongs(client)[2]
        for (applyMine in listOf(false, true)) {
            val answer = if (applyMine) "apply mine" else "discard"
            val tag = unique()
            withShare(client, songId, tag) { share ->
                val id = share.id!!
                fun onServer() = ShareRevocationBridge.listedValue(sharesOf(client).single { it.id == id })
                OutboxLifecycleHarness.open(live, user()).use { h ->
                    try {
                        knowServer(h)
                        val edit = ShareMetadataOutbox(dao = h.db.outboxDao(), store = h.store, remote = h.factory, changes = h.changes, writer = h.writer)
                        val processor = h.processor(edit)
                        assertTrue("set-up: the edit was not saved", runBlocking { edit.enqueue(h.serverId, h.epoch(), id, "$tag-base", null, onServer()) })
                        h.deliver(processor)
                        assertEquals("set-up: description on the server", "$tag-base", onServer().description)
                        assertEquals("set-up: the phone shows the server's share", onServer(), shownShare(h, edit, client, id))
                        val loaded = onServer()

                        scenario("updateShare", "answer-other-client", "another client changes the description")
                        ok(client.sharingClient.updateShare(id, "$tag-theirs", null))
                        val injected = live.injectedAnswers
                        live.answerWith(setOf("updateShare"), 500, "text/plain", "error page", times = 1)
                        assertTrue("$answer: the edit was not saved", runBlocking { edit.enqueue(h.serverId, h.epoch(), id, "$tag-mine", null, loaded) })
                        h.deliver(processor)
                        assertEquals("$answer: answers given by the route", injected + 1, live.injectedAnswers)
                        live.clearFaults()
                        h.deliver(processor)
                        val question = waiting(h.db, h.serverId).map { Triple(it.kind, it.state, it.shareReason) }
                        assertEquals("$answer: the question", listOf(Triple(PendingChangeKind.SHARE, PendingChangeState.REFUSED, ShareEditReason.CONFLICT)), question)
                        assertEquals("$answer: the server keeps the other client's description", "$tag-theirs", onServer().description)

                        val row = h.rows(ShareRevocation.EDIT_KIND).single()
                        assertTrue("$answer: the answer was not carried out", runBlocking {
                            if (applyMine) edit.retry(row, h.epoch()) else edit.discard(row, h.epoch())
                        })
                        h.deliver(processor)

                        val after = onServer()
                        assertEquals("$answer: description on the server", if (applyMine) "$tag-mine" else "$tag-theirs", after.description)
                        assertEquals("$answer: the share on the phone", after, shownShare(h, edit, client, id))
                        assertEquals("$answer: waiting", emptyList<PendingChange>(), waiting(h.db, h.serverId))
                        assertEquals("$answer: rows left: ${h.describe(ShareRevocation.EDIT_KIND)}", 0, h.rows(ShareRevocation.EDIT_KIND).size)
                    } finally {
                        live.clearFaults()
                    }
                }
            }
        }
    }

    private fun stationsOf(client: Subsonic): List<InternetRadioStation> {
        scenario("getInternetRadioStations", "station-read", "the stations of the server")
        return ok(client.internetRadioClient.getInternetRadioStations()).internetRadioStations?.internetRadioStations.orEmpty()
    }

    /**
     * Another client edits a station and the phone edits it too: the person is asked. The app offers only Discard. The
     * Radio tab asks the server again when the editor closes, then shows its saved stations. Not shown here: when the list
     * was last read before the other client's edit, Discard alone brings nothing new to the phone until the next read.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aStationQuestionAnsweredLeavesPhoneAndServerEqualAndNothingWaiting() {
        sut.assumeOperationSupported("createInternetRadioStation")
        sut.assumeOperationSupported("updateInternetRadioStation")
        val account = admin()
        val client = live.client(account)
        val stem = unique()
        RadioOutboxHarness.open(live, account).use { h ->
            try {
                scenario("createInternetRadioStation", "answer-setup", "the case's station, created by the app")
                val created = h.createStation(stem, RADIO_STREAM, RADIO_HOME)
                h.deliver()
                h.assertAcknowledged(created)
                val id = stationsOf(client).single { it.name == stem }.id!!
                fun shown() = h.overlay().single { it.id == id }
                assertEquals("set-up: the station on the phone", stem, shown().name)

                scenario("updateInternetRadioStation", "answer-other-client", "another client edits the station")
                ok(client.internetRadioClient.updateInternetRadioStation(id, RADIO_STREAM, "$stem-theirs", RADIO_HOME))
                val edit = h.updateStation(id, "$stem-mine", RADIO_STREAM, RADIO_HOME)
                assertFalse("the station list could not be read after the edit", h.refreshList().failed)
                h.deliverAndAwait()
                assertEquals("the question", listOf(PendingChangeKind.RADIO to PendingChangeState.CONFLICT), asked(h.db, h.serverId))
                assertEquals("the server keeps the other client's station", "$stem-theirs", stationsOf(client).single { it.id == id }.name)

                assertTrue("discard: the answer was not carried out", h.discard(edit))
                h.deliverAndAwait()

                val after = stationsOf(client).single { it.id == id }
                assertEquals("discard: name on the server", "$stem-theirs", after.name)
                val phone = shown()
                assertEquals("discard: name on the phone", after.name, phone.name)
                assertEquals("discard: stream on the phone", after.streamUrl, phone.streamUrl)
                assertEquals("discard: home page on the phone", after.homePageUrl.orEmpty().trim(), phone.homePageUrl.orEmpty().trim())
                assertNull("discard: the station still shows a pending state", phone.pendingState)
                assertEquals("discard: waiting", emptyList<PendingChange>(), waiting(h.db, h.serverId))
                assertEquals("discard: radio rows left", 0, h.radioRows().size)
                h.drain()
                assertEquals("updates sent (the other client's only)", 1, h.writeRequests("updateInternetRadioStation").size)
            } finally {
                live.clearFaults()
                try {
                    for (station in stationsOf(client).filter { it.name.orEmpty().startsWith(stem) }) {
                        client.internetRadioClient.deleteInternetRadioStation(station.id!!).execute()
                    }
                } catch (e: Exception) {
                    measure("cleanup of the station failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    // ---- likes -----------------------------------------------------------------------------------------------------

    private object NoSender : FavoriteSender {
        override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback): Unit = error("the likes are sent through serverSend")
        override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback): Unit = error("the likes are sent through serverSend")
    }

    private fun isStarred(client: Subsonic, songId: String): Boolean {
        scenario("getStarred2", "starred-read", "the starred songs of the account")
        return ok(client.albumSongListClient.getStarred2()).starred2?.songs.orEmpty().any { it.id == songId }
    }

    /**
     * A like and then an unlike saved on the phone (`FavoriteIntentWriter`: the Room projection and the queue row together)
     * are sent by the production `FavoriteOutboxProcessor` through the production write client: one `star`, the server's
     * starred list holds the song, the queue row is gone; one `unstar`, the song is gone from the list, the row is gone.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-001")
    fun aLikeAndItsUnlikeAreDeliveredAndTheServersStarredListFollows() {
        sut.assumeOperationSupported("star")
        sut.assumeOperationSupported("unstar")
        val client = live.client(user())
        val songId = harbourSongs(client)[5]
        val was = isStarred(client, songId)
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                if (was) ok(client.mediaAnnotationClient.unstar(songId, null, null))
                val writer = FavoriteIntentWriter(h.db, h.changes, {}, scope = h.scope, activeServer = { h.serverId })
                val processor = FavoriteOutboxProcessor(
                    favoriteDao = h.db.favoriteDao(), sender = NoSender,
                    coordinator = com.gesaracino.cithara.library.sync.SyncCoordinator(h.scope), onFlushed = {},
                    activeServerId = MutableStateFlow<String?>(h.serverId), scope = h.scope, nowMillis = h.clock::now,
                    serverSend = FavoriteWriteSender(h.writer, h.changes)::send, changes = h.changes,
                )
                fun rows() = h.db.favoriteDao().getForServer(h.serverId)
                fun flush() = h.awaitPass(h.launchPass { processor.flush() })

                drain()
                writer.enqueue(h.serverId, h.epoch(), songId, null, null, true, null, null)
                h.await("the like to be saved") { rows().size == 1 }
                assertTrue("the queued row is not a like", rows().single().toStar)
                flush()
                assertEquals("star requests", 1, requestsOf("star"))
                assertTrue("the song is not starred on the server", isStarred(client, songId))
                assertEquals("rows left after the like", 0, rows().size)

                writer.enqueue(h.serverId, h.epoch(), songId, null, null, false, null, null)
                h.await("the unlike to be saved") { rows().size == 1 }
                flush()
                assertEquals("unstar requests", 1, requestsOf("unstar"))
                assertFalse("the song is still starred on the server", isStarred(client, songId))
                assertEquals("rows left after the unlike", 0, rows().size)
            } finally {
                live.clearFaults()
                runCatching { if (isStarred(client, songId) != was) ok(if (was) client.mediaAnnotationClient.star(songId, null, null) else client.mediaAnnotationClient.unstar(songId, null, null)) }
            }
        }
    }

    // ---- playlists -------------------------------------------------------------------------------------------------

    private fun playlistOutbox(h: OutboxLifecycleHarness) = PlaylistMetadataOutbox(
        db = h.db, changes = h.changes, revisions = PlaylistRevision(), writer = h.writer, onEnqueued = {},
        onConfirmed = { _, _ -> }, clock = h.clock::now,
    )

    /** One pass of the playlist outbox's own loop (it is not an `OutboxHandler`: the app runs it beside the processor's). */
    private fun runPlaylists(h: OutboxLifecycleHarness, outbox: PlaylistMetadataOutbox) =
        h.awaitPass(h.launchPass { outbox.run(h.serverId) })

    private fun serverPlaylist(id: String): Playlist? = kit.listed().firstOrNull { it.id == id }

    private fun localPlaylist(h: OutboxLifecycleHarness, id: String): Playlist = h.db.playlistDao().getAllSync(h.serverId).single { it.id == id }

    /**
     * A playlist created on the phone (a temporary local id) is created by one `createPlaylist` of the production
     * outbox: the server holds exactly one playlist of that name with the songs in order, the temporary id now maps to the
     * server's id, and the create row is acknowledged.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun aPlaylistCreatedOnThePhoneIsDeliveredOnceAndMappedToTheServersPlaylist() {
        sut.assumeOperationSupported("createPlaylist")
        val songs = kit.songs(3)
        val name = kit.name("outbox-create")
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val outbox = playlistOutbox(h)
                drain()
                val localId = runBlocking { outbox.enqueueCreate(h.serverId, h.epoch(), name, songs) }
                assertNotNull("the create was not saved", localId)
                assertEquals("rows after the save: ${h.describe(PlaylistMetadataOutbox.CREATE)}", 1, h.rows(PlaylistMetadataOutbox.CREATE).size)
                runPlaylists(h, outbox)
                assertEquals("createPlaylist requests", 1, requestsOf("createPlaylist"))
                val onServer = kit.listed().filter { it.name == name }
                assertEquals("playlists of that name on the server", 1, onServer.size)
                assertEquals("songs of the new playlist", songs, kit.read(onServer.single().id).entries.orEmpty().map { it.id })
                assertEquals("rows left: ${h.describe(PlaylistMetadataOutbox.CREATE)}", 0, h.rows(PlaylistMetadataOutbox.CREATE).size)
                val mapped = runBlocking { outbox.resolvedId(h.serverId, localId!!) }
                assertEquals("the temporary id maps to the server's playlist", onServer.single().id, mapped)
                assertNotEquals("the temporary id was not mapped", localId, mapped)
            } finally {
                live.clearFaults()
            }
        }
    }

    /**
     * A rename and two track changes saved on the phone are delivered as the person left them. The playlist is the case's
     * own, made raw. The rename and an add (the base list is read at the send, as the app's add does when the page was never
     * opened) go first; then a page load saves the server's list (as the playlist page does) and a removal of the second
     * song is queued on it. The server ends with the new name and the songs [first, third]. Index 1 is removed, not 0: Ampache
     * drops a zero value (rule `ampache.zero-valued-parameters-dropped`), which the app's server profile handles and this
     * harness does not hold.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun aPlaylistRenamedExtendedAndTrimmedOnThePhoneEndsAsTheLastIntentOnTheServer() {
        sut.assumeOperationSupported("updatePlaylist")
        val songs = kit.songs(3)
        val id = kit.create(kit.name("outbox-edit"), listOf(songs[0], songs[1]))
        val renamed = kit.name("outbox-edit renamed")
        OutboxLifecycleHarness.open(live, user()).use { h ->
            val outbox = playlistOutbox(h)
            val current = kit.listed().single { it.id == id }
            h.db.playlistDao().insertFor(h.serverId, Playlist(id, current.name).apply { isUniversal = current.isUniversal })
            drain()
            assertTrue("the rename was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), id, renamed, null, null) })
            assertTrue("the add was not saved", runBlocking { outbox.enqueueTracks(h.serverId, h.epoch(), id, "append", null, null, listOf(Child(songs[2])), null) })
            runPlaylists(h, outbox)
            assertEquals("name on the server", renamed, kit.listed().single { it.id == id }.name)
            assertEquals("songs on the server after the add", songs, kit.read(id).entries.orEmpty().map { it.id })

            val page = kit.read(id)
            PlaylistDetailStore(h.db).save(h.serverId, page, page.entries.orEmpty())
            assertTrue("the removal was not saved", runBlocking {
                outbox.enqueueTracks(h.serverId, h.epoch(), id, "remove", page.entries, null, emptyList(), 1)
            })
            runPlaylists(h, outbox)
            assertEquals("songs on the server after the removal", listOf(songs[0], songs[2]), kit.read(id).entries.orEmpty().map { it.id })
            assertEquals("name on the server after the removal", renamed, kit.listed().single { it.id == id }.name)
            assertEquals("updatePlaylist requests (rename, add, removal)", 3, requestsOf("updatePlaylist"))
            assertFalse("playlist rows are left", runBlocking { outbox.hasWork(h.serverId) })
        }
    }

    /** A playlist deleted on the phone is deleted by one `deletePlaylist`; the server's list no longer has it; the row is gone. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun aPlaylistDeletedOnThePhoneIsDeliveredAndTheServerNoLongerHoldsIt() {
        sut.assumeOperationSupported("deletePlaylist")
        val id = kit.create(kit.name("outbox-delete"), kit.songs(2))
        OutboxLifecycleHarness.open(live, user()).use { h ->
            val outbox = playlistOutbox(h)
            drain()
            assertTrue("the deletion was not saved", runBlocking { outbox.enqueueDelete(h.serverId, h.epoch(), id) })
            assertEquals("rows after the save: ${h.describe(PlaylistMetadataOutbox.DELETE)}", 1, h.rows(PlaylistMetadataOutbox.DELETE).size)
            runPlaylists(h, outbox)
            assertEquals("deletePlaylist requests", 1, requestsOf("deletePlaylist"))
            assertEquals("the playlist is still on the server", null, serverPlaylist(id))
            assertEquals("rows left: ${h.describe(PlaylistMetadataOutbox.DELETE)}", 0, h.rows(PlaylistMetadataOutbox.DELETE).size)
        }
    }

    /**
     * On the real servers: the person makes a playlist public (or private), the playlist page loads and
     * answers with the server's old visibility, and the person then renames it. The local visibility keeps the person's
     * choice through the load and the rename, and the server ends with the person's last intent: the new visibility AND the
     * new name (the rename carries the visibility; nothing restores the old one). Not on Nextcloud Music, which ignores
     * `public` and reports it false (INTEG-024's `IGNORES_PUBLIC`, evidence in its server notes).
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun aVisibilityChangeThenAPageLoadThenARenameEndsWithTheLastIntentOnTheServer() {
        sut.assumeOperationSupported("updatePlaylist")
        if (INTEG024Suite.IGNORES_PUBLIC.contains(sut.name)) {
            skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} ignores public on update and reports false: there is no visibility to keep")
        }
        val songs = kit.songs(2)
        val id = kit.create(kit.name("outbox-visibility"), songs)
        val renamed = kit.name("outbox-visibility renamed")
        val before = kit.listed().single { it.id == id }.isUniversal == true
        val wanted = !before
        OutboxLifecycleHarness.open(live, user()).use { h ->
            val outbox = playlistOutbox(h)
            h.db.playlistDao().insertFor(h.serverId, Playlist(id, kit.listed().single { it.id == id }.name).apply { isUniversal = before })
            drain()
            assertTrue("the visibility change was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), id, null, wanted, null) })
            assertEquals("local visibility after the change", wanted, localPlaylist(h, id).isUniversal)
            // The page load: the server still answers with the old visibility.
            PlaylistDetailStore(h.db).save(h.serverId, Playlist(id, localPlaylist(h, id).name).apply { isUniversal = before }, songs.map { Child(it) })
            assertEquals("a page load must not undo the queued visibility", wanted, localPlaylist(h, id).isUniversal)
            assertTrue("the rename was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), id, renamed, null, null) })
            assertEquals("local visibility after the rename", wanted, localPlaylist(h, id).isUniversal)
            runPlaylists(h, outbox)
            val onServer = kit.listed().single { it.id == id }
            assertEquals("visibility on the server ends as the person's last intent", wanted, onServer.isUniversal == true)
            assertEquals("name on the server", renamed, onServer.name)
            assertEquals("local visibility at the end", wanted, localPlaylist(h, id).isUniversal == true)
            assertFalse("playlist rows are left", runBlocking { outbox.hasWork(h.serverId) })
        }
    }

    /**
     * A refused mutation, made deterministic by the documented answer to a change of something the server no longer has
     * (Subsonic error 70, "the requested data was not found"; the outbox classifies it `refused`, never retried). The playlist
     * is made and deleted raw; a visibility change is queued on it. The row ends `refused` after one request; the local
     * visibility goes back to the value the playlist had (a refused visibility is never shown as the server's); a later pass,
     * the clock past any backoff, sends nothing and changes nothing (a refused visibility is never resent implicitly);
     * Discard removes the row. Gonic answers the update with error 0 (`uncertain`): the row is not resent, the next pass reconciles it by
     * a read whose fresh error 70 refuses it and marks the playlist missing, and the same assertions then hold.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aRefusedVisibilityChangeIsNeverSentAgainAndTheLocalVisibilityIsRestored() {
        sut.assumeOperationSupported("updatePlaylist")
        if (INTEG024Suite.IGNORES_PUBLIC.contains(sut.name)) {
            skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} ignores public and answers ok to a visibility-only update, even of a deleted playlist: no refusal can be provoked")
        }
        val id = kit.create(kit.name("outbox-gone"), kit.songs(1))
        val name = kit.listed().single { it.id == id }.name
        kit.delete(id)
        OutboxLifecycleHarness.open(live, user()).use { h ->
            val outbox = playlistOutbox(h)
            h.db.playlistDao().insertFor(h.serverId, Playlist(id, name).apply { isUniversal = false })
            drain()
            assertTrue("the visibility change was not saved", runBlocking { outbox.enqueue(h.serverId, h.epoch(), id, null, true, null) })
            assertEquals("local visibility after the change", true, localPlaylist(h, id).isUniversal)
            runPlaylists(h, outbox)
            assertEquals("updatePlaylist requests", 1, requestsOf("updatePlaylist"))
            val row = h.rows(PlaylistMetadataOutbox.KIND).singleOrNull()
            assertNotNull("the change left no row", row)
            if (sut.name in ANSWERS_ERROR_0_FOR_A_MISSING_PLAYLIST) {
                assertEquals("state of the row on a server that answers error 0: ${h.describe(PlaylistMetadataOutbox.KIND)}", OutboxProcessor.UNCERTAIN, row!!.state)
                // Gonic answers error 0 (not 70) for a missing playlist; error 0 is `uncertain` by the documented table, so the
                // update is never resent. The next pass reconciles it by a read, and the read's fresh error 70 settles it as on the
                // other servers: the row is refused, the playlist is marked missing, and nothing more is sent.
                measure("a visibility change of a deleted playlist: error 0, the row is uncertain, then refused by the reconciling read")
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                runPlaylists(h, outbox)
                assertEquals("updatePlaylist requests in total after a later pass", 1, requestsOf("updatePlaylist"))
                val later = h.rows(PlaylistMetadataOutbox.KIND).single()
                assertEquals("the revision changed on a later pass (resent?)", row.revision, later.revision)
                assertEquals("state of the row after the reconciling read: ${h.describe(PlaylistMetadataOutbox.KIND)}", OutboxProcessor.REFUSED, later.state)
                assertNotNull("the playlist was not marked missing", h.db.librarySavedSongListDao().getSync(h.serverId, PlaylistDetailStore.missingKey(id)))
                assertEquals("a refused visibility is not shown", false, localPlaylist(h, id).isUniversal)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                runPlaylists(h, outbox)
                assertEquals("updatePlaylist requests in total after one more pass", 1, requestsOf("updatePlaylist"))
                assertEquals("the row changed on a later pass", later, h.rows(PlaylistMetadataOutbox.KIND).single())
                assertTrue("Discard did not remove the refused row", runBlocking { outbox.discard(later, h.epoch()) })
                assertEquals("rows left after Discard", 0, h.rows(PlaylistMetadataOutbox.KIND).size)
                return@use
            }
            assertEquals("state of the row: ${h.describe(PlaylistMetadataOutbox.KIND)}", OutboxProcessor.REFUSED, row!!.state)
            assertEquals("a refused visibility is shown as the server's", false, localPlaylist(h, id).isUniversal)

            h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
            runPlaylists(h, outbox)
            assertEquals("updatePlaylist requests in total after a later pass", 1, requestsOf("updatePlaylist"))
            assertEquals("the row changed on a later pass", row, h.rows(PlaylistMetadataOutbox.KIND).single())
            assertTrue("Discard did not remove the refused row", runBlocking { outbox.discard(row, h.epoch()) })
            assertEquals("rows left after Discard", 0, h.rows(PlaylistMetadataOutbox.KIND).size)
        }
    }

    /**
     * Duplicate prevention for a playlist create: the route applies the create and hands the client a 500 without an
     * envelope. The answer is `uncertain`: the create row waits for the person's decision (`conflict`, "AMBIGUOUS_CREATE"), it
     * is never sent again by a later pass (the clock past any backoff), the route has seen one `createPlaylist` and the
     * server holds exactly one playlist of the name.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aPlaylistCreateWhoseAnswerWasLostIsNeverSentAgainAndTheServerHoldsOnePlaylist() {
        sut.assumeOperationSupported("createPlaylist")
        val songs = kit.songs(2)
        val name = kit.name("outbox-lost")
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val outbox = playlistOutbox(h)
                drain()
                live.replaceAnswers(setOf("createPlaylist"), times = 1, status = 500)
                assertNotNull("the create was not saved", runBlocking { outbox.enqueueCreate(h.serverId, h.epoch(), name, songs) })
                runPlaylists(h, outbox)
                assertEquals("answers replaced", 1, live.replacedAnswers)
                val row = h.rows(PlaylistMetadataOutbox.CREATE).singleOrNull()
                assertNotNull("the create left no row after a lost answer: it was taken as delivered", row)
                assertEquals("state after a lost answer", "conflict", row!!.state)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                runPlaylists(h, outbox)
                assertEquals("createPlaylist requests over the two passes", 1, requestsOf("createPlaylist"))
                assertEquals("playlists of that name on the server", 1, kit.listed().count { it.name == name })
                assertEquals("the row changed on a later pass", row, h.rows(PlaylistMetadataOutbox.CREATE).singleOrNull())
            } finally {
                live.clearFaults()
            }
        }
    }

    /**
     * A gateway error after the server created the playlist: the route forwards the creation and hands the client a
     * 502, 503 or 504 without a Subsonic body. The creation is never sent again, neither by a later pass nor by a new
     * outbox over the same saved rows: the row waits for the person, and the server holds one playlist of the name. The
     * server's profile says what the server is, as in the app, so that a server that allows equal names is treated as one.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aPlaylistCreateAnsweredWith502AfterItWasAppliedIsNeverSentAgain() = createAnsweredWithAGatewayError(502)

    /** As [aPlaylistCreateAnsweredWith502AfterItWasAppliedIsNeverSentAgain]. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aPlaylistCreateAnsweredWith503AfterItWasAppliedIsNeverSentAgain() = createAnsweredWithAGatewayError(503)

    /** As [aPlaylistCreateAnsweredWith502AfterItWasAppliedIsNeverSentAgain]. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aPlaylistCreateAnsweredWith504AfterItWasAppliedIsNeverSentAgain() = createAnsweredWithAGatewayError(504)

    private fun createAnsweredWithAGatewayError(status: Int) {
        sut.assumeOperationSupported("createPlaylist")
        val songs = kit.songs(2)
        val name = kit.name("outbox-gateway-$status")
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                ServerProfileStore().put(h.serverId, ServerProfile(type = sut.name, refreshedAt = 1L))
                val outbox = playlistOutbox(h)
                drain()
                live.replaceAnswers(setOf("createPlaylist"), times = 1, status = status)
                assertNotNull("the create was not saved", runBlocking { outbox.enqueueCreate(h.serverId, h.epoch(), name, songs) })
                runPlaylists(h, outbox)
                assertEquals("answers replaced", 1, live.replacedAnswers)
                val row = h.rows(PlaylistMetadataOutbox.CREATE).singleOrNull()
                assertNotNull("the create left no row after a $status: it was taken as delivered", row)
                assertEquals("state after a $status", "conflict", row!!.state)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                runPlaylists(h, outbox)
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                runPlaylists(h, playlistOutbox(h))
                assertEquals("createPlaylist requests over the passes", 1, requestsOf("createPlaylist"))
                assertEquals("playlists of that name on the server", 1, kit.listed().count { it.name == name })
                assertEquals("the row changed on a later pass", row, h.rows(PlaylistMetadataOutbox.CREATE).singleOrNull())
            } finally {
                live.clearFaults()
            }
        }
    }

    // ---- replacement and recovery ----------------------------------------------------------------------------------

    /**
     * Replacement during an in-flight delivery (a value kind: a rating). The answer of the first `setRating` is held by the
     * route, so the pass is still running; a second rating of the same song is saved meanwhile (a new revision of the same
     * row). Released, the first answer is not applied to the new revision, a later pass sends the second value, and the
     * server ends with the latest intent: one `setRating` per revision (two), the second value on the song, no row left.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-002")
    fun aRatingReplacedDuringItsDeliveryEndsAsTheLatestIntentWithOneRequestPerRevision() {
        sut.assumeOperationSupported("setRating")
        val client = live.client(user())
        val songId = harbourSongs(client)[4]
        val before = ratingOf(client, songId)
        val (first, second) = listOf(2, 3, 4, 5).filter { it != before }.let { it[0] to it[1] }
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val outbox = RatingOutbox(h.db, h.store, h.changes, h.writer)
                val processor = h.processor(outbox)
                fun save(stars: Int) = runBlocking { outbox.enqueue(h.serverId, h.epoch(), RatingItemType.SONG, songId, stars, System.currentTimeMillis()) }
                drain()
                live.holdAnswers(setOf("setRating"), maxHoldSeconds = 20)
                assertTrue("the first rating was not saved", save(first))
                val running = h.pass(processor)
                h.await("the answer of the first setRating to be held by the route", 30) { live.heldAnswers >= 1 }
                val firstRow = h.rows(RatingOutbox.KIND).single()
                assertTrue("the replacing rating was not saved", save(second))
                assertTrue("the first pass ended when the replacement was saved: the barrier proves nothing", running.isActive)
                val replaced = h.rows(RatingOutbox.KIND).single()
                assertNotEquals("the replacement kept the old revision", firstRow.revision, replaced.revision)
                assertEquals("state of the replacement", OutboxProcessor.PENDING, replaced.state)

                live.releaseAnswers()
                h.awaitPass(running)
                assertEquals("the second row was acknowledged by the first answer: ${h.describe(RatingOutbox.KIND)}", 1, h.rows(RatingOutbox.KIND).size)
                h.deliver(processor)
                h.await("no row to be left", 30) { h.rows(RatingOutbox.KIND).isEmpty() }
                assertEquals("setRating requests (one per revision)", 2, requestsOf("setRating"))
                assertEquals("the song's rating on the server is the latest intent", second, ratingOf(client, songId))
            } finally {
                live.clearFaults()
                runCatching { if (ratingOf(client, songId) != before) client.mediaAnnotationClient.setRating(songId, before).execute() }
            }
        }
    }

    /**
     * Recovery after reconnection, across kinds: a rating, a bookmark position and a playlist rename are saved while the route
     * refuses connections. Each ends `retry` with one attempt and nothing reaches the server; the route is restored and
     * nothing is sent until the backoff has passed; then each is delivered exactly once and each is on the server.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-002", "SUB-QUEUE-002", "SUB-PLAYLIST-001")
    fun changesSavedWhileTheServerIsUnreachableAreDeliveredOnceAfterTheRouteIsRestored() {
        sut.assumeOperationSupported("setRating")
        sut.assumeOperationSupported("createBookmark")
        sut.assumeOperationSupported("updatePlaylist")
        val client = live.client(user())
        val songs = harbourSongs(client)
        val ratedSong = songs[4]
        val bookmarkedSong = songs[3]
        val ratingBefore = ratingOf(client, ratedSong)
        val stars = if (ratingBefore == 4) 3 else 4
        val bookmarkBefore = bookmarkOf(client, bookmarkedSong)
        val position = 47_000L
        val id = kit.create(kit.name("outbox-recover"), kit.songs(2))
        val renamed = kit.name("outbox-recover renamed")
        OutboxLifecycleHarness.open(live, user()).use { h ->
            try {
                val rating = RatingOutbox(h.db, h.store, h.changes, h.writer)
                val bookmarks = Bookmarks(h, resumePoint(h, bookmarkedSong, position, "token-${unique()}"), mutableListOf(), mutableListOf())
                val playlists = playlistOutbox(h)
                h.db.playlistDao().insertFor(h.serverId, Playlist(id, kit.listed().single { it.id == id }.name))
                val processor = h.processor(rating, bookmarks.position, bookmarks.deletion)
                fun rowsOf() = listOf(RatingOutbox.KIND, BookmarkPositionOutbox.KIND, PlaylistMetadataOutbox.KIND).associateWith { h.rows(it) }
                drain()
                live.refuseConnections()
                assertTrue("the rating was not saved", runBlocking { rating.enqueue(h.serverId, h.epoch(), RatingItemType.SONG, ratedSong, stars, System.currentTimeMillis()) })
                assertTrue("the position was not made durable", runBlocking { bookmarks.position.migrate(h.serverId, h.epoch()) })
                assertTrue("the rename was not saved", runBlocking { playlists.enqueue(h.serverId, h.epoch(), id, renamed, null, null) })
                h.deliver(processor)
                runPlaylists(h, playlists)
                for ((kind, rows) in rowsOf()) {
                    assertEquals("one $kind row while unreachable", 1, rows.size)
                    assertEquals("state of the $kind row while unreachable", OutboxProcessor.RETRY, rows.single().state)
                    assertEquals("attempts of the $kind row while unreachable", 1, rows.single().attempts)
                }
                assertEquals("requests that reached the route while connections were refused", 0, requestsOf("setRating") + requestsOf("createBookmark") + requestsOf("updatePlaylist"))

                live.acceptConnections()
                h.deliver(processor)
                runPlaylists(h, playlists)
                assertEquals("requests sent before the backoff had passed", 0, requestsOf("setRating") + requestsOf("createBookmark") + requestsOf("updatePlaylist"))

                h.clock.advance(OutboxProcessor.backoffMillis(1) + 1_000)
                h.deliver(processor)
                runPlaylists(h, playlists)
                assertEquals("setRating requests", 1, requestsOf("setRating"))
                assertEquals("createBookmark requests", 1, requestsOf("createBookmark"))
                assertEquals("updatePlaylist requests", 1, requestsOf("updatePlaylist"))
                assertEquals("the song's rating on the server", stars, ratingOf(client, ratedSong))
                val stored = bookmarkOf(client, bookmarkedSong)
                assertNotNull("the server holds no bookmark of the song", stored)
                assertTrue("the position on the server is ${stored!!.position} for $position", stored.position in (position - 1_000)..position)
                assertEquals("name on the server", renamed, kit.listed().single { it.id == id }.name)
                for ((kind, rows) in rowsOf()) assertEquals("$kind rows left: ${h.describe(kind)}", 0, rows.size)
            } finally {
                live.clearFaults()
                runCatching { if (ratingOf(client, ratedSong) != ratingBefore) client.mediaAnnotationClient.setRating(ratedSong, ratingBefore).execute() }
                restoreBookmark(client, bookmarkedSong, bookmarkBefore)
            }
        }
    }

    private companion object {
        /** Servers known to answer Subsonic error 0, not 70, to an update of a playlist that is gone (matrix evidence: Gonic 0.23.0). */
        val ANSWERS_ERROR_0_FOR_A_MISSING_PLAYLIST = setOf("gonic")

        const val HARBOUR = "Harbour Lights"
        const val QUEUE_ALBUM = "Two Windows"

        /** A station's addresses, as INTEG-027 uses them; nothing plays them. */
        const val RADIO_STREAM = "http://127.0.0.1:4632/test.ogg"
        const val RADIO_HOME = "http://127.0.0.1:4632/"

        /** A small dataset album INTEG-025 does not play in a case of its own (its plays go to the albums of its TIME_ALBUMS). */
        const val PLAY_ALBUM = "Loose Ends"

        /** The podcast feed as the servers reach it, inside the Docker network (aux/README.md). */
        const val FEED_URL = "http://feed/feed.xml"
        const val FEED_TITLE = "Harbour Lane Tales"
        val FEED_EPISODES = listOf("The Lamplighter's Map", "A Bell for the Baker", "Seven Gulls and a Ledger")

        /** The gap Ampache needs after a queue save before its next scrobble or save (INTEG-025's SAVE_GAP_MS). */
        const val AMPACHE_GAP_MS = 3_500L

        const val SECONDS_PER_DAY = 86_400L
        const val SLOT_SECONDS = 30 * SECONDS_PER_DAY
    }
}
