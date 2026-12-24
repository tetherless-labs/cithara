package com.gesaracino.cithara.repository

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.database.dao.SessionMediaItemDao
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.SessionMediaItem
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * The lists the car has been given: the `session_media_item` table and the list browsed last. The car sends back only
 * the id of a row, and two libraries can use the same ids, so each list belongs to the server and library it was asked
 * of (004-3): it is used only while they are the ones in use, and an answer that arrives later is dropped.
 *
 * One limit remains: a row of another server still on the car's screen, whose id a list of the server in use also holds,
 * means the song of the server in use, because only the id arrives.
 *
 * Process scoped. The table is read and written on one thread, in the order of the calls.
 */
@OptIn(UnstableApi::class)
object CarLists {
    /** The server and library a list is asked of, and the life of the playback service it is asked in. */
    data class Origin(val server: String?, val epoch: Long, val service: Long)

    private val endedServices = AtomicLong()
    private val table = Executors.newSingleThreadExecutor()

    // Both are touched on the table thread only.
    private var stored: Origin? = null
    private var lastTimestamp = 0L

    @Volatile private var browsed: Pair<Origin, List<MediaItem>>? = null
    @Volatile private var shown: Origin? = null

    /** What a list asked now belongs to. */
    fun origin(): Origin {
        val server = ActiveServer.current()
        val epoch = server?.let { LibraryGraph.serverChangeCounter.current(it) } ?: 0L
        return Origin(server, epoch, endedServices.get())
    }

    fun isCurrent(asked: Origin?): Boolean = asked != null && asked == origin()

    /** Keeps the list browsed last; [ofTheServer] is false for the folders of the car's own tree. */
    fun browsed(asked: Origin, items: List<MediaItem>, ofTheServer: Boolean) {
        if (!isCurrent(asked)) return
        browsed = asked to items
        if (ofTheServer) shown = asked
    }

    /** The list browsed last, when it is of the server in use and holds [id]; else null. */
    fun browsedWith(id: String): List<MediaItem>? =
        browsed?.takeIf { (asked, items) -> isCurrent(asked) && items.any { it.mediaId == id } }?.second

    /** Whether the server and library in use have shown the car any list. */
    fun hasShownAList(): Boolean = isCurrent(shown)

    /** One request for a list: what it records belongs to the server and library in use when it was made. */
    class Request internal constructor(private val dao: SessionMediaItemDao) {
        private val asked = origin()

        /** False once the server or library in use is not the one the request was made for. */
        fun isCurrent(): Boolean = CarLists.isCurrent(asked)

        fun setChildrenMetadata(children: List<Child>) = store(dao, asked, children.map { SessionMediaItem(it) })

        fun setPodcastEpisodesMetadata(episodes: List<PodcastEpisode>) =
            store(dao, asked, episodes.map { SessionMediaItem(it) })

        fun setInternetRadioStationsMetadata(stations: List<InternetRadioStation>) =
            store(dao, asked, stations.map { SessionMediaItem(it) })
    }

    private fun store(dao: SessionMediaItemDao, asked: Origin, rows: List<SessionMediaItem>) {
        table.execute {
            if (!isCurrent(asked)) return@execute
            if (stored != asked) dao.deleteAll()
            // the timestamp is what tells one list from the next
            lastTimestamp = maxOf(System.currentTimeMillis(), lastTimestamp + 1)
            rows.forEach { it.timestamp = lastTimestamp }
            dao.insertAll(rows)
            stored = asked
            shown = asked
        }
    }

    /** The newest list that holds [id], empty when the server in use has none. Waits for the writes before it. */
    fun newestWith(dao: SessionMediaItemDao, id: String): List<MediaItem> = table.submit(
        Callable {
            if (!isCurrent(stored)) return@Callable emptyList<MediaItem>()
            val timestamp = dao.get(id)?.timestamp ?: return@Callable emptyList<MediaItem>()
            dao.get(timestamp).map { it.getMediaItem() }
        }
    ).get()

    /** Empties what belongs to a server or library that is no longer in use. */
    fun forgetOthers(dao: SessionMediaItemDao) {
        if (!isCurrent(browsed?.first)) browsed = null
        table.execute { if (!isCurrent(stored)) clear(dao) }
    }

    /** Empties everything, at the end of the playback service; answers still on their way are dropped. */
    fun forgetAll(dao: SessionMediaItemDao) {
        endedServices.incrementAndGet()
        browsed = null
        table.execute { clear(dao) }
    }

    private fun clear(dao: SessionMediaItemDao) {
        dao.deleteAll()
        stored = null
    }
}
