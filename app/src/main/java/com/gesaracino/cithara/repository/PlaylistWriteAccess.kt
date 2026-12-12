package com.gesaracino.cithara.repository

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.util.Preferences

/**
 * PLAYLIST-004 (F-18): the one place that answers "can the signed-in user change this playlist?".
 * Edit, rename, add to and delete are offered only where it says yes; reading, playing, downloading
 * and pinning never ask.
 *
 * What the servers send (recorded fixtures, LIB-004): `readonly` never tells ownership. Navidrome's
 * `true` means a smart or file-synced playlist, and its `false` is sent on another user's public
 * playlist too, whose writes are refused; Gonic sends no `readonly` and answers ok to a write on
 * another user's playlist without changing anything; LMS sends `false` on another user's playlist;
 * Ampache sends `true` on every playlist a user created, the signed-in owner's own included. `owner`
 * is sent by all five servers on every playlist they list and is the sign-in name, exact.
 *
 * The rules, in order:
 * 1. The owner is known and is not the signed-in user (compared trimmed, ignoring case): no.
 * 2. Where `readonly` is meaningless (the server policy
 *    [ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY] is active): yes, `readonly` is ignored,
 *    only the owner tells and rule 1 has already used it.
 * 3. `readonly` is true: no.
 * 4. Otherwise (`readonly` false or not known, owner equal or not known): yes, as before this task.
 *
 * No server `type` is compared here: the Ampache rule is asked through [ServerPolicies] only.
 *
 * Offline rows: `owner` and `readonly` are columns of the cached playlist row (database version 30),
 * so a playlist read from the local database carries both, as of the last refresh. A row cached
 * before version 30 has no `readonly` (null, not known) and so follows rule 4 until the next
 * refresh rewrites it; its owner was stored all along.
 */
object PlaylistWriteAccess {

    /** [canChange] for [playlist] under the active server's policy and the signed-in user. False for no playlist. */
    @JvmStatic
    fun canChange(playlist: Playlist?): Boolean {
        if (playlist == null) return false
        return canChange(playlist, Preferences.getUser(), readonlyIsMeaninglessOnActiveServer())
    }

    /** The playlists the signed-in user may change, in their order; null stays null. */
    @JvmStatic
    fun changeable(playlists: List<Playlist>?): List<Playlist>? {
        if (playlists == null) return null
        val user = Preferences.getUser()
        val meaningless = readonlyIsMeaninglessOnActiveServer()
        return playlists.filter { canChange(it, user, meaningless) }
    }

    /** The decision for one playlist, with the user and the server's policy given. */
    @JvmStatic
    fun canChange(playlist: Playlist, signedInUser: String?, readonlyIsMeaningless: Boolean): Boolean =
        canChange(playlist.readonly, playlist.owner, signedInUser, readonlyIsMeaningless)

    /** The decision from its four inputs; see the class comment for the rules. */
    @JvmStatic
    fun canChange(readonly: Boolean?, owner: String?, signedInUser: String?, readonlyIsMeaningless: Boolean): Boolean {
        val ownerName = owner?.trim().orEmpty()
        val userName = signedInUser?.trim().orEmpty()
        if (ownerName.isNotEmpty() && userName.isNotEmpty() && !ownerName.equals(userName, ignoreCase = true)) return false
        if (readonlyIsMeaningless) return true
        return readonly != true
    }

    /** True when the active server's `readonly` says nothing about writing (the Ampache rule is active for its profile). */
    @JvmStatic
    fun readonlyIsMeaninglessOnActiveServer(): Boolean = readonlyIsMeaningless(ServerProfileStore(), ActiveServer.current())

    @JvmStatic
    fun readonlyIsMeaningless(store: ServerProfileStore, serverId: String?): Boolean {
        if (serverId.isNullOrEmpty()) return false
        return readonlyIsMeaningless(store.get(serverId))
    }

    @JvmStatic
    fun readonlyIsMeaningless(profile: ServerProfile): Boolean =
        ServerPolicies.isActive(ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY, profile, false)
}
