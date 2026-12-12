package com.gesaracino.cithara.util

import com.gesaracino.cithara.model.Download

/**
 * Removes every download of one server when the server is deleted (never when its address or user
 * changes). Which storage holds a download is decided per row from its `download_uri`, not from the
 * current storage setting, because the setting may have changed since the song was saved:
 *
 * - `http`/`https`: a Media3 download (also queued or failed): removed by its request id.
 * - `content:`/`file:`: a file in the user's download folder: deleted like "Remove download" does.
 * - empty or anything else: the storage is unknown, so only the Media3 removal by request id is
 *   asked (a no-op when Media3 has no such entry) and no file is touched, since the folder files
 *   are matched by artist, title and album and a guess could delete another server's file.
 *
 * In every case the row goes. Pending folder works of the server (with or without a row) are
 * cancelled first. Other servers' rows, works and Media3 entries are never touched. Blocks: call
 * off the main thread.
 */
object ServerDownloadPurge {
    /** What the purge needs from the app; a test replaces it. */
    interface Backend {
        fun cancelFolderWorks(serverId: String)
        fun rowsOf(serverId: String): List<Download>
        fun removeMedia3(requestId: String)
        fun deleteFolderFile(row: Download)
        fun deleteRows(serverId: String, ids: List<String>)
    }

    @JvmStatic
    fun purge(serverId: String, backend: Backend) {
        if (serverId.isEmpty()) return
        backend.cancelFolderWorks(serverId)
        val rows = backend.rowsOf(serverId).filter { it.serverId == serverId }
        for (row in rows) {
            val uri = row.downloadUri.orEmpty().trim().lowercase()
            if (uri.startsWith("content:") || uri.startsWith("file:")) {
                backend.deleteFolderFile(row)
            } else {
                // http(s), empty or unknown.
                backend.removeMedia3(DownloadIds.requestId(serverId, row.id))
            }
        }
        if (rows.isNotEmpty()) backend.deleteRows(serverId, rows.map { it.id })
    }
}
