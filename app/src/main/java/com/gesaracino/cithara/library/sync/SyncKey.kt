package com.gesaracino.cithara.library.sync

/**
 * A synchronised resource of the library cache. The enum [name] is persisted in
 * `library_sync_state.resource`, so entries must never be renamed.
 *
 * NOTE: the literal `'ALBUM_DETAIL'` in the `LibraryAlbumDao` SQL must equal
 * `SyncResource.ALBUM_DETAIL.name` (a unit test asserts it). The same holds for `'ARTIST_DETAIL'`
 * in the `LibraryArtistDao` SQL.
 */
enum class SyncResource {
    ALBUM_CATALOGUE,
    ALBUM_DETAIL,
    ALBUM_LIST,
    ARTIST_INDEX,
    ARTIST_DETAIL,
    /** The complete, server-wide `getGenres` index (scope `all`). */
    GENRE_INDEX,
    /** The complete, server-wide `getPlaylists` catalogue (scope `all`). */
    PLAYLIST_CATALOGUE,

    /**
     * The queued stars and unstars of one server (scope `all`). Used only as a single-flight key
     * for `FavoriteOutboxProcessor`: it has no TTL and no `library_sync_state` row.
     */
    FAVORITE_OUTBOX,

    /** Reserved legacy play-outbox resource; new reports use the shared outbox. */
    PLAY_OUTBOX,

    /**
     * The starred albums, artists and songs of one server (scope `all`): one `getStarred2` request
     * applied in one transaction.
     */
    STARRED,
    SERVER_FINGERPRINT,

    /**
     * The server's bookmark list behind "Continue listening" (scope `all`): one `getBookmarks`
     * request merged into the saved resume points. The points live in `Preferences`, so the row
     * only records when the server last answered.
     */
    BOOKMARKS,
}   // extended by later phases

/**
 * Identity of one unit of sync work: a resource of one server within a scope. [scope] is a folder
 * scope (see [SyncScopes]), the album id for [SyncResource.ALBUM_DETAIL], or the artist id for
 * [SyncResource.ARTIST_DETAIL].
 */
data class SyncKey(val serverId: String, val resource: SyncResource, val scope: String)

object SyncScopes {
    /** Scope of a resource that covers every music folder. */
    const val ALL = "all"

    /** The scope for a music folder id, or [ALL] when no folder is selected. */
    fun folder(folderId: String?): String = folderId ?: ALL
}
