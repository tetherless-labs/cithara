package com.gesaracino.cithara.repository

import android.util.Log
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.artist.ArtistExtrasStore
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * What the phone holds that a song list can show when the server cannot answer (OUX-2.04): the
 * active server's downloaded songs of a genre, of a range of years, and an artist's saved top
 * songs. Every read answers for the active server only and delivers to the callback on the main
 * thread, exactly once: an empty list when nothing matches, there is no server, or the read fails.
 */
interface SavedSongsSource {
    /** The completed downloads of any of these genres (union, in album order). */
    fun forGenres(names: List<String>, callback: Consumer<List<Child>>)

    /** The completed downloads whose year is in [from]..[to], both inclusive. */
    fun forYears(from: Int, to: Int, callback: Consumer<List<Child>>)

    /** The top songs the artist page saved for [artistId] (see `ArtistExtrasStore`). */
    fun topSongsOf(artistId: String, callback: Consumer<List<Child>>)
}

/** The production [SavedSongsSource]: Room's `download` table and the artist extras. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RoomSavedSongsSource(
    private val downloadDao: Supplier<DownloadDao> = Supplier { AppDatabase.getInstance().downloadDao() },
    private val extras: Supplier<ArtistExtrasStore> = Supplier { LibraryGraph.artistExtrasStore },
    private val activeServer: () -> String? = ActiveServer::current,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) : SavedSongsSource {
    override fun forGenres(names: List<String>, callback: Consumer<List<Child>>) {
        read(callback) { server ->
            val dao = downloadDao.get()
            val seen = HashSet<String>()
            names.flatMap { dao.getCompletedByGenreSync(server, it) }.filter { seen.add(it.id) }
        }
    }

    override fun forYears(from: Int, to: Int, callback: Consumer<List<Child>>) {
        read(callback) { server -> downloadDao.get().getCompletedByYearRangeSync(server, from, to) }
    }

    override fun topSongsOf(artistId: String, callback: Consumer<List<Child>>) {
        scope.launch {
            val server = withContext(dispatchers.io) { activeServer() }
            if (server == null) {
                withContext(dispatchers.main) { callback.accept(emptyList()) }
                return@launch
            }
            val songs = try {
                extras.get().readTopSongs(server, artistId).orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "saved top songs read failed (${e.javaClass.simpleName})")
                emptyList()
            }
            withContext(dispatchers.main) { callback.accept(songs) }
        }
    }

    private fun read(callback: Consumer<List<Child>>, query: (serverId: String) -> List<Child>) {
        scope.launch {
            val songs = try {
                withContext(dispatchers.io) { activeServer()?.let(query).orEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "saved songs read failed (${e.javaClass.simpleName})")
                emptyList()
            }
            withContext(dispatchers.main) { callback.accept(songs) }
        }
    }

    private companion object {
        const val TAG = "SavedSongsSource"
    }
}
