package com.gesaracino.cithara.library.outbox

import androidx.annotation.Keep
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asLiveData
import androidx.lifecycle.switchMap
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.favorites.itemKey
import com.gesaracino.cithara.library.playlist.PlaylistCreateIntent
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.podcast.PodcastIntent
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.rating.RatingIntent
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.shares.ShareMetadataIntent
import com.gesaracino.cithara.library.shares.ShareMetadataOutbox
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.PendingPlay
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/** What a change is, for a person: the kinds the list of waiting changes names. */
enum class PendingChangeKind { RATING, LIKE, PLAY, PLAYLIST, SHARE, PODCAST, RADIO, BOOKMARK, QUEUE }

/** Where a change stands, for a person. [CONFLICT] is any state that needs a choice (a queue, playlist or station that differs on the server). */
enum class PendingChangeState { WAITING, SIGN_IN, REFUSED, UNCERTAIN, CONFLICT }

/** The row a change is, to reach its owner for Retry and Discard. Never shown. */
sealed interface PendingChangeSource {
    data class Outbox(val entry: OutboxEntry) : PendingChangeSource

    /** The queued likes of one item (`Favorite.itemKey`). */
    data class Like(val itemKey: String) : PendingChangeSource

    /** A play of the older saved list (`pending_play`). */
    data class LegacyPlay(val id: Long) : PendingChangeSource
}

/**
 * One change that has not reached the server. [name] is the item it is about where Room knows it (a song or album
 * title, a playlist or station name), else null: the list then shows the kind alone and never an id, a server id,
 * an operation id or an address.
 */
data class PendingChange(
    val key: String,
    val serverId: String,
    val kind: PendingChangeKind,
    val name: String?,
    val state: PendingChangeState,
    /** The same operation can be sent again without harm (see [PendingChangeRules]). */
    val retrySafe: Boolean,
    val since: Long,
    val source: PendingChangeSource,
    /** Why a station change was not delivered (`RadioDeliveryReason`); read for a radio change only, null for every other kind. */
    val radioReason: String? = null,
    /** Why a share edit waits for the person (`ShareEditReason`); null for every other change. */
    val shareReason: String? = null,
) {
    /** Retry is offered for a stuck change (refused, waiting for sign-in, not confirmed) whose new attempt is safe. */
    val canRetry: Boolean
        get() = retrySafe && (state == PendingChangeState.REFUSED || state == PendingChangeState.SIGN_IN || state == PendingChangeState.UNCERTAIN)
}

/** The rule of Retry in one place. */
object PendingChangeRules {
    /** An outbox state as a person sees it. */
    fun stateOf(outboxState: String): PendingChangeState = when (outboxState) {
        OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.SENDING -> PendingChangeState.WAITING
        OutboxProcessor.AUTH -> PendingChangeState.SIGN_IN
        OutboxProcessor.REFUSED -> PendingChangeState.REFUSED
        OutboxProcessor.UNCERTAIN -> PendingChangeState.UNCERTAIN
        else -> PendingChangeState.CONFLICT
    }

    /**
     * Whether a new attempt of an outbox row is safe, by what it does. A new attempt may reach the server twice
     * when the first answer was lost, so only an operation that ends the same either way is offered:
     *
     * | operation | Retry |
     * | --- | --- |
     * | set a rating, save a bookmark position, delete a bookmark, save the play queue | safe: it sets a value, or "already gone" counts as done |
     * | change a playlist's name or visibility, delete a playlist | safe: it sets a value, or "already gone" counts as done |
     * | edit or revoke a share, remove a podcast channel or episode, change or delete a station | safe: it sets a value, or "already gone" counts as done |
     * | add to a playlist or replace its tracks, create a playlist, add a podcast, create a station | not safe: a repeat can duplicate or overwrite (Discard only) |
     * | report a play | not safe: a repeat can count the play twice (Discard only) |
     * | like or unlike an item | safe once the server refused it for good: it sets a value (an accepted or waiting like has no Retry: it is sent anyway) |
     *
     * [action] is the payload's own verb where one kind does both (a podcast "add" or "channel", a station "create").
     */
    fun retrySafe(kind: String, action: String?): Boolean = when (kind) {
        RatingOutbox.KIND, BookmarkPositionOutbox.KIND, BookmarkDeletionOutbox.KIND, QueueSnapshotOutbox.KIND,
        PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.DELETE, ShareRevocation.KIND, ShareRevocation.EDIT_KIND -> true
        PodcastOutbox.KIND -> action != PodcastOutbox.ADD
        RadioOutbox.KIND -> action != RADIO_CREATE
        else -> false
    }

    /** The action word of a station that is created ([RadioOutbox] keeps it private). */
    private const val RADIO_CREATE = "create"
}

@Keep
private data class RadioAction(val action: String? = null, val name: String? = null, val reason: String? = null)
@Keep
private data class SongRef(val songId: String? = null, val mediaId: String? = null)

/**
 * The changes that have not reached a server, for one server: outbox rows a person made on purpose, queued likes
 * and plays of the older saved list, each with the item's name where Room knows it. The count is the one
 * `ServerMutationDao.countUnsent` gives (the same kinds, a liked item once). Rows of confirmed changes do not exist
 * (a confirmation deletes the row) and the bookkeeping rows of the outbox are not changes.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class UnsentChangesList(
    private val db: () -> AppDatabase = { AppDatabase.getInstance() },
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    private val gson = Gson()

    /** The list, again whenever a row of any of the three tables changes. */
    fun observe(serverId: String): Flow<List<PendingChange>> {
        val dao = db().pendingChangesDao()
        return combine(dao.observeOutbox(serverId), dao.observeFavorites(serverId), dao.observePlays(serverId)) { outbox, likes, plays ->
            build(serverId, outbox, likes, plays)
        }.flowOn(dispatchers.io)
    }

    /** How many changes wait: the length of [observe], counted by the database. */
    fun observeCount(serverId: String): Flow<Int> = db().pendingChangesDao().observeCount(serverId)

    suspend fun list(serverId: String): List<PendingChange> = observe(serverId).first()

    /** The count of the active server, following a change of server, for the offline sheet and Settings. 0 with no server. */
    fun activeServerCount(activeServer: LiveData<String?> = ActiveServer.serverIdLiveData()): LiveData<Int> =
        activeServer.switchMap { id ->
            if (id == null) MutableLiveData(0) else observeCount(id).asLiveData()
        }

    companion object {
        /** For Java callers: the count of the active server. */
        @JvmStatic
        fun activeServerCountLiveData(): LiveData<Int> = UnsentChangesList().activeServerCount()
    }

    private suspend fun build(serverId: String, outbox: List<OutboxEntry>, likes: List<Favorite>, plays: List<PendingPlay>): List<PendingChange> {
        val rows = mutableListOf<PendingChange>()
        for (entry in outbox) outboxChange(serverId, entry)?.let(rows::add)
        // The newest queued like or unlike of an item is the change; older ones are replaced by it.
        val newest = LinkedHashMap<String, Favorite>()
        for (like in likes) {
            val key = like.itemKey()
            val current = newest[key]
            if (current == null || like.timestamp > current.timestamp) newest[key] = like
        }
        for ((itemKey, like) in newest) {
            val name = when {
                like.songId != null -> songTitle(serverId, like.songId)
                like.albumId != null -> albumName(serverId, like.albumId)
                like.artistId != null -> artistName(serverId, like.artistId)
                else -> null
            }
            // A like the server definitively refused is "Not accepted" and can be tried again: a star or an unstar sets a value.
            val refused = like.refusalCode != null
            rows += PendingChange("like:$itemKey", serverId, PendingChangeKind.LIKE, name,
                if (refused) PendingChangeState.REFUSED else PendingChangeState.WAITING, refused,
                like.timestamp, PendingChangeSource.Like(itemKey))
        }
        for (play in plays) {
            rows += PendingChange("legacy-play:${play.id}", serverId, PendingChangeKind.PLAY, songTitle(serverId, play.songId),
                PendingChangeState.WAITING, false, play.playedAt, PendingChangeSource.LegacyPlay(play.id))
        }
        return rows.sortedBy { it.since }
    }

    private suspend fun outboxChange(serverId: String, entry: OutboxEntry): PendingChange? {
        var action: String? = null
        var radioReason: String? = null
        var shareReason: String? = null
        val (kind, name) = when (entry.kind) {
            RatingOutbox.KIND -> {
                val intent = parse(entry, RatingIntent::class.java)
                PendingChangeKind.RATING to intent?.let { itemName(serverId, it.itemType, it.itemId) }
            }
            BookmarkPositionOutbox.KIND ->
                PendingChangeKind.BOOKMARK to parse(entry, com.gesaracino.cithara.util.Preferences.ResumePoint::class.java)?.title?.takeIf { it.isNotBlank() }
            BookmarkDeletionOutbox.KIND ->
                PendingChangeKind.BOOKMARK to parse(entry, SongRef::class.java)?.mediaId?.let { songTitle(serverId, it) }
            PlayReportOutbox.KIND ->
                PendingChangeKind.PLAY to parse(entry, SongRef::class.java)?.songId?.let { songTitle(serverId, it) }
            QueueSnapshotOutbox.KIND -> PendingChangeKind.QUEUE to null
            RadioOutbox.KIND -> {
                val radio = parse(entry, RadioAction::class.java)
                action = radio?.action
                radioReason = com.gesaracino.cithara.library.radio.RadioDeliveryReason.normalize(radio?.reason)
                PendingChangeKind.RADIO to radio?.name?.takeIf { it.isNotBlank() }
            }
            ShareRevocation.KIND -> PendingChangeKind.SHARE to null
            ShareRevocation.EDIT_KIND -> {
                val edit = parse(entry, ShareMetadataIntent::class.java)
                shareReason = edit?.reason
                PendingChangeKind.SHARE to edit?.description?.takeIf { it.isNotBlank() }
            }
            PodcastOutbox.KIND -> {
                action = parse(entry, PodcastIntent::class.java)?.action
                PendingChangeKind.PODCAST to null
            }
            PlaylistMetadataOutbox.CREATE ->
                PendingChangeKind.PLAYLIST to parse(entry, PlaylistCreateIntent::class.java)?.name?.takeIf { it.isNotBlank() }
            PlaylistMetadataOutbox.DELETE, PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.TRACKS, PlaylistMetadataOutbox.TRACKS_BLOCKED ->
                PendingChangeKind.PLAYLIST to playlistName(serverId, entry.orderingKey.removePrefix(PlaylistMetadataOutbox.KEY_PREFIX))
            else -> return null
        }
        return PendingChange("outbox:${entry.operationId}", serverId, kind, name, PendingChangeRules.stateOf(entry.state),
            PendingChangeRules.retrySafe(entry.kind, action), entry.createdAt, PendingChangeSource.Outbox(entry), radioReason, shareReason)
    }

    private fun <T> parse(entry: OutboxEntry, type: Class<T>): T? = try { gson.fromJson(entry.payload, type) } catch (_: RuntimeException) { null }

    private suspend fun itemName(serverId: String, type: RatingItemType, id: String): String? = when (type) {
        RatingItemType.SONG -> songTitle(serverId, id)
        RatingItemType.ALBUM -> albumName(serverId, id)
        RatingItemType.ARTIST -> artistName(serverId, id)
    }

    private suspend fun songTitle(serverId: String, id: String): String? =
        db().librarySongDao().getSong(serverId, id)?.title?.takeIf { it.isNotBlank() }

    private suspend fun albumName(serverId: String, id: String): String? =
        db().libraryAlbumDao().getAlbum(serverId, id)?.name?.takeIf { it.isNotBlank() }

    private suspend fun artistName(serverId: String, id: String): String? =
        db().libraryArtistDao().getArtist(serverId, id)?.name?.takeIf { it.isNotBlank() }

    private suspend fun playlistName(serverId: String, id: String): String? = withContext(dispatchers.io) {
        db().playlistDao().getPlaylistName(serverId, id)?.takeIf { it.isNotBlank() }
    }
}
