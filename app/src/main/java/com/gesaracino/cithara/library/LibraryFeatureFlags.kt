package com.gesaracino.cithara.library

/**
 * Compile-time switches of the offline library (D-8). They are one-line hotfix levers that need
 * no schema or UI revert.
 */
object LibraryFeatureFlags {
    /**
     * When false, the album repository always runs in network-only mode: it reads from the server
     * and persists nothing.
     */
    const val OFFLINE_ALBUMS = true

    /**
     * When false, the artist repository always runs in network-only mode: it reads from the server
     * and persists nothing. The album repository is not affected.
     */
    const val OFFLINE_ARTISTS = true

    /**
     * When false, the starred repository always runs in network-only mode: it reads `getStarred2`
     * from the server and persists nothing. The album and artist repositories are not affected.
     */
    const val OFFLINE_STARRED = true

    /**
     * When false, no background work exists (D-11): `BackgroundSyncController.start()` cancels the
     * unique works `library-sync`, `library-sync-now`, `favorite-outbox` and `play-outbox`, and
     * nothing is ever enqueued afterwards (no periodic refresh, no catch-up after a failed sync, no
     * favorite flush after `starLater`, no play flush after a play was queued). The foreground
     * behaviour of Phases 3 to 5 (revalidation on screen open and the in-process favorite flush) and
     * the in-process play flush (app start, a server switch, the end of offline mode) are not affected.
     */
    const val BACKGROUND_SYNC = true
}
