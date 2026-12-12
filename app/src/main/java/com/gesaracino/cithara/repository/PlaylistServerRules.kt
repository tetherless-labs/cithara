package com.gesaracino.cithara.repository

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import java.text.Normalizer
import java.util.Locale

/**
 * PLAYLIST-005 (F-11, F-18): the two Ampache playlist rules the playlist writes ask about, and the
 * decision "does a new playlist of this name clash with one the server would reuse?".
 *
 * No server `type` is compared here: the rules are asked through [ServerPolicies] only.
 *
 * What Ampache does (LIB-004, Ampache 8.4.0, recorded under `ampache-8.4.0/createPlaylist/quirk-same-name-*`):
 * a create with the name of the caller's own public playlist reuses it (same id, no second playlist)
 * and, when songs are sent, empties and refills it. A private playlist of that name is not reused, and
 * another user's playlist is never reused (the server looks for `name`, owner and type).
 *
 * How the server compares names: its lookup is the SQL `WHERE name = ? AND user = ? AND type = ?` on a
 * table in the default collation `utf8mb4_unicode_ci`, so the match ignores case and accents. [sameName]
 * therefore folds both: a name that differs only by case or accent is a clash. The risk is one-sided: a
 * clash missed means the user's playlist is silently emptied, a clash asked too much is one extra
 * question. See [normalised].
 */
object PlaylistServerRules {

    /** True when the active server drops every parameter whose value is 0, so `songIndexToRemove=0` removes nothing. */
    @JvmStatic
    fun zeroIndexIsDropped(): Boolean = activeOnActiveServer(ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED)

    /** True when the active server reuses and refills the playlist a create with an existing name names. */
    @JvmStatic
    fun createRefillsExistingPlaylist(): Boolean = activeOnActiveServer(ServerPolicies.AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING)

    private fun activeOnActiveServer(ruleId: String): Boolean {
        val serverId = ActiveServer.current()
        if (serverId.isNullOrEmpty()) return false
        return ServerPolicies.isActive(ruleId, ServerProfileStore().get(serverId), false)
    }

    /**
     * The playlist a create named [name] would reuse on a server whose rule is active, from the
     * playlists [playlists] the app knows; null when there is none (or [ruleActive] is false, or the
     * name is blank).
     *
     * A playlist counts when it is the signed-in user's own and public, and its name is [sameName]. An
     * owner or a visibility that is not known counts as own and public: asking one question too many
     * costs a tap, missing the clash costs the user's playlist. When several qualify, the first in list order.
     */
    @JvmStatic
    fun existing(name: String?, playlists: List<Playlist>?, signedInUser: String?, ruleActive: Boolean): Playlist? {
        if (!ruleActive || playlists == null || name.isNullOrBlank()) return null
        return playlists.firstOrNull { isOwn(it, signedInUser) && it.isUniversal != false && sameName(it.name, name) }
    }

    /** True when [playlist] belongs to the signed-in user; an owner or a user that is not known counts as own. */
    private fun isOwn(playlist: Playlist, signedInUser: String?): Boolean {
        val owner = playlist.owner?.trim().orEmpty()
        val user = signedInUser?.trim().orEmpty()
        if (owner.isEmpty() || user.isEmpty()) return true
        return owner.equals(user, ignoreCase = true)
    }

    /** True when the server would take [a] and [b] for one name: equal once trimmed, case and accents ignored. */
    @JvmStatic
    fun sameName(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return normalised(a) == normalised(b)
    }

    /** The name as the server's collation reads it: trimmed, accents dropped, lower case. */
    @JvmStatic
    fun normalised(name: String): String {
        val decomposed = Normalizer.normalize(name.trim(), Normalizer.Form.NFD)
        return decomposed.filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase(Locale.ROOT)
    }
}
