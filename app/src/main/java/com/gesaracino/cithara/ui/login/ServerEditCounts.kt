package com.gesaracino.cithara.ui.login

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.outbox.UnsentChanges
import com.gesaracino.cithara.util.FolderDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * What a server entry has on this phone, counted before an edit of it is saved: its downloads, finished or waiting,
 * with those that wait for a folder and have no row yet, and its unsent changes. Null when a count failed.
 */
data class ServerEditCounts(val downloads: Int?, val unsent: Int?) {
    @OptIn(UnstableApi::class)
    class Source(
        private val rows: (String) -> Int = { AppDatabase.getInstance().downloadDao().getEveryRowSync(it).size },
        private val folderSongs: (Context, String) -> Int = { context, id -> FolderDownloads.pendingSongIds(context, id).size },
        private val unsent: suspend (String) -> Int = { UnsentChanges.shared.count(it) },
        private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    ) {
        suspend fun count(context: Context, serverId: String): ServerEditCounts = withContext(dispatchers.io) {
            ServerEditCounts(
                orNull { rows(serverId) + folderSongs(context, serverId) },
                orNull { unsent(serverId) },
            )
        }

        private inline fun orNull(count: () -> Int): Int? = try {
            count()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
}
