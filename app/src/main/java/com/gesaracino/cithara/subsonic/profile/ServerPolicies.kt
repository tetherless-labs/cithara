package com.gesaracino.cithara.subsonic.profile

import com.gesaracino.cithara.subsonic.protocol.OperationVersions

/**
 * One documented server defect (or server demand) the client cannot detect from the server's
 * capabilities, with the evidence that justifies it. Rules are data: they say nothing about what a
 * caller does about them.
 *
 * Ids are stable strings (`<server>.<what>`); consumers refer to a rule by [id] and an id is never
 * reused for another meaning.
 */
data class ServerPolicyRule(
    /** Stable id, for example `lms.random-songs-ignores-genre-years`. */
    val id: String,
    /**
     * The server `type` the rule is about, as the server sends it in the `ping` answer (stored in
     * [ServerProfile.type]). Matched exactly, ignoring case.
     */
    val serverType: String,
    /** The server version the rule was read from in the server's source (not a confirmation). */
    val auditedVersion: String,
    /** What the server does, in one sentence. */
    val reason: String,
    /**
     * Where it is written: the evidence note (`docs/api/evidence/server-*.md`, section and line) and
     * the server's own source file and lines the note cites.
     */
    val source: String,
    /** The finding id in `docs/api/API_INTEROPERABILITY_FINDINGS.md`, for example `F-15`. */
    val finding: String,
    /**
     * True once the behaviour was seen on a running server and recorded as fixtures: LIB-004's
     * `quirk-*` fixtures, MEDIA-005's `stream/measure-*` fixtures. A rule is confirmed only from such
     * live evidence, and `ServerPolicyEvidenceTest` fails for a confirmed rule whose fixtures it does
     * not read. A rule that is not confirmed rests on source evidence only.
     */
    val confirmed: Boolean = false,
    /** Server versions the behaviour was seen on; empty until confirmed. */
    val confirmedVersions: List<String> = emptyList(),
    /** When it was last confirmed (ISO date), or null when never. REL-001 re-checks it. */
    val lastConfirmedDate: String? = null,
    /** The server version of the last confirmation, or null when never. */
    val lastConfirmedServerVersion: String? = null,
    /**
     * Operations the server's OFFICIAL documentation says it does not implement, by operation name.
     * Empty for every other rule. A rule that lists operations must name the documentation page in
     * [source]; what a server answers to an operation is not a reason to list it.
     */
    val documentedUnsupportedOperations: Set<String> = emptySet(),
    /**
     * With [documentedUnsupportedOperations]: the lowest server version (the `serverVersion` of `ping`) the
     * documentation covers, inclusive; null for no lower limit. Compared per numeric component.
     */
    val documentedFromVersion: String? = null,
    /** With [documentedUnsupportedOperations]: the highest server version the documentation covers, inclusive; null for no upper limit. */
    val documentedUntilVersion: String? = null,
)

/** What a playlist write that does not name the visibility does with it, on the server that answered. */
enum class PlaylistWritePolicy {
    /** Navidrome, Gonic and LMS: the visibility stays as it is. */
    KEEPS,
    /** Nextcloud Music: the visibility stays, and `public` itself is ignored. */
    KEEPS_AND_IGNORES,
    /** Ampache, named by the answer just read: an update makes the playlist private, a replacement makes it public. */
    SETS,
    /** Ampache by the stored type only, because the answer names no type. */
    SETS_UNPROVEN,
    /** A server that is none of the five, or does not say what it is. */
    UNKNOWN;

    val keeps: Boolean get() = this == KEEPS || this == KEEPS_AND_IGNORES
    val sets: Boolean get() = this == SETS || this == SETS_UNPROVEN
}

/**
 * The one place where server-specific behaviour is decided (AA-01): no other code compares the
 * server `type`. A consumer asks [isActive] (or [activeRule]) with the active server's
 * [ServerProfile] and acts only when the rule is active.
 *
 * What the registry guarantees:
 * - No rule is active for a profile whose `type` is null, empty or blank (a server that sent no
 *   `type`, or an unknown server never meets a workaround), or whose `type` is none of the rules'
 *   types. Type matching is exact (no trimming, no partial match) and ignores case.
 * - A rule that is not [ServerPolicyRule.confirmed] is **inactive by default**. A consumer that may
 *   act on source evidence alone must say so explicitly with `allowUnconfirmed = true`; only
 *   [documentsUnsupported] does today (a server's own documentation is its evidence), and a source-audit
 *   test (`ServerPoliciesTest`) fails if any other code outside this file does. A new use is a decision,
 *   taken by changing that test.
 * - A confirmed rule is active for every server version of its type; REL-001 re-checks the rules
 *   when a server version changes.
 *
 * Server `type` strings (what each target server sends in `type` of `ping`, from the evidence
 * notes): LMS `lms`; Ampache `ampache` (only in OpenSubsonic mode: in legacy mode it sends none, so
 * no rule ever activates); Navidrome `navidrome`; Nextcloud Music `nextcloud music` (the ownCloud
 * line is expected to send `owncloud music`, not confirmed, so no rule covers it); Gonic `gonic`
 * (two rules: the transcoding formats it produces, MEDIA-006, and how it sends an empty podcast list). A server that
 * sends no `type` never activates any rule.
 */
object ServerPolicies {
    /** Verified create semantics: the server creates a separate playlist for a reused name. */
    fun createsSeparatePlaylistForSameName(profile: ServerProfile): Boolean =
        profile.isRefreshed && profile.type?.equals(TYPE_NAVIDROME, ignoreCase = true) == true
    /**
     * What a playlist write without `public` does (BS-000-713). The server is the one [answerType], the `type` of the
     * answer just read, names. An answer that names none is taken for Ampache when the [stored] profile says so, without
     * what only a proven answer allows, and is unknown otherwise. Without an answer in hand, pass the stored type as
     * [answerType] through [playlistWritePolicyOfStoredType].
     *
     * Measured on the test servers on 2026-12-31: Navidrome 0.64.2, Gonic 0.23.0 and LMS 3.82.0 keep the visibility with
     * every write; Nextcloud Music 3.3.1 ignores the field. These four are not rules of [RULES]: no recorded fixture shows
     * a state read back after a write. Ampache is the rule [AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY].
     */
    fun playlistWritePolicy(answerType: String?, stored: ServerProfile): PlaylistWritePolicy {
        if (answerType.isNullOrBlank()) {
            return if (setsPlaylistVisibility(stored)) PlaylistWritePolicy.SETS_UNPROVEN else PlaylistWritePolicy.UNKNOWN
        }
        return when {
            setsPlaylistVisibility(ServerProfile(type = answerType)) -> PlaylistWritePolicy.SETS
            answerType.equals(TYPE_NEXTCLOUD_MUSIC, ignoreCase = true) -> PlaylistWritePolicy.KEEPS_AND_IGNORES
            listOf(TYPE_NAVIDROME, TYPE_GONIC, TYPE_LMS).any { answerType.equals(it, ignoreCase = true) } ->
                PlaylistWritePolicy.KEEPS
            else -> PlaylistWritePolicy.UNKNOWN
        }
    }

    /** [playlistWritePolicy] where no answer is in hand: what the [stored] profile alone says. */
    fun playlistWritePolicyOfStoredType(stored: ServerProfile): PlaylistWritePolicy = playlistWritePolicy(stored.type, stored)

    private fun setsPlaylistVisibility(profile: ServerProfile): Boolean =
        isActive(AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY, profile)

    /**
     * The visibility a playlist answer of a server of [serverType] states by [flag] (`public`), null when it states none.
     * Navidrome and Gonic leave the flag out of a private playlist (measured on 2026-12-31).
     */
    fun playlistVisibility(serverType: String?, flag: Boolean?): Boolean? = flag
        ?: false.takeIf { listOf(TYPE_NAVIDROME, TYPE_GONIC).any { serverType.equals(it, ignoreCase = true) } }

    /** [playlistVisibility] of a playlist saved from an earlier answer, by the [stored] profile. */
    fun savedPlaylistVisibility(stored: ServerProfile, flag: Boolean?): Boolean? = playlistVisibility(stored.type, flag)

    /** `type` sent by LMS. */
    const val TYPE_LMS = "lms"

    /**
     * Ampache keeps a share's expiry as a whole number of days, so the date it lists is less than a day away from the
     * one that was sent (consumer: the queued share edit, which compares the two). Recorded on 8.4.0: a share created
     * at 07:51:12 was sent the expiry 1798243200000 (2026-12-26T00:00:00Z) and lists 2026-12-26T07:51:12+00:00
     * (fixtures `ampache-8.4.0/updateShare/description-and-expiry` and `ampache-8.4.0/getShares/after-update`,
     * read by `ShareEditUnknownOutcomeTest`).
     */
    fun keepsShareExpiryInWholeDays(profile: ServerProfile): Boolean =
        profile.type?.equals(TYPE_AMPACHE, ignoreCase = true) == true

    /** `type` sent by Ampache in OpenSubsonic mode. */
    const val TYPE_AMPACHE = "ampache"

    /** `type` sent by Navidrome. */
    const val TYPE_NAVIDROME = "navidrome"

    /** `type` sent by the Nextcloud line of the Music app. */
    const val TYPE_NEXTCLOUD_MUSIC = "nextcloud music"

    /** `type` sent by Gonic. */
    const val TYPE_GONIC = "gonic"

    /** Every playlist write sets the visibility on Ampache (consumers: the playlist outbox, BS-000-713 and BS-000-740). */
    const val AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY = "ampache.playlist-writes-set-visibility"

    /** LMS ignores `genre`, `fromYear` and `toYear` of `getRandomSongs` (consumer: LIB-005). */
    const val LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS = "lms.random-songs-ignores-genre-years"

    /** Ampache drops every parameter whose value is `0` (consumers: PLAYLIST-005, SYNC-005). */
    const val AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED = "ampache.zero-valued-parameters-dropped"

    /** Ampache reuses and refills a playlist created with an existing name (consumer: PLAYLIST-005). */
    const val AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING = "ampache.create-playlist-refills-existing"

    /** Ampache fails a radio station sent without `homepageUrl` (consumer: SYNC-002). */
    const val AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL = "ampache.radio-station-needs-homepage-url"

    /** Navidrome accepts a bare artist id as the id of `getCoverArt` (consumer: MEDIA-008). */
    const val NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID = "navidrome.cover-art-accepts-bare-artist-id"

    /** LMS refuses the account password; it needs the API key (consumer: AUTH-006, hints only). */
    const val LMS_ACCOUNT_PASSWORD_REFUSED = "lms.account-password-refused"

    /** Ampache token sign-in refuses the account password (consumer: AUTH-006, hints only). */
    const val AMPACHE_ACCOUNT_PASSWORD_REFUSED = "ampache.account-password-refused"

    /** Nextcloud Music refuses the account password; it needs an API password (consumer: AUTH-006). */
    const val NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED = "nextcloud-music.account-password-refused"

    /**
     * Ampache sends `readonly: true` on every playlist a user created, the signed-in owner's own included although the
     * owner's writes work, so `readonly` cannot tell which playlists to make read-only; `owner` can (consumer: PLAYLIST-004).
     */
    const val AMPACHE_OWN_PLAYLISTS_MARKED_READONLY = "ampache.own-playlists-marked-readonly"

    /**
     * Navidrome produces `mp3`, `opus` and `aac` from every source, with and without a bitrate limit; it answers `flac`
     * for a lossy source with Ogg Opus (consumer: MEDIA-006, `TranscodeFormats`).
     */
    const val NAVIDROME_TRANSCODE_FORMATS = "navidrome.transcode-formats"

    /** Gonic produces `mp3` and `opus` only; `aac` and `flac` are answered with the original file (consumer: MEDIA-006). */
    const val GONIC_TRANSCODE_FORMATS = "gonic.transcode-formats"

    /** LMS produces `mp3` and `opus`; `aac` is answered with the original and `flac` with a limit fails (consumer: MEDIA-006). */
    const val LMS_TRANSCODE_FORMATS = "lms.transcode-formats"

    /**
     * Ampache produces `mp3` only, and only through the server's transcoder; `opus`, `aac` and `flac` are answered with
     * another format or an error (consumer: MEDIA-006).
     */
    const val AMPACHE_TRANSCODE_FORMATS = "ampache.transcode-formats"

    /**
     * Nextcloud Music (v3.3.1) produces `mp3`, `opus` and `aac` through ffmpeg; `flac` with a limit is an error document
     * (consumer: MEDIA-006).
     */
    const val NEXTCLOUD_MUSIC_TRANSCODE_FORMATS = "nextcloud-music.transcode-formats"

    /**
     * Gonic sends an empty list of podcast channels, and of newest episodes, as `null`; a channel without episodes leaves
     * its `episode` member out (consumers: every reader of the two lists, which otherwise takes `null` for no list; asked
     * through [sendsEmptyPodcastListsAsNull]).
     */
    const val GONIC_EMPTY_PODCAST_LISTS_AS_NULL = "gonic.empty-podcast-lists-as-null"

    /**
     * True when a server of [serverType] means an empty podcast list (channels, newest episodes) by `null`. Pass the
     * `type` of the answer that holds the list: the rule is then that of the server that answered, also before its profile
     * is stored, and for the HTTP cache, which knows no saved server.
     */
    fun sendsEmptyPodcastListsAsNull(serverType: String?): Boolean =
        isActive(GONIC_EMPTY_PODCAST_LISTS_AS_NULL, ServerProfile(type = serverType))

    /**
     * Every rule known today. All sixteen are confirmed on a running server (LIB-004, 2026-11-26 and 2026-11-27; MEDIA-005,
     * 2026-11-27; the Gonic podcast lists, 2026-12-29; the visibility writes of Ampache, recorded on 2026-11-26) and are
     * active. A rule is confirmed only from live evidence recorded as
     * fixtures (LIB-004's `quirk-*`, MEDIA-005's `stream/measure-*`, the recorded answers of a list), and
     * `ServerPolicyEvidenceTest` fails for a confirmed rule that names no recorded evidence or whose fixtures do not show
     * what the rule says.
     */
    val RULES: List<ServerPolicyRule> = listOf(
        ServerPolicyRule(
            id = LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS,
            serverType = TYPE_LMS,
            auditedVersion = "3.82.0",
            reason = "getRandomSongs ignores genre, fromYear and toYear and returns unfiltered random songs, without an error " +
                "(confirmed live: a genre that does not exist and the years 1900 to 1900 still return a full list of songs of every genre and year).",
            source = "docs/api/evidence/server-lms.md section 3b line 186 and section 10 line 521 " +
                "(server source src/libs/subsonic/impl/endpoints/AlbumSongLists.cpp:255-279)",
            finding = "F-15",
            confirmed = true,
            confirmedVersions = listOf("3.82.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "3.82.0",
        ),
        ServerPolicyRule(
            id = AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "The request parser keeps a parameter only if its value is truthy, so every parameter whose value is 0 is dropped " +
                "before the handler sees it. Seen live: songIndexToRemove=0 is answered ok and removes nothing (among other indexes only " +
                "the others go), rating=0 and a bookmark position=0 are answered error 10, a count of 0 in search3 and getRandomSongs size=0 " +
                "fall back to the server's default instead of giving none.",
            source = "docs/api/evidence/server-ampache.md section 2 'Request-parameter parser' line 99 " +
                "(server source SubsonicApiApplication.php:451)",
            finding = "F-11",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "8.4.0",
        ),
        ServerPolicyRule(
            id = AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "createPlaylist with the name of the caller's existing public playlist reuses it (same id, no second playlist) and, " +
                "when songs are sent, empties and refills it instead of creating a new one; with no songs it is reused and keeps its songs. " +
                "A private playlist of that name is not reused: a new one is made.",
            source = "docs/api/evidence/server-ampache.md section 3 'Playlists' line 148, section 8 line 351, " +
                "section 10 line 387 (server source OpenSubsonic/Handler/PlaylistHandler.php:54-103, " +
                "Repository/Model/Playlist.php:142-157)",
            finding = "F-18",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "8.4.0",
        ),
        ServerPolicyRule(
            id = AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "createInternetRadioStation and updateInternetRadioStation read homepageUrl without a default: omitting it fails " +
                "with error 0 ('Error creating response.') and changes nothing. An empty homepageUrl fails the same way (the parser drops " +
                "it like a 0), so an empty value is no workaround; a single space is accepted by a create and by an update alike, and the " +
                "station is stored with an empty home page (read back as \"\"; SYNC-002 recorded both).",
            source = "docs/api/evidence/server-ampache.md section 3 'Internet radio' lines 188-189, section 10 line 392 " +
                "(server source OpenSubsonic/Handler/InternetRadioHandler.php:66,166)",
            finding = "F-19",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "8.4.0",
        ),
        ServerPolicyRule(
            id = NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID,
            serverType = TYPE_NAVIDROME,
            auditedVersion = "0.64.2",
            reason = "getCoverArt accepts a bare artist id (the id getArtist gives, with no 'ar-' prefix or timestamp) and answers an image " +
                "(HTTP 200, image/webp), as it does for a bare album id. On the test library, where no artist has a picture, that image is " +
                "Navidrome's artist placeholder (the same bytes for every artist, not a picture of the artist, and not the album placeholder); " +
                "whether it serves the artist's own picture where one exists was not seen. Song, playlist and radio ids were not tried.",
            source = "docs/api/evidence/server-navidrome.md section 3 'Media' line 208 and section 5 lines 283-285 " +
                "(server source core/artwork/artwork.go:370-385, model/artwork_id.go:83-111)",
            finding = "F-16",
            confirmed = true,
            confirmedVersions = listOf("0.64.2"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "0.64.2",
        ),
        ServerPolicyRule(
            id = LMS_ACCOUNT_PASSWORD_REFUSED,
            serverType = TYPE_LMS,
            auditedVersion = "3.82.0",
            reason = "The Subsonic layer authenticates only against the user's own API key: any other value (the account password) is " +
                "refused with error 40, in token and in plain-password mode; the key is accepted in both. The test accounts have no web " +
                "password (the server uses its http-headers backend), so the refusal was seen with a stand-in text, not with a real account password.",
            source = "docs/api/evidence/server-lms.md section 2 'Authentication' lines 72 and 81-82, section 10 line 493 " +
                "(server source src/libs/subsonic/impl/AuthUtils.cpp:42-52,107-115,154)",
            finding = "F-06",
            confirmed = true,
            confirmedVersions = listOf("3.82.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "3.82.0",
        ),
        ServerPolicyRule(
            id = AMPACHE_ACCOUNT_PASSWORD_REFUSED,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "Token sign-in is checked against the per-user 'Subsonic Password' or the API key, so a token made with the account " +
                "password is refused with error 40 (never 41, so no fallback is tried); a token made with the Subsonic password is accepted, " +
                "and plain p sign-in still accepts the account password.",
            source = "docs/api/evidence/server-ampache.md section 1 line 43, section 2 'Authentication' lines 71-75, " +
                "section 10 line 385 (server source Authentication/AuthenticationManager.php:133-172)",
            finding = "F-06",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "8.4.0",
        ),
        ServerPolicyRule(
            id = NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED,
            serverType = TYPE_NEXTCLOUD_MUSIC,
            auditedVersion = "3.3.1",
            reason = "A separate API password, generated in the Music settings, is mandatory; the Nextcloud account password is never accepted. " +
                "Seen live: a plain (Legacy) ping with the account's own web password is answered error 40 ('Wrong username or password'), " +
                "the same value as a token (t, s) is answered error 41 like any token (a token is never accepted: the server keeps only a hash " +
                "of the API password), and the API password in p is accepted.",
            source = "docs/api/evidence/server-nextcloud-music.md section 1 line 30, section 2 line 61, " +
                "section 12.1 line 383 (server source v3.3.1 lib/Middleware/SubsonicMiddleware.php:115-131, " +
                "lib/Controller/SettingController.php:195-216; v2.6.2 :108-124 and :182-205)",
            finding = "F-06",
            confirmed = true,
            confirmedVersions = listOf("3.3.1"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "3.3.1",
        ),
        ServerPolicyRule(
            id = AMPACHE_OWN_PLAYLISTS_MARKED_READONLY,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "getPlaylists and getPlaylist send readonly true on every playlist a user created, the signed-in owner's own (public or " +
                "private) included, although the owner's writes are accepted; another user's public playlist carries readonly true too and its " +
                "writes are refused with error 50; only the system smart playlists (owner 'System') carry readonly false. So on Ampache " +
                "readonly says nothing about whether the signed-in user may write: the owner does (owner equal to the sign-in name).",
            source = "docs/api/evidence/server-ampache.md section 3 'Playlists' line 146 (server source OpenSubsonic/Handler/PlaylistHandler.php:191-225); " +
                "seen live by INTEG-024 and INTEG-033 (FU-58)",
            finding = "F-18",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "8.4.0",
        ),
        ServerPolicyRule(
            id = NAVIDROME_TRANSCODE_FORMATS,
            serverType = TYPE_NAVIDROME,
            auditedVersion = "0.64.2",
            reason = "Measured on a FLAC and an MP3 file, with no limit and with 128 kbps: mp3 arrives as MP3, opus as Ogg Opus and aac as " +
                "AAC (ADTS), from both sources. flac arrives as FLAC from a FLAC file but as Ogg Opus from an MP3 file (a lossy source cannot " +
                "be turned into FLAC: the server falls back to Opus without saying so), so flac is not offered.",
            source = "docs/api/evidence/server-navidrome.md section 6 lines 316-325 (server source " +
                "core/stream/decider.go:262-266,371-397, legacy_client.go:80-87); MEDIA-005 stream/measure-default-* fixtures",
            finding = "F-12",
            confirmed = true,
            confirmedVersions = listOf("0.64.2"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "0.64.2",
        ),
        ServerPolicyRule(
            id = GONIC_TRANSCODE_FORMATS,
            serverType = TYPE_GONIC,
            auditedVersion = "0.23.0",
            reason = "Measured on a FLAC and an MP3 file: mp3 arrives as MP3 and opus as Ogg Opus when the limit is 0 (and, with a limit, " +
                "when it is below the source's bitrate: the test FLAC is about 99 kbps, so 128 gave the original file, which is the server's " +
                "choice). aac and flac are not formats the server knows: it answers the original file whatever was asked, so they are not offered.",
            source = "docs/api/evidence/server-gonic.md section 6 lines 263-271 (server source transcode/transcode.go:25-36,85-86)",
            finding = "F-12",
            confirmed = true,
            confirmedVersions = listOf("0.23.0"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "0.23.0",
        ),
        ServerPolicyRule(
            id = LMS_TRANSCODE_FORMATS,
            serverType = TYPE_LMS,
            auditedVersion = "3.82.0",
            reason = "Measured on a FLAC and an MP3 file, with no limit and with 128 kbps: mp3 arrives as MP3 and opus as Ogg Opus. aac is " +
                "answered with the original file, silently (FLAC from a FLAC, MP3 from an MP3), so it is not offered. flac with a limit from " +
                "an MP3 file is answered HTTP 400, so flac is not offered either.",
            source = "docs/api/evidence/server-lms.md section 6 lines 223 and 334-338 (server source " +
                "TranscodeResourceHandler.cpp:53-90, MimeType.cpp:53)",
            finding = "F-12",
            confirmed = true,
            confirmedVersions = listOf("3.82.0"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "3.82.0",
        ),
        ServerPolicyRule(
            id = AMPACHE_TRANSCODE_FORMATS,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "Measured on a FLAC and an MP3 file in the stock install (no transcoder: every request is answered with the original file) " +
                "and with the server's transcoder: mp3 arrives as MP3 with and without a limit. opus arrives as Ogg Opus only from the FLAC file with a " +
                "limit and as MP3 otherwise; aac with a limit from the FLAC file is HTTP 500 and MP3 otherwise; flac without a limit arrives as MP3. So only mp3 is " +
                "offered, and it needs the server's transcoder (without it the original file plays).",
            source = "docs/api/evidence/server-ampache.md section 6 lines 292-299 (server source Stream.php:737-744, Song.php:2197-2246)",
            finding = "F-12",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "8.4.0",
        ),
        ServerPolicyRule(
            id = NEXTCLOUD_MUSIC_TRANSCODE_FORMATS,
            serverType = TYPE_NEXTCLOUD_MUSIC,
            auditedVersion = "3.3.1",
            reason = "Measured on a FLAC and an MP3 file, in the stock install (no ffmpeg: every request is answered with the original file) " +
                "and with ffmpeg: mp3 arrives as MP3, opus as Ogg Opus and aac as AAC (ADTS), with and without a limit. flac with a limit is " +
                "HTTP 200 carrying a Subsonic XML error (code 0), so flac is not offered. The three formats need ffmpeg on the server " +
                "(without it the original file plays).",
            source = "docs/api/evidence/server-nextcloud-music.md section 12.3 lines 436-439 (server source " +
                "AudioTranscodeResponse.php:28-75, AudioTranscodeService.php:31-73)",
            finding = "F-12",
            confirmed = true,
            confirmedVersions = listOf("3.3.1"),
            lastConfirmedDate = "2026-11-27",
            lastConfirmedServerVersion = "3.3.1",
        ),
        ServerPolicyRule(
            id = GONIC_EMPTY_PODCAST_LISTS_AS_NULL,
            serverType = TYPE_GONIC,
            auditedVersion = "0.23.0",
            reason = "With no podcast channel getPodcasts answers \"channel\": null, and with no episode getNewestPodcasts answers " +
                "\"episode\": null, where the other servers leave the list out or send [] (confirmed live, with and without a channel " +
                "that has no episode; such a channel leaves its own episode member out).",
            source = "docs/api/evidence/server-gonic.md section 3 'Podcasts, radio, shares, scan, lyrics' lines 139-140 and section 10 " +
                "line 407 (server source S/handlers_podcast.go:20-25,36-40, S/spec/spec.go:449-455)",
            finding = "F-17",
            confirmed = true,
            confirmedVersions = listOf("0.23.0"),
            lastConfirmedDate = "2026-12-29",
            lastConfirmedServerVersion = "0.23.0",
        ),
        ServerPolicyRule(
            id = AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY,
            serverType = TYPE_AMPACHE,
            auditedVersion = "8.4.0",
            reason = "Every write of a playlist sets its visibility: updatePlaylist without public makes it private (seen with a rename " +
                "and with an added song), and createPlaylist with playlistId, which replaces the songs, makes it public. public=true " +
                "in an updatePlaylist makes it public, and public=false leaves it private, as leaving public out does (its source " +
                "reads false as sent; only 0 and empty values are dropped). So no write leaves the visibility as another client set it.",
            source = "docs/api/evidence/server-ampache.md section 3 'Playlists' line 149, section 10 line 387 " +
                "(server source OpenSubsonic/Handler/PlaylistHandler.php:244,291)",
            finding = "F-18",
            confirmed = true,
            confirmedVersions = listOf("8.4.0"),
            lastConfirmedDate = "2026-11-26",
            lastConfirmedServerVersion = "8.4.0",
        ),
    )

    /**
     * True when the official documentation of the server in [profile] says it does not implement
     * [operation]: an active rule of that server type lists it in
     * [ServerPolicyRule.documentedUnsupportedOperations], and the server's version is one the documentation covers
     * ([ServerPolicyRule.documentedFromVersion] to [ServerPolicyRule.documentedUntilVersion]). A profile with no
     * readable server version is not covered, so no declaration applies to it. False for an unknown type and for every
     * operation no rule lists: no declaration is defined today, and the radio operations have none because no
     * server's documentation says it lacks internet radio. [rules] is for tests.
     */
    @JvmOverloads
    fun documentsUnsupported(profile: ServerProfile, operation: String, rules: List<ServerPolicyRule> = RULES): Boolean =
        rules.any { rule ->
            operation in rule.documentedUnsupportedOperations && isActive(rule, profile, allowUnconfirmed = true) &&
                documentationCovers(rule, profile.serverVersion)
        }

    private fun documentationCovers(rule: ServerPolicyRule, serverVersion: String?): Boolean {
        if (OperationVersions.parse(serverVersion) == null) return false
        val aboveFrom = rule.documentedFromVersion?.let { (OperationVersions.compareVersions(serverVersion, it) ?: return false) >= 0 } ?: true
        val belowUntil = rule.documentedUntilVersion?.let { (OperationVersions.compareVersions(serverVersion, it) ?: return false) <= 0 } ?: true
        return aboveFrom && belowUntil
    }

    /** The rule with this [id], or null when there is none. */
    fun byId(id: String): ServerPolicyRule? = RULES.firstOrNull { it.id == id }

    /**
     * True when [serverType] (the `type` a server sent) is [rule]'s server type: exact, ignoring
     * case. False for null, empty and blank.
     */
    fun matchesType(rule: ServerPolicyRule, serverType: String?): Boolean =
        !serverType.isNullOrBlank() && rule.serverType.equals(serverType, ignoreCase = true)

    /**
     * Every rule about the server in [profile], active or not (an empty list for an unknown or empty
     * type). Use it to list, not to decide: decide with [isActive].
     */
    fun rulesFor(profile: ServerProfile): List<ServerPolicyRule> = RULES.filter { matchesType(it, profile.type) }

    /**
     * True when [rule] applies to the server in [profile] and the caller may act on it: the type
     * matches and the rule is confirmed. An unconfirmed rule is active only when the consumer passes
     * `allowUnconfirmed = true`, that is, when it has decided that source evidence alone is enough
     * for what it does (for example a hint text). The default is false; only [documentsUnsupported] passes true today.
     */
    @JvmOverloads
    fun isActive(rule: ServerPolicyRule, profile: ServerProfile, allowUnconfirmed: Boolean = false): Boolean =
        matchesType(rule, profile.type) && (rule.confirmed || allowUnconfirmed)

    /** [isActive] for the rule with this [ruleId]; false when there is no such rule. */
    @JvmOverloads
    fun isActive(ruleId: String, profile: ServerProfile, allowUnconfirmed: Boolean = false): Boolean {
        val rule = byId(ruleId) ?: return false
        return isActive(rule, profile, allowUnconfirmed)
    }

    /** The rules of [profile]'s server that [isActive] accepts. */
    @JvmOverloads
    fun activeRules(profile: ServerProfile, allowUnconfirmed: Boolean = false): List<ServerPolicyRule> =
        RULES.filter { isActive(it, profile, allowUnconfirmed) }
}
