package com.gesaracino.cithara.util

/**
 * The id of a download in Media3's index: `<serverId>|<songId>`.
 *
 * Downloads are per server, and a song id is unique only within one server, so the server is part
 * of the id Media3 knows the download by. Server ids are UUIDs and contain no `|`, but a song id
 * can, so the id is split at the first `|`. An id without one is the old format (the bare song id,
 * from before schema 35) and has no server.
 */
object DownloadIds {
    private const val SEPARATOR = '|'

    /** A request id read back: the server it belongs to and the song id. */
    data class Parsed(val serverId: String, val songId: String)

    @JvmStatic
    fun requestId(serverId: String, songId: String): String = "$serverId$SEPARATOR$songId"

    /** The server and song of a request id, or null for an id in the old format (no `|`). */
    @JvmStatic
    fun parse(requestId: String?): Parsed? {
        if (requestId == null) return null
        val at = requestId.indexOf(SEPARATOR)
        if (at < 0) return null
        return Parsed(requestId.substring(0, at), requestId.substring(at + 1))
    }
}
