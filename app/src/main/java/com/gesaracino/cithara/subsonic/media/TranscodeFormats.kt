package com.gesaracino.cithara.subsonic.media

import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore

/**
 * MEDIA-006 (F-12, SUB-MEDIA-001): the transcoding formats the settings offer are the ones the active server produces.
 *
 * The three format settings (Wi-Fi, mobile data, downloads) list `raw`, `opus`, `aac`, `mp3` and `flac` (`arrays.xml`).
 * A server does not produce all of them: Navidrome answers `flac` for an MP3 file with Ogg Opus, Gonic knows `mp3` and
 * `opus` only, LMS has no `aac`, stock Ampache has no transcoder, Nextcloud Music needs ffmpeg. Which formats each server
 * produces was measured by MEDIA-005 (`stream/measure-*` fixtures) and is recorded as one rule per server type in
 * [ServerPolicies] (`*.transcode-formats`); this object holds only the offered set of each of those rules, keyed by the
 * rule id. It compares no server `type` itself: the rule being active for the profile is the whole decision.
 *
 * - [offered]: `raw` and the formats of the first active format rule of the profile; every format when none is active
 *   (no `type`, Ampache in legacy mode, a server the registry does not know), as before this task.
 * - [effective]: what is asked of the server for a stored choice: the choice itself when it is offered, `raw` (the
 *   original file) when it is not. The stored value is never rewritten, so the settings backup and a later change of
 *   server (or of the server's installation) keep the user's choice.
 *
 * A server that has no transcoder of its own in its stock installation (Ampache, Nextcloud Music without ffmpeg)
 * answers the original file to an offered format: that plays, so the format stays offered.
 *
 * The profile is the stored one ([ServerProfileStore]), so this works offline.
 */
object TranscodeFormats {
    /** The original file, no transcoding. Always offered. */
    const val RAW = "raw"

    /** Every format of the settings, in the order of `arrays.xml`. */
    @JvmField
    val ALL: List<String> = listOf(RAW, "opus", "aac", "mp3", "flac")

    /** The transcoded formats each `*.transcode-formats` rule offers, by rule id. `raw` is added by [offered]. */
    private val OFFERED_BY_RULE: Map<String, Set<String>> = mapOf(
        ServerPolicies.NAVIDROME_TRANSCODE_FORMATS to setOf("mp3", "opus", "aac"),
        ServerPolicies.GONIC_TRANSCODE_FORMATS to setOf("mp3", "opus"),
        ServerPolicies.LMS_TRANSCODE_FORMATS to setOf("mp3", "opus"),
        ServerPolicies.AMPACHE_TRANSCODE_FORMATS to setOf("mp3"),
        ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS to setOf("mp3", "opus", "aac"),
    )

    /** The ids of the rules this object has a set for. */
    @JvmStatic
    fun ruleIds(): Set<String> = OFFERED_BY_RULE.keys

    /** The transcoded formats (without `raw`) a rule offers, or null for a rule that is not a format rule. */
    @JvmStatic
    fun setOfRule(ruleId: String): Set<String>? = OFFERED_BY_RULE[ruleId]

    /** The set of the format rule that is active for [profile] (the first one, in the order of the registry), or null. */
    private fun activeSet(profile: ServerProfile): Set<String>? {
        for (rule in ServerPolicies.activeRules(profile)) {
            OFFERED_BY_RULE[rule.id]?.let { return it }
        }
        return null
    }

    /** `raw` and [set], in the order of [ALL]. */
    private fun offeredFrom(set: Set<String>): Set<String> = ALL.filterTo(LinkedHashSet()) { it == RAW || it in set }

    /**
     * The formats the server of [profile] produces, in the order of [ALL]: `raw` and the set of the active format rule,
     * or every format when no format rule is active.
     */
    @JvmStatic
    fun offered(profile: ServerProfile): Set<String> = activeSet(profile)?.let { offeredFrom(it) } ?: ALL.toSet()

    /**
     * The format to ask [profile]'s server for when [stored] is what the user chose: [stored] when it is offered,
     * [RAW] when it is not (or when nothing is stored). When no format rule is active the choice is returned as it
     * is, whatever it is.
     */
    @JvmStatic
    fun effective(stored: String?, profile: ServerProfile): String {
        val set = activeSet(profile) ?: return stored ?: RAW
        return if (stored != null && (stored == RAW || stored in set)) stored else RAW
    }

    // ---- the active server -----------------------------------------------------------------------------------------------

    /**
     * One store (and so one `Gson`) for the helpers of the active server: they run for every song when a queue is mapped
     * and again for the whole queue on a network change. The store caches no profile, it reads the preferences on each
     * [ServerProfileStore.get], so a profile change or a switch of server is seen at once. Created on first use, after
     * `App.onCreate`.
     */
    @Volatile
    private var sharedStore: ServerProfileStore? = null

    private fun store(): ServerProfileStore =
        sharedStore ?: synchronized(this) { sharedStore ?: ServerProfileStore().also { sharedStore = it } }

    /** Drops the shared store, so that the next use builds one over the preferences of the current application (tests: Robolectric builds one per test). */
    @JvmStatic
    fun resetSharedStoreForTests() {
        sharedStore = null
    }

    /** The stored profile of the server [serverId], [ServerProfile.EMPTY] for none. */
    private fun profileOf(store: ServerProfileStore, serverId: String?): ServerProfile =
        if (serverId.isNullOrEmpty()) ServerProfile.EMPTY else store.get(serverId)

    /** [offered] for the active server. */
    @JvmStatic
    fun offeredForActiveServer(): Set<String> = offered(profileOf(store(), ActiveServer.current()))

    /** [effective] for the active server. */
    @JvmStatic
    fun effectiveForActiveServer(stored: String?): String = effective(stored, profileOf(store(), ActiveServer.current()))

    /** [offered] for the server [serverId] of [store] (tests and callers that hold a store). */
    @JvmStatic
    fun offered(store: ServerProfileStore, serverId: String?): Set<String> = offered(profileOf(store, serverId))

    /** [effective] for the server [serverId] of [store]. */
    @JvmStatic
    fun effective(stored: String?, store: ServerProfileStore, serverId: String?): String = effective(stored, profileOf(store, serverId))
}
