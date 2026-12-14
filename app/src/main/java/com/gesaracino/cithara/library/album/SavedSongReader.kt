package com.gesaracino.cithara.library.album

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.service.EpisodeStorage
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer

/**
 * The saved copy of one song of the active server, for a link to the song when the server cannot
 * answer: the song's `library_song` row, else its completed download that is not a podcast episode. Rows of other servers and
 * downloads that are not complete are ignored. Read-only: nothing is written and nothing is
 * revalidated. Reads run off the main thread.
 */
class SavedSongReader(
    private val songDao: LibrarySongDao,
    private val downloadDao: DownloadDao,
    private val activeServerId: () -> String?,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    /** The saved song, or null when there is no active server, nothing is saved, or the read fails. */
    suspend fun read(songId: String): Child? = try {
        withContext(dispatchers.io) {
            val serverId = activeServerId()
            if (serverId == null) {
                null
            } else {
                songDao.getSong(serverId, songId)?.toChild()
                    ?: downloadDao.getOne(serverId, songId)?.takeIf {
                        // A podcast episode is not a song: it has its own saved-item reads.
                        it.downloadState == DOWNLOAD_COMPLETE && !EpisodeStorage.isPodcastType(it.type)
                    }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(TAG, "saved song read failed (${e.javaClass.simpleName})")
        null
    }

    /** Java bridge: [read], delivered to [callback] on the main thread. */
    fun cachedSongAsync(songId: String, callback: Consumer<Child?>) {
        scope.launch {
            val song = read(songId)
            withContext(dispatchers.main) { callback.accept(song) }
        }
    }

    companion object {
        private const val TAG = "SavedSongReader"
        private const val DOWNLOAD_COMPLETE = 1

        /** The reader of the app: the active server, the real database and dispatchers. */
        @OptIn(markerClass = [UnstableApi::class])
        @JvmStatic
        fun forApp(): SavedSongReader {
            val db = AppDatabase.getInstance()
            return SavedSongReader(db.librarySongDao(), db.downloadDao(), ActiveServer::current)
        }
    }
}
