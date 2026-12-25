package com.gesaracino.cithara.subsonic.protocol

/**
 * The Subsonic API version that introduced each operation, so an operation the server's reported
 * `version` predates can be treated as unsupported without a request (EXT-006, F-22, SUB-REQ-003).
 *
 * Source of the table: the "## <operation> — since <version>" lines of `docs/api/evidence/spec-endpoints.md`,
 * which were read from the OpenSubsonic specification (`opensubsonic/open-subsonic-api`, commit
 * `dfbfccf427c2dd33f6a9effd68a5de427c2aec83`, public documentation). The table was generated once from
 * that file by a throw-away script kept outside the repository; edit it by hand only to follow the
 * specification.
 *
 * What is left out, on purpose: the OpenSubsonic-only operations, which have no Subsonic version and
 * are governed by the extensions the server lists, not by its version (`getOpenSubsonicExtensions`,
 * which the specification gives only an OpenSubsonic version, and `getLyricsBySongId`, extension
 * `songLyrics`). An operation that is not in the table (those two, and any name the specification does
 * not list) is never refused by version.
 *
 * Keys are operation names as sent on the wire, without a trailing `.view`, case sensitive (the same
 * keys [com.gesaracino.cithara.subsonic.capability.OperationCapabilities] uses).
 */
object OperationVersions {
    private val INTRODUCED_IN: Map<String, String> = mapOf(
        "ping" to "1.0.0",
        "getMusicFolders" to "1.0.0",
        "getIndexes" to "1.0.0",
        "getMusicDirectory" to "1.0.0",
        "getGenres" to "1.9.0",
        "getArtists" to "1.8.0",
        "getArtist" to "1.8.0",
        "getAlbum" to "1.8.0",
        "getSong" to "1.8.0",
        "getArtistInfo2" to "1.11.0",
        "getAlbumInfo2" to "1.14.0",
        "getSimilarSongs" to "1.11.0",
        "getSimilarSongs2" to "1.11.0",
        "getTopSongs" to "1.13.0",
        "getAlbumList2" to "1.8.0",
        "getRandomSongs" to "1.2.0",
        "getSongsByGenre" to "1.9.0",
        "getStarred2" to "1.8.0",
        "search3" to "1.8.0",
        "getPlaylists" to "1.0.0",
        "getPlaylist" to "1.0.0",
        "createPlaylist" to "1.2.0",
        "updatePlaylist" to "1.8.0",
        "deletePlaylist" to "1.2.0",
        "star" to "1.8.0",
        "unstar" to "1.8.0",
        "setRating" to "1.6.0",
        "scrobble" to "1.5.0",
        "getBookmarks" to "1.9.0",
        "createBookmark" to "1.9.0",
        "deleteBookmark" to "1.9.0",
        "getPlayQueue" to "1.12.0",
        "savePlayQueue" to "1.12.0",
        "getPodcasts" to "1.6.0",
        "getNewestPodcasts" to "1.13.0",
        "refreshPodcasts" to "1.9.0",
        "createPodcastChannel" to "1.9.0",
        "deletePodcastChannel" to "1.9.0",
        "deletePodcastEpisode" to "1.9.0",
        "downloadPodcastEpisode" to "1.9.0",
        "getInternetRadioStations" to "1.9.0",
        "createInternetRadioStation" to "1.16.0",
        "updateInternetRadioStation" to "1.16.0",
        "deleteInternetRadioStation" to "1.16.0",
        "getShares" to "1.6.0",
        "createShare" to "1.6.0",
        "updateShare" to "1.6.0",
        "deleteShare" to "1.6.0",
        "startScan" to "1.15.0",
        "getScanStatus" to "1.15.0",
        "getLyrics" to "1.2.0",
        "stream" to "1.0.0",
        "download" to "1.0.0",
        "getCoverArt" to "1.0.0",
    )

    /** The table, parsed once. A malformed entry would be a programming error and is simply left out. */
    private val parsed: Map<String, List<Int>> =
        INTRODUCED_IN.mapNotNull { (operation, version) -> parse(version)?.let { operation to it } }.toMap()

    /** The number of operations in the table. */
    val size: Int get() = parsed.size

    /** The version [operation] was introduced in (for example `1.16.0`), or null when it is not in the table. */
    fun introducedIn(operation: String): String? = INTRODUCED_IN[operation]

    /**
     * True when a server that reports [serverApiVersion] may have [operation]. True when the version is
     * null, blank or not readable, and when the operation is not in the table: missing knowledge never
     * blocks a request. False only when both are known and the server's version is lower than the one
     * that introduced the operation. Versions are compared per numeric component (1.9.0 is lower
     * than 1.10.0); a missing component counts as 0 (`1.16` equals `1.16.0`).
     */
    fun isAvailable(operation: String, serverApiVersion: String?): Boolean {
        val introduced = parsed[operation] ?: return true
        val server = parse(serverApiVersion) ?: return true
        return compare(server, introduced) >= 0
    }

    /**
     * The numeric components of [version], or null when it is null, blank or does not start with a
     * number. Anything after a component's digits is ignored (`1.16.1-beta` reads as 1.16.1); a
     * component without digits ends the version (`1.x` reads as 1).
     */
    internal fun parse(version: String?): List<Int>? {
        val text = version?.trim().orEmpty()
        if (text.isEmpty()) return null
        val parts = ArrayList<Int>(3)
        for (piece in text.split('.')) {
            val digits = piece.takeWhile { it in '0'..'9' }
            if (digits.isEmpty()) break
            // More than nine digits cannot be a version of this API; refuse rather than overflow.
            parts += digits.toIntOrNull() ?: return null
            if (digits.length != piece.length) break
        }
        return parts.takeIf { it.isNotEmpty() }
    }

    /**
     * Compares two versions per numeric component (see [parse]; a missing component counts as 0). Null when either one
     * is null, blank or not readable.
     */
    internal fun compareVersions(a: String?, b: String?): Int? {
        val left = parse(a) ?: return null
        val right = parse(b) ?: return null
        return compare(left, right)
    }

    private fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val c = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
